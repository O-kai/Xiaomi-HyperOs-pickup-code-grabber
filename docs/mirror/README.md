# 取件码助手 (PickupCodeGrabber)

一个 **LSPosed 模块**：从短信和 App 通知提取取件码，存进本地记录，首页与桌面小组件直接看到，并可同步写进系统待办。**默认不联网**。

支持：小米 / 红米（HyperOS · MIUI）、一加 / OPPO（ColorOS 16）、荣耀（MagicOS）、vivo / iQOO（OriginOS 5+）、努比亚 / 红魔（MyOS）；魅族 Flyme 支持抓取。
需要 root（Magisk / KernelSU）+ LSPosed，Android 9+。

## 主要特性
- 取件码来源：短信 Hook + 菜鸟 / 丰巢 / 京东 / 淘宝 / 拼多多 / 抖音等通知；支持菜鸟 / 拼多多 App 内包裹提取（默认关闭）；支持自定义规则
- 本地记录：按时间 / 地点查看、搜索筛选，超一天标「滞留 N 天」（只提醒不删）
- 桌面小组件与小米负一屏组件（4×2 / 2×2）：配色 / 字号 / 透明度可调；另有小米超级岛与背屏提醒（默认关闭）
- 写入目标：系统待办（小米笔记 / ColorOS 日历待办与便签 / 荣耀日历 / vivo 日历 / 努比亚记事本）+ 软件内部记录；可选 Obsidian
- 规则集 v14
- **默认不联网更安全**：所有功能离线可用；「允许联网检查」默认关闭，仅在线检查更新 / 规则集时手动开启；新版本走夸克网盘，微信搜「欧锴的宝藏屋」

## 安装
1. 安装 APK
2. LSPosed 中启用模块，勾选作用域：系统框架、电话、短信、电话和短信存储；小米设备如使用小米系统待办，再勾「小米笔记」
3. 重启手机
4. 打开 App → 首页状态卡 → 点击体检

## 链接
- 完整说明：[GitHub README](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber#readme)
- 更新日志：[CHANGELOG](https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/blob/main/CHANGELOG.md)
- 反馈：QQ 群 901543676 ｜ 公众号「欧锴的宝藏屋」｜ [酷安](https://coolapk.com/u/1222904) ｜ Issues

## 声明
- 实测：Redmi K90 Pro Max / HyperOS 4.0；荣耀 MagicOS 11、vivo OriginOS 6、努比亚 MyOS 14（社区适配）；魅族 Flyme 抓取（社区验证）；ColorOS 16 部分路径无实机验证
- 只写本地库与已授权系统待办，不收集、不上传数据；账号同步由系统负责，模块不介入
- 与小米 / OPPO 等厂商无关；MIT License，使用风险自担
