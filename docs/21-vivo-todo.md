# vivo / iQOO 系统待办适配（OriginOS）

> 2026-12-07 定版。**不是猜的**：用标记法在 V2606A / Android 17 真机上直接命中。
> 代码来自本仓库主线，未引入新的社区 PR。

## 一、真机证据（标记法）

让用户建一条内容为 `PCDIAG7788` 的待办，全机只读搜索，命中：

```
HIT=/data/user_de/0/com.android.providers.calendar/databases/calendar.db
HITTABLE=Todos
ROW=2|PCDIAG7788||4||1|0||1796589904098||1.0|1|...
```

关键字段对齐（DDL 与样例逐列核对过）：

| 字段 | 样例值 | 用法 |
|---|---|---|
| `title` | `PCDIAG7788` | **正文存这里** |
| `calendar_id` | `4` | 账号 ID，**绝不写死**，运行时从现有待办取 |
| `status` | `1`（样本被勾过） | **0=未完成，1=已完成**；插入写 0，已取件写 1 |
| `sort_order` | `1.0` | 排序，取当前最大值 +1 |
| `is_all_day` | `1` | 无提醒的快捷待办 |
| `created` / `modified` | 毫秒时间戳 | 用 `strftime('%s','now')*1000` |
| `deleted` | `0` | 软删标记 |
| `_sync_id` | 32 位十六进制 | `lower(hex(randomblob(16)))` |

库里还有 `notes_todo_migration` 表——**vivo 把旧的 `notes_todo` 迁移到了这里**，
这就是原子笔记 `notes.db` 里 `notes_todo` 永远是 0 行的原因。

之前的错误路线：按包名 + `*.db` 扫 `/data/user/0/*/databases/`，
既漏了 `user_de`（设备加密区），也漏了真正的表名 `Todos`。

## 二、实现

新增后端 `BACKEND_VIVO_TODO = "vivo_todo"`（只在 vivo / iQOO 上露出）：

- 库：`/data/user_de/0/com.android.providers.calendar/databases/calendar.db`
- 表：`Todos`
- 新增：`NotesBackend.insertSqlOf / markDoneSqlOf / existsSqlOf / countProbeSqlOf`
- 体检：复用通用分支，表名改为 `Todos`
- 冻结兜底：跳过（与其它 opt-in 后端一致，系统进程不碰私有库）
- 测试：`BackendDispatchTest` 增加 7 条钉死断言（常量 / 路径 / 四条 SQL / 文案）

对其它 ROM 无影响：`isVivoRom()` 先命中，小米 / ColorOS / 荣耀 / 魅族 / nubia 分支不变。


## 二点六、关于「要不要允许自启动」

先纠正一个容易误导的说法：vivo 并**不是必须**打开自启动权限才能写。写库有两条路：

| 路径 | 前提 | 说明 |
|---|---|---|
| 常规：Hook → 模块 App 的 Provider → 写库 | 模块 App 进程活着（或被系统唤醒） | 默认走这条，链路测试通过就是它 |
| 兜底：Hook 在系统进程内直接 `su + sqlite3` 写 | 设置里开「冻结免疫直写」+ 给系统框架授权 root | App 被划掉/冻结时也照写 |

vivo 这次同时接入了兜底：它的库路径是常量、SQL 是静态模板，系统进程不需要读模块的
SharedPreferences，所以 `SystemDirectWriter` 可以直接写 `calendar.db`。

**为什么不默认开**：兜底要给常驻系统进程授权 root，攻击面变大。默认关，只在
「发现漏记」时再开。

**为什么小米不需要**：HyperOS 上模块的 Provider 不会被冻结挡住，写入一直正常，
所以设置页里这一项在小米机型上根本不显示（代码判断里就排除掉了）。

**ColorOS 为什么特殊**：它冻结最激进，连 Provider 都唤醒不了，所以除了兜底，
还单独做了 `ColorOsProviderWake`（先尝试唤醒再写）。

## 三、验证包与话术

`artifacts/pickup-code-grabber-4.3.1-debug-vivo-20261207-1437.apk`
（正式签名 + 可调试，可覆盖已装版本；构建时间 2026-12-07 14:37:20）

**文件名带构建时间**：这几天发过多版同名 debug 包，用户分不清哪份是哪份——
曾把 14:22 的旧包当成 14:37 的新包装，导致「写入目标」里没有 vivo 待办。
以后所有验证包一律用 `...-YYYYMMDD-HHmm.apk` 命名。

> 你好，找到原因了：vivo 的待办不在记事本里，而是存在系统日历的一个待办表中。
> 已经适配好了，麻烦最后验证一次：
>
> **1）先核对版本（很重要）**
> 点底部「设置」→ 点页面**顶部大字「设置」**（或它下面那行小字）→「项目版本信息」。
> 看「构建时间」是不是 **2026-12-07 14:37:20**。
> - 不是 → 装的是旧包（14:22:55 那版没有 vivo 待办），请用这次的包**覆盖安装**（不要卸载），装完重启，再从这里核对一次。
> - 是 → 继续第 2 步。
>
> **2）覆盖安装**这个包，**不要卸载**；装完**重启**手机。
> **3）设置 →「取件码写入目标」**，确认「**vivo 待办**」已经勾上（如果没勾，勾上）。
>    那条 `PCDIAG7788` 的测试待办可以删掉了。
> **4）正常收几天快递短信**，看两处：App 首页待取件列表、系统「待办」里有没有对应条目。
> **5）标记一条为已取件**，看待办是不是变成了完成状态。
>
> 如果有问题：设置 →「诊断模式」→ 导出报告发我。
> 如果都正常，我就把这份代码合进主线发版。


## 二点五、接入点完整性（避免「漏接一处」）

新后端不是只改 `availableTodoTargets()` 就完事。已逐处核对：

| 位置 | 处理 |
|---|---|
| `NotesBackend.insertSqlOf / markDoneSqlOf / existsSqlOf / countProbeSqlOf / selectContentSqlOf` | 各自加了 vivo 分支 |
| `dbPathOf / targetPkgOf / targetAppNameOf` | 指向 user_de 的 calendar.db、`com.bbk.calendar` |
| `systemDefaultTodo / propsBackend / resolveByPackage` | 返回 `vivo_todo` |
| `normalize / 旧值迁移` | 接受 `vivo_todo` |
| `TodoWriter.writeTodoFor` | 走通用 SQL 路径（`insertSqlOf` + `runSql`） |
| `SystemDirectWriter`（冻结兜底） | 跳过（系统进程不碰私有库） |
| `Diagnostics.checkNotesDb` | 表名用 `Todos`，路径取 `dbPathOf` |
| `LauncherActivity` | 目标名/副标题/右侧值/环境标签四处补齐 |
| `BackendDispatchTest` | 7 条钉死断言 |

**已知待验**：`existsSqlOf` 目前按 `deleted=0 AND title LIKE` 判重，**没有加 `status=1`**——
因为 `status` 的语义（1=未完成）只有一条真机样例。等真实短信跑通、确认状态位含义后，
再决定是否补上「已取件后重发能重新建」这条规则（其它 ROM 用 `finish_time IS NULL`）。

## 四、已知取舍

- ~~`status` 的语义~~ **已确认并修正（2026-12-07 19:33）**：最初按扫描到的样本推断
  「1=未完成」是错的——那条样本在 04:38 时未勾选，到 14:29 被用户勾上了，所以读到 1。
  按 1 写入后，新条目在待办里**直接显示成已完成**（带蓝色对勾），截图证实。
  现在插入写 `status=0`、已取件写 `status=1`，去重与读取都只认 `status=0`。
- 待办是 AOSP CalendarProvider 的私有扩展表，vivo 可能在系统升级后改结构；
  写入失败会明确报错，不会静默落到别的表。
- 其它 Android 用户（分身 / 隐私空间）里的待办不写——模块跑在 user 0，
  跨用户写私有数据库既不可靠也没必要。
