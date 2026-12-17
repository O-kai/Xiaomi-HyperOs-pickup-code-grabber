# 在 HyperOS 负一屏查找取件码助手

取件码助手使用标准 Android `AppWidgetProvider`。应用可以请求固定到桌面，无法指定负一屏为目标。小米的[小部件设计规范](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1664)介绍了小部件中心和安卓小部件入口，未保证所有原生 Android 小组件都能放到负一屏。

## 验证步骤

1. 点击负一屏右上角「+」，查看搜索页是否有「安卓小部件」。
2. 如果能找到「取件码助手」，检查是否可以选择「添加到负一屏」。添加后回到负一屏确认组件位置。
3. 也可从桌面长按已添加的组件，查看能否拖到负一屏。如果系统只允许放到桌面，建议放在桌面第 1 页。

当前尚未在真机上确认负一屏可以承载本组件。项目保留现有桌面组件，不会因添加引导而改变已有组件的布局或注册方式。

小米专属小部件另有标识和审核要求，见[技术规范](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1584)和[常见问题](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1591)。
