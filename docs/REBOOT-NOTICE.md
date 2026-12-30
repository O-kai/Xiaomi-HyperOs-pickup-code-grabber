# 重启提示的判定与校验

> 本文是「升级后要不要提示重启」的**唯一判定依据**。
> 每次发版必须走一遍本文的校验流程——这条判断错了，用户要么白重启一遍（烦），
> 要么漏掉必要的重启（功能不生效，以为坏了来报 bug）。

## 一、判定只有一条

> **从你上次跑的版本（seenCode）升到当前版本，中间有没有跨过「改了系统进程代码」的版本？**

跨过 → 系统进程里还是旧 hook，必须重启才生效 → 提示。
没跨过（同一 hook 纪元内只改了 App 内代码）→ 不提示，用更新弹窗说明即可。

```java
// app/src/io/github/okaidev/pickupcode/RebootNotice.java
/** 最近一次改了系统进程/目标 App Hook 的版本码（hook 纪元）。
 *  4.4.0(440)：Flyme 抓取 + 通知钩子自检；4.5.0(450)：PR #21（API 102、菜鸟/拼多多、背屏等）；
 *  4.5.0.dev(451)：静态作用域 + XposedEntry 新增 ColorOS 短信分支 */
public static final int HOOK_EPOCH_CODE = 451;
```

判定函数：

```java
public static boolean shouldNotify(int seenCode) {
    if (seenCode == 0) return true;        // 首次安装 / 没记录过版本：一律提示
    return seenCode < HOOK_EPOCH_CODE;     // 只有跨过 hook 改动的那一版升上来才提示
}
```

例：`4.4.0(440) → 4.5.0(450)` 合入 PR #21 后新增了 API 102 入口与目标 App Hook，
纪元置 450，`shouldNotify(440)` = true → 装完提示重启；同纪元内（seenCode ≥ 450）升级不提示。
`4.5.0(450) → 4.5.0.dev(451)` 改了静态作用域与 `XposedEntry` 的 ColorOS 短信分支，
纪元置 451，`shouldNotify(450)` = true → 从 450 升上来提示重启；同版 451 不提示。

`NEEDS_REBOOT` 仍保留，但改为推导值 `HOOK_EPOCH_CODE == ReleaseNotes.CURRENT_CODE`
（表示「本版就是改了 hook 的那一版」），不再手写 true/false。

**为什么首次安装除外**：LSPosed 只在进程启动时注入，刚装完不重启什么都抓不到，
用户会以为「装完就能用」。

### 什么算「系统进程代码」

- `XposedEntry` 里的 Hook 注册、Hook 方法体
- `NotiHook` / 短信 Provider 相关 Hook
- 跑在 `system_server`、`com.android.providers.telephony`、`com.android.mms` 里的任何代码
- 新增/删除 Hook 点、改 Hook 的作用方法签名
- 静态作用域清单变更（`module.prop`/`scope.list`）需要 LSPosed 重新读取，同样按改了 Hook 处理

### 什么不算（不要设 true）

- UI 层：`LauncherActivity`、各 Activity、`UiKit`、`WidgetPin`
- 纯规则：`rules/rules.json`、`sms-cases.txt`
- 只跑在 App 自己进程里的工具类
- 文档、注释、测试

> 拿不准就问：**这段代码如果不重启，会不会还是旧的？**
> 会 → 算；不会 → 不算。

## 二、发版时怎么判断（一条命令）

```bash
git log --oneline 上一个tag..HEAD -- app/src/io/github/okaidev/pickupcode/XposedEntry.java \
    app/src/io/github/okaidev/pickupcode/NotiHook.java
```

- **有输出** → 改过系统进程/目标 App Hook → 把 `HOOK_EPOCH_CODE` 改成**这一版的 versionCode**
  （如 4.5.0/450 → `HOOK_EPOCH_CODE = 450`）
- **没输出** → 没改 → `HOOK_EPOCH_CODE` 保持不变（同纪元内的补丁版不弹重启提示）

> 4.4.0(440) 改了 system_server 侧的通知自检与 Flyme 抓取 → 纪元 440；
> 4.5.0(450) 合入 PR #21（API 102、菜鸟/拼多多、背屏宿主等 Hook）→ 纪元置 450，
> 保证从 4.4.0 及更早版本升上来的用户收到提示。
> 判断只看「这段代码在不在 system_server / 目标 App 里跑」，不看「这版主要是 UI 还是功能」。

体检里的「通知钩子」那一项会顺带做同一件事的运行时判定：包是这次开机之后装的，
就直接提示「system_server 里跑的还是旧代码，重启后再体检」。两者结论一致，
只是一个在启动时提醒，一个在体检时解释原因。

## 三、判定表（发版前核对）

| 场景 | 结果 | 说明 |
|---|---|---|
| 首次安装 / seenCode=0 | **提示** | LSPosed 要重启才注入 |
| 升级，跨过 hook 纪元（seenCode < HOOK_EPOCH_CODE） | **提示**，点叉后仍会提醒直到重启 | 不重启功能不生效 |
| 升级，同一 hook 纪元内（seenCode ≥ HOOK_EPOCH_CODE） | 不提示 | 同纪元内补丁/重装（如 450 同版重装） |
| 已重启过（开机晚于安装） | 不提示，并清掉 dismissed | 已经生效了 |

## 四、校验步骤（每次发版必做）

### 1. 判断常量该不该改

见第二节那条 `git log` 命令。

### 2. 跑单测

```bash
bash tools/run_all_tests.sh
```

`FeatureTest.rebootNoticeTests()` 会断言当前行为：`shouldNotify(0)` 与
`shouldNotify(HOOK_EPOCH_CODE - 1)` 为 true、`shouldNotify(HOOK_EPOCH_CODE)` 为 false、
当前 `NEEDS_REBOOT` 为 true（4.5.0(450) 含 PR #21 的 Hook 改动）。
以后哪版改了 hook、把 `HOOK_EPOCH_CODE` 抬到本版 versionCode 时，测试会随常量联动并提醒更新期望。

### 3. 真机验证

| 场景 | 做法 | 期望 |
|---|---|---|
| 本版需要重启 | 装上一版 → 覆盖装新版 → 冷启动 | 出现重启卡 |
| 本版不需要重启 | 同上 | **不出现**重启卡 |
| 重启后消失 | 出现卡片后重启手机 → 再打开 | 卡片不再出现 |
| 首次安装 | 卸载 → 全新安装 → 打开 | 出现重启卡（含作用域提示） |

### 4. 文案一致性

如果这版不需要重启但卡片还是弹了，或者卡片说「建议重启」但文案讲不出为什么要重启，
说明判定和文案对不上，先修再发。

## 五、为什么只有一部分改动需要重启

**本质原因**：LSPosed 只在「进程启动时」注入一次，注入后代码就固定了。
所以「改了哪个进程里的代码」，就要「重启那个进程」。

我们模块的 hook 分在三种进程里：

| 进程 | 里面跑什么 | 能单独重启吗 |
|---|---|---|
| App 自己（`io.github.okaidev.pickupcode`） | UI、数据库、工具类 | ✅ 装新包时系统自动杀，不用管 |
| `com.android.mms` | 短信应用的多点冗余 Hook（S2-S11） | ✅ 杀了几秒自恢复 |
| `com.android.phone` | 短信 Provider 的 insert Hook（S8） | ✅ 杀了几秒自恢复（期间短暂断信号） |
| **`system_server`（`android`）** | **`NotiHook` 通知管线 + `ColorOsProviderWake`** | ❌ **杀掉 = 软重启** |

所以判定标准只有一条：

> **这次改的代码，有没有落在 `system_server` 里？**
> 落在里面（`NotiHook.java` / `ColorOsProviderWake.java`）→ 必须重启。
> 没落在里面 → 不用重启（用户无感）。

### 实测记录（HyperOS，2026-12-03）

**短信链路可 kill 重载**：

```
kill 前 pid: 29831 (com.android.mms)
$ su -c 'killall com.android.mms'
kill 后 pid: 18374                        ← 系统自动拉起
LSPosed 日志: S6 OK (BeidouSmsReceiver)   ← 自动重新注入
kill 前插短信 → 识别 ✅    kill 后插短信 → 识别 ✅
```

**短信 Provider 可 kill 重载**：

```
kill 前 pid: 5968 (com.android.phone)
$ su -c 'killall com.android.phone'
kill 后 pid: 12066
日志: S8 OK ... (bulkInsert disabled)     ← 加载的是 4.3.0 新代码
信号: 5G 正常（没影响通话数据）   短信识别: 正常
```

**结论**：4.2.0 → 4.3.0 只改了 bulkInsert 这一个 Hook（在 `com.android.phone`），
理论上可以不重启手机完成升级——但这**不代表所有版本都能这么干**。

### 为什么不做「自动重载」功能

技术上可行（App 有 root，能 `su killall`），但**不建议**：

1. 要维护一张「版本 → 改了哪些进程」的表，漏填就出错
2. 自动杀系统进程风险不对称——万一某台机器卡住，用户会以为 App 把手机搞坏了
3. 大多数版本会同时动 `system_server`，那时还是得重启，按钮用不上

### 提示的边界：温和，但不确定的不做

**曾经做过一版、又被撤掉的方案**（记录在此，避免以后重犯）：

新增体检项「系统进程代码」，靠「开机时间 vs 安装时间」判断有没有重启过，
没重启就把首页状态卡从「一切正常·已激活」改成红色「重启一次后生效」。

撤掉的原因：

| 风险 | 后果 |
|---|---|
| 用户改过系统时间 | 判断反了 |
| 某些 ROM 的 `elapsedRealtime` 异常 | 判断反了 |
| 多用户 / 应用分身 | 可能永远判为「未重启」 |

**一旦判错，用户重启多少次首页还是红字**——把人卡在无效重启里，比不提示更糟。

**现在的原则（用户定）**：

> 宁可少提示、温和提示，也不要不确定的、阻断性的异常态。

理由：即使规则没热更成功，用户用旧规则也能正常工作；
在首页放个感叹号把「没重启」这种小事放大成「你有问题」，反差太大。

**所以最终做法**：只在可关闭的升级卡里说一句，包括那个最容易困惑的点：

> 短信和通知的识别代码要重启才换。没重启时「一键链路测试」能通过，
> 但实际收发可能抓不到。重启后这条自动消失。

用户关掉就不再来烦；判断错了最多多一句废话，不会阻断使用。

## 六、与其他文档的关系

| 文档 | 管什么 |
|---|---|
| `version.properties` | 版本号本体（两个字段，不推导） |
| `docs/VERSION-MAP.md` | 版本号规范与语义 |
| `docs/RELEASE-CHECKLIST-4.0.md` | 发版操作清单 |
| **本文** | 重启提示怎么判、怎么验、怎么重载 |
| `ReleaseNotes.HIGHLIGHTS` | 本版更新说明（只放当前版本新增） |
| `docs/19-flyme-adaptation.md` | 魅族适配现状与待办后端补齐方法 |
