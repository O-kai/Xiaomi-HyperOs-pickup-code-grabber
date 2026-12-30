<div align="center">

# 取件码助手

**取件短信一到，取件码就躺在你手边。**

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/O-kai/Xiaomi-HyperOs-pickup-code-grabber?style=flat-square)](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases)
[![Android](https://img.shields.io/badge/Android-9.0%2B-3ddc84?style=flat-square&logo=android)](#环境要求)

一个跑在 **LSPosed** 上的取件码聚合模块：从短信、App 通知以及菜鸟 / 拼多多 App 内包裹数据里认出取件码，
存进本地库，顺手同步到系统待办，并给桌面、小米负一屏、超级岛与背屏一个提醒。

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

📱 [酷安（开发者主页）](https://coolapk.com/u/1222904) · 🧩 [LSPosed 模块仓库](https://github.com/Xposed-Modules-Repo/io.github.okaidev.pickupcode) · 💬 QQ 群 **901543676**（备注「取件码助手」）

📰 公众号 **欧锴的宝藏屋**（微信搜索，同步公告与下载链接） · 📦 [夸克网盘（最新版本下载）](https://pan.quark.cn/s/0f6549448079)

</div>

---

## 它到底解决什么

取件码散在驿站短信、快递柜通知、电商 App 推送里，格式五花八门（`12-3-4567`、`A88123`……），
翻找费劲，过期了才发现。这个模块做三件事：

1. **认出来** —— 短信、菜鸟 / 丰巢 / 京东 / 淘宝 / 抖音等 App 通知，以及菜鸟 / 拼多多 App 内包裹数据；
2. **存下来** —— 落进本地 Room 库，带状态、地点、时间，可搜索、筛选、导出；
3. **放到眼前** —— 首页、通知、桌面小组件、小米负一屏（4×2 / 2×2）、超级岛与背屏，需要时同步进系统待办。

> 取件信息**只存在你手机里**，默认不联网（所有功能都能用）；只有主动打开「允许联网检查」才会在线检查更新与规则集。见[隐私与安全](#隐私与安全)。

---

## 环境要求

| 项目 | 要求 |
|---|---|
| 系统 | HyperOS / MIUI、ColorOS 16、荣耀 MagicOS 7+、vivo / iQOO（OriginOS 5+）、努比亚 / 红魔（MyOS）、魅族 Flyme；Android 9 及以上 |
| Root | Magisk 或 KernelSU（写入系统待办依赖 root；荣耀给日历权限后可不 root） |
| 框架 | 支持 libxposed API 102 的 LSPosed 或兼容实现 |
| 作用域 | **静态作用域（可选应用已固定）**：LSPosed 只允许勾选推荐应用清单——系统框架、电话、短信/短信存储、各品牌桌面、小米笔记、背屏、菜鸟、拼多多等；清单外应用不可选、不会被注入。新安装会预勾选推荐项，旧版覆盖安装请按需在清单内补勾并重启手机。详情见[安装](#安装) |

> ⚠️ 静态作用域已包含「系统框架」，但装完或覆盖安装后必须**重启手机**，LSPosed 才会按新清单重新加载模块。

---

## 安装

1. 从 [Releases](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases) 或[夸克网盘](https://pan.quark.cn/s/0f6549448079)下载 APK 安装；
2. 打开 **LSPosed** → 模块 → 启用「取件码助手」；
3. 启用后可选应用锁定为推荐清单（系统框架、电话、短信/短信存储、各品牌桌面、小米笔记等；短信包名含小米/一加 `com.android.mms`、荣耀 `com.hihonor.mms`、魅族 `com.meizu.mms`）；新安装会预勾选推荐项，清单外不可选；旧版覆盖安装请按需在清单内补勾（如菜鸟、拼多多、桌面）；
4. **重启手机**；
5. 打开 App → 点开首页状态卡 → **点击体检**。全绿就装好了。

`sqlite3` 由 App 自己部署到应用私有目录——**不需要手动推文件、不需要 Termux**。
写入目标按系统自动选（小米笔记 / ColorOS 日历待办与便签 / 荣耀日历 / vivo 日历待办 / 努比亚记事本），也能在首页手动调整；另有可选后端 **Obsidian**（追加成库里的 Markdown 任务）。

---

## 用起来是什么样

- **首页** —— 最上面就是待取件，点码复制，点 ✓ 标记已取；下面的状态卡可展开体检清单，里面有「点击体检」与「进入排查向导」。
- **取件记录** —— 全部 / 待取 / 已取 + 搜索。超过一天没取的标「滞留 N 天」，只是提醒，**绝不自动删除**；卡片左侧是「完整信息」、右侧是状态与删除，点卡片或取件码直接复制。
- **桌面小组件** —— 固定行高、一行一条，内容少时留白；外观可调（配色 / 字号 / 透明度），点标题进 App。
- **小米负一屏组件** —— HyperOS 长按应用图标可添加「负一屏大组件（4×2）」与「负一屏小组件（2×2）」；组件先落到桌面，再长按拖入负一屏（标准桌面组件不能拖入）。两种规格都是固定四行槽位，设置页可左右滑动预览。
- **菜鸟 / 拼多多 App 内包裹提取** —— 默认关闭：设置 →「App 内包裹提取」打开（静态作用域清单内包含菜鸟/拼多多，按需勾选），再强停并重启对应 App；打开物流页加载数据即可触发。拼多多仅记录待取且带明确取件码的包裹。[说明](docs/app-parcel-hooks.md)
- **超级岛与背屏** —— 支持的 HyperOS 机型可把待取件通知显示在超级岛或背屏；两项开关独立、默认关闭，按需开启。背屏依赖 `com.xiaomi.subscreencenter`（静态作用域清单内包含，按需勾选）与系统设置。[说明](docs/pending-reminders.md)
- **简洁 / 进阶模式** —— 简洁模式一页看完待取件、规则集、写入目标与链路测试；「更多选项 → 进阶模式」随时切回，数据共享。

**写入目标默认两处，都开**：系统待办（小米笔记 / ColorOS 日历待办与便签 / 荣耀日历 / vivo 日历待办 / 努比亚记事本）与软件内部记录（首页「待取件」，桌面与负一屏组件读的也是它）。另可单独开启 **Obsidian**（本地 Markdown 任务，不联网）。桌面小组件不是写入目标，只是内部记录的展示投影；至少保留一个目标。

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

- **只留 Provider 一个跨进程入口。** 早期导出的广播入口已删掉，不存在任何 App 都能伪造取件短信的口子。
- **root 只调一次。** 常驻 `su -M -c sh` 通道，之后所有写入走它的 stdin——**打开 App 本身完全不碰 su**。
- **sqlite3 装在应用私有目录**，卸载时随应用数据一起删除，不在系统里留二进制。

---

## 常见问题

**收到短信，首页没反应？**
点状态卡 → 点击体检。多数是装完/覆盖安装后没重启，或 LSPosed 尚未重新读取静态作用域。

**通知抓不到？**
「通知提取」页确认开关开着（4.5.0 起默认开启；简洁模式需先切到进阶模式才能看到），对应 App 在白名单里。菜鸟、菜鸟裹裹、京东、淘宝、拼多多、顺丰、丰巢、抖音默认都在；不在列表里的可以从已安装应用里自己加。

**提示写入失败？**
写入系统待办需要 root；看体检里「root 授权」「待办库访问」两项说明。也可以在首页把「系统待办」关掉，只用软件内部记录。

**更新怎么装？要联网吗？**
默认不联网。要更新时：设置 →「点击获取最新版本」跳夸克网盘（下载在浏览器/网盘里完成，不经过本模块）；也可以在微信搜「欧锴的宝藏屋」获取公告与下载链接。想在线检查更新 / 规则集，再打开「允许联网检查」（默认关，升级会重置为关；开启后 3 天一次）。

**升级后要不要重启？**
要。抓取逻辑跑在系统进程里，LSPosed 只在进程启动时注入——App 升级后会提示一次。

**桌面小组件显示错乱？**
长按移除后重新添加一次；设置 → 桌面小组件 →「小组件自检」可以先确认组件本身有没有问题。

**Obsidian 那项是干什么的？**
不联网、不用注册，只是把取件码追加成你库里的 Markdown 任务（`- [ ] 取件码 3-4-7788｜菜鸟驿站｜1号柜｜… #取件`），走本地 root 写文件。需先装 Obsidian 并在「写入目标 → 配置 Obsidian 库」填共享存储路径（不能带空格）。默认关闭，不用可以不管。

---

## 隐私与安全

- **默认不联网**：所有功能离线可用；只有手动打开「允许联网检查」才在线检查更新 / 规则集（3 天一次）。
- **不上传**：短信正文、取件码、地址只在本机处理，没有服务器；来源原文仅保留在「完整信息」，诊断只记录阶段、长度与脱敏摘要。
- **下载隔离**：新版本走夸克网盘（浏览器 / 网盘内完成），不经过本模块；通知用于提醒，开机广播用于恢复背屏提醒。
- **系统待办同步与本模块无关**：写进去的待办归系统待办 App 管，是否同步到其它设备取决于它自己的账号设置。

---

## 已知限制

- **需要 root + LSPosed**；模块更新后必须重启手机才生效（App 会提示一次）。
- **HyperOS 会忽略 `requestPinAppWidget`**，自动添加小组件不一定弹框，可手动长按桌面添加。
- **软件内部记录只在本机**；跨设备看就开「系统待办」，同步由系统待办 App 完成，本模块不参与、不联网。
- **ColorOS 16 / 魅族 Flyme**：写入与抓取已适配，但部分新路径与 Flyme 抓取为社区验证，维护者无实机，欢迎带日志反馈；**魅族系统待办**暂未适配，只写软件内部记录。
- **荣耀 MagicOS / vivo / 努比亚**：系统待办已按机型适配，分别在 MagicOS 11、OriginOS 6、MyOS 14 有真机验证。

---

## 版本与更新

当前开发版 **V4.5.0.dev**（`versionCode 451`；正式版 4.5.0 / 450），提取规则集 **v14**。版本号 `大.小.修`：加功能进中位，修 bug 进末位，不兼容变更加大版本。

**更新方式（默认不联网）**：设置 →「点击获取最新版本」跳夸克网盘；微信搜「欧锴的宝藏屋」同步获取公告与链接。在线检查更新 / 规则集：设置里打开「允许联网检查」。

完整演进与决策记录见 [`docs/HISTORY.md`](docs/HISTORY.md) 与 [`docs/DECISIONS.md`](docs/DECISIONS.md)；`git log` 保留每次提交的原因（含被推翻的决定）。

---

## 从源码构建

```bash
git clone https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber.git
cd Xiaomi-HyperOs-pickup-code-grabber
./gradlew assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
```

需要 JDK 17–21（项目用 21）、Android SDK Platform 37.0 与 Build Tools 37.0.0，细节见 [`docs/TOOLCHAIN.md`](docs/TOOLCHAIN.md)。正式包由维护者用生产 keystore 签名发布，CI 只产 debug 包。改完规则可跑 `bash tools/run_all_tests.sh`（全量脱机回归）。

---

## 文档

| 文档 | 内容 |
|---|---|
| [`docs/ARCHITECTURE-4.0.md`](docs/ARCHITECTURE-4.0.md) | 架构：进程拓扑、链路、数据模型（接手开发先读） |
| [`docs/HISTORY.md`](docs/HISTORY.md) / [`docs/DECISIONS.md`](docs/DECISIONS.md) | 演进史与决策记录 |
| [`docs/WIDGET-HYPEROS-2026-10-30.md`](docs/WIDGET-HYPEROS-2026-10-30.md) / [`docs/WIDGET-NEGATIVE-SCREEN-2026-12-17.md`](docs/WIDGET-NEGATIVE-SCREEN-2026-12-17.md) | 桌面小组件与小米负一屏组件的适配、踩坑与验证 |
| [`docs/app-parcel-hooks.md`](docs/app-parcel-hooks.md) / [`docs/pending-reminders.md`](docs/pending-reminders.md) | App 内包裹提取、超级岛与背屏提醒 |
| 系统适配 | [ColorOS 16](docs/17-coloros-adaptation.md) · [荣耀 MagicOS](docs/18-honor-adaptation.md) · [魅族 Flyme](docs/19-flyme-adaptation.md) · [vivo](docs/21-vivo-todo.md) · [努比亚](docs/22-nubia-myos-fixes.md) |
| [`docs/TOOLCHAIN.md`](docs/TOOLCHAIN.md) | 工具链版本与升级 |
| [`CHANGELOG.md`](CHANGELOG.md) | 每个版本改了什么 |
| [`docs/legacy/`](docs/legacy/README.md) | 4.0 之前的分析文档（不维护，可能误导，慎入） |

更多文档见 [`docs/`](docs)。

---

## 致谢

- [@ByteJuno](https://github.com/ByteJuno) —— ColorOS 适配主力：通知通道校验、冻结后 Provider 唤醒放行、短信 Hook 类名、CI 修复等。
- [@W1lsp0](https://github.com/W1lsp0) —— PR #21：libxposed API 102 迁移、菜鸟 / 拼多多 App 内提取、超级岛与背屏、负一屏与桌面组件、界面重设计。
- [@wangzhen9331](https://github.com/wangzhen9331) —— 桌面小组件社区改版（行数自适应与刷新时序参考）。
- [@Seven2023Six](https://github.com/Seven2023Six) / [@VWV2005](https://github.com/VWV2005) / [@zxcdeyouxiang](https://github.com/zxcdeyouxiang) —— 界面重构提案与讨论、早期 ColorOS 16 适配、努比亚记事本与 Obsidian 后端（PR #24 / #25）。
- 社区用户 **279\*\*\*865**（vivo 真机协助调试）、**709\*\*\*560**，以及公众号、QQ 群与酷安一直帮忙测试和反馈的朋友们。
- 以及所有提过 issue、贴过日志的人——这个模块的很多修复都是从一行日志开始的。

---

## 许可

[MIT](LICENSE)。仅供个人学习与自用，请自行评估 root 与 Hook 带来的风险。
