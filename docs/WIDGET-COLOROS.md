# ColorOS 16 桌面小组件添加路径（2026-12-01 实测）

> 路径与 `requestPinAppWidget` 表现由社区用户实测提供（ColorOS 16 + v4.3.0），
> 代码适配在初版补丁基础上调整后合入。

## 结论

ColorOS 16 上第三方 AppWidget **不在「卡片中心」首屏**，也**不被卡片搜索收录**。
它藏在二级页：

1. 桌面双指捏合（或长按空白处）进入编辑模式；
2. 点底部「卡片」；
3. 选「全部卡片」；
4. 一直拉到列表最底部，点「插件」；
5. 找到「取件码助手 · 4×2」，点一下或长按拖到桌面；
6. 点右上角「完成」。

在「卡片中心」搜「取件码」只会出现「快递·快递服务」等系统卡片，搜不到本 App；
这不是 Provider 没注册，而是 ColorOS 的卡片搜索只索引系统卡片。

## requestPinAppWidget 的表现

App 内「添加到桌面」调用 `AppWidgetManager.requestPinAppWidget` 后，
ColorOS 16 在 400ms 内没有弹出确认框，现有逻辑会提示「系统没有响应这次添加」。
手动走「卡片 → 全部卡片 → 插件」可以正常添加，组件显示待取件码。

## 已做的适配

- `WidgetPin` 增加 ColorOS 检测（OPPO / OnePlus / realme / opporom / oplusrom）。
- `showGuide` 增加 ColorOS 分支，引导走「卡片 → 全部卡片 → 插件」，不再显示
  HyperOS 的「桌面快捷方式 / 安卓小部件」步骤。
- ColorOS 上 `watchPin` 的等待窗口从 400ms 放宽到 1.5s，给系统确认框留时间；
  仍无响应则回退到手动步骤。
