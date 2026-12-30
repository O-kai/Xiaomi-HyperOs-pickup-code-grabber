> 下一版（未发布）发布说明草稿。发版时改名为 `docs/release-notes-<版本>.md`，正文从对应 tag 取。

## 4.5.0.dev（未发布，草稿）

- targetSdk 升到 35，K90 真机回归通过（16KB ELF 对齐已确认，暂用 edge-to-edge opt-out 保持现有布局）
- 安全加固：用户正则长度上限与多分支量词拦截、Provider 限流、快捷方式调用方校验
- 清理口径收口：跨进程临时路径集中管理，清理与卸载说明补全
- 内部重构：拆分诊断脱敏与 Nubia XML 编解码；文档按实际工程校正
- 继续拆分 UiKit / TodoWriter / Diagnostics / 组件设置页 / Launcher 的独立逻辑块，行为保持不变
