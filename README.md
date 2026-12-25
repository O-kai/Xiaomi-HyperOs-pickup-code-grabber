<div align="center">

# 取件码助手

**取件短信一到，取件码就躺在你手边。**

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/O-kai/Xiaomi-HyperOs-pickup-code-grabber?style=flat-square)](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases)
[![Android](https://img.shields.io/badge/Android-9.0%2B-3ddc84?style=flat-square&logo=android)](#环境要求)

一个跑在 **LSPosed** 上的取件码聚合模块：从短信、App 通知以及菜鸟 / 拼多多 App 内包裹数据里认出取件码，
存进本地库，顺手同步到系统待办，并给桌面和小米负一屏一个小部件。

取件码原本散在驿站短信、快递柜通知、电商 App 的推送里，格式还各不相同；
取件时翻半天，过期了才发现。这个模块把它们收拢到一处——**收到就记下，要用时一眼看到**。

</div>

<p align="center">
  <img src="docs/screenshots/home.png" width="23%" />
  <img src="docs/screenshots/records.png" width="23%" />
  <img src="docs/screenshots/simple.png" width="23%" />
  <img src="docs/screenshots/settings.png" width="23%" />
</p>
<p align="center">
  <img src="docs/screenshots/widget.png" width="36%" />
  <img src="docs/screenshots/negative_widget.png" width="36%" />
</p>
<p align="center"><sub>首页 · 取件记录 · 简洁模式 · 设置 · 桌面小组件 · 小米负一屏组件</sub></p>

<div align="center">

📱 [酷安（开发者主页）](https://coolapk.com/u/1222904) · 🧩 [LSPosed 模块仓库](https://github.com/Xposed-Modules-Repo/io.github.okaidev.pickupcode) · 💬 开发者 QQ 群 **901543676**（备注「取件码助手」）

📰 软件公众号 **欧锴的宝藏屋**（微信搜索，同步发布公告与下载链接） · 📦 [夸克网盘（最新版本下载）](https://pan.quark.cn/s/0f6549448079)

</div>

---

## 它到底解决什么

取件短信散在驿站、快递柜、电商平台各自的通道里，格式五花八门（`12-3-4567`、`A88123`……），
翻找费劲，过期了才发现。这个模块做三件事：

1. **认出来** —— 短信、菜鸟 / 丰巢 / 京东 / 淘宝 / 抖音等 App 的通知，以及菜鸟 / 拼多多 App 内包裹数据，都能提取取件码；
2. **存下来** —— 落进本地库（Room），带状态、地点、时间，能搜索、能筛选、能导出；
3. **放到眼前** —— 首页一眼看到、桌面小组件与小米负一屏组件常驻（4×2 / 2×2）、超级岛与背屏提醒，需要时同步进系统待办。

> 取件信息**只存在你手机里**。默认不联网（更安全，所有功能都能用）；只有主动打开「允许联网检查」才会在线检查更新与规则集，更新下载走夸克网盘隔离在模块之外。见[隐私与安全](#隐私与安全)。

---

## 环境要求

| 项目 | 要求 |
|---|---|
| 系统 | HyperOS / MIUI、ColorOS 16（一加 / OPPO / realme）、荣耀 MagicOS 7+、**vivo / iQOO（OriginOS 5+）**、**努比亚 / 红魔（MyOS）**、魅族 Flyme；Android 9 及以上 |
| Root | Magisk 或 KernelSU（需要 `su`；写入系统待办依赖 root。荣耀侧给日历权限后可不 root 写入） |
| 框架 | 支持 libxposed API 102 的 LSPosed 或兼容实现 |
| 作用域 | 必勾 4 项：**系统框架**（API 102 使用 system）、**电话**、**短信**（小米/一加是 `com.android.mms`，荣耀是 `com.hihonor.mms`，魅族部分版本是 `com.meizu.mms`）、**电话和短信存储**（`com.android.providers.telephony`）；**小米设备且把「小米系统待办（小米笔记）」设为写入目标时还需勾「小米笔记」**（`com.miui.notes`，4.4.0 起修正「手动新增待办」的排序；不勾只是手动新增可能排在新取件码下面，不影响抓取/写入；不选这个写入目标则无需勾）。可选加强项：**系统桌面**（读组件在桌面上的真实像素矩形，预览 1:1；不勾则按格子换算，误差 1~2px）；重复的「Android 系统」不用勾（勾着也不影响） |

> ⚠️ 作用域里的**框架那一项**（新版叫「系统框架」、旧版叫「Android 系统」）最容易被漏掉——
> 漏勾它，模块会显示已激活却什么都抓不到。勾完必须**重启手机**。

---

菜鸟、拼多多的 App 内包裹提取默认关闭。在设置打开开关后，在 LSPosed 勾选对应 App 并重启它。打开物流页加载包裹数据即可触发提取。拼多多仅记录待取且带有明确取件码的包裹。[App 内包裹提取说明](docs/app-parcel-hooks.md)

小米 HyperOS 支持**小米负一屏组件**：长按应用图标可添加「桌面小组件」「负一屏大组件（4×2）」「负一屏小组件（2×2）」。负一屏组件会先落到桌面，再长按拖入负一屏。标准「桌面小组件」只用于桌面，不能拖入负一屏。两种负一屏规格都采用固定四行槽位，不足四条时位置和字号不变；设置页可左右滑动实时预览并调整外观。[负一屏组件说明](docs/WIDGET-NEGATIVE-SCREEN-2026-12-17.md)

支持的 HyperOS 机型还可以在超级岛和背屏显示待取件。背屏跟随全部本地待取记录，重点展示取件码、地点与件数。背屏适配依赖 `com.xiaomi.subscreencenter` 作用域和系统背屏设置。[推送与背屏说明](docs/pending-reminders.md)

## 安装

1. 从 [Releases](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases) 下载 APK 安装；
2. 打开 **LSPosed** → 模块 → 启用「取件码助手」；
3. 进「作用域」，勾上表里要求的项（最常漏的是「系统框架」）；小米设备要用小米系统待办时，再把「小米笔记」勾上；
4. **重启手机**；
5. 打开 App → 点开首页状态卡 → **点击体检**。全绿就装好了。

`sqlite3` 会由 App 自己部署到应用私有目录——**不需要手动推文件、不需要 Termux**。
写入目标默认按系统自动选（小米笔记 / ColorOS 日历待办 / 荣耀日历待办 / **vivo 待办** / **nubia 记事本**；魅族 Flyme 抓取已支持，记录在软件内部记录）。也能在首页手动调整，另外还有一个任何机型都能用的可选后端：**Obsidian**（追加成库里的 Markdown 任务）。

---

## 用起来是什么样

**首页** —— 最上面就是待取件，点码复制，点 ✓ 标记已取。
下面的状态卡点一下展开体检清单、再点收起；清单里有「点击体检」和「进入排查向导」。

**取件记录** —— 全部 / 待取 / 已取三种筛选 + 搜索。超过一天没取的标「滞留 N 天」，
超过七天写「滞留 7 天以上」——只是提醒，**绝不自动删除**。

**桌面小组件** —— 每行固定高度、一行一条，内容少时下面留白（不会把一条拉高撑满整个组件）。
外观设置里「显示取件码」是上级开关：关掉后整行收起，只显示「N 个待取 · M 个已取」；
「显示取件地点」在它下面，码不显示时这一项自动失效（保留你的选择，重新打开码就恢复）。点标题进 App。

**小米负一屏组件** —— HyperOS 长按应用图标添加，支持 4×2（取件码 + 地址 + 已取划线）和 2×2（纯取件码清单）两种规格；固定四行槽位，条目不足四条时停在前几行不拉伸；设置页可左右滑动预览 4×2 / 2×2。

**简洁模式** —— 首页只有待取件、规则集、写入目标与格式、链路测试，外加一个「更多选项」入口。
适合只想「看码、取件」的人：不用在四个 Tab 之间找东西。
想要更多规则、来源和外观设置，点「更多选项 → 进阶模式」随时切回来，数据完全共享。

**设置（进阶模式）** —— 界面模式、桌面小组件、外观（四套配色 + 底栏效果，图标跟着换）、
取件码通知开关、允许联网检查（默认关）、软件公众号与夸克网盘获取最新版本；关于里有版本、项目主页、错题本、QQ 群、酷安主页、清理与卸载。

**写入目标默认两处，都开。**

| 目标 | 表现 |
|---|---|
| 系统待办 | 小米笔记待办；ColorOS 是日历待办与便签（两个独立的库，可同时写）；荣耀是日历「待办」（走 CalendarProvider，给日历权限后无需 root）；**vivo 是日历 → 待办**（`calendar.db` 的 `Todos` 表）；**努比亚是记事本待办** |
| 软件内部记录 | 首页顶部「待取件」；桌面小组件与小米负一屏组件读的也是它 |

还有一档默认关闭、需要自己打开：**Obsidian**（把码写成你库里的 Markdown 任务，不需要账号，也不联网）。

桌面小组件不是写入目标——它没有自己的库，只是内部记录的展示投影。关掉内部记录时：App 内记录一并清空、首页整块消失、桌面小组件一起移除；想再看就重新打开记录，到「设置 → 桌面小组件」重新添加。

至少保留一个目标（关掉最后一个会被拦下）。选项只显示你手机系统上真有的那些。

---

## 它是怎么工作的

```
短信 ──┐
       ├─► LSPosed Hook（system_server / 电话进程）
通知 ──┘        │  提取取件码
                ▼
        Provider（唯一的跨进程入口）
                │
                ▼
        本地库 Room（事实源）──► 首页 / 记录页 / 桌面小组件
                │
                └─► root 直写系统待办（可关）
```

几个刻意的设计：

- **只留 Provider 一个跨进程入口。** 早期用导出的广播，任何 App 都能伪造一条取件短信；
  那个入口已经删掉了。
- **root 只调一次。** 用常驻的 `su -M -c sh` 通道，之后所有写入走它的 stdin——
  Magisk 的授权弹窗不会每抓一条就响一次，**打开 App 本身完全不碰 su**。
- **sqlite3 装在应用私有目录**，卸载时随应用数据一起删除，不会在系统里留 1.5MB 的二进制。

---

## 常见问题

**收到了短信，但首页没反应**
点状态卡 → 点击体检。多数是作用域漏了「Android 系统」，或者装完没重启。

**通知抓不到**
「通知提取」页确认开关开着（4.5.0 起默认开启；简洁模式需先切到进阶模式才能看到）、对应 App 在白名单里。菜鸟、菜鸟裹裹、京东、淘宝、拼多多、
顺丰、丰巢、抖音默认都在；不在列表里的 App 可以从已安装应用里自己加。

**提示写入失败**
写入系统待办需要 root。看体检里「root 授权」「待办库访问」两项的说明；
也可以在首页把「系统待办」关掉，只用软件内部记录（取件码照常显示，只是不写进笔记/日历）。

**桌面小组件显示错乱**
长按移除后重新添加一次。桌面不会重建已存在组件的视图树，布局结构变过就得重加。
设置 → 桌面小组件 →「小组件自检」可以先确认组件本身有没有问题。

**升级后要不要重启？**
要。抓取逻辑跑在系统进程里，LSPosed 只在进程启动时注入——App 在升级后会提示一次。

**更新怎么装？要联网吗？**
默认不联网（更安全），所有功能都能用。要更新时：设置 →「点击获取最新版本」直接跳夸克网盘下载（下载在浏览器/网盘里完成，不经过本模块）；也可以在微信搜「欧锴的宝藏屋」获取公告与下载链接。

想在线检查软件更新/规则集：在设置里打开「允许联网检查」（默认关，升级会统一重置为关），之后 3 天自动检查一次，也可以点这一行立即检查；规则集在关闭时点击会弹出说明并引导去夸克网盘。

**Obsidian 那项是干什么的？要联网吗？**
不用联网，也不用注册。它只是把取件码追加成你库里的一行 Markdown 任务
（`- [ ] 取件码 3-4-7788｜菜鸟驿站｜1号柜｜… #取件`），写文件走本地 root，不上传任何东西。

需要先装 Obsidian 并指定一个库文件夹，在「写入目标 → 配置 Obsidian 库」里填路径
（必须是 `/sdcard/…` 之类的共享存储，且**不能带空格**）。
想在手机和电脑之间同步是另一件事，用 Obsidian 自己的同步或 Syncthing / Git 都行，与本模块无关。

没装 Obsidian、也不想用：不用管这一项，它默认关闭，不影响任何功能。

**ColorOS 能用吗？**
写入侧（日历待办 / 便签）从 v2.7.0 起就支持，社区在 ColorOS 16 / 一加 9 Pro 上端到端验证过。
4.0.3 又补了三处 ColorOS 专属适配（短信 Hook 类名、冻结后的 Provider 唤醒放行、配置 SELinux 标签），
但这三处**维护者没有实机验证过**。体检里会多一项「ColorOS 唤醒」告诉你适配目标还在不在——
用 ColorOS 的话欢迎带日志反馈，我按你的日志调。

**魅族（Flyme）能用吗？**
能。短信和通知抓取已适配：Flyme 沿用 AOSP 的类名（短信 `com.android.mms.transaction.*`、通知
`NotificationManagerService#enqueueNotificationInternal`、短信库 `SmsProvider#insert`），
装好并授权作用域后，取件码进入软件内部记录，首页和桌面小组件正常显示。

社区在魅族 21 Note（Flyme 12.7.0.0A / Android 16）上验证过短信与通知链路；
**维护者没有魅族实机**，这部分依据的是社区测试记录。

**vivo / iQOO 能用吗？**
能用。短信与通知链路已在 vivo V2606A（OriginOS 6 / Android 17）上验证，
通知钩子自检通过（约 110ms 回环）。

**系统待办已适配**（4.4.0 起）：vivo 的待办不在原子笔记里，而在系统日历的私有扩展表
`/data/user_de/0/com.android.providers.calendar/databases/calendar.db` 的 `Todos` 表。
写入目标里会多一项「vivo 待办」；勾上后取件码直接进「日历 → 待办」，
「已取件」由 `status` 位表示。细节与真机证据见
[`docs/21-vivo-todo.md`](docs/21-vivo-todo.md)。

**努比亚 / 红魔能用吗？**
能用，短信与系统待办都已适配（社区在 nubia NX721J / MyOS 14.5.6 / Android 14 上验证）。

**短信包名不是 `com.android.mms`**：MyOS 的「信息」是 AOSP Messages，包名
`com.android.messaging`。4.4.0 起作用域检查会按「系统默认短信 App」自动取，
不再写死旧名字——之前那个红叉在努比亚上永远消不掉，就是写死了旧包名。

**系统待办是记事本**：取件码写进 `cn.nubia.notepad.preset` 的记事本待办，
标记已取件会把正文里的条目勾上，同柜的多个包裹合并成一条。
细节见 [`docs/20-nubia-obsidian.md`](docs/20-nubia-obsidian.md) 与
[`docs/22-nubia-myos-fixes.md`](docs/22-nubia-myos-fixes.md)。

**荣耀能用吗？**
4.1.0 起支持：短信抓取走 AOSP 的 `SmsProvider`（与 ROM 无关），
待办写入目标是**日历 → 待办**，先试 CalendarProvider（给日历权限就不需要 root），
不行再按真实表结构 `su sqlite3` 直写 `calendar.db`。
作用域里勾的是 `com.hihonor.mms`，不是 `com.android.mms`——荣耀这代机器上后者不存在。
已在荣耀 MagicOS 11（Android 17）真机上端到端跑通：短信 → 提取 → 写入
`task.db` 的 `Tasks` 表 → 日历「待办」与桌面小组件实时刷新。
写入优先走荣耀自己的待办 Provider（`com.android.calendar.task`，只要日历权限，**不需要 root**），
它不可用时才回落 `su` 直写；直写会按真实表结构自适应，并在写完后补发变更通知。
体检里有一项「荣耀待办库」，会把真实列名打出来。
详见 [`docs/18-honor-adaptation.md`](docs/18-honor-adaptation.md)。

---

## 隐私与安全

- **默认不联网**：不联网更安全，所有功能都能用；手动打开「允许联网检查」才在线检查更新/规则集（3 天一次），关闭后完全离线。
- **下载隔离**：新版本走夸克网盘下载（在浏览器/网盘内完成），不经过本模块，把联网场景隔在模块外。
- **不上传**。短信正文、取件码、地址都只在本地处理，没有服务器。
- **来源原文**：默认保留在「完整信息」中（便于查看/复制与排查），仅存本机；诊断只保留阶段、长度与脱敏摘要。
- 本地数据在应用私有目录，root 可见，其他 App 读不到。
- 通知用于提醒，网络仅在开启「允许联网检查」后用于检查更新与规则，开机广播用于恢复背屏提醒。荣耀日历写入可选用读写日历权限。
- **写进系统待办之后，那份内容归系统待办 App 管。** 它的账号同步（小米 / OPPO）
  与我们无关：模块只把一条待办写进本地库，传不传到别的设备取决于系统那边有没有
  登录账号、开没开同步；同步过程不经过本模块，也拿不到模块里的任何东西。
- Hook 设置通过框架远程偏好同步。取件记录和包裹数据通过模块 Provider 本地传递。

---

## 已知限制

- **需要 root**。没有 root 只能用到「通知提取」的一部分能力，写入待办不可用。
- **抓取依赖 LSPosed**，模块更新后必须重启手机才生效（App 会提示一次）。
- **HyperOS 会忽略 `requestPinAppWidget`**，「重新添加小组件」不一定能自动弹出添加框，
  需要手动长按桌面添加。
- **软件内部记录只在本机。** 要跨设备看就开着「系统待办」：写进去的那条是
  系统待办 App 的数据，它有自己的账号同步，同账号的平板、另一台手机也能收到。
  **同步这一步在系统那边完成，本模块不参与、也不联网。**
- **ColorOS 16 的 4.0 新适配路径**（`ColorOsProviderWake`、配置文件的 SELinux 标签、
  日历待办与便签双库同时写）维护者没有实机验证，用 ColorOS 的话欢迎带日志反馈。
- **荣耀 MagicOS 的写入路径**（`honor_todo`）：已在 MagicOS 11（Android 17）实测，
  覆盖 Provider 写入、`su` 直写兜底、已取件、重复短信重发四条路径。
  更早的 MagicOS 版本（7/8/9）结构可能有差异，靠运行时的表结构自适应兜住；
  真遇到不认识的结构，体检里的「荣耀待办库」会列出真实列名，带它反馈即可适配。

---

## 版本与更新

当前 **V4.5.0**（`versionCode 450`），提取规则集 **v14**。

**更新方式（默认不联网）**：设置 →「点击获取最新版本」跳夸克网盘（浏览器/网盘内完成，与模块隔离）；微信搜「欧锴的宝藏屋」同步获取公告与链接。
想在线检查软件更新与规则集：设置里打开「允许联网检查」（默认关、升级统一重置为关；开启后 3 天一次，也可点该行立即检查）。

```
V<大版本>.<小版本>.<修复版本>
  4        .3       .0
  │         │        └── 修 bug
  │         └─────────── 加功能
  └───────────────────── 不兼容的架构变更
```

<details>
<summary><b>一点小历史（点开看）</b></summary>

<br>

这个项目从 v12 一路长到现在，中间推翻过两次大方向：

- **v1 ~ v16**：想靠「通知监听 + 手写 Xposed stub」搞定。模块在 LSPosed 里显示已激活，
  但 `handleLoadPackage` 从来没被调用过——方向本身就是错的；
- **v2 重构**：按 LSPosed 的规范重写，才第一次真正抓到短信；
- **v3.x**：把取件码写进小米笔记待办，能用了，但「拿别人家的待办库当事实源」一直很别扭；
- **v4.0**：重写——本地库成为事实源，写待办降级为「同步出去的一个副本」；
  界面改成 Java 自绘，不用 Compose（Hook 侧不能让 AndroidX 进 system_server）。

**所有阶段性提交都保留着，没有 squash。** 想知道当时为什么那么改，
`git log` 里每个 commit 的正文都写了原因——包括后来被推翻的决定。
被推翻的分析文档也没删，收在 [`docs/legacy/`](docs/legacy/README.md)，读之前建议先看那份说明。

</details>

---

## 从源码构建

```bash
git clone https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber.git
cd Xiaomi-HyperOs-pickup-code-grabber
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

需要 JDK 17、Android SDK Platform 37.0 和 Build Tools 37.0.0。正式包由维护者用生产 keystore 签名后发布，
CI 只产出 debug 包。改完规则可以跑 `bash tools/run_all_tests.sh`（全量脱机回归：规则、通知、小组件、后端、数据与诊断）。

---

## 文档

| 文档 | 内容 |
|---|---|
| [`docs/ARCHITECTURE-4.0.md`](docs/ARCHITECTURE-4.0.md) | 4.0 架构：进程拓扑、链路、数据模型（接手开发先读这份） |
| [`docs/TOOLCHAIN.md`](docs/TOOLCHAIN.md) | 工具链版本：JDK 21 / Gradle 8.6 / AGP 8.2.2，为什么这么定、怎么升级 |
| [`docs/ROM-TODO-PROBE.md`](docs/ROM-TODO-PROBE.md) | 未知 ROM 的待办适配：标记法取证流程与决策树（最后一轮用） |
| [`docs/21-vivo-todo.md`](docs/21-vivo-todo.md) | vivo / OriginOS 待办适配：calendar.db 的 Todos 表、真机证据与验证包 |
| [`docs/22-nubia-myos-fixes.md`](docs/22-nubia-myos-fixes.md) | 努比亚 MyOS：短信包名按默认短信 App 取、正文 XML 失败定位到 su 重定向吞了 stderr |
| [`docs/pr-review/meizu-pr2-20261208.md`](docs/pr-review/meizu-pr2-20261208.md) | 魅族第二份 PR 评审：采纳 4 处（a11y 日志、短信专项日志、su 路径对齐）、其余不采纳的原因 |
| [`docs/14-hooks.md`](docs/14-hooks.md) | Hook 点清单与捕获链路 |
| [`docs/WIDGET-HYPEROS-2026-10-30.md`](docs/WIDGET-HYPEROS-2026-10-30.md) | 桌面小组件的坑（资源 ID / dp 缩放 / RemoteViews 白名单） |
| [`docs/WIDGET-NEGATIVE-SCREEN-2026-12-17.md`](docs/WIDGET-NEGATIVE-SCREEN-2026-12-17.md) | HyperOS 负一屏小米 Widget 适配与验证步骤 |
| [`docs/WIDGET-DESIGN-SYSTEM.md`](docs/WIDGET-DESIGN-SYSTEM.md) | 小组件视觉设计系统与响应式规则 |
| [`docs/WIDGET-COLOROS.md`](docs/WIDGET-COLOROS.md) | ColorOS 16 桌面小组件添加路径（卡片 → 全部卡片 → 插件） |
| [`docs/REBOOT-NOTICE.md`](docs/REBOOT-NOTICE.md) | 重启提示怎么判、怎么验（发版必读） |
| [`docs/17-coloros-adaptation.md`](docs/17-coloros-adaptation.md) | ColorOS 16 适配：日历待办的库侦察与端到端验证 |
| [`docs/18-honor-adaptation.md`](docs/18-honor-adaptation.md) | 荣耀 MagicOS 适配：待办 Provider + 自适应直写 |
| [`docs/19-flyme-adaptation.md`](docs/19-flyme-adaptation.md) | 魅族 Flyme 适配：短信与通知抓取（社区验证） |
| [`docs/20-nubia-obsidian.md`](docs/20-nubia-obsidian.md) | nubia 记事本与 Obsidian 两个可选写入后端（库结构、清理策略、验证方法） |
| [`docs/DECISIONS.md`](docs/DECISIONS.md) | 决策记录：为什么这么选，以及哪些决定被推翻了 |
| [`docs/HISTORY.md`](docs/HISTORY.md) | 完整演进史 |
| [`docs/legacy/`](docs/legacy/README.md) | 4.0 之前的分析文档（不维护，可能误导，慎入） |
| [`CHANGELOG.md`](CHANGELOG.md) | 每个版本改了什么 |

---

## 致谢

- [@ByteJuno](https://github.com/ByteJuno) —— ColorOS 一条线基本是他在推：通知通道在
  ColorOS 17 / Android 16 上的参数校验、冻结后的 Provider 唤醒放行、短信 Hook 类名适配、CI 修复
  （4.0.3 已逐条移植，见 [`docs/PR-REVIEW-2026-11-05.md`](docs/PR-REVIEW-2026-11-05.md)）；
  4.0.4 又带来两笔：ColorOS 唤醒体检改读 DEX 类定义（原先在真机上必然误报）、
  设置开关的触摸与无障碍交互（`ACTION_MOVE` 一抖就点不动）。每份 PR 都带真机证据和测试。
- [@wangzhen9331](https://github.com/wangzhen9331) —— 桌面小组件的社区改版
  （[仓库](https://github.com/wangzhen9331/xiaomi-hyperos-pickup-code-grabber)）。
  行数自适应与「立即刷 + 补刷」的刷新时序参考了它的做法；实现与数据口径仍以本项目为准。
- [@Seven2023Six](https://github.com/Seven2023Six) —— 界面重构提案与讨论，其中不少判断被 4.0 的 UI 采纳。
- [@VWV2005](https://github.com/VWV2005) —— 早期 ColorOS 16 适配（写入侧），v2.7.0 起整合进本仓库。
- [@zxcdeyouxiang](https://github.com/zxcdeyouxiang) —— 努比亚记事本与 Obsidian 两个可选写入后端（PR #24）。
- [@W1lsp0](https://github.com/W1lsp0) —— PR #21：libxposed API 102 迁移、菜鸟/拼多多 App 内包裹提取、
  小米超级岛与背屏提醒、HyperOS 负一屏与桌面小组件、主应用与小组件 UI 重设计。
- 社区用户 **279\*\*\*865** —— 多次用 vivo 真机远程协助调试，打通 vivo/iQOO 系统待办适配；
  **709\*\*\*560**、QQ 群与酷安的朋友们 —— Flyme 验证、ColorOS 小组件引导与日常反馈。
- 以及所有提过 issue、贴过日志的人——这个模块的很多修复都是从一行日志开始的。

---

## 许可

[MIT](LICENSE)。仅供个人学习与自用，请自行评估 root 与 Hook 带来的风险。
