#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""新后端（Obsidian / nubia）接线结构的静态断言（纯文本扫描，不编译、不运行 App）。

背景
----
这两个后端不是「加两张 SQL 模板」就完事，它们触碰了三条红线：
  1. 不能让「自动判定」把用户没选的后端偷偷打开（隐私 / 误写）；
  2. 系统进程的兜底直写通道不能拿新后端的字符串去拼 sqlite 命令（新后端根本不走 SQL）；
  3. shell 命令里绝不能出现双引号或真实个人路径 —— 上游 suExec 会替换引号，
     真机上已多次踩坑；源码里也不能硬编码某个人的库路径 / 设备型号。

本脚本读源码做静态检查，跑法：
    python test/check_backend_structure.py
退出码 0 = 全部通过；1 = 至少一条失败（会打印每条失败原因）。

本轮的加固（都是「原来能绕过」的检查）
--------------------------------------
  * 「唯一 su 执行器」原来是 `Runtime.exec | RootShell` 的**或**关系 —— 两个都有也能过；
    改成**互斥**：必须走 RootShell，且文件里不得出现 Runtime.getRuntime / ProcessBuilder。
  * 「SystemDirectWriter 跳过新后端」原来只查关键词 `skip`（注释里有 skip 就能过）；
    改成**结构匹配**：新后端常量必须出现在 `if (...) { … continue; … }` 的花括号块里。
  * 个人信息扫描原来先 `strip_comments()` 再扫，**注释里的泄露全被跳过**；
    改成代码与注释都扫：代码用全量模式（4 类，命中即 FAIL），注释用宽松模式
    （只报手机号 / 身份证；手机号降级为 WARN 并打印位置，示例号不至于挡住提交）。
  * `read()` 文件不存在时返回空串 → 4 条个人信息检查会「全 PASS」；现在文件缺失直接 FAIL。
  * `body_of_method()` 找不到方法时静默 continue → 现在 `check(..., False, "方法未找到")`。

断言名与输出一律不含 emoji（cp936 控制台下 print 会直接崩），并在文件头把
stdout 固定成 UTF-8。
"""

import os
import re
import sys

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(REPO, "app", "src", "io", "github", "okaidev", "pickupcode")


PASS = 0
fails = []
warns = []


def check(name, ok, detail=""):
    global PASS
    if ok:
        PASS += 1
        print("PASS  " + name)
    else:
        fails.append(name)
        print("FAIL  " + name + ("  -> " + detail if detail else ""))


def warn(msg):
    warns.append(msg)
    print("WARN  " + msg)


# ---------------------------------------------------------------- (0) 版本号一致性
# 为什么要有这一条：一次发版要改 6 处（version.properties 两个字段、ReleaseNotes 两个常量、
# README 版本段、VERSION-MAP、CHANGELOG、release-notes 文件名），人一定会漏。
# 4.3.1→4.4.0 这次就是「预设的小版本最后变成大版本」，改的时候最怕漏。
# 这里只钉死最容易漏、后果最直接的一对：version.properties ↔ ReleaseNotes。
# 两者不同步时：App 界面显示的版本号和 APK 里写的版本号会对不上，
# 用户反馈「我装的是 4.4.0」而实际 code 是 431 —— 排查会直接跑偏。
_vp = os.path.join(REPO, "version.properties")
_rn = os.path.join(SRC, "ReleaseNotes.java")
_vname = _vcode = None
if os.path.isfile(_vp):
    for _line in open(_vp, encoding="utf-8"):
        _line = _line.strip()
        if _line.startswith("VERSION_NAME="):
            _vname = _line.split("=", 1)[1].strip()
        elif _line.startswith("VERSION_CODE="):
            _vcode = _line.split("=", 1)[1].strip()
_rn_src = open(_rn, encoding="utf-8").read() if os.path.isfile(_rn) else ""
_m_code = re.search(r"CURRENT_CODE\s*=\s*(\d+)", _rn_src)
_m_ver = re.search(r'CURRENT_VERSION\s*=\s*"V?([0-9A-Za-z.\-]+)"', _rn_src)
check("version.properties 可读（VERSION_NAME / VERSION_CODE 都在）",
      bool(_vname) and bool(_vcode), "缺字段：%s" % _vp)
check("ReleaseNotes 可读（CURRENT_CODE / CURRENT_VERSION 都在）",
      bool(_m_code) and bool(_m_ver), "缺字段：%s" % _rn)
if _vname and _vcode and _m_code and _m_ver:
    check("版本号两处一致：version.properties 与 ReleaseNotes",
          _vname == _m_ver.group(1) and _vcode == _m_code.group(1),
          "version.properties=%s/%s，ReleaseNotes=V%s/%s"
          % (_vname, _vcode, _m_ver.group(1), _m_code.group(1)))
    check("VERSION_CODE 为整数（升级判定依赖它）", _vcode.isdigit(), "VERSION_CODE=%s" % _vcode)


# ---------------------------------------------------------------- 源码读取
# 缺任何一个文件，下面的检查都会变成「扫空串 = 全 PASS」，所以先统一校验存在性。
FILES = [
    "NotesBackend.java",
    "SystemDirectWriter.java",
    "ObsidianBackend.java",
    "NubiaNotesBackend.java",
    "ObsidianStore.java",
    "Diagnostics.java",
    "TodoWriter.java",
]

raw = {}
missing = []
for _name in FILES:
    _p = os.path.join(SRC, _name)
    if not os.path.isfile(_p):
        raw[_name] = None
        missing.append(_name)
        check("源文件存在: " + _name, False, "文件不存在: " + _p)
    else:
        with open(_p, "r", encoding="utf-8") as _f:
            raw[_name] = _f.read()
        check("源文件存在: " + _name, True)

if missing:
    print()
    print("缺 %d 个源文件，静态检查无法继续：%s" % (len(missing), ", ".join(missing)))
    print("PASS=%d FAIL=%d" % (PASS, len(fails)))
    sys.exit(1)


# ---------------------------------------------------------------- 文本工具
def body_of_method(src, signature):
    """粗提取一个方法的源码片段（从签名到配对的那个 }）。

    对格式化不敏感：找 signature 的位置，从它后面第一个 { 开始扫花括号配对。
    找不到返回 None —— 调用方必须把它当成一次**失败**，不能静默跳过。
    """
    i = src.find(signature)
    if i < 0:
        return None
    brace = src.find("{", i)
    if brace < 0:
        return None
    depth = 0
    for j in range(brace, len(src)):
        if src[j] == "{":
            depth += 1
        elif src[j] == "}":
            depth -= 1
            if depth == 0:
                return src[i:j + 1]
    return None


def strip_comments(src):
    src = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    src = re.sub(r"//[^\n]*", "", src)
    return src


def blank_comments(src):
    """把注释字符换成空格（保留长度与换行），用于区分「代码里的命中」和「注释里的命中」。

    比 strip_comments 更准：strip_comments 会把字符串里的 `//` 之后整段砍掉，
    那里若藏着手机号就成了盲区。这里按 Java 词法走（字符串 / 字符 / 行注释 / 块注释）。
    """
    out = list(src)
    i, n, state = 0, len(src), "code"
    while i < n:
        c = src[i]
        if state == "code":
            if c == '"':
                state = "str"
            elif c == "'":
                state = "char"
            elif c == "/" and i + 1 < n and src[i + 1] == "/":
                state = "line"
                i += 2
                continue
            elif c == "/" and i + 1 < n and src[i + 1] == "*":
                out[i] = " "
                out[i + 1] = " "
                state = "block"
                i += 2
                continue
        elif state == "str":
            if c == "\\":
                i += 2
                continue
            if c == '"':
                state = "code"
        elif state == "char":
            if c == "\\":
                i += 2
                continue
            if c == "'":
                state = "code"
        elif state == "line":
            if c == "\n":
                state = "code"
            else:
                out[i] = " "
        elif state == "block":
            if c == "*" and i + 1 < n and src[i + 1] == "/":
                out[i] = " "
                out[i + 1] = " "
                state = "code"
                i += 2
                continue
            if c != "\n":
                out[i] = " "
        i += 1
    return "".join(out)


def line_of(src, offset):
    return src.count("\n", 0, offset) + 1


def if_blocks(src):
    """列出源码里每个 `if (...) { ... }` 的 (条件文本, 花括号块文本)。

    条件里可以有嵌套括号（`BACKEND_NUBIA.equals(backend)`），所以按配对扫。
    """
    out = []
    for m in re.finditer(r"\bif\s*\(", src):
        i = m.end() - 1                      # 指向 if 后面的 (
        depth, j = 0, i
        while j < len(src):
            if src[j] == "(":
                depth += 1
            elif src[j] == ")":
                depth -= 1
                if depth == 0:
                    break
            j += 1
        else:
            continue
        cond = src[i + 1:j]
        k = j + 1
        while k < len(src) and src[k] in " \t\r\n":
            k += 1
        if k >= len(src) or src[k] != "{":
            continue
        depth, e = 0, k
        while e < len(src):
            if src[e] == "{":
                depth += 1
            elif src[e] == "}":
                depth -= 1
                if depth == 0:
                    break
            e += 1
        else:
            continue
        out.append((cond, src[k:e + 1]))
    return out


notes = strip_comments(raw["NotesBackend.java"])
system = strip_comments(raw["SystemDirectWriter.java"])
obs_backend = strip_comments(raw["ObsidianBackend.java"])
nubia_backend = strip_comments(raw["NubiaNotesBackend.java"])
obs_store = strip_comments(raw["ObsidianStore.java"])

# ---------------------------------------------------------------- (a) 自动判定
# 新后端的常量不能出现在 systemDefaultTodo() / propsBackend() 的返回分支里。
# 用「方法体扫描」而不是全文搜索——全文里常量在注释/其他方法出现是完全正常的。
# 签名带上 `static String`：直接搜 `systemDefaultTodo()` 会先命中别处的**调用**，
# 于是方法体从调用点开始截，检查就变成「扫一段无关代码」。
for method in ("static String systemDefaultTodo(", "static String propsBackend("):
    body = body_of_method(notes, method)
    label = method.split("(")[0].split()[-1]
    check("方法可定位: NotesBackend." + label, body is not None, "方法未找到")
    if body is None:
        continue
    check("自动判定不含 Obsidian: " + label,
          "BACKEND_OBSIDIAN" not in body and '"obsidian"' not in body,
          "自动判定不能把 Obsidian 后端偷偷选中")
    check("自动判定不含 nubia: " + label,
          "BACKEND_NUBIA" not in body and '"nubia_notes"' not in body,
          "自动判定不能把 nubia 后端偷偷选中")

# ---------------------------------------------------------------- (b) 兜底通道结构守卫
# SystemDirectWriter 必须对新后端显式跳过（它们的文件/XML 写入走 app 进程的 ObsidianStore）。
# 不能只靠「dbPathOf 返回空串」——那样会拼出畸形 sqlite 命令并静默失败。
# 也不能只查关键词 `skip`：注释里出现 skip 就能骗过检查。必须真的是
#   if (... BACKEND_NUBIA ... BACKEND_OBSIDIAN ...) { ... continue; ... }
fb = body_of_method(system, "void fallback(")
check("方法可定位: SystemDirectWriter.fallback", fb is not None, "方法未找到")

if fb is not None:
    OBS_REFS = ("BACKEND_OBSIDIAN", '"obsidian"')
    NUB_REFS = ("BACKEND_NUBIA", '"nubia_notes"')

    def guarded(refs):
        """存在一个 if 块：条件里提到该后端，块里 continue/return 掉了。"""
        for cond, block in if_blocks(fb):
            if not any(r in cond for r in refs):
                continue
            if re.search(r"\b(continue|return)\b", block):
                return True
        return False

    check("SystemDirectWriter.fallback 在 if 块内 continue 跳过 Obsidian",
          guarded(OBS_REFS),
          "需要一个 if (... BACKEND_OBSIDIAN ...) { ... continue; ... } 结构")
    check("SystemDirectWriter.fallback 在 if 块内 continue 跳过 nubia",
          guarded(NUB_REFS),
          "需要一个 if (... BACKEND_NUBIA ...) { ... continue; ... } 结构")

# ---------------------------------------------------------------- (c) 唯一 su 执行器
# 新后端类里不允许自己 new Runtime.getRuntime().exec(...su...)；
# 同时 ObsidianStore 必须是**互斥**的唯一通道：走 RootShell，且自己不再持有
# Runtime.getRuntime()/ProcessBuilder。原来是「或」关系 —— 两个都有也能过，形同虚设。
EXEC_PAT = re.compile(r"Runtime\s*\.\s*getRuntime|ProcessBuilder")
for name, src in (("ObsidianBackend.java", obs_backend), ("NubiaNotesBackend.java", nubia_backend)):
    check(name + " 不自建 su exec", not EXEC_PAT.search(src),
          "发现 Runtime.getRuntime()/ProcessBuilder")
check("ObsidianStore 是唯一 su 执行器（RootShell 且无自建 exec）",
      "RootShell" in obs_store and not EXEC_PAT.search(obs_store),
      "ObsidianStore 应只经 RootShell 执行文件操作；不得出现 Runtime.getRuntime()/ProcessBuilder")

# ---------------------------------------------------------------- (c2) su 路径清单不得分叉
# 真实缺陷（2026-12-08）：RootShell 有 9 个 su 路径，Diagnostics.suExecPublic 只有 7 个，
# 缺 /system/xbin/su 与 KernelSU / APatch 的 su → 同一台机器上「常驻通道能连、
# 体检却报 root 跑不起来」。现在两边共用 RootShell.suBins()，这里钉死这层依赖。
check("su 路径清单单一事实源（Diagnostics 引用 RootShell.suBins）",
      "RootShell.suBins()" in (raw.get("Diagnostics.java") or ""),
      "Diagnostics.suExecPublic 应取 RootShell.suBins()，不得自己再抄一份路径清单")

# ---------------------------------------------------------------- (d) nubia shell 命令不得含双引号
# 历史坑：`sh -c` → `su -c` 两层会剥掉双引号，命令里的 " 会被解释成别的 token，
# 实测把 /system/bin/sh、inaccessible… 当成表名。这里检查「生成 shell 命令」的方法体
# 里的字符串字面量：凡看起来是 shell 命令的片段，正文不得含字面双引号。
# 注意：Java 源码里 `dbPath.contains("\"")` 是【校验守卫】，它本身是好事，不算命令片段。
SHELL_TOKENS = ("sqlite3", "echo ", "printf", "mkdir", "chown", "chmod", "rm ", "ls ", "pm list")
for method in ("discover(", "xmlWriteCommand(", "recon("):
    body = body_of_method(nubia_backend, method)
    check("方法可定位: NubiaNotesBackend." + method.rstrip("("), body is not None, "方法未找到")
    if body is None:
        continue
    lits = re.findall(r'"((?:[^"\\]|\\.)*)"', body)
    shell_lits = [s for s in lits if any(k in s for k in SHELL_TOKENS)]
    bad = [s for s in shell_lits if '\\"' in s]
    check("nubia " + method + " shell 命令无双引号", not bad,
          str([s[:80] for s in bad[:2]]))

# ---------------------------------------------------------------- (e) 无硬编码个人信息 / 设备标识
# 拦截真机型号（NX...）、具体 Android 构建号、真实手机号码、身份证号。
# 允许通用包名候选（cn.nubia.notepad 等）——那是后端适配常量，不是个人信息。
CODE_PATTERNS = {
    "device-model": re.compile(r"\bNX[0-9]{3,5}[A-Z]?\b"),
    "build-number": re.compile(r"\bMyOS\s*14\.[0-9]+\b"),
    "phone": re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)"),
    "id-card": re.compile(r"(?<![0-9A-Za-z])\d{17}[\dXx](?![0-9A-Za-z])"),
}
# 注释里只报「真实个人标识」两类。手机号常见于脱敏示例/文档举例，降级为 WARN
# （打印文件:行号，方便人工确认），不挡住提交；身份证号没有「示例」的正当理由，仍算失败。
PERSONAL_FILES = ("ObsidianBackend.java", "NubiaNotesBackend.java",
                  "ObsidianStore.java", "Diagnostics.java")


def mask_pii(s):
    """日志里不打印完整号码：保留首 3 位与末 4 位。"""
    return s[:3] + "****" + s[-4:] if len(s) >= 8 else s[0] + "****"


for name in PERSONAL_FILES:
    src = raw[name]
    blank = blank_comments(src)

    # 1) 代码里：四类全查，命中即失败（号码类只打印掩码，避免把真号码写进 CI 日志）
    for label, pat in CODE_PATTERNS.items():
        hits = [m.group(0) for m in pat.finditer(blank)]
        if label in ("phone", "id-card"):
            hits = [mask_pii(h) for h in hits]
        check("%s 代码里无硬编码 %s" % (name, label), not hits, str(hits[:3]))

    # 2) 注释里：手机号 -> WARN（打印出来），身份证号 -> FAIL
    for m in CODE_PATTERNS["phone"].finditer(src):
        if src[m.start()] == blank[m.start()]:
            continue                          # 在代码里，已由上面查过
        warn("%s:%d 注释里有疑似真实手机号 %s（示例号按 WARN 放行）"
             % (name, line_of(src, m.start()), mask_pii(m.group(0))))
    id_hits = []
    for m in CODE_PATTERNS["id-card"].finditer(src):
        if src[m.start()] == blank[m.start()]:
            continue
        id_hits.append("%s:%d %s" % (name, line_of(src, m.start()), mask_pii(m.group(0))))
    check("%s 注释里无身份证号" % name, not id_hits, str(id_hits[:3]))

# ---------------------------------------------------------------- (f) 清理已完成项：归属判据
# 只删「本模块写的」行。此前 purgeDone 只看「是不是 - [x]」，于是用户在同一个笔记里
# 的 `- [x] 买菜` 会被一起删掉（开了每日笔记时那条笔记就是用户当天的日记）。
pb = body_of_method(obs_backend, "PurgeResult purgeDone(")
check("方法可定位: ObsidianBackend.purgeDone", pb is not None, "方法未找到")
if pb is not None:
    check("ObsidianBackend.purgeDone 用归属判据 isOwnTaskBody", "isOwnTaskBody" in pb,
          "清理已完成项必须只删本模块写的行（isOwnTaskBody），不能退回到「看是不是 - [x] 就删」")

# ---------------------------------------------------------------- (g) nubia：软删 + 文件名白名单
# 判错了还能恢复：用 UPDATE notes SET deleted=1，不用 DELETE。正文 XML 也不删。
check("NubiaNotesBackend 不再出现 DELETE FROM notes",
      re.search(r"DELETE\s+FROM\s+notes", nubia_backend, re.I) is None,
      "必须软删：UPDATE notes SET deleted=1 WHERE ...")
check("NubiaNotesBackend 走软删 UPDATE notes SET deleted=1",
      "UPDATE notes SET deleted=1" in nubia_backend,
      "softDeleteSql 必须是软删，不能是 DELETE")
pc = body_of_method(nubia_backend, "parseCleanupRows(")
check("方法可定位: NubiaNotesBackend.parseCleanupRows", pc is not None, "方法未找到")
if pc is not None:
    check("parseCleanupRows 用 safeXmlName 白名单", "safeXmlName" in pc,
          "正文文件名来自数据库 content 列，进 root 命令前必须过 safeXmlName")

# ---------------------------------------------------------------- (h) 同码「只补空缺」接入
# 上游 v4.2.1 的 TodoContentMerge 让「同码后来消息只补空缺到系统待办」。
# 新后端必须在这条链路里分流，否则会走到 selectContentSqlOf（查错库/空库路径）。
todo_src = strip_comments(raw["TodoWriter.java"] or "")
# v4.4.x 合入 PR #21：按目标循环拆成 fillBlankInTarget（逐个后端分流）
fb = body_of_method(todo_src, "void fillBlankInTarget(")
check("方法可定位: TodoWriter.fillBlankInTarget", fb is not None, "方法未找到")
if fb is not None:
    check("fillBlankInTarget 分流 Obsidian", "BACKEND_OBSIDIAN" in fb,
          "新后端不是 sqlite 目标，必须在这里分流，否则拼出查错库的 SQL")
    check("fillBlankInTarget 分流 nubia", "BACKEND_NUBIA" in fb,
          "新后端不是 sqlite 目标，必须在这里分流")
check("TodoWriter 定义 fillBlankObsidian", "fillBlankObsidian(" in todo_src, "缺失")
check("TodoWriter 定义 fillBlankNubia", "fillBlankNubia(" in todo_src, "缺失")
check("ObsidianBackend 提供 fillBlankInText", "fillBlankInText(" in obs_backend, "缺失")
check("NubiaNotesBackend 提供 fillBlankInXml", "fillBlankInXml(" in nubia_backend, "缺失")

# ---------------------------------------------------------------- (i) 后续修复静态守卫
obs_store_src = strip_comments(raw["ObsidianStore.java"] or "")
check("ObsidianStore 有 stripTrailingSemis（防 ;; 语法错误）",
      "stripTrailingSemis" in obs_store_src,
      "xmlWriteCommand 等末尾分号与 '; echo' 拼接会形成 ';;' 触发 sh 语法错误")
check("runShell/runShellForNubia/runSu 均过滤尾分号",
      obs_store_src.count("stripTrailingSemis(cmd)") >= 3,
      "所有拼接哨兵的 su helper 都必须剥离尾分号")
check("ObsidianStore 有 writeAppOwnedCommand（保持应用属主）",
      "writeAppOwnedCommand" in obs_store_src,
      "nubia 正文 XML 后续更新不能被写成 root:root")
nub_src = strip_comments(raw["NubiaNotesBackend.java"] or "")
check("xmlWriteCommand 恢复 tmp/mv 原子写",
      ".pickup_xml_" in nub_src and " && mv " in nub_src,
      "不能再退回直写（假成功风险）")
check("xmlWriteCommand 使用 chown uid:gid 冒号语法且不吞错",
      "):$(stat -c %g " in nub_src and "&& chown $(stat -c %u " in nub_src,
      "chown 必须用 uid:gid（冒号连接），且失败不能 || true 后继续 chmod 600")
check("writeAppOwnedCommand 使用 chown uid:gid 冒号语法且不吞错",
      "):$(stat -c %g " in obs_store_src and "&& chown $(stat -c %u " in obs_store_src,
      "chown 必须用 uid:gid（冒号连接），且失败不能 || true 后继续 chmod 600")
check("NubiaNotesBackend 有 hasOpenItemForCode",
      "hasOpenItemForCode" in nub_src,
      "按单个 item 判重，不能用整份 XML contains")
check("setAttr 用 Matcher.quoteReplacement",
      "quoteReplacement" in nub_src,
      "替换值含 $ / \\ 时必须转义，否则抛异常")
todo_src2 = strip_comments(raw["TodoWriter.java"] or "")
check("writeObsidian 传裸正文给 groupTask",
      "subtaskBody" in todo_src2 and "groupTask(existing, locker, subtaskBody)" in todo_src2,
      "不能把带 '- [ ] ' 前缀的整行传进去（写出双前缀）")

# ---------------------------------------------------------------- 汇总
print()
print("-" * 52)
if fails:
    print("FAILED %d check(s):" % len(fails))
    for f in fails:
        print("  - " + f)
    print("PASS=%d FAIL=%d WARN=%d" % (PASS, len(fails), len(warns)))
    sys.exit(1)
print("PASS=%d FAIL=0 WARN=%d" % (PASS, len(warns)))
print("ALL PASS")
