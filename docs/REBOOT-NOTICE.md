# 重启提示的判定与校验

> 本文是「升级后要不要提示重启」的**唯一判定依据**。
> 每次发版必须走一遍本文的校验流程——这条判断错了，用户要么白重启一遍（烦），
> 要么漏掉必要的重启（功能不生效，以为坏了来报 bug）。

## 一、判定只有一条

> **这一版本身改没改「系统进程代码」？**

改了 → 装完必须重启才生效 → 提示。
没改 → 不提示，用更新弹窗说明即可。

```java
// app/src/io/github/okaidev/pickupcode/RebootNotice.java
public static final boolean NEEDS_REBOOT = false;   // 4.3.1：只改小组件引导
```

判定函数：

```java
public static boolean shouldNotify(int seenCode) {
    if (seenCode == 0) return true;   // 首次安装一律提示
    return NEEDS_REBOOT;              // 之后只看本版本
}
```

**为什么首次安装除外**：LSPosed 只在进程启动时注入，刚装完不重启什么都抓不到，
用户会以为「装完就能用」。

### 什么算「系统进程代码」

- `XposedEntry` 里的 Hook 注册、Hook 方法体
- `NotiHook` / 短信 Provider 相关 Hook
- 跑在 `system_server`、`com.android.providers.telephony`、`com.android.mms` 里的任何代码
- 新增/删除 Hook 点、改 Hook 的作用方法签名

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

- **有输出** → 改过 hook → `NEEDS_REBOOT = true`
- **没输出** → 没改 → `NEEDS_REBOOT = false`

## 三、判定表（发版前核对）

| 场景 | 结果 | 说明 |
|---|---|---|
| 首次安装 | **提示** | LSPosed 要重启才注入 |
| 升级，本版改了 hook | **提示**，点叉后仍会提醒直到重启 | 不重启功能不生效 |
| 升级，本版没改 hook | 不提示 | 用更新弹窗说明即可 |
| 已重启过（开机晚于安装） | 不提示，并清掉 dismissed | 已经生效了 |

## 四、校验步骤（每次发版必做）

### 1. 判断常量该不该改

见第二节那条 `git log` 命令。

### 2. 跑单测

```bash
bash tools/run_all_tests.sh
```

`FeatureTest.rebootNoticeTests()` 会断言 `NEEDS_REBOOT` 的当前值——
如果这版改了 hook 却忘了改常量，这条测试会直接挂掉，**拦住发版**。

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

## 五、补充：不重启系统也能重载 hook（实测）

**这一点很重要**——它意味着「漏提示重启」的后果没那么严重，也给未来优化留了路。

### 实测结论（HyperOS，2026-12-03）

```
kill 前 pid: 29831 (com.android.mms)
$ su -c 'killall com.android.mms'
kill 后 pid: 18374          ← 系统自动拉起新进程
LSPosed 日志: S6 OK (BeidouSmsReceiver)   ← 自动重新注入
```

**杀掉目标进程，系统会自己拉起，LSPosed 会重新注入模块**，不需要重启整台手机。

### 可以按进程粒度重载的范围

| Hook 位置 | 重载方式 | 用户感知 |
|---|---|---|
| 短信进程（`com.android.mms`） | `killall com.android.mms` | 无感（秒级恢复） |
| 短信 Provider（`com.android.providers.telephony`） | `killall` 或等它按需重启 | 无感 |
| 通知（`system_server` 内） | 只能软重启（`setprop ctl.restart zygote`） | 界面重建，20~30 秒 |

**注意**：`system_server` 里的 Hook 没法单独重载——它和整个框架是同一个进程，
只能软重启（比完整重启快，但用户仍会看到桌面重建）。

### 未来可做的优化

在重启卡上加一个「立即重载」按钮：检测到只涉及短信/Provider 的改动时，
直接 `su killall` 对应进程，用户不用重启手机。

**前提**：需要 root（本模块本来就需要），且不同 ROM 的进程名要兼容。
**收益**：把「重启手机」降级成「点一下按钮」，体验提升明显。

暂未实现，记录在此备查。

## 六、与其他文档的关系

| 文档 | 管什么 |
|---|---|
| `version.properties` | 版本号本体（两个字段，不推导） |
| `docs/VERSION-MAP.md` | 版本号规范与语义 |
| `docs/RELEASE-CHECKLIST-4.0.md` | 发版操作清单 |
| **本文** | 重启提示怎么判、怎么验、怎么重载 |
| `ReleaseNotes.HIGHLIGHTS` | 本版更新说明（只放当前版本新增） |
