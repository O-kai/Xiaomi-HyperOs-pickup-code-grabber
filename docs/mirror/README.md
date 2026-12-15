# 取件码助手 (PickupCodeGrabber)

一个 **LSPosed 模块**：从短信和 App 通知里认出取件码，存进本地库，
首页顶部就是「待取件」，桌面小组件常驻；需要时再同步进系统待办。

支持 **小米 / 红米（HyperOS / MIUI）**、**一加 / OPPO（ColorOS 16）**、**荣耀（MagicOS）**、
**vivo / iQOO（OriginOS 5+）**、**努比亚 / 红魔（MyOS）**；**魅族 Flyme** 已支持抓取（系统待办暂未适配）。
需要 root（Magisk / KernelSU）+ LSPosed。

## ✨ 特性

- **两个来源**：短信 Hook（不申请短信权限）+ App 通知提取（菜鸟、菜鸟裹裹、京东、淘宝、拼多多、顺丰、丰巢、抖音等）
- **本地库是事实源**：带状态、地点、时间，能搜索、筛选、导出；超过一天没取的标「滞留 N 天」，只提醒不删
- **写入目标两处，默认都开**：
  - 系统待办：小米笔记 / ColorOS 日历待办与便签 / 荣耀日历待办 / **vivo 日历待办** / **努比亚/红魔记事本**（可跟账号云同步）；魅族暂只写内部记录
  - 软件内部记录：首页「待取件」和桌面小组件读的就是它
  - 可选：**Obsidian**（把码写成你库里的 Markdown 任务，不用账号、不联网）
- **桌面小组件**：每行固定高度、一行一条；配色 / 透明度 / 字号可调，实时预览与桌面一致；长按图标可一键添加
- **识别规则 v14**：覆盖主流驿站写法；单段「字母-数字」码、混排码不再被拆错；
  一条短信里有几个取件码就出几条；电商那种「提醒你有件但不给码」的推送不会被误判
- **取件记录**：可按时间倒序或按地点聚拢（新消息整组置顶）；每条能展开看原始短信/通知并全文复制
- **取件码通知**：按码拆分通知，可点击复制；通知上可直接标记已取件
- **自定义规则**：自建驿站 / 学校自提柜可以按号码或正则单独写一条
- **一键链路测试**：不消耗真实短信，验证「解析 → 写入 → 去重 → 通知」整条链路
- **隐私（默认不联网）**：不联网更安全，所有功能都能用；不收集、不上传任何数据。
  「允许联网检查」默认关闭（升级统一重置为关）；需要在线检查更新/规则集时才打开（3 天一次）。
  更新下载走夸克网盘（浏览器/网盘内完成），与模块隔离；微信搜「欧锴的宝藏屋」获取公告与链接

## 🔧 环境要求

| 项目 | 要求 |
|---|---|
| 系统 | HyperOS / MIUI、ColorOS 16、荣耀 MagicOS、vivo / iQOO（OriginOS 5+）、努比亚 / 红魔（MyOS）；魅族 Flyme（仅抓取）；Android 9+ |
| Root | Magisk 或 KernelSU |
| 框架 | LSPosed 或兼容实现 |
| 作用域 | 必勾：**系统框架**（LSPosed 2.x 显示为「系统框架 / system」，旧版为「Android 系统 / android」，两者等价，勾一个即可）、**电话**、**短信**（小米/一加 `com.android.mms`，荣耀 `com.hihonor.mms`，努比亚 `com.android.messaging`）、**电话和短信存储**（`com.android.providers.telephony`）；**小米设备且选了小米系统待办时，还需勾「小米笔记」**（`com.miui.notes`，用于手动新增排序修正；不勾不影响抓取/写入） |

⚠️ 框架那一项在 LSPosed 2.x 里叫「**系统框架**」（`system`），置顶且带「推荐应用」标记；
旧版叫「Android 系统」（`android`）。两者指同一个进程，**勾一个即可**，不用两个都勾。

## 📲 安装

1. 下载 APK 安装；
2. LSPosed 启用模块，按上表勾作用域；
3. **重启手机**；
4. 打开 App → 点开首页状态卡 → 点「点击体检」，全绿即完成。

## 📖 文档与反馈

- 完整说明：[GitHub README](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber#readme)
- 更新日志：[CHANGELOG](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/blob/main/CHANGELOG.md)
- 反馈：QQ 群 901543676（备注「取件码助手」）｜ [酷安](https://coolapk.com/u/1222904) ｜ [Issues](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/issues)

## ⚠️ 声明

- 实测：Redmi K90 Pro Max / HyperOS 4.0 / Android 17；荣耀 MagicOS 11 / Android 17、vivo / OriginOS 6 / Android 17、努比亚 MyOS 14.5.6 / Android 14、魅族 Flyme 12（抓取，社区适配）；ColorOS 16 的部分适配路径无实机验证；
- 直写系统待办库：只增行 / 定点标记，不删改已有数据。跨设备靠系统账号同步，
  同步由系统负责（没登录账号或关掉同步就不会传），模块不介入这个过程；
- 与小米 / OPPO 无关联，MIT 许可，使用风险自担。
