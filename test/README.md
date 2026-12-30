# 🧪 测试与回归

本目录是项目的**脱机回归测试**（不需要真机、不需要 LSPosed 环境）。
所有测试都用 `android.jar` 作 classpath 动态编译项目源码，可在普通 JVM 上运行。

## 目录内容

| 文件 | 说明 |
|---|---|
| `RulesRegression.java` | **官方规则引擎回归**：跑 `sms-cases.txt` 全部用例 + 冒烟自检 |
| `FullReg.java` | **全量回归（码 + 地点，20 项）**：一次性验证提取码与地点解析，含反例拦截。改规则后首选跑这个 |
| `ChannelParity.java` | **双通道一致性（7 项）**：同一段文本分别用「短信 sender」与「通知 sender」跑，结果必须完全一致。保证短信通道与通知通道共用同一套规则集、不会各跑各的 |
| `ProbeRule.java` | **单条短信分层诊断**：打印 Tier0/TierA/B/C/D 每一层是否命中、命中了什么，用来定位「这条短信为什么没识别」 |
| `ProbeTierD.java` | **TierD 评分复刻**：逐项打印特征词/动作词/码形各得几分、离阈值差多少 |
| `ProbeLook.java` | **门禁诊断**：`lookLikePickupSms` / `hasFeatureWords` / `patternAnyToken` 为何通过或失败 |
| `TierExclusionTest.java` | **语义排除回归（v3.1.0 新增，21 项）**：锁住「TierA/TierB 不得绕过 `isExcludedToken`」。一半用例验证该拦的拦住（格口号/金额/尾号/订单号/掩码手机号），一半验证真码不被误伤——**这组是红线，加新规则时最容易踩坏的地方** |
| `CallerPolicyTest.java` | **IPC 调用方白名单（4.0 Stage 0 新增，11 项）**：验证系统/电话/短信/telephony 包名放行，第三方/伪造包名/null 拒绝 |
| `SecurityChecklist.md` | **真机 IPC 安全验收清单**：未授权 `onSms`/`markDone`、旧广播、Launcher `done` extra、通知动作回归 |
| `UserRulesTest.java` | **用户自定义规则安全测试**：危险正则拦截 / 强制自测 / 50ms 熔断 / 四层发送方匹配 / 优先级 / 导入导出往返 |
| `RuleLab.java` | **规则实验台（v7 新增）**：直接加载 `rules/rules.json` 跑语料，不编译装机就能验证规则改动。改正则时先跑它，30 秒出结果；`RulesRegression` 只能跑编译进代码的那份副本 |
| `check_rules_consistency.py` | **规则三副本一致性校验**（改规则后必跑，见下）。v7 起额外校验 `dashPattern` / `alnumPattern` 两份码形正则 |
| `check_backend_structure.py` | **新后端接线结构的静态断言**（纯文本扫描源码，不编译、不跑 App）：自动判定不得把 Obsidian / nubia 偷偷选中；`SystemDirectWriter.fallback` 里必须真有 `if (… BACKEND_NUBIA/BACKEND_OBSIDIAN …) { … continue; … }` 结构（只查 `skip` 关键词能被注释骗过）；`ObsidianStore` 是**唯一** su 执行器（走 `RootShell`，且文件里不得出现 `Runtime.getRuntime` / `ProcessBuilder`）；nubia 生成的 shell 命令不含双引号；个人信息**代码与注释都扫**（代码命中即失败，注释里的手机号只 WARN 并打印行号）；`ObsidianBackend.purgeDone` 必须用归属判据 `isOwnTaskBody`；nubia 必须软删（`UPDATE notes SET deleted=1`，不得 `DELETE FROM notes`）且 `parseCleanupRows` 过 `safeXmlName` 白名单 |
| `obsidian_shell_test.py` | **Obsidian 写入命令的真 shell 行为测试**：把 Java 生成出来的命令（`ObsidianStore.appendCommand` / `writeCommand` 的等价产物）丢进**真实 POSIX shell** 执行，再断言磁盘上的文件内容 —— 追加语义、不粘行、首次只写一次头、Base64 往返（中文 / emoji）、`cp` 失败不得覆盖目标、写入失败原文件完好、命令里不得出现 `exit`。另有与 `ObsidianStore.java` 的静态一致性断言（模板片段逐字比对、`exit 1` 不得出现），Java 侧改了命令会立刻 FAIL。本机没有可用 POSIX shell 时整组 **SKIP**（不计 PASS，退出码 0）；`PICKUP_REQUIRE_SHELL=1` 可把「无 shell」升级为失败 |
| `ObsidianTextTest.java` / `NubiaXmlTest.java` | **新后端的纯逻辑回归（Java 侧，权威副本）**：路径白名单、标签规范化、任务行、勾选、purge 归属判据、XML 转义往返、去重、柜号分组。Python 侧**不再**复刻这些逻辑 —— 复刻出来的副本必然与生产代码漂移 |
| `sms-cases.txt` | 官方规则用例集（`ID｜期望码｜短信原文`，期望为 `-` 表示反例）。**已扩到 100 条**：001–039 为原有用例（033/034 是 GitHub issue #10/#11 的真实短信，036–039 是防止码形放宽引入误判的反例）；040–075 覆盖各主流快递、各锚点词（取件码/取货码/提货码/自提码/提取码/动态取件码/取件号/取货号/提货号/收货码/取件密码/凭码）、各种码形（1 位纯数字、2 位、4 段、字母前缀、混合）；076–100 是 25 条反例（银行/订单号/验证码/会员码/优惠券/挂号单/行程单/共享单车/停车/话费/授权码…） |
| `sms-corpus-public.jsonl` | **公开脱敏语料集**（100 条，含 issue #10/#11 正例与 e-mail、订单号等反例），供研究与二次开发。由 `GenCorpus.java` 从权威集导出 |
| `GenCorpus.java` | 从 `sms-cases.txt` 导出公开语料集（码与「是否反例」以权威集为准，来源与地点取引擎实际输出） |
| `DataTest.java` | 4.0 数据层单测：保留期策略、导出/导入格式往返与坏输入、规则完整性校验 |
| `FeatureTest.java` | 4.0 新功能单测：四套配色 × 明暗的对比度不变量、每日提醒调度、历史导入解析 |
| `../tools/run_all_tests.sh` | **全量离线回归的单一入口**（二十余套，800+ 项断言，以汇总表为准） |
| `../tools/soak.sh` | **真机浸泡测试**：反复走关键路径，盯崩溃 / ANR / 内存增长 / 本地库完整性 |

> 真机验证（识别 → 写入待办全链路）用 `tools/device-probe/probe.py`，见该目录 README。

## ColorOS 唤醒体检静态定位回归

```bash
sh tools/test_coloros_gate.sh
# 可选：只读验证本机系统 JAR，不要把 ROM 文件提交到仓库
sh tools/test_coloros_gate.sh /path/to/oplus-services.jar
```

只需 JDK 11+，不需要 Android SDK / Xposed / root。测试现场生成的 `.class` 与
DEX JAR，覆盖多 DEX、引用不能当定义、精确包名、坏头/越界/坏 ZIP、大小与条目预算。
Android `Build`/`Log` 用最小替身；真正被测的是 `ColorOs.containsGate` 与 DEX 探针。
这些测试只证明静态定位，不代表 Hook 已安装或冻结后的 Provider 唤醒成功。

## 设置开关交互（Robolectric / 真实 Android View 分发）

```bash
./gradlew :app:testDebugUnitTest --tests '*SwitchInteractionTest'
```

测试源码的 Gradle 权威副本位于 `app/src/test/java/`，独立于现有手工 javac 测试。
`test/ui/` 保留为审计用镜像，改动时要同步两份。

> AGP 在 Windows 上无法从含中文的 `build/` 路径加载测试类，同时要求 buildDir 与
> projectDir 在同一盘符根下。项目根构建脚本会自动把非 ASCII 检出目录的构建产物移到
> 「与检出目录同盘」的 ASCII 目录（可用 `-PpickupBuildDir` 或 `PICKUP_BUILD_DIR` 覆盖），
> 因此中文路径也能直接运行。`tools/run_all_tests.sh` 通过 `:app:printBuildDir` 读取同一构建目录，
> 不会读旧类；切换目录或 AGP 版本后第一次建议先执行 `gradlew :app:clean :app:testDebugUnitTest`。
> 同一个提交在 CI 的 Linux 上正常。覆盖轻微手指移动、超出
范围/取消手势、`performClick`、无障碍 ACTION_CLICK、键盘、禁用态、整行点击、
父子不重复触发、测量约束和目标勾选保存后重新读取。运行在 Robolectric 沙盒中，
不会改设备上的写入目标、清空本机记录、操作 root 或移除桌面小组件。

## 一键跑完全部回归

```bash
bash tools/run_all_tests.sh
```

二十余套、800+ 项断言，末尾给出汇总表。任何一项失败退出码非 0。
（具体条数以汇总表为准，随用例增减变化，不在文档里写死。）

> 本机（Windows + 离线 JDK，没有 gradle 依赖）会出现的**既有失败**，与本次新增的两个
> Python 检查无关：`FullReg` / `ChannelParity` / `PkgInputTest` 里写死了开发机上的旧仓库
> 与 SDK 绝对路径，`RulesRegression` 的依赖链会拖进 `PickupRecord`（需要
> `androidx.room` / `androidx.annotation`，离线环境没有）。
> 这两类失败会让脚本在本机报 `RESULT: 有失败项`；`新后端结构静态检查` 与
> `obsidian_shell_test.py` 应始终 `[ OK ]`。

> 注意：`test/libs/org.json.jar` 必须排在 `android.jar` 前面——
> android.jar 里的 org.json 只是空壳（调用即抛 `Stub!`），
> 真实现放在这里专供离线测试，**不会打进 APK**。

## Python 侧只保留「真 shell 行为」测试

```bash
python test/obsidian_shell_test.py      # 真 shell 行为 + 与 ObsidianStore.java 的静态一致性
python test/check_backend_structure.py  # 新后端接线结构（纯源码扫描）
```

Python 侧**只保留两件事**：真 shell 行为测试，与源码结构静态检查。

为什么不再用 Python 写「逻辑测试」：把 ObsidianStore / ObsidianBackend /
NubiaNotesBackend 的纯逻辑用 Python 再实现一遍，再拿那份 Python 实现验证它自己，
既发现不了 Java 侧漂移，也测不到任何 shell 行为；更糟的是本机没有 sh 时会**静默降级**
成 Python 参照实现，于是几十条断言变成「测 Python 文件 IO」，却照样计入 PASS。
现在：

- 纯逻辑全部交给 `test/ObsidianTextTest.java` / `test/NubiaXmlTest.java`（Java 侧权威副本，
  断言全部是固定期望值）；
- Python 只做一件事：把 Java 生成的命令丢进**真 POSIX shell** 跑，再断言落盘结果；
- 探测不到可用 shell（需要 `mkdir` / `cp` / `mv` / `tail` / `od` / `tr` / `base64` / `chmod`，
  且能在临时目录里真的写出文件）时**整组 SKIP**：打印 `SKIP`、退出码 0、**不计入 PASS**；
  设 `PICKUP_REQUIRE_SHELL=1` 可让它在没有 shell 时直接失败（给 CI 用）；
- 目标路径全部走 `tempfile.mkdtemp()`，不往仓库里写临时文件；
- 命令模板与 `ObsidianStore.java` 的对应关系由静态断言守着：模板片段逐字比对、
  `appendCommand` 里 `exit` 一律不许出现，Java 侧改了命令会立刻 FAIL。

## ⚠️ 改规则后必跑：一致性校验

官方规则在仓库里有**三份副本**，必须完全一致：

| 副本 | 作用 | 漏改的后果 |
|---|---|---|
| `rules/rules.json` | 远端热更源 | 用户拿不到新规则 |
| `app/assets/rules/rules.json` | APK 内置兜底 | 断网用户用旧规则 |
| `ExtractorRules.java` 的 `createDefault()` | 编译进代码的默认值 | **系统进程（通知/冻结兜底通道）永远跑旧规则** |

第三份最隐蔽：系统进程没有 `Context`，读不到前两份，只能用编译进去的这份。
漏改它时**短信通道是好的、界面完全看不出异常**，只有通知取件会悄悄漏抓。

```bash
python test/check_rules_consistency.py
```

脚本会一次性核对：字节级一致性、隐藏字符（BOM/零宽/NBSP/全角空格）、
`version` / `minAppVersionCode` / `keywordAnchors` 三处对齐情况。
退出码 `0` 表示一致，`1` 表示有问题（提交前请先修掉）。

## 环境准备

需要两样东西：

1. **JDK 17–21**（推荐 21；Gradle 8.6 不支持 22+）
2. **Android SDK 的 `android.jar`**（提供 `org.json` 与 Android API 声明）

## 运行方式

### 官方规则回归

```bash
cd test
javac -encoding UTF-8 RulesRegression.java
java RulesRegression [仓库路径] [android.jar路径]
```

两个参数可省略，默认值面向本机开发环境；其他机器请显式传入：

```bash
java RulesRegression /path/to/Xiaomi-HyperOs-pickup-code-grabber /path/to/platforms/android-34/android.jar
```

也可以用环境变量：

```bash
export PICKUP_REPO=/path/to/repo
export ANDROID_JAR=/path/to/android.jar
java RulesRegression
```

**结果**：结果写入 `reg-result.txt`，末行会输出
`TOTAL CODES: N PASS=N FAIL=0` 与 `TOTAL PLACE: N PASS=N FAIL=0`。

### 调用方白名单测试

```bash
cd test
mkdir -p out-security
javac -encoding UTF-8 -cp "$ANDROID_JAR" -d out-security \
  ../app/src/io/github/okaidev/pickupcode/CallerPolicy.java CallerPolicyTest.java
java -cp out-security io.github.okaidev.pickupcode.CallerPolicyTest
```

**预期**：末行 `TOTAL: PASS=11 FAIL=0`。

### 用户规则安全测试

`UserRulesTest` 直接引用 `UserRules`，需要先把项目源码编译到临时目录：

```bash
cd test
SRC=../app/src/io/github/okaidev/pickupcode
OUT=./out
mkdir -p $OUT

# 1) 编译项目源码（android.jar 提供 org.json 与 Android API 声明）
javac -encoding UTF-8 -nowarn -cp "$ANDROID_JAR" -d $OUT \
  $SRC/UserRules.java $SRC/Repair.java $SRC/Diagnostics.java \
  $SRC/TodoWriter.java $SRC/PickupExtractor.java $SRC/ExtractorRules.java \
  $SRC/MissedSmsStore.java $SRC/NotesBackend.java

# 2) 编译并运行测试
javac -encoding UTF-8 -nowarn -cp "$ANDROID_JAR;$OUT" -d $OUT UserRulesTest.java
java -cp "$OUT;$ANDROID_JAR" io.github.okaidev.pickupcode.UserRulesTest
```

**预期**：末行输出 `总计: PASS=45 FAIL=0`

---

## ⚠️ 给贡献者：改动源码后请同步更新编译清单

`RulesRegression.java` 里的 `NEED` 数组列出了要参与编译的源文件。
如果你新增了 `PickupExtractor` / `UserRules` / `TodoWriter` 的依赖，**记得把它加进 `NEED`**，
否则回归脚本会 `COMPILE FAIL`（这是本项目踩过的坑）。

当前依赖链：

```
ExtractorRules  ←── 无 Android 依赖
PickupExtractor ←── UserRules, ExtractorRules
UserRules       ←── Repair, Diagnostics（仅同步文件路径用）
TodoWriter      ←── PickupExtractor, NotesBackend, MissedSmsStore
NotesBackend    ←── TodoWriter
```

## 新增用例

发现新场景请补进 `sms-cases.txt`：

```
028 | 4-5-6789 | 【某驿站】凭4-5-6789到XX店取件
029 | - | 【某营销】您的订单已发货，单号123456789，详见 https://xxx.cn/a
```

- 第一列：编号（两位数递增）
- 第二列：期望取出的取件码；**反例写 `-`**
- 第三列：短信原文（**务必脱敏**：姓名 / 手机号 / 住址）

## 公开语料集

`sms-corpus-public.jsonl` 是脱敏后的公开语料，每行一个 JSON：

```json
{"sms":"...","expectCodes":["16-4-9626"],"expectSource":"菜鸟驿站","expectPlace":null,"isCounterExample":false}
```

用途：
- 二次开发时作为测试素材
- 提交自定义规则时附上你的样本（**记得自行脱敏**）

## 组合场景数据形态边界（D3–D13）

`ComboDataShapeTest.java` 覆盖 `COMBO_TEST_DESIGN.md` 第 3 节 D3–D13：无地点占位、超长码/2 位码、SQL 转义、LIKE 子串、正文上限、语义排除、跨年事件时间、500 条去重淘汰、ColorOS 便签 `raw_text` HTML 转义（D13，2026-12-31 审批新增）。已接入 `tools/run_all_tests.sh`（当前 36 项，含纯横线码拒绝 2 项）。
