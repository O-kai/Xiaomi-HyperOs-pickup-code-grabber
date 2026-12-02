# 魅族 Flyme：适配现状与待办后端的补齐方法

> 版本基线：4.3.1。社区用户（魅族 21 Note / Flyme 12.7.0.0A / Android 16）提供初版补丁，
> 维护者整理后合入。

## 已完成

| 能力 | 状态 | 说明 |
|---|---|---|
| 短信抓取 | ✅ | 走 AOSP `providers.telephony.SmsProvider#insert`，模块无关 ROM 设计 |
| 短信 App Hook | ✅ | Flyme 沿用 `com.android.mms.transaction.*` 类名，直接复用既有链路 |
| 通知抓取 | ✅ | `NotificationManagerService#enqueueNotificationInternal` 是 AOSP 原类，Flyme 未改名 |
| 规则提取 / 记录 / 小组件 / 导出 | ✅ | 纯本地逻辑，本来就与 ROM 无关 |
| 桌面组件像素探测 | ✅ | `com.meizu.flyme.launcher` 已加入 `LAUNCHER_PKGS` |
| **系统待办写入** | ❌ **未适配** | 见下 |

## 系统待办为什么留空

原逻辑在「未知 ROM」上会默认当成 ColorOS，然后拿 `tasks.db` 的路径去 `su sqlite3` 直写。
在魅族上那个库根本不存在——**属于静默写进一个不存在的文件**，用户看到的是「成功」，实际什么都没落下。

所以这次引入 `NotesBackend.BACKEND_NONE`，语义是「明确没有」：

- `dbPathOf(NONE)` → 空串（调用方据此跳过，**不会**落回小米库默认路径）
- `targetPkgOf(NONE)` → 本 App
- `targetAppNameOf(NONE)` → 「无系统待办（仅内部记录）」
- `availableTodoTargets()` → 空列表，`normalize()` 只保留 `TARGET_LOCAL`

结果：魅族用户拿到的写入目标是「仅内部记录」，码照常抓、首页和小组件正常，
只是不同步到系统备忘录。

**这是有意的取舍**：宁可少一个功能，不要一个会丢数据的后端。

## 以后要补，需要三样样本

在魅族真机上跑（换成实际包名）：

```bash
# ① 找备忘录/待办 App 的真实包名
adb shell pm list packages | grep -iE "note|memo|todo"

# ② 看它有哪些库
adb shell su -c "ls -l /data/user/0/<包名>/databases/"

# ③ 导出表结构（建表语句 + 索引）
adb shell su -c "sqlite3 /data/user/0/<包名>/databases/<库>.db .schema"
```

拿到 `.schema` 之后，照 `HonorWriter` 的路子做适配最省事——它已经是
「先读表结构再拼 SQL」的自适应实现，不依赖硬编码的表名与字段。

## 已知限制

**`user_rules.json` 同步在 Flyme 上被 SELinux 拦**

```
W PICKUPDEBUG: loadForSystemProcess failed: FileNotFoundException:
  /data/local/tmp/pickup_sqlite/user_rules.json: open failed: EACCES
```

现有 `chmod 644` + `chcon system_data_file` 在 Flyme 的策略下不生效。

影响面：**仅「用户自定义规则」在系统进程侧不生效**，内置规则与抓取主流程不受影响。

如果要修，方向是把跨进程同步目录换到系统进程本来就允许读的位置——
那会牵动 `ProcessSync` 的协议（涉及小米/ColorOS/荣耀所有已适配机型），
风险明显大于收益，**暂不处理**。等真有机型反馈「自定义规则失效」再评估。
