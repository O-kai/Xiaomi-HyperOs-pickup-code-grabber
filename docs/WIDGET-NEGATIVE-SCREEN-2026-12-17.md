# 在 HyperOS 负一屏添加取件码助手

取件码助手现在按小米官方 MIUI Widget 方式注册。组件声明了 `miuiWidget=true`、负一屏刷新 Action，并把根布局注册为 `@android:id/background`。这让支持第三方 MIUI Widget 的 HyperOS 版本可以在负一屏小部件入口收录它。

小米官方规范要求 MIUI Widget 使用 `miuiWidget` 标识，并说明桌面和负一屏都由 AppWidgetHost 承载。[技术规范](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1584)

## 添加步骤

1. 进入负一屏，点击右上角「+」。
2. 在小部件中心搜索「取件码助手」或「安卓小部件」。
3. 选择取件码助手并添加到负一屏。

如果升级安装后仍看不到，先从负一屏小部件中心退出，再重新打开，或重启一次桌面。系统可能缓存旧的 Provider 清单。桌面已有的旧组件不需要删除，更新后会继续使用同一个 Provider。

## 适用范围

负一屏是否收录第三方 MIUI Widget 仍由当前 HyperOS 版本、地区和负一屏服务决定。应用不能通过公开 Android API 强制把组件放到负一屏。当前实现保留标准 Android Widget 能力，并额外声明小米 Widget 能力。

小米规范还要求根布局有背景色。当前组件的动态主题背景仍由 Provider 更新，透明度设置可能在负一屏被系统统一处理。
