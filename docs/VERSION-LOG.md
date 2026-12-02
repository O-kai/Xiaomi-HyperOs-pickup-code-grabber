# 版本变更记录（PR 分支）

> 约定（用户要求，见 fork AGENTS.md）：**每次修改，版本号最后一位 +1，versionCode 同步 +1**。
> 本分支基于上游 4.3.0，版本机制为 `version.properties` 单文件（上游 `checkVersionConsistency`
> 强制唯一来源，禁止在 Manifest 里硬编码），故不直接用 fork 的双写脚本，但语义一致。

| 时间 | 版本 | versionCode | 说明 |
|---|---|---|---|
| 2026-12-02 23:44 | 4.3.0 → **4.3.1** | 430 → 431 | nubia/Obsidian 后端 + AOSP Messaging 适配 + 文件写入恢复 fork 起点的一次性 su（真机修复） |
| 2026-12-03 07:30 | 4.3.1 → **4.3.2** | 431 → 432 | nubia 正文 XML 写入命令改回 fork 建项目时的形态（去掉 `$$`/tmp/mv/`{ }` 块，修真机 `sh: syntax error`） |

## 说明

- 4.3.0 / 430 是上游基线（`7dcd390`），前两次提交（`9e23fd8`、`bfbd9bb`）期间未 bump，
  这是我的疏漏 —— 手机上多次重打包却始终显示 4.3.0，无法区分装的是哪一版。
- 现补 bump 到 4.3.1 / 431，使本机测试包与基线可区分；符合「每次修改最后一位 +1」的约定。
- 上游 `checkVersionConsistency` 只要求 versionCode >= 310 且Manifest 不含硬编码版本，431 合法。
