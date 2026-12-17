# 努比亚 MyOS 适配：两个真实缺陷（2026-12-07）

真机报告：nubia NX721J（MyOS 14.5.6 / Android 14），模块 V4.3.1。

## 一、短信包名写死，体检报「缺 com.android.mms」

报告：

```
[✗] LSPosed 作用域: 缺少必需作用域：com.android.mms
当前：com.android.phone, com.android.providers.telephony, system
```

但 `com.android.mms` **在这台机器上不存在**——MyOS 的「信息」是 AOSP Messages，
包名 `com.android.messaging`（报告里 `/data/user/0/com.android.messaging/databases/bugle_db` 为证）。
用户照着提示去 LSPosed 里根本找不到那一项，永远消不掉这个红叉。

**修法**：`Repair.smsAppPackage()` 先问系统 `Telephony.Sms.getDefaultSmsPackage()`，
再回落候选列表（补 `com.android.messaging`、`com.google.android.apps.messaging`）。
硬编码候选永远列不全，默认短信包名才是权威。

**连带**：`CallerPolicy.TRUSTED_SMS_PACKAGES` 也没有这两个包名。
 Provider 会按调用方包名放行，缺了它们，**即使作用域勾对，短信事件也会被拒**。
已一并补上。

## 二、写正文 XML 失败，但没有任何原因

报告：

```
nubia：写正文 XML 失败 → /data/user/0/cn.nubia.notepad.preset/files/user-0/613d…xml
```

三个线索放在一起看：

- `nubia 记事本库访问：notes 表可读，当前 12 条 ✓` —— 一次性 su 是好的；
- `链路预演：库文件 存在 ✓ / 可写 ✓`；
- 但写文件用的是常驻 `RootShell`，`ObsidianStore.runSu()` 在它返回 null 时**直接返回空结果**，没有回退。

于是：常驻通道那一瞬不可用 → 返回空 → 上层只看到「失败」，且日志打的是 `xr[1]`
（runSu 把 `2>&1` 并进了 output，stderr 恒为空），所以原因永远是空白。

**修法**：

1. `ObsidianStore.runSu()` 增加一次性 su 回退（带 `-M`，否则看不到别的 App 的私有目录）；
2. `TodoWriter.writeNubia` 的失败日志改打 `xr[0]`（真正的合并输出），下次能看到具体原因。

## 三、验证方式

新包里让用户再跑一次「一键链路测试」：

- 体检「LSPosed 作用域」应显示缺 `com.android.messaging`（这次是真实可勾的项）；
- 勾上它并重启后，该项变绿，**真实短信**才会被 Provider 放行；
- 链路测试若仍失败，`最近一次写库结果` 会带上具体报错，不再是空白。

## 四、给用户的话

> 你这份报告里其实有两个问题，都不是你操作的问题：
>
> 1. **作用域提示里的包名不对**。你手机上根本没有 `com.android.mms`（那是老 AOSP 的名字），
>    MyOS 的短信 App 叫 `com.android.messaging`。以前体检写死了旧名字，所以这个红叉你永远消不掉。
>    新版会显示正确的名字，届时在 LSPosed 里勾上 **信息（com.android.messaging）** 再重启即可。
> 2. **写待办失败但没给原因**。已经修好，新包如果再失败，报告里会写出具体是哪一步。
>
> 麻烦装新包后：勾上正确的短信作用域 → 重启 → 再跑一次「一键链路测试」→ 导一份报告给我。

## 五、第三轮：根因定死（2026-12-08）

连续两轮「失败但没有原因」的最终根因，**不在写库命令，在 su 输出通道**：

```java
// d3d447c 的 runSu：
RootShell.execResult(cmd + " 2>&1", timeoutMs);
// 而传进来的 cmd 本身是：xmlCmd + "; echo SU_MARK"
```

`2>&1` 只作用于**末尾那个 echo**，没有覆盖前面的 `xmlCmd`。
如果 XML 写入错在 stderr（`base64 -d`、`chown`、SELinux 拒绝等），
stderr 被丢，stdout 又没有内容 → 上层拿到空串 → 判失败 → 日志空白。

**本地实证**：把生成的命令抠出来、替换成临时目录在 Git Bash 里实跑，
XML 正确写出、成功哨兵正常打印——命令本身完全没问题。

**最终修法**：给 nubia 增加专用通道 `runShellForNubia()`，命令拼成
`cmd + " 2>&1; echo PROBE_MARK"`，重定向覆盖整条命令；哨兵拿不到或输出为空
都返回明确标记（`PC-SU-NO-OUTPUT` / `PC-SU-EMPTY`），绝不再静默返回空串。
Obsidian 的公共 `runShell` 一行未动（用户确认 Obsidian 正常，不能冒险）。

同时保留：正文目录写入体检项、失败日志的通道状态、正确的短信包名。

**验证包**：`artifacts/pickup-code-grabber-4.3.1-debug-nubia.apk`
构建时间 2026-12-08 15:11:48，SHA256 `b83cb013…39695ff`。

## 六、最终验收包（2026-12-08 15:11）

`artifacts/pickup-code-grabber-4.3.1-debug-nubia.apk`
SHA256 `b83cb01340d0ab345cc13521c0659abe92af7c323e537736e0838d13439695ff`
构建时间 2026-12-08 15:11:48

**交付前验证（小米真机 25102RKBEC / HyperOS V816 / Android 17）**：

- 正式签名包覆盖安装成功（红线：不卸载）；
- 首页状态卡显示「一切正常 · 已激活」；
- 完整体检 8 项全绿（LSPosed 注入 / root 授权 / 作用域 / 通知权限 / 通知钩子 104ms / sqlite3 / 待办库 36 条 / 配置快照）；
- 写入目标显示「小米笔记待办 · 内部记录」——**vivo / nubia 分支在小米上零触发**，分支隔离正确；
- 设置页「诊断模式（debug 专用）」入口可见，一键导出成功，报告落在 Download 并弹出分享；
- 报告内 8 项体检全绿，日志抓取正常，无 nubia/vivo 专属项；
- 全量回归全绿，干净构建成功。

**两条线的关系**：vivo 与 nubia 都是新增后端，共用诊断/链路预演/构建流程；
各自的 ROM 判定、库路径、SQL/正文写入、后端标签完全隔离，互不触发。

## 七、最终交付包（命名规范落地）

`artifacts/pickup-code-grabber-4.3.1-debug-nubia-20261208-2318.apk`
SHA256 `5ee7483dc81f7bd56a2f6a849ac1a193e66fc220a81e4e5c553c9641a50e852d`
构建时间 2026-12-08 23:18:17

由 `tools/build_diag_apk.sh nubia` 自动命名：场景名 + 从 APK 内 assets 读出的真实构建时间，
杜绝手工改名导致的文件名/构建时间不一致。

交付前校验：sqlite3 与全部依赖 .so 齐全、六项关键修复字符串全部在包内、
全量回归全绿。包体积 6.87MB（干净构建；上一版 7.72MB 是增量构建夹带的旧资源，
不是功能差异）。
