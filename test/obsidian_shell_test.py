#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Obsidian 写入命令的 shell 行为测试：真跑 POSIX shell，只断言落盘结果。

为什么只保留这一组
------------------
本文件的前身 `test/fork_obsidian_test.py` 把 ObsidianStore / ObsidianBackend 的
**纯逻辑**（路径校验、标签规范化、任务行拼接、勾选复选框）用 Python 又实现了一遍，
再拿这份 Python 实现去验证它自己 —— 既发现不了 Java 侧的漂移，也没有测到任何
shell 行为；更糟的是它在本机没有 sh 时会**静默降级**成 Python 参照实现，于是
20 多条断言变成「测 Python 文件 IO」，却照样计入 PASS。

纯逻辑部分已由 Java 侧的 `test/ObsidianTextTest.java` 覆盖（路径白名单、标签、
任务行、勾选、purge 归属判据）。本文件只做一件事：

    把 **Java 生成出来的 shell 命令**（ObsidianStore.appendCommand / writeCommand
    的等价产物）丢进真实 POSIX shell 执行，然后断言磁盘上的文件内容。

「追加语义 / 原子落盘 / 失败不覆盖 / 不粘行 / 只写一次头 / Base64 往返」这些
只有真 shell 才能验证；本项目历史上「测试全绿但功能不工作」的元凶正是这一类
（见 docs/legacy/ARCHITECTURE.md §3.6：shell 会吃掉双引号，所以内容必须先 Base64）。

命令模板的同步责任
------------------
下面 `append_command()` / `write_command()` 是 `ObsidianStore.java` 里命令字符串的
**逐字副本**（不是逻辑复刻：这里没有重写任何产品决策，只是把同一条命令文本拼出来，
因为它测的对象就是「这段命令在 shell 里跑成什么样」）。若 Java 侧改了命令，必须同步
这里；文件末尾 [S] 段的静态断言会读 ObsidianStore.java，一旦两边不再一致就 FAIL，
防止悄悄漂移。

没有可用 shell 时整组 SKIP
--------------------------
探测不到能真正执行这条命令的 POSIX shell（需要 mkdir/cp/mv/tail/od/tr/base64/chmod，
且能在临时目录里写出文件）时，本文件打印 SKIP、退出码 0、**不把用例计入 PASS**。
宁可少测，也不要拿 Python 参照实现冒充真 shell —— 那是假通过。
需要把「无 shell」升级为硬失败（CI 用）时设环境变量 `PICKUP_REQUIRE_SHELL=1`。

[6]（cp 失败不得覆盖目标）与 [8]（写入失败原文件完好）需要构造一次失败：优先用
只读目录（Linux 有效），否则 PATH 注入一个必然失败的 cp/mv（Windows 上权限位拦不住
写入）。两者都构造不出来时这两条单独 SKIP，绝不假装通过。

用法：
    python test/obsidian_shell_test.py
"""

import base64
import os
import re
import shutil
import subprocess
import sys
import tempfile

# Windows 默认 cp936 控制台：输出里的中文/emoji 会让 print 直接 UnicodeEncodeError
# 崩掉（那与代码对错无关）。先兜住编码，再谈断言。
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
if hasattr(sys.stderr, "reconfigure"):
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(HERE)
STORE_JAVA = os.path.join(REPO, "app", "src", "io", "github", "okaidev",
                          "pickupcode", "ObsidianStore.java")

# 与 ObsidianStore 里的哨兵常量逐字一致
SU_MARK = "__PICKUP_OBS_END__"
FAIL_MARK = "__PICKUP_OBS_FAIL__"
TMP_APPEND = ".pickup_append_$$.tmp"
TMP_WRITE = ".pickup_write_$$.tmp"

# 产品默认 emoji（只用于**夹具内容**，断言名里一律用 ASCII 的 [PKG] / [DUE]）
PKG = "\U0001F4E6"   # 取件码前缀
DUE = "\U0001F4C5"   # 到期日

PASS = 0
FAIL = 0
SKIPPED = 0
FAILED = []
WARNED = []


# --------------------------------------------------------------------------- 基础设施
def check(name, cond, extra=""):
    global PASS, FAIL
    if cond:
        PASS += 1
        print("  [PASS] " + name)
    else:
        FAIL += 1
        FAILED.append(name)
        print("  [FAIL] " + name + ("  -> " + extra if extra else ""))


def skip(name, why):
    global SKIPPED
    SKIPPED += 1
    print("  [SKIP] " + name + ("  -> " + why if why else ""))


def warn(text):
    WARNED.append(text)
    print("  [WARN] " + text)


def section(title):
    print("\n" + title)


def read_text(path):
    """按 UTF-8 原样读（newline='' 保留真实字节，避免 Windows 换行翻译掩盖问题）。"""
    with open(path, "r", encoding="utf-8", errors="replace", newline="") as f:
        return f.read()


def write_text(path, text):
    d = os.path.dirname(path)
    if d and not os.path.isdir(d):
        os.makedirs(d, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def b64(s):
    """等价于 android.util.Base64.encodeToString(s.getBytes(UTF_8), NO_WRAP)。"""
    return base64.b64encode(s.encode("utf-8")).decode("ascii")


def parent_of(abs_path):
    """ObsidianStore.parentOf 的逐字对应（只用于拼 tmp 路径，不含任何产品判断）。"""
    i = abs_path.rfind("/")
    return "/" if i <= 0 else abs_path[:i]


# --------------------------------------------------- 命令模板（与 Java 侧逐字一致）
def append_command(abs_path, b64_text, b64_head):
    """ObsidianStore.appendCommand 命令字符串的副本。

    ⚠️ 命令模板与 `ObsidianStore.appendCommand` 保持一致；Java 侧改动需同步这里，
    否则 [S] 段的静态断言会 FAIL。
    """
    d = parent_of(abs_path)
    tmp = d + "/" + TMP_APPEND
    # 「确保以换行结尾」的小组（Java 侧变量名 ensureNewline），写前写后各用一次
    nl = ('{ [ -s ' + tmp + ' ] && [ "$(tail -c 1 ' + tmp
          + " | od -An -c | tr -d ' \\n')\" != '\\n' ] && echo >> " + tmp
          + " || true; }")
    sb = []
    sb.append("mkdir -p " + d + " && ")
    # `printf '' > tmp` 而不是 `: > tmp`：`:` 是 POSIX 特殊内建，
    # 重定向失败会让常驻 shell 直接退出（同 exit 的后果）
    sb.append("{ if [ -f " + abs_path + " ]; then cp " + abs_path + " " + tmp
              + "; else printf '' > " + tmp + "; fi; } && ")
    if b64_head:
        sb.append("{ [ -s " + tmp + " ] || printf '%s' '" + b64_head
                  + "' | base64 -d >> " + tmp + "; } && ")
    sb.append(nl + " && ")
    sb.append("printf '%s' '" + b64_text + "' | base64 -d >> " + tmp
              + " && " + nl
              + " && mv " + tmp + " " + abs_path
              + " && { chmod 644 " + abs_path + " 2>/dev/null || true; }"
              + " && echo " + SU_MARK
              + " || { rm -f " + tmp + "; echo " + FAIL_MARK + "; };")
    return "".join(sb)


def write_command(abs_path, text):
    """ObsidianStore.writeCommand 命令字符串的副本（整体覆盖写）。"""
    d = parent_of(abs_path)
    tmp = d + "/" + TMP_WRITE
    return ("mkdir -p " + d + " && "
            + "printf '%s' '" + b64(text) + "' | base64 -d > " + tmp
            + " && mv " + tmp + " " + abs_path
            + " && { chmod 644 " + abs_path + " 2>/dev/null || true; }"
            + " && echo " + SU_MARK
            + " || { rm -f " + tmp + "; echo " + FAIL_MARK + "; };")


# ------------------------------------------------------------------ shell 能力探测
def _to_shell(path, style):
    """把 Windows 路径转成该 shell 认得的写法（msys: C:/x -> /c/x；raw: 原样正斜杠）。"""
    p = path.replace("\\", "/")
    m = re.match(r"^([A-Za-z]):/(.*)$", p)
    if not m:
        return p
    if style == "msys":
        return "/" + m.group(1).lower() + "/" + m.group(2)
    return p


def _base_env(sh):
    """跑命令用的环境：把该 shell 自己的 bin 目录放在 PATH 最前面。

    为什么要动 PATH：从 Windows 进程（cmd / PowerShell / 本文件的 python）启动
    `Git\\usr\\bin\\sh.exe` 时，它**不会**自动把 /usr/bin 加进 PATH，于是
    mkdir/cp/mv/tail/od/tr/base64/chmod 全都 command not found。而 `Git\\bin\\sh.exe`
    这个包装器会自己拼 PATH（把 /usr/bin 放在继承值之前），反过来又不认外部注入的
    同名命令。两种行为都得兼容，所以这里显式把 shell 的 bin 目录补进去。
    """
    env = os.environ.copy()
    bin_dir = os.path.dirname(sh)
    if bin_dir:
        env["PATH"] = bin_dir + os.pathsep + env.get("PATH", "")
    return env


def _probe_basic(sh, style):
    """这个 shell 能不能真的跑通 appendCommand 需要的那套外部命令？

    判据不是 `sh -c "echo ok"`：`echo` 是内建命令，残缺的 msys 也能返回 0，但
    appendCommand 需要 mkdir/cp/mv/tail/od/tr/base64/chmod 这些**外部程序**。
    所以逐条 `command -v` 之外，还要求真的在临时目录里写进一个文件并被 Python 读到
    —— 否则「命令返回 0、文件没写出来」这种假成功会被当成测试通过。
    返回 (ok, why)。
    """
    need = "mkdir cp mv tail od tr base64 chmod"
    root = tempfile.mkdtemp(prefix="pickup_shell_probe_")
    try:
        marker = os.path.join(root, "__probe__.txt")
        cmd = ("for c in " + need + "; do command -v $c >/dev/null 2>&1 "
               "|| echo MISSING:$c; done; printf probe > " + _to_shell(marker, style))
        r = subprocess.run([sh, "-c", cmd], capture_output=True,
                           encoding="utf-8", errors="replace", timeout=60,
                           env=_base_env(sh))
        out = r.stdout or ""
        missing = [x.split(":", 1)[1] for x in out.split() if x.startswith("MISSING:")]
        if missing:
            return False, "缺少外部命令：" + " ".join(missing)
        if not os.path.isfile(marker):
            return False, "命令返回 0 但文件没写出来（路径不可见或不兼容）"
        if read_text(marker) != "probe":
            return False, "写出来的内容不对"
        return True, ""
    except Exception as e:  # noqa: BLE001 —— 探测失败的原因要打出来，不是吞掉
        return False, repr(e)
    finally:
        shutil.rmtree(root, ignore_errors=True)


def _probe_shim(sh):
    """这个 shell 认不认「PATH 前置一个同名脚本」这种失败注入？

    [6] cp 失败、[8] mv 失败两条用例靠它构造。Windows 上权限位拦不住写入
    （实测 chmod 000/555 之后 cp 照样成功），所以只能注入一个必然失败的命令。
    """
    root = tempfile.mkdtemp(prefix="pickup_shimprobe_")
    try:
        d = os.path.join(root, "bin")
        os.makedirs(d)
        p = os.path.join(d, "pickup_stub_probe")
        with open(p, "w", encoding="utf-8", newline="\n") as f:
            f.write("#!/bin/sh\necho PICKUP_SHIM_OK\n")
        os.chmod(p, 0o755)
        env = _base_env(sh)
        env["PATH"] = d + os.pathsep + env["PATH"]
        r = subprocess.run([sh, "-c", "pickup_stub_probe"], capture_output=True,
                           encoding="utf-8", errors="replace", timeout=30, env=env)
        return "PICKUP_SHIM_OK" in (r.stdout or "")
    except Exception:  # noqa: BLE001 —— 注入不可用只影响两条用例，不影响其余
        return False
    finally:
        shutil.rmtree(root, ignore_errors=True)


def _probe_shell():
    """返回 (argv_prefix, path_style, why)。找不到可用 shell 时 argv_prefix 为 None。"""
    if " " in tempfile.gettempdir():
        return None, None, ("临时目录路径含空格（%s），命令模板不支持空格路径"
                            % tempfile.gettempdir())
    # 真 msys shell 排在前面：它原样继承 PATH，能配合失败注入；Git\bin\sh.exe 是
    # 包装器，会重排 PATH，所以放在后面兜底。
    cands = []
    for p in (r"C:\Program Files\Git\usr\bin\sh.exe",
              r"C:\Program Files\Git\bin\sh.exe",
              "/bin/sh", "/usr/bin/sh", "/bin/bash", "/usr/bin/bash"):
        if os.path.isfile(p) and p not in cands:
            cands.append(p)
    w = shutil.which("sh")
    if w and w not in cands:
        cands.append(w)
    if not cands:
        return None, None, "本机找不到 sh"
    basic = []
    tried = []
    for sh in cands:
        for style in ("msys", "raw"):
            ok, why = _probe_basic(sh, style)
            if ok:
                basic.append((sh, style))
                break
            tried.append("%s [%s]: %s" % (sh, style, why))
    if not basic:
        return None, None, " | ".join(tried[:4])
    # 优先选「认 PATH 注入」的那个，好让 [6]/[8] 两条失败用例能真跑
    for sh, style in basic:
        if _probe_shim(sh):
            return [sh], style, ""
    return [basic[0][0]], basic[0][1], ""


SHELL, STYLE, SHELL_WHY = _probe_shell()


def sh_path(path):
    return _to_shell(path, STYLE)


def run_cmd(cmd, shim_dir=None):
    """真跑一条命令。返回 (rc, stdout, stderr)。

    注意：命令末尾是 `|| { rm -f …; echo FAIL; };`，所以**失败时 rc 也是 0** ——
    判成功必须看哨兵，与生产代码 `appendText()` 的判据一致（r[0].contains(SU_MARK)）。
    """
    env = _base_env(SHELL[0])
    if shim_dir:
        env["PATH"] = shim_dir + os.pathsep + env["PATH"]
    r = subprocess.run(SHELL + ["-c", cmd], capture_output=True,
                       encoding="utf-8", errors="replace", timeout=120, env=env)
    return r.returncode, r.stdout or "", r.stderr or ""


def _shim_dir(parent, name):
    """造一个 PATH 前置目录，里面放一个**必然失败**的 `name` 脚本。

    Windows 上没法用权限位制造失败：实测 `chmod 000 file` 后 `cp` 仍成功、
    `chmod 555 dir` 后照样能往里写（msys 的 chmod 不落成 Windows ACL）。
    所以「cp / mv 失败」这一步用 PATH 注入来构造 —— 被测的仍然是同一条命令，
    只是让它依赖的那一步真的返回非 0，然后看命令的失败闭合是否正确。
    """
    d = tempfile.mkdtemp(prefix="pickup_shim_", dir=parent)
    p = os.path.join(d, name)
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write("#!/bin/sh\n"
                "# 故意失败：模拟 " + name + " 出错（权限 / I-O 错误 / 被占用）\n"
                "exit 1\n")
    os.chmod(p, 0o755)
    return d


def _readonly_works():
    """探测本平台是否真的用权限位阻止写入（Linux 是，Windows/msys 不是）。"""
    root = tempfile.mkdtemp(prefix="pickup_ro_probe_")
    d = os.path.join(root, "ro")
    os.makedirs(d)
    try:
        os.chmod(d, 0o555)
        probe = os.path.join(d, "x")
        try:
            with open(probe, "w", encoding="utf-8") as f:
                f.write("x")
            blocked = not os.path.isfile(probe)
        except OSError:
            blocked = True
        return blocked
    finally:
        try:
            os.chmod(d, 0o755)
        except OSError:
            pass
        shutil.rmtree(root, ignore_errors=True)


READONLY_WORKS = _readonly_works() if SHELL else False
# 失败注入是否可用（读不到 shell 时谈不上）
SHIM_OK = _probe_shim(SHELL[0]) if SHELL else False


# ============================================================ [S] 静态一致性检查
def strip_comments(src):
    src = re.sub(r"/\*.*?\*/", "", src, flags=re.S)
    src = re.sub(r"//[^\n]*", "", src)
    return src


def body_of_method(src, signature):
    """从签名处扫花括号配对，取出方法体；找不到返回 None（调用方必须判 False）。"""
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


# 命令模板里出现的 shell 片段：必须在 Java 源码里逐字找到，否则两边已经漂移。
APPEND_FRAGS = [
    "mkdir -p ",
    "{ if [ -f ",
    "; else printf '' > ",
    "; fi; } && ",
    "{ [ -s ",
    " | od -An -c | tr -d ' \\\\n'",
    " != '\\\\n' ]",
    " || true; }",
    "| base64 -d >> ",
    " && echo >> ",
    " && mv ",
    " && { chmod 644 ",
    " 2>/dev/null || true; }",
    " || { rm -f ",
    "printf '%s' '",
]
WRITE_FRAGS = [
    "mkdir -p ",
    "printf '%s' '",
    "| base64 -d > ",
    " && mv ",
    " && { chmod 644 ",
    " 2>/dev/null || true; }",
    " && echo ",
    " || { rm -f ",
]


def static_section():
    """返回 False 表示 ObsidianStore.java 读不到，后面的 shell 用例没有意义。"""
    section("[S] 命令文本与 ObsidianStore.java 的一致性（静态，不需要 shell）")

    try:
        store_raw = read_text(STORE_JAVA)
    except OSError as e:
        check("读取 ObsidianStore.java", False, "文件不存在或不可读：%s（%s）"
              % (STORE_JAVA, e))
        return False
    store = strip_comments(store_raw)

    # --- 1) 命令里绝不能出现 exit（会杀掉 RootShell 的常驻 shell）---
    sample_app = append_command("/sdcard/Documents/vault/inbox.md",
                               b64("- [ ] sample\n"), b64("> head\n"))
    sample_write = write_command("/sdcard/Documents/vault/inbox.md", "- [ ] sample\n")
    check("appendCommand 产物不含 exit", "exit" not in sample_app,
          "命令里出现 exit 会杀掉常驻 root shell：" + sample_app[:160])
    check("writeCommand 产物不含 exit", "exit" not in sample_write,
          "命令里出现 exit 会杀掉常驻 root shell：" + sample_write[:160])
    check("ObsidianStore.java 源码不含 'exit 1'", "exit 1" not in store_raw,
          "命令串里不能出现 exit 1（旧写法用它中止，会杀掉常驻 shell）")

    # --- 2) appendCommand / writeCommand 的方法体 ---
    body_app = body_of_method(store, "public static String appendCommand(")
    body_write = body_of_method(store, "public static String writeCommand(")
    check("方法可定位：ObsidianStore.appendCommand", body_app is not None, "方法未找到")
    check("方法可定位：ObsidianStore.writeCommand", body_write is not None, "方法未找到")

    if body_app is not None:
        check("appendCommand 方法体不含 exit 语句",
              re.search(r"\bexit\b", body_app) is None,
              "方法体里出现 exit —— 常驻 shell 会被杀掉")
        i_and = body_app.find("&&")
        i_sent = body_app.find("SU_MARK")
        i_fail = body_app.find("FAIL_MARK")
        check("appendCommand：成功哨兵在 && 链内（&& 先于 SU_MARK 出现）",
              0 <= i_and < i_sent, "&& 必须先于 echo SU_MARK 出现，否则失败也会回显成功")
        check("appendCommand：失败哨兵是 || 分支（FAIL_MARK 在 SU_MARK 之后）",
              i_fail > i_sent >= 0, "|| 分支必须只回显 FAIL_MARK")

    # --- 3) 模板片段必须在 Java 源码里逐字存在（防单边改动）---
    if body_app is not None:
        missing = [f for f in APPEND_FRAGS if f not in body_app]
        check("appendCommand 模板片段与 Java 源码一致（%d 段）" % len(APPEND_FRAGS),
              not missing, "Java 侧缺少这些片段（模板已漂移）：" + repr(missing[:4]))
    if body_write is not None:
        missing = [f for f in WRITE_FRAGS if f not in body_write]
        check("writeCommand 模板片段与 Java 源码一致（%d 段）" % len(WRITE_FRAGS),
              not missing, "Java 侧缺少这些片段（模板已漂移）：" + repr(missing[:4]))

    return True


# ================================================================ 真 shell 行为用例
def case_append_semantics():
    """[1] 首次创建（mkdir -p + 只写一次头）与 [2] 二次追加（不重复写头、不粘行）。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    try:
        target = os.path.join(root, "sub", "inbox.md")   # 目录不存在 → 走 mkdir -p
        head = "> 由「取件码助手」自动追加。\n"
        t1 = ("- [ ] " + PKG + " 取件码 16-4-9626｜菜鸟驿站｜3号柜｜2026-10-04 14:22 "
              + DUE + " 2026-10-05 #取件")
        rc, out, err = run_cmd(append_command(sh_path(target), b64(t1 + "\n"), b64(head)))
        content = read_text(target) if os.path.isfile(target) else ""

        check("[1] 缺失目录被自动创建（mkdir -p）", os.path.isdir(os.path.dirname(target)),
              "dir=%r" % os.path.dirname(target))
        check("[1] 成功哨兵已回显", SU_MARK in out, "rc=%d out=%r err=%r" % (rc, out[-160:], err[-160:]))
        check("[1] 成功路径不回显 FAIL 哨兵", FAIL_MARK not in out, "out=%r" % out[-160:])
        check("[1] 目标文件已创建", os.path.isfile(target))
        check("[1] 首次创建写入头部", content.startswith(head), repr(content[:40]))
        check("[1] 任务行独占一行", t1 in content.split("\n"), repr(content))
        check("[1] 文件以换行结尾", content.endswith("\n"), repr(content[-20:]))
        left = [f for f in os.listdir(os.path.dirname(target))
                if f.startswith(".pickup_append_")]
        check("[1] 成功后无临时文件残留", not left, repr(left))

        # --- 二次追加 ---
        t2 = ("- [ ] " + PKG + " 取件码 8-9-7777｜丰巢｜A柜｜2026-10-04 14:22 "
              + DUE + " 2026-10-05 #取件")
        rc2, out2, err2 = run_cmd(append_command(sh_path(target), b64(t2 + "\n"), b64(head)))
        content2 = read_text(target)
        lines = content2.split("\n")
        check("[2] 第二次追加成功", SU_MARK in out2, "rc=%d err=%r" % (rc2, err2[-160:]))
        check("[2] 头部只写了一次", content2.count("由「取件码助手」自动追加") == 1,
              "count=%d" % content2.count("由「取件码助手」自动追加"))
        check("[2] 两条任务各自独占一行", t1 in lines and t2 in lines, repr(lines[:8]))
        check("[2] 没有粘连行（一行里只有一个取件码）",
              all(l.count("取件码") <= 1 for l in lines),
              repr([l for l in lines if l.count("取件码") > 1][:2]))

        # 生产调用方传的 text 已经以 \n 结尾（TodoWriter / ObsidianNubiaUi 都是 line + "\n"）。
        # 命令在正文前后各兜一次换行，所以文件里**不该**出现空行：
        # 多出的空行会把 Markdown 列表拆成多段，父任务与子任务也会断开。
        check("[2] 没有多余空行（每条任务后不跟空行）",
              "\n\n" not in content2, repr(content2))
    finally:
        shutil.rmtree(root, ignore_errors=True)


def case_no_trailing_newline():
    """[3] 已有文件末尾没有换行时，追加后不会粘行。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    try:
        target = os.path.join(root, "nonl.md")
        old = "- [ ] 老任务没有结尾换行"
        write_text(target, old)
        t3 = "- [ ] " + PKG + " 取件码 5-5-5555｜驿站｜B柜｜2026-10-04 14:22"
        # 仍然传头部：文件非空时必须走「不写头」分支，而不是把头部塞进老内容前面
        rc, out, err = run_cmd(append_command(sh_path(target), b64(t3 + "\n"),
                                              b64("> 由「取件码助手」自动追加。\n")))
        content = read_text(target)
        lines = content.split("\n")
        check("[3] 追加成功", SU_MARK in out, "rc=%d err=%r" % (rc, err[-160:]))
        check("[3] 先补换行再追加（老行不再被粘连）", old + "\n" in content, repr(content))
        check("[3] 新任务独立成行", t3 in lines, repr(lines))
        check("[3] 没有任何一行同时含老任务与新任务",
              all(not (old in l and t3 in l) for l in lines), repr(content))
        check("[3] 已有内容的文件不补写头部", "自动追加" not in content, repr(content[:40]))
    finally:
        shutil.rmtree(root, ignore_errors=True)


def case_repeat_append():
    """[4] 连续追加 3 次：3 条任务、3 行，不丢不粘。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    try:
        target = os.path.join(root, "multi.md")
        task = "- [ ] " + PKG + " 取件码 1-2-3456｜驿站｜C柜"
        for i in range(3):
            rc, out, err = run_cmd(append_command(sh_path(target), b64(task + "\n"), ""))
            if SU_MARK not in out:
                check("[4] 第 %d 次追加成功" % (i + 1), False,
                      "rc=%d out=%r err=%r" % (rc, out[-160:], err[-160:]))
                return
        content = read_text(target)
        lines = [l for l in content.split("\n") if l != ""]
        check("[4] 三次追加都在文件里", lines.count(task) == 3, "count=%d" % lines.count(task))
        check("[4] 非空行都是完整任务行（无截断 / 无粘连）",
              bool(lines) and all(l == task for l in lines), repr(lines))
    finally:
        shutil.rmtree(root, ignore_errors=True)


def case_encoding_roundtrip():
    """[5] 中文与 emoji 经 Base64 往返不损坏（docs/legacy/ARCHITECTURE.md §3.6）。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    try:
        target = os.path.join(root, "enc.md")
        text = ("- [ ] " + PKG + " 取件码 16-4-9626｜菜鸟驿站｜3号柜 "
                + DUE + " 2026-10-05\n第二行：含 ' \" \\ $ ` ; & | < > 等 shell 元字符")
        rc, out, err = run_cmd(append_command(sh_path(target), b64(text), ""))
        content = read_text(target)
        check("[5] 追加成功", SU_MARK in out, "rc=%d err=%r" % (rc, err[-200:]))
        check("[5] 中文未损坏", "菜鸟驿站" in content and "第二行" in content, repr(content))
        check("[5] [PKG] emoji 未损坏", PKG in content, repr(content))
        check("[5] [DUE] emoji 未损坏", DUE in content, repr(content))
        check("[5] shell 元字符原样保留（Base64 未被 shell 展开）",
              "' \" \\ $ ` ; & | < >" in content, repr(content))
        check("[5] 正文逐字一致", text in content, "期望 %r 实际 %r" % (text, content))
    finally:
        shutil.rmtree(root, ignore_errors=True)


def case_cp_failure():
    """[6] cp 失败时不得继续覆盖目标（旧写法 `cp … || : > tmp` 会把笔记清空）。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    d = os.path.join(root, "vault")
    os.makedirs(d)
    target = os.path.join(d, "inbox.md")
    old = "- [ ] 原有笔记，绝不能被覆盖\n- [ ] 第二条\n"
    write_text(target, old)
    shim = None
    try:
        if READONLY_WORKS:
            mechanism = "只读目录（chmod 555）"
            os.chmod(d, 0o555)
        elif SHIM_OK:
            mechanism = "PATH 注入一个必然失败的 cp（本平台 chmod 不阻止写入）"
            shim = _shim_dir(root, "cp")
        else:
            skip("[6] cp 失败不得覆盖目标",
                 "本平台 chmod 不阻止写入，且该 shell 不认 PATH 注入 —— 构造不出 cp 失败")
            return
        print("      失败构造方式：" + mechanism)
        rc, out, err = run_cmd(append_command(sh_path(target), b64("- [ ] 新任务\n"), ""),
                               shim_dir=shim)
        content = read_text(target)
        check("[6] cp 失败后目标内容完好", content == old, "实际=%r" % content)
        check("[6] cp 失败回显 FAIL 哨兵", FAIL_MARK in out, "out=%r err=%r" % (out[-160:], err[-160:]))
        check("[6] cp 失败不回显成功哨兵", SU_MARK not in out, "out=%r" % out[-160:])
        left = [f for f in os.listdir(d) if f.startswith(".pickup_append_")]
        check("[6] cp 失败后清理临时文件", not left, repr(left))
    finally:
        try:
            os.chmod(d, 0o755)
        except OSError:
            pass
        shutil.rmtree(root, ignore_errors=True)


def case_write_ok():
    """[7] writeCommand 正常覆盖写：内容精确等于新文本，不留临时文件。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    try:
        target = os.path.join(root, "over.md")
        write_text(target, "- [ ] 旧内容\n")
        new = "- [x] " + PKG + " 取件码 16-4-9626｜已取件\n"
        rc, out, err = run_cmd(write_command(sh_path(target), new))
        content = read_text(target)
        check("[7] 覆盖写成功哨兵已回显", SU_MARK in out, "rc=%d err=%r" % (rc, err[-160:]))
        check("[7] 覆盖写成功路径不回显 FAIL 哨兵", FAIL_MARK not in out, "out=%r" % out[-160:])
        check("[7] 覆盖写内容逐字一致", content == new, "实际=%r" % content)
        left = [f for f in os.listdir(root) if f.startswith(".pickup_write_")]
        check("[7] 覆盖写后无临时文件残留", not left, repr(left))
    finally:
        shutil.rmtree(root, ignore_errors=True)


def case_write_failure():
    """[8] 写入失败（mv 失败 / 目录只读）时原文件必须保持完好。"""
    root = tempfile.mkdtemp(prefix="pickup_obs_")
    d = os.path.join(root, "vault")
    os.makedirs(d)
    target = os.path.join(d, "over.md")
    old = "- [ ] 原始内容，写入失败时必须完好\n"
    write_text(target, old)
    shim = None
    try:
        if READONLY_WORKS:
            mechanism = "只读目录（chmod 555）"
            os.chmod(d, 0o555)
        elif SHIM_OK:
            mechanism = "PATH 注入一个必然失败的 mv（本平台 chmod 不阻止写入）"
            shim = _shim_dir(root, "mv")
        else:
            skip("[8] 写入失败时原文件必须完好",
                 "本平台 chmod 不阻止写入，且该 shell 不认 PATH 注入 —— 构造不出写入失败")
            return
        print("      失败构造方式：" + mechanism)
        rc, out, err = run_cmd(write_command(sh_path(target), "- [x] 新内容\n"),
                               shim_dir=shim)
        content = read_text(target)
        check("[8] 写入失败后原文件完好", content == old, "实际=%r" % content)
        check("[8] 写入失败回显 FAIL 哨兵", FAIL_MARK in out,
              "out=%r err=%r" % (out[-160:], err[-160:]))
        check("[8] 写入失败不回显成功哨兵", SU_MARK not in out, "out=%r" % out[-160:])
        left = [f for f in os.listdir(d) if f.startswith(".pickup_write_")]
        check("[8] 写入失败后清理临时文件", not left, repr(left))
    finally:
        try:
            os.chmod(d, 0o755)
        except OSError:
            pass
        shutil.rmtree(root, ignore_errors=True)


SHELL_CASES = (
    case_append_semantics,
    case_no_trailing_newline,
    case_repeat_append,
    case_encoding_roundtrip,
    case_cp_failure,
    case_write_ok,
    case_write_failure,
)


# --------------------------------------------------------------------------- main
def main():
    print("=" * 62)
    print(" Obsidian 写入命令 · 真 shell 行为测试")
    print("=" * 62)

    if not static_section():
        return finish(force_fail=True)

    section("[1..8] 真 shell 行为（命令生成 + shell 执行 + 结果文件内容断言）")
    if SHELL is None:
        skip("整组 shell 行为用例未执行（本机没有可用的 POSIX shell）", SHELL_WHY)
        print("       未执行用例：%s" % ", ".join(f.__name__ for f in SHELL_CASES))
        print("       SKIP 不计入 PASS，也不计为失败；本次 shell 语义未覆盖。")
        if os.environ.get("PICKUP_REQUIRE_SHELL") == "1":
            check("PICKUP_REQUIRE_SHELL=1 要求必须有可用 shell", False, SHELL_WHY)
    else:
        print("      执行方式：真实 POSIX shell %s（路径风格 %s）" % (SHELL[0], STYLE))
        for fn in SHELL_CASES:
            try:
                fn()
            except Exception as e:  # noqa: BLE001 —— 场景内异常必须记成 FAIL，不能吞
                check(fn.__name__ + " 场景执行", False, "抛出异常：%r" % (e,))
    return finish()


def finish(force_fail=False):
    print("\n" + "=" * 62)
    print("PASS=%d  FAIL=%d  SKIP=%d" % (PASS, FAIL, SKIPPED))
    if WARNED:
        print("WARN=%d（不计入失败）" % len(WARNED))
    if FAILED:
        print("失败项：")
        for f in FAILED:
            print("  - " + f)
    if SKIPPED:
        print("跳过：%d 组（未计入 PASS）" % SKIPPED)
    print("=" * 62)
    if FAIL or force_fail:
        print("RESULT: FAIL")
        return 1
    if SKIPPED:
        print("RESULT: SKIP（shell 行为组未执行）")
        return 0
    print("RESULT: OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
