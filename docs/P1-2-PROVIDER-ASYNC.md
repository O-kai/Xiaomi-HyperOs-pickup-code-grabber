# P1-2 立项：`TodoProvider.onSms` 异步化（入队 + 快速回执）

> 立项日期：2026-12-31　基线：`19cb55d`　状态：已实施（见 §8）
> 关联：`docs/AUDIT-2026-12-31.md` §4 P1-2

## 1. 背景

`TodoProvider.onSms` 目前是同步处理：Hook 进程（短信 Provider / 短信 App / system_server）
通过 `ContentResolver.call` 进入模块进程后，**在 Binder 线程上依次执行**：

1. 规则预检 + `PickupExtractor.extract`；
2. `PickupRepository.ingest`（Room 事务：查重、插入、更新来源/地点、写事件表）；
3. `TodoWriter.handleDetailed`（多目标 `activeTodoExists` 探针 + `writeTodoFor` + `fillBlank`，
   其中含 su/sqlite3 调用，单次 15s 超时，失败回退一次性 su 5 路径 × 15s）；
4. `Notifier.notifyCodes`（通知构建、渠道创建、快照查询）；
5. `DiagEvents.record`（事件文件整文件重写）。

调用方在 `SmsBridge.dispatch` 里同步等待 `ContentResolver.call` 返回；通知通道
`NotiRelay` 已在后台线程调用，但同样占用 Provider 的 Binder 线程。

### 影响

- **短信入库被拖慢**：telephony/短信进程的 Hook 线程在 `call` 上等待；root 授权弹窗
  未处理或 sqlite 锁等待时，一次调用可阻塞数十秒。
- **Binder 线程池耗尽**：多条短信/通知并发时，Provider 的 Binder 线程被 su 占满，
  后续 `markDone`、`appParcelEnabled`、自检回执也排队。
- **P1-1 已拆分锁**：`DEDUP_LOCK` 不再持锁写库，但慢 IO 仍在调用线程上，只是把
  “锁阻塞”变成了“Binder 线程阻塞”。

## 2. 目标与非目标

### 目标

- `onSms` 的 Binder 调用在**毫秒级**返回（参数校验 + 特征词预检 + 持久化入队），
  不执行 Room、su、通知构建。
- 事件**不丢**：入队前落盘（原子写），进程被杀后下次 Provider 被唤起/下一条短信到达
  时按序恢复处理。
- 处理结果可观测：`ingestResult` 按事件 id 查询；链路测试走真实异步链路并轮询结果。
- 保持既有协议兼容：`SmsBridge` / `NotiRelay` 只关心 `rc`；链测回执字段不变。
- 不违反“打开 App 不许调 su”：队列恢复只在收到新事件/用户主动 root 操作时触发，
  `Application.onCreate` 与 `Provider.onCreate` 不主动 drain。

### 非目标

- 不改变 `onAppParcel` 的同步契约：外部 App 生产者依赖同步 `rc=-1` 决定是否重试，
  异步化会破坏失败重试语义；调用频率低，保留同步，后续如需要另立项。
- 不改变 `markDone` 的同步回执：通知动作/链测需要立即知道结果；调用频率低。
- 不引入 JobScheduler/WorkManager 等新组件；持久队列 + 进程内消费者 + 下次唤起恢复
  已覆盖主要场景，避免额外权限/ROM 限制。
- 不改变提取规则、去重语义、通知内容与写入目标。

## 3. 方案选型

| 方案 | 说明 | 结论 |
|---|---|---|
| A. 同步 + 缩短超时 | 把 su 超时从 15s 降到 3s，失败即放弃 | 不采用：会静默丢写入；Binder 仍被慢 IO 占用 |
| B. 持久入队 + 快速回执 + 单线程消费 | `onSms` 落盘即返回 `queued`；后台单线程按序执行原处理逻辑；`ingestResult` 查询 | **采用** |
| C. 独立进程 / JobScheduler | 把处理搬到独立进程或 JobService | 不采用：增加组件与 ROM 后台限制风险；Provider 同进程已能唤醒 |

## 4. 详细设计

### 4.1 组件

- **`SmsIngest`**（新）：从 `TodoProvider` 抽出的单条事件处理器。输入
  `(ctx, sender, body, ts, test)`，执行原 `feature=true` 之后的完整逻辑
  （黑名单、提取、Room ingest、`TodoWriter.handleDetailed`、通知、`DiagEvents`），
  返回与原 `onSms` 相同字段的 `Bundle`。
- **`SmsIngestQueue`**（新）：持久队列 + 单线程消费者 + 结果缓存。
- **`TodoProvider`**：
  - `onSms`：校验 → 特征词预检 → 入队 → 返回 `queued`；入队失败回退同步；
  - `ingestResult`：仅自身 UID，按 `event_id` 查询处理结果；
  - `sync=true`：仅自身 UID 生效，跳过队列直接同步处理（单测/兜底）。
- **`ChainTestActivity`**：调用 `onSms` 后若 `queued`，轮询 `ingestResult` 直到完成/超时。

### 4.2 队列模型

- 目录：`<filesDir>/sms_queue/`（应用私有，卸载即删）。
- 一条事件一个 JSON 文件，字段：`id`、`sender`、`body`、`ts`、`test`、`enqAt`。
- 文件名：`<13 位毫秒时间戳>-<4 位序号>-<8 位随机>.json`，按文件名排序即入队顺序。
- 写入：先写 `.tmp` 再 `renameTo`，避免半截文件；失败删除临时文件并返回 `null`，
  调用方回退同步处理。
- 上限：最多 100 条待处理；超出时删除最旧文件并记录日志。超过 7 天的文件在入队时清理。
- 隐私：正文只存在于应用私有目录的队列文件，处理成功/失败后立即删除；不入日志。

### 4.3 消费者

- 单线程 `ExecutorService`（守护线程 `pickup-sms-ingest`），`drain` 循环按文件名顺序
  逐个读取、处理、记录结果、删除文件。
- 每轮重新列目录，处理期间新入队的事件会被同一轮看到；`finally` 中若仍有积压则重新调度，
  避免“刚好在列目录之后入队”的遗漏。
- 处理异常：捕获 `Throwable`，记录日志与结果（`rc=-2, status=process_failed, diag=...`），
  删除该文件，避免坏事件卡死队列。
- 结果缓存：进程内 `LinkedHashMap` 保留最近 256 条 `event_id → Bundle`；
  `ingestResult` 命中返回 `done=true`，未命中返回 `done=false`。
- 恢复：不自动在 `Application.onCreate`/`Provider.onCreate` 启动消费者；
  下一次 `onSms` 入队会触发 drain，先处理积压再处理新事件。
  这样用户只是打开 App 不会触发 su 授权弹窗；积压事件也不会丢。
  （曾考虑在 `TodoWriter.runViaRootShell` 成功后顺手 drain，但 `TodoWriter` 属于离线规则
  回归的编译依赖链，引用本队列会拖入 Room/AndroidX；当前不实现，靠下一条事件恢复。）

### 4.4 协议变更

`onSms` 非同步模式成功入队：

```
rc=0
status="queued"
queued=true
event_id="<id>"
result="[]"
```

`ingestResult`（method，arg=event_id 或 extras.event_id）：

```
done=true|false
rc=0
（done=true 时携带与 onSms 原回执一致的字段：
  status / code_count / written_count / dedup_count / failed_count / diag / result）
```

`sync=true`：仅 `CallerPolicy.isSelf(uid)` 生效；否则忽略，仍走队列。

### 4.5 调用方适配

- **`SmsBridge.dispatch`**：无需改动；`rc=0` 即视为已接受。Provider 返回后立即释放
  telephony/短信进程的 Hook 线程。
- **`NotiRelay`**：无需改动；日志 `accepted=(rc==0)` 语义不变。
- **`ChainTestActivity`**：识别 `queued`，每 500ms 轮询 `ingestResult`，最长 25s
  （限流 120 次/60s 内）；超时给出明确文案，不误报为“写入失败”。
- **`HonorProviderSafetyTest`**：使用 `sync=true` 保持同步断言（仅自身 UID）。

### 4.6 安全

- 队列目录在应用私有存储，无跨进程读取面。
- `ingestResult` 只允许自身 UID；`sync` 只允许自身 UID。
- 队列项仍受 `onSms` 入口的调用方白名单、限流、正文长度、sender 长度、未来时间钳制约束。
- 日志不打印正文；`DiagEvents` 仍按原隐私策略记录。

## 5. 风险与对策

| 风险 | 对策 |
|---|---|
| call 返回后进程被冻结/杀死，后台线程未跑完 | 队列文件落盘；下次 `onSms` 入队或 root 操作触发恢复；事件不丢 |
| 同一事件被多个 Hook 点重复投递 | 队列按 `eventHash` 去重（Room）与 `TodoWriter` 去重集合兜底；`enqueue` 不去重（保持与原同步路径一致） |
| 队列顺序与并发 | 单线程消费者按文件名顺序；`TodoWriter` 已有 `DEDUP_LOCK`/`WRITE_LOCK` |
| 队列积压占空间 | 上限 100 条 / 7 天清理；每条正文 ≤4000 字符 |
| 入队失败（磁盘满/IO 异常） | 返回 `null` → Provider 回退同步处理，不丢事件 |
| 打开 App 触发 su 弹窗 | 启动路径不 drain；仅新事件/用户主动 root 操作触发 |
| 链测轮询触发限流 | 500ms 间隔 + 25s 上限（约 50 次），低于 120 次/60s |

## 6. 测试计划

- 单测（Robolectric）：
  - `onSms` 非同步返回 `queued` + `event_id`，不阻塞；随后 `ingestResult` 返回 `done=true`
    且 `status` 与同步路径一致；
  - 入队后队列文件被消费并删除；
  - 同一事件重复入队，第二次结果为 `deduplicated`；
  - 坏队列文件被跳过并清理，不阻塞后续事件；
  - 队列上限/过期清理；
  - `ingestResult` 非自身 UID 被拒；
  - `sync=true` 仅自身 UID 生效。
- 既有测试：`HonorProviderSafetyTest` 改 `sync=true` 后全部通过；
  `AppParcelProviderTest` / `AppParcelFlowTest` 不变。
- 离线回归 `tools/run_all_tests.sh`、Gradle 单测、lint、生产签名构建。
- 真机 K90：覆盖安装、冷启动、`onSms` 入队日志、链测走异步结果。

## 7. 回滚

- 代码回滚：`git revert` 本次提交即可恢复同步 `onSms`；队列目录在应用私有存储，
  回滚后旧版本不会读取，卸载/清除数据即删。
- 运行期开关（不引入）：如需临时关闭异步，可在 `TodoProvider` 强制 `sync=true` 分支，
  但会失去本次收益，不作为常规手段。

## 8. 实施记录

- 新增 `app/src/io/github/okaidev/pickupcode/SmsIngest.java`、`SmsIngestQueue.java`；
  `TodoProvider` 抽出 `onSms` 处理逻辑、新增 `ingestResult` 与 `sync` 分支；
  `ChainTestActivity` 轮询异步结果；`HonorProviderSafetyTest` 使用 `sync=true`；
  新增 `SmsIngestQueueTest`（5 项：快速入队+结果、重复去重、坏文件跳过、查询鉴权、sync 仅自身）。
- 诊断报告基本信息增加“待处理短信事件”计数（只数 `sms_queue/*.json`，不引队列类）。
- 同轮 P3 加固：`Notifier` 渠道按需创建（`getNotificationChannel == null` 才建，保留清除后重建）；
  `DiagEvents.append` 改为追加写、超过 96KB 再压缩；`scope.list` 补齐 AOSP/ColorOS/华为/小米短信包名。
- 验证结果见 `CHANGELOG.md` 与 `docs/AUDIT-2026-12-31.md` 更新记录。
