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
