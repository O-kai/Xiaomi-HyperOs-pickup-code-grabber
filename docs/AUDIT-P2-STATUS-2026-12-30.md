# 审计 P2 项处置记录（2026-12-30 · 4.5.0.dev）

> 对应 `_tmp/audit-report-20261221.md` 的 P2-1 ~ P2-6。原则：低风险、可回归的先落地；
> 涉及系统链路或大改动的保留现状并写清原因，不做一次性大重构。

## P2-1 targetSdk 34 兼容性

- **状态**：已升级 `targetSdk 34 → 35`（`app/build.gradle`），版本进入 `4.5.0.dev(451)`。
- **依据**：
  - 随包 `assets/sqlite3/sqlite3` 与 `lib/*.so` 的 ELF `PT_LOAD` 对齐均为 **16384**，满足 16KB 页设备。
  - 主题加 `android:windowOptOutEdgeToEdgeEnforcement=true`（AppTheme.NoActionBar / Dark / Wallpaper / Transparent），
    保持现有自绘布局，避免 targetSdk 35 强制 edge-to-edge 后状态栏/手势条遮挡。
  - K90（Android 17 / API 37）覆盖安装实测：首页、设置、取件记录、负一屏/桌面组件正常，无 crash。
- **保留项**：完整 edge-to-edge 适配与 targetSdk 36+（predictive back / 大屏适配）另立专项，不混入本版。

## P2-2 导出组件攻击面

- **状态**：已做保守加固。
  - `WidgetAddActivity`：API 34+ 在能取到调用方包名时用 `getLaunchedFromPackage()` 校验，只接受默认桌面、
    系统或自身拉起；取不到调用方（null，例如 adb shell）时保持旧行为不阻断（真机桌面静态快捷方式入口不受影响）。
  - `MiuiPickupWidgetProvider` / `MiuiSmallPickupWidgetProvider`：自定义 `miui.appwidget.action.APPWIDGET_UPDATE`
    必须带非空 `appWidgetIds` 才触发刷新。
  - `TodoProvider`：保留原有 UID/包名白名单，新增按调用方 UID 的 60 秒 120 次速率限制
    （`IpcRateLimiter`，超限返回 `rate_limited`）。
- **保留项**：`TodoProvider` 仍必须 exported（系统进程唤醒）；`WidgetAddActivity` 在 API < 34 或调用方包名为 null
  时无法校验；MIUI 自定义广播仍可被伪造触发刷新（仅资源消耗，不涉及数据读写）。如后续要更严格，需要系统级签名权限方案，
  会牵动桌面/系统广播链路，暂不冒险。

## P2-3 用户正则运行时 ReDoS

- **状态**：已落地。
  - `UserRules`：正文进入正则前统一截断到 `MAX_MATCH_TEXT = 1024`（`matchInput`，覆盖 `matchCode`/`matchCodes`/`tryMatch`/地点正则）。
  - `UserRules.scanDangerous` 新增拦截「括号内多分支再套量词」（如 `(a|aa)+`）。
  - `PickupExtractor` 增加 `MAX_BODY_CHARS = 4096` 的正文兜底截断（Provider 入口本身已限制 4000）。
  - 回归：`UserRulesTest` 增加多分支套量词拦截、正文上限截断、超长后段不参与匹配等断言。
- **保留项**：Java `Pattern` 无协作式中断；仍建议后续评估更严格的正则子集或 RE2/J，但不阻塞当前版本。

## P2-4 跨进程残留文件口径

- **状态**：已收口。
  - `RuntimePaths` 集中声明 `WIDGET_BACKDROP_TMP`（`/data/local/tmp/pickup_bd.png`）与
    `SELFTEST_DB`（`/data/local/tmp/pickup_selftest.db`）；`WidgetBackdrop` / `Repair` 改为引用常量。
  - `Repair.cleanupLegacy` 与 `purgeSyncDir` 清理范围补上上述临时文件；卸载说明补充 Hook 轨迹文件。
- **现状口径**：
  - 卸载时系统自动删：应用私有目录（含 sqlite3/依赖库、Room、设置、诊断事件）。
  - 仍在 `/data/local/tmp/pickup_sqlite/` 的少量文本：`app_state.json`、`enable_noti_hook`、`user_rules.json`
    （约 5KB；系统进程免 root 读取所必需）；「卸载前清理 → 彻底清理」可全部删除。
  - 导出诊断可能创建 `hook_trace.log` / `/data/misc/radio/pickup_hook_trace.log`；彻底清理会一并删除。

## P2-5 架构文档超前与超大文件

- **状态**：部分完成，按渐进方式推进。
  - `docs/ARCHITECTURE-4.0.md` 增加现状校正，第二节改为实际单 `:app` 模块结构，目标多模块标注为未落地。
  - `docs/TOOLCHAIN.md` 按实际工具链重写（Gradle 9.3.1 / AGP 9.1.1 / JDK 21 / compileSdk 37 / targetSdk 35 / API 102）。
  - `docs/DECISIONS.md` 增加 D-24（targetSdk 35），D-23 标记被取代；`docs/modern-xposed.md` 历史测试段加时间边界说明。
  - 代码拆分第一轮：
    - `Diagnostics` 脱敏逻辑抽到 `DiagSanitizer`（`Diagnostics.sanitize` 保留转调）。
    - `NubiaNotesBackend` 的 XML 编解码/条目操作抽到 `NubiaXmlCodec`（旧静态入口保留转调，测试无需改调用）。
  - 代码拆分第二轮（2026-12-31）：
    - `UiKit`（1124 → 791 行）：弹窗实现 → `UiDialog`；开关绘制/交互 → `UiSwitch`（`UiKit.Switch` 继承并保留 OnToggle API）；
      两端行 → `UiSplitRow`（`UiKit.SplitRow` 继承）。`UiKit` 保留全部旧入口转调。
    - `TodoWriter`（1196 → 858 行）：纯文本规则/来源/黑名单 → `TodoContent`；Nubia 写入/分组/已取件 → `TodoNubia`。
    - `Diagnostics`（1772 → 1384 行）：报告生成、JSON、导出 → `DiagReport`（探针与体检仍在 Diagnostics）。
    - `WidgetSettingsActivity` / `MiuiWidgetSettingsActivity`：纯颜色计算 → `WidgetThemeMath`；
      色盘/色阶条/配色按钮构造 → `WidgetAppearanceUi`（两端共用，去掉重复实现）。
    - `LauncherActivity`（4834 → 4639 行）：外部链接/反馈渠道 → `AppLinks`；长文案与致谢名单 → `AppTexts`；
      版本/协议/关于弹窗 → `AboutUi`。
    - 新增 `SplitLogicTest` 覆盖 `WidgetThemeMath` 与 `TodoContent` 纯逻辑；Gradle 单测 91 / 0 失败。
  - 代码拆分第三轮（2026-12-31 续）：
    - 新增 `WidgetSettingsBaseActivity`：桌面 / 负一屏组件设置页 44 个完全相同的字段与方法上移基类
      （外观、色盘、透明度、预览抓背景、无障碍引导、主题分段）；两端只保留各自预览渲染与偏好钩子。
      `WidgetSettingsActivity` 1422 → 975 行，`MiuiWidgetSettingsActivity` 1632 → 1185 行。
    - `Diagnostics` 1384 → 1008 行：待办库检查、链路预演、深度探测、候选扫描、表名探测抽到 `DiagProbes`。
    - `LauncherActivity` 4639 → 4456 行：纯工具方法抽到 `LauncherUtils`，首页升级提示卡抽到 `UpgradeNotice`。
    - 门禁：`run_all_tests.sh` 全绿；Gradle 单测 91 / 0；`lintRelease` 0 Error / 336 Warning；K90 覆盖安装正常。
- **下一步拆分顺序（后续按需推进）**：纯规则/模型 → Provider contract → 数据层 → 后端适配 → UI 状态。
  当前大文件：`LauncherActivity`（UI 编排，后续可按首页/设置/规则/通知四个 tab 继续抽）、
  `MiuiWidgetSettingsActivity` / `WidgetSettingsActivity`（仅剩各自预览渲染，规模已明显收敛）、
  `Diagnostics`（体检项仍在其中，可再抽 `DiagChecks`）；每次只抽一个无状态逻辑块并保留旧入口。

## P2-6 历史文档把旧测试当现状

- **状态**：已处理。`docs/modern-xposed.md` 的原移植分支验证段增加「历史记录，当前门禁以实跑为准」；
  `docs/TOOLCHAIN.md` 已按当前实际工具链重写；本文件记录当前 P2 状态与验证。

## 2026-12-31 独立审批复核（补充）

- 新增独立报告 `docs/AUDIT-2026-12-31.md`：基线 `3413046` 全量重读 + 回归 + 生产签名构建 + K90 覆盖安装。
- 门禁更新：离线回归 24 项全绿（`ComboDataShapeTest` 扩至 D3–D13 / 36 项、`DataTest` 97 项）；Gradle 单测 **95 / 0**；
  `lintRelease` **0 Error / 328 Warning**；生产签名 APK（4.5.0.dev / 451，SHA-256 `64dd8771…`）构建成功。
- 两轮共修 29 项（A1–A29）：配置快照黑名单缺省、`SystemDirectWriter` 超时/临时文件、便签 HTML 转义、分条通知撤销、
  异步弹窗生命周期、导入校验/大小上限/事务、`todo_mode` 回写、`markDone` 纯数字码、`ProcessSync` 去反射、旧目录文案、Locale、
  `RootShell` 预算/队列、`HookConfig` 快照就绪、桌面探针权限、链路测试回执；以及 `DEDUP_LOCK`/`WRITE_LOCK` 拆分、
  写库诊断 ThreadLocal、诊断 su 位置参数与 shell 转义、小米笔记 chmod 写后恢复 660、诊断导出默认不含正文预览、
  `NotiRelay` 队列、兜底节流原子化、死代码清理、`isValidCode` 收紧、截图降采样。
- 仍待处理：**P1-2 `TodoProvider.onSms` 同步执行 Room + su + 通知**（异步化架构专项）；P3 项（Hook 轨迹 666、Notifier 渠道重复创建、
  `UserRules.lastHitRule` 进程级、拆分等），详见报告 §4。P1-1 与 P2 已处理。

## 2026-12-31 P1-2 异步化与 P3 加固（补充）

- 新增立项/设计 `docs/P1-2-PROVIDER-ASYNC.md` 并实施：`TodoProvider.onSms` 持久入队 + 快速回执，
  `SmsIngest`/`SmsIngestQueue` 后台单线程消费，`ingestResult` 查询；`ChainTestActivity` 轮询；
  `SmsIngestQueueTest` 5 项。
- 同轮 P3：`Notifier` 渠道按需创建、`DiagEvents` 追加写 + 阈值压缩、`scope.list` 补齐短信包名、
  诊断报告显示待处理短信事件。
- 门禁更新：离线回归 24 项全绿（1071 断言）；Gradle 单测 **100 / 0**；`lintRelease` **0 Error / 328 Warning**；
  生产签名 APK（4.5.0.dev / 451，SHA-256 `ae0aa3eb…`）构建成功；K90 覆盖安装冷启动正常。
- 累计三轮共修 33 项（A1–A33）。剩余仅 P3：`SmsAudit` 轨迹 666、`UserRules.lastHitRule` 进程级、
  `Notifier` 重复刷新评估、`LauncherActivity` 等继续拆分；P1-1/P1-2/P2 已处理。

## 2026-12-31 静态作用域（补充）

- `module.prop` 设 `staticScope=true`；新增 `XposedTargets` 单一事实源，`scope.list` 与 `XposedEntry`
  注入目标一一对齐（补齐 9 个桌面包、`com.oplus.mms`；移除无专用 Hook 的 AOSP/Google/华为/旧 ColorOS/
  `com.miui.mms` 短信包，短信入库由 telephony provider 覆盖）。
- 新增 `ScopeListTest`：强制 `staticScope=true`、API 102、清单与 `XposedTargets` 一致、含 `system`
  不含 `android`、无重复；以后新增可选应用漏改清单会单测失败。
- 门禁更新：离线回归 24 项全绿（1071 断言）；Gradle 单测 **102 / 0**；`lintRelease` **0 Error / 328 Warning**；
  生产签名 APK（4.5.0.dev / 451，SHA-256 `fcbc4af0…`）构建成功；K90 覆盖安装冷启动正常。
- 累计四轮共修 34 项（A1–A34）。静态作用域在 LSPosed 管理器页面的实际显示/重启生效待真机确认。

## 2026-12-31 App 内更新日志与重启纪元（补充）

- `ReleaseNotes` 换为 4.5.0.dev 五项要点（后台写入、静态作用域、隐私安全、识别通知、兜底细节）；
  `README` 更新版本/静态作用域/安装说明；`HOOK_EPOCH_CODE` 抬到 451（从 450 升级提示重启，同版不重复），
  `FeatureTest` 65/65。
- 门禁：离线 24 项全绿（约 1071 断言）；Gradle 102/0；lint 0E/328W；APK SHA-256 `fcbc4af0…`。
- 累计五轮共修 35 项（A1–A35）。

## 2026-12-31 P3 收尾与真机复核（补充）

- `UserRules` 溯源改 ThreadLocal、启用规则保存前强制自测；`SmsIngest` 小米路径去重通知；
  `ReleaseNotesUi` 拆分（LauncherActivity 4460→4308 行）；全部静态作用域文案按真机验证对齐；
  `Repair.scopeRequired` 只要求清单内短信 App。
- K90 重启后核对 LSPosed `modules_config.db`：原有 7 项作用域全部在 `scope.list` 清单内，无清单外条目；
  `staticScope=true` 固定可选范围（清单内按需勾选、清单外不可选）。
- 门禁：离线 24 项全绿（约 1071 断言）；Gradle 102/0；lint 0E/328W；APK SHA-256 `fcbc4af0…`；
  K90 覆盖安装冷启动正常。
- 累计六轮共修 36 项（A1–A36）。
