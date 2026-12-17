# 魅族（Flyme）适配：能跑的部分、留空的部分与补齐方法

> 版本：v4.4.0 ｜ 目标系统：Flyme（实测 12.7.0.0A / Android 16）
>
> **来源说明**：初版补丁由社区用户提供（魅族 21 Note 真机测试），
> 经维护者审查、整理后合入。本仓库无魅族实机，**Flyme 侧结论依据的是该用户的实测记录**。
>
> 日期：2026-12-03 ｜ 实测设备：MEIZU 21 Note · Flyme 12.7.0.0A · Android 16（SDK 36）· Magisk + LSPosed

---

## 〇、结论速览

| 侧 | 结论 |
|---|---|
| 短信捕获 | **零改动**。主通道 S8 挂在 AOSP 的 `providers.telephony.SmsProvider#insert`，Flyme 沿用；短信 App 的 `com.android.mms.transaction.*` 类名也与 AOSP 一致，直接复用既有 `hookMmsApp` 链路 |
| 通知捕获 | **零改动**。挂在 `NotificationManagerService#enqueueNotificationInternal`，AOSP 原类，Flyme 未改名 |
| 提取 / 记录 / 小组件 / 导出 | **零改动**，纯本地逻辑 |
| 桌面组件像素探测 | 新增桌面包名 `com.meizu.flyme.launcher` 到 `LAUNCHER_PKGS` |
| 待办写入 | **明确留空**：新增后端值 `none`。Flyme 备忘录库结构无实测样本，不猜路径 |
| 真机验证 | 短信与通知链路由社区用户端到端验证；**维护者无魅族实机，未复核** |

一句话：**Flyme 落在「ROM 无关」那一层，能抓能记能显示，只是不同步到系统备忘录。**

---

## 一、为什么只需要很小的改动

原实现里，短信和通知这两条主链路的 Hook 点本来就选在 AOSP 组件上：

| Hook 点 | 位置 | 为什么跨 ROM 通用 |
|---|---|---|
| `SmsProvider#insert` | `com.android.providers.telephony` | AOSP 标准组件，所有 ROM 都有 |
| `NotificationManagerService#enqueueNotificationInternal` | `system_server` | AOSP 原类，Flyme 未改名 |
| `com.android.mms.transaction.*` 的各类 Receiver | 短信 App 进程 | Flyme 沿用 AOSP 命名，无需换类名 |

所以真正缺的只有三样：**短信/电话进程的包名白名单、桌面包名、待办后端**。

对比荣耀是「独立信息 App（`com.hihonor.mms`）+ 独立待办体系」，
Flyme 这次接近「装上去就能用」——这也说明当初把 Hook 点选在 AOSP 组件上是对的。

---

## 二、改动清单（7 文件，+123 / −3）

### 1. `Flyme.java`（新增）

ROM 判定 + 包名常量，定位与 `Honor.java` 同级。

- 版本探测：`ro.build.version.flyme` → `ro.flyme.version` → `ro.meizu.build.flyme`，
  都取不到时回退 `Build.DISPLAY` / `Build.MANUFACTURER`（含 `mblu`）
- 常量：`com.meizu.mms`、`com.meizu.flyme.mms`、`com.meizu.phone`、
  `com.meizu.flyme.launcher`、`com.meizu.notepaper`
- 判定结果做了缓存（`isFlyme()` 在渲染路径上会被频繁调用，每次反射没必要）

### 2. `XposedEntry.java`（+8）

- `LAUNCHER_PKGS` 增加 `com.meizu.flyme.launcher`
- `handleLoadPackage` 增加两支：Flyme 信息 → 复用 `hookMmsApp`；Flyme 电话 → 复用 `hookTelephony`
- **没有新增 Hook 点**

### 3. `CallerPolicy.java`（+3）

`TRUSTED_SMS_PACKAGES` 增加 `com.meizu.mms`、`com.meizu.flyme.mms`、`com.meizu.phone`。
（多数 Flyme 版本的信息 App 就是 `com.android.mms`，这三条属于部分版本/定制版兜底。）

### 4. `NotesBackend.java`（+24 / −1）

新增 `BACKEND_NONE = "none"`，语义是「**明确没有**系统待办后端」，不是「随便挑一个」。

- `systemDefaultTodo()` / `propsBackend()` / `resolveByPackage()`：Flyme 返回 `BACKEND_NONE`
- `availableTodoTargets()`：Flyme 不提供待办目标 → `normalize()` 只保留 `TARGET_LOCAL`
- `dbPathOf(BACKEND_NONE)` → 空串；`targetPkgOf` → 本 App；`targetAppNameOf` → 「无系统待办（仅内部记录）」

### 5. `SystemDirectWriter.java`（+3）

系统进程直写兜底循环里，遇到 `BACKEND_NONE` 或空库路径直接 `continue`，
**不回落到小米库默认路径**。

### 6. `Diagnostics.java`（+12 / −1）

- device 段增加 `flyme` 版本号
- `checkNotesDb()`：后端为 `BACKEND_NONE` 时直接判「不适用 ✓」

  > 修复前：拿空路径跑 su，体检报
  > `[✗] 待办库访问: root 命令没跑起来：/su/bin/su: inaccessible or not found`，
  > 把「这台机器没有这个功能」误报成「root 坏了」，会让人白折腾 Magisk。
  > **这个坑不只祸害魅族，其他未知 ROM 也会踩到。**

- `checkRoot` 的 su 路径表补：`/system/xbin/su`、`/debug_ramdisk/su`、
  `/data/adb/ksu/bin/su`、`/data/adb/ap/bin/su`（Magisk 24+ / KernelSU / APatch 的实际位置）

### 7. `RootShell.java`

同上补 su 路径表。

**无资源、无构建配置、无规则文件改动。**

---

## 三、系统待办为什么留空

原逻辑在「未知 ROM」上是这样兜底的：

```java
return (hasMiuiNotes || isMiuiRom()) ? BACKEND_XIAOMI : BACKEND_COLOROS_TODO;
```

在魅族上，`hasMiuiNotes` 为假、`isMiuiRom()` 为假 → 返回 `coloros_todo`，
然后拿 `com.android.providers.calendar` 的 `tasks.db` 路径去 `su sqlite3` 直写。

**那台机器上这个库根本不存在**——属于静默写进一个不存在的文件。
用户看到的是「写入成功」，实际备忘录里什么都没有。

改造后：

```java
if (hasMiuiNotes || isMiuiRom()) return BACKEND_XIAOMI;
if (Honor.isHonor()) return BACKEND_HONOR_TODO;
if (Flyme.isFlyme()) return BACKEND_NONE;      // ← 魅族明确「没有」
return BACKEND_COLOROS_TODO;
```

**安全边界已验证**：`todoTargets()` 只遍历 `availableTodoTargets()`（Flyme 为空列表），
所以即使选择集合里混入 `none`，也进不了写入路径。

> **取舍**：宁可少一个功能，不要一个会丢数据的后端。

---

## 四、已知限制

### `user_rules.json` 同步被 SELinux 拦

```
W PICKUPDEBUG: loadForSystemProcess failed: java.io.FileNotFoundException:
  /data/local/tmp/pickup_sqlite/user_rules.json: open failed: EACCES (Permission denied)
```

现有 `chmod 644` + `chcon system_data_file` 在 Flyme 的 SELinux 策略下没有生效。

**影响面**：仅「用户自定义规则」在系统进程侧不生效。内置规则与抓取主流程不受影响。

**暂不处理的原因**：修它要把跨进程同步目录换到系统进程本来就允许读的位置，
这会牵动 `ProcessSync` 的协议（涉及小米 / ColorOS / 荣耀所有已适配机型）。
风险明显大于收益，等真有机型反馈「自定义规则失效」再评估。

---

## 五、以后要补系统待办，需要三样样本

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
参见 [`18-honor-adaptation.md`](18-honor-adaptation.md)。

---

## 六、相关文档

| 文档 | 内容 |
|---|---|
| [`17-coloros-adaptation.md`](17-coloros-adaptation.md) | ColorOS 16：日历待办库侦察与验证 |
| [`18-honor-adaptation.md`](18-honor-adaptation.md) | 荣耀 MagicOS：待办 Provider + 自适应直写 |
| [`14-hooks.md`](14-hooks.md) | Hook 点清单与捕获链路（跨 ROM 通用性的来源） |
