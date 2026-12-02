# nubia 记事本 / Obsidian 两个可选写入后端

> 4.3.1 起提供。两者都是 **opt-in**：不勾就不写，`systemDefaultTodo()`、`propsBackend()`、
> `resolveByPackage()` 与冻结兜底通道的行为一律不变。
> 代码来自社区 PR #24（作者 zxcdeyouxiang），本仓库做了冲突合并、机型收敛与测试链修复。

## 结论速览

| | nubia 记事本 | Obsidian |
|---|---|---|
| 目标 | `notepad.db` + 正文 XML | 用户指定的 `.md` 文件 |
| 什么时候露出 | **只在 nubia / 红魔 / 中兴系机型** | 所有机型 |
| 完成态存在哪 | 正文 XML（`todo_title_checked` / `item checked`），库里没有完成列 | Markdown 复选框 `- [ ]` / `- [x]` |
| 同柜聚合 | 一条待办多个 `<item>` | 父任务 + 两空格缩进子任务 |
| 清理已完成 | **软删除**（`deleted=1`），正文 XML 保留 | 只删本模块写过的行，先留 `.bak` |
| 需要什么 | root（本来就依赖） | root + 用户填的库路径 |
| 真机验证 | **作者在努比亚真机验证写入语义**；本仓库只验证「不误伤其他机型」 | 本仓库在 HyperOS 上端到端验证（写入/去重/清理/备份） |

## nubia 记事本

### 库结构（真机确认）

```
/data/user/0/cn.nubia.notepad.preset/databases/notepad.db   表 notes
classify = -10000 → 待办；0 → 普通笔记
content 列存的是**文件名**，真正正文在 files/user-0/<hash>_<ts>.xml
<nubia-note todo_title_checked="0"><item type="text" checked="0" content="…" /></nubia-note>
```

两个坑（都已在代码里处理）：

1. **只插库不给正文**，会得到一条「有标题、点进去空白」的坏记录 → 写入顺序固定为
   **先落 XML、成功后才插 db 行**；
2. `item` 上**必须显式写 `checked`**。省掉时应用按自己的默认值渲染，真机表现为
   「标题显示已完成、内容未完成」。

### 清理与「已取件」

- 清理：只清 `classify=-10000` 且标题形态是本模块写的（以「号柜」结尾，或含「取件码」），
  逐条读 XML 确认**所有 item 都已勾选**才动手；动作是 `deleted=1` 软删，正文 XML 不删。
- 已取件：只翻**对应的那个 item**，不会把同柜其它包裹一起勾掉；整条都勾完才置
  `todo_title_checked=1`。
- 归属判据不认「标题里含某个中文词」——早期版本用 `LIKE '%号柜%'`，会把用户自建的
  「去 1 号柜取快递」也当成模块的条目，而后续动作是删除。现在要求**以「号柜」结尾**。

### 为什么只在这几个机型露出

`availableTodoTargets()` 用 `NubiaNotesBackend.looksLikeNubia()`（品牌/厂商含
nubia / redmagic / zte）决定是否露出。别的机器上那个库根本不存在，露出来只会让用户
勾完发现「写了没反应」。已勾选的历史配置不会被清，只是不再露出入口。

## Obsidian

### 写出来的样子

```markdown
- [ ] 取件码 3-4-7788｜菜鸟驿站｜XX小区1号柜｜2026-12-03 04:09 📅 2026-12-04 #取件
  - [ ] …（同柜的第二个包裹，两个空格缩进）
```

父任务标题是精简后的「N号柜」，子任务才是完整信息——取件时按柜子走一趟，不用来回切。

### 三条安全线

1. **读不到就拒绝写**：`readText() == null` 且文件存在 → 直接失败，绝不把用户笔记当空文件覆盖；
2. **清理只删自己的行**：要求该行「含取件码形态」且「含『取件码』字样或模块标签」，
   或是「缩进子块里有这样的行」的父任务；认不出就不删。已完成的父任务若还有未完成子任务，
   只把父任务改回未完成，保留分组标题；
3. **改前留 `.bak`**：清理是不可逆覆盖写，先 `cp` 一份副本。

另外「每日笔记」模式下**完全不做清理**——那种模式的目标是用户当天的日记。

### 路径与 shell

- 库根目录只允许共享存储（`/storage/emulated/0/…`、`/sdcard/…`），并拒绝
  `/system`、`/data/adb` 等；整条落盘路径再过一遍 shell 安全校验；
- 内容一律 Base64 后经 heredoc 送入，`printf '%s' '<b64>' | base64 -d`，避免引号事故；
- 先写临时文件再 `mv`，失败只回显 FAIL 哨兵；成功哨兵必须在 `&&` 链末尾，
  且脚本里**不出现 `exit`**（常驻 root shell 会被杀掉，调用方白等超时）。

### 码形识别

`ObsidianBackend.CODE_RE` 必须和引擎认得的一样宽，否则判重、已取件、清理三件事会**静默失效**。
4.3.1 补上了「字母 + 数字-数字」（如 `A7-7777`）这一类——真机上曾经出现过这类码的
已完成行清不掉。

## 已知取舍

| 情况 | 行为 |
|---|---|
| App 被冻结 | 兜底直写通道**跳过**这两个后端（配置在 App 私有 prefs，系统进程读不到）。该期间的取件只进内部记录 |
| 非 nubia 机型 | 不露出 nubia 入口；已勾选的历史配置保留但不写入 |
| nubia 库结构换版本 | `buildWrite` 写死 `notes` 表与列名，列不全就明确失败，不按猜测拼列名 |
| Selinux（魅族） | 与本文件无关，见 `19-flyme-adaptation.md` |

## 怎么验

```bash
# 编译与回归（含三套新增测试）
bash tools/run_all_tests.sh

# 真机（Obsidian）：
#   写入目标 → 配置 Obsidian 库 → 库根目录填 /sdcard/xxx（ASCII，输入法打中文不进去）
#   → 插一条真实短信 → 看目标文件是否出现任务行
#   再构造 - [x] 用户任务与 - [x] 模块任务 → 触发一次写入 → 只删后者，且生成 .bak
```

## 相关文档

- `docs/14-hooks.md` —— 提取链路
- `docs/17-coloros-adaptation.md` / `18-honor-adaptation.md` / `19-flyme-adaptation.md` —— 其它 ROM
- `docs/REBOOT-NOTICE.md` —— 什么时候需要重启（本文件不涉及 hook 改动）
