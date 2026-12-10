#!/usr/bin/env bash
# 发版准备：把「结算版本号」这一步的机械动作一次做齐，然后停下等人。
#
# 用法：
#   bash tools/release-prepare.sh 4.4.0 440 --dry-run   # 只看会改什么，不动文件
#   bash tools/release-prepare.sh 4.4.0 440             # 真改，跑回归 + 构建
#
# 它做什么：
#   ① 校验版本号格式、versionCode 只增不减、工作区干净
#   ② 改 6 处（version.properties / ReleaseNotes / README / VERSION-MAP
#      / release-notes 改名 / CHANGELOG 骨架）
#   ③ 跑全量回归（必须全绿）
#   ④ 构建正式包 + 校验无 debuggable
#   ⑤ 打印「还得人来做的」清单（截图、真机验证、推送、tag、Release）
#
# 它【绝对不做】的事：
#   - 不 git commit / push / tag
#   - 不建 GitHub Release、不同步镜像
#   —— 对外动作一律人工，见最后打印的清单。
#
# 为什么要有这个脚本：一次发版要改 6 处，漏一处就自相矛盾
# （App 显示 4.4.0、APK 里 code 还是 431）。静态检查能兜住其中两处，
# 其余靠脚本一次改齐。
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
export MSYS2_ARG_CONV_EXCL='*'

NEW_VER="${1:-}"
NEW_CODE="${2:-}"
DRY=0
for a in "$@"; do [ "$a" = "--dry-run" ] && DRY=1; done

JDK="${JAVA_HOME:-D:/develop/Java/jdk-21.0.13.1+2}"
SDK="${ANDROID_SDK:-D:/develop/android-sdk}"
BT="$SDK/build-tools/34.0.0"
KS="${PICKUP_KEYSTORE:-D:/project/sms-pickup-module/release/pickup-release.keystore}"
KSPASS_FILE="${PICKUP_KEYSTORE_PASS_FILE:-D:/project/sms-pickup-module/release/keystore-pass.txt}"
ALIAS="${PICKUP_KEY_ALIAS:-pickupcode}"

die() { echo "✗ $*" >&2; exit 1; }

# ---------------------------------------------------------------- ① 校验
[ -n "$NEW_VER" ] || die "用法：bash tools/release-prepare.sh <版本号> <versionCode> [--dry-run]"
[ -n "$NEW_CODE" ] || die "缺 versionCode（如 440）"

echo "$NEW_VER" | grep -qE '^[0-9]+\.[0-9]+\.[0-9]+$' \
  || die "版本号必须形如 4.4.0（不带 v、不带后缀）：$NEW_VER"
echo "$NEW_CODE" | grep -qE '^[0-9]+$' || die "versionCode 必须是整数：$NEW_CODE"

CUR_NAME="$(grep -E '^VERSION_NAME=' version.properties | cut -d= -f2 | tr -d ' \r')"
CUR_CODE="$(grep -E '^VERSION_CODE=' version.properties | cut -d= -f2 | tr -d ' \r')"

echo "当前：$CUR_NAME / $CUR_CODE"
echo "目标：$NEW_VER / $NEW_CODE"

[ "$NEW_CODE" -gt "$CUR_CODE" ] \
  || die "versionCode 必须大于当前值（$NEW_CODE 不大于 $CUR_CODE）。降级会导致已装用户无法覆盖安装。"

# 已发布版本（最后一个 tag）用于提示跨越幅度
LAST_TAG="$(git describe --tags --abbrev=0 2>/dev/null || echo '')"
if [ -n "$LAST_TAG" ]; then
  echo "上一个已发布 tag：$LAST_TAG（距现在 $(git rev-list --count "$LAST_TAG"..HEAD) 个提交）"
fi

if [ "$DRY" != "1" ] && [ -n "$(git status --porcelain)" ]; then
  echo ""
  echo "⚠ 工作区有未提交改动："
  git status --short | head -10
  echo ""
  echo "发版准备应在「工作区干净」时做（否则版本号改动会和业务改动混在一个提交里）。"
  die "请先提交或 stash，再跑本脚本。"
fi

[ -f docs/release-notes-next.md ] \
  || die "找不到 docs/release-notes-next.md。是否已经改过名？"

if [ -n "$(git ls-files "docs/release-notes-$NEW_VER.md")" ]; then
  die "docs/release-notes-$NEW_VER.md 已存在，这个版本号似乎已经结算过了。"
fi

if [ "$DRY" = "1" ]; then
  echo ""
  echo "=== DRY RUN：以下是将要做的改动（不会写入）==="
  echo "  1. version.properties      $CUR_NAME/$CUR_CODE → $NEW_VER/$NEW_CODE"
  echo "  2. ReleaseNotes.java       CURRENT_VERSION/CODE 同步"
  echo "  3. README.md               「版本与更新」段 → V$NEW_VER"
  echo "  4. docs/VERSION-MAP.md     当前版本标签 → v$NEW_VER"
  echo "  5. docs/release-notes-next.md → docs/release-notes-$NEW_VER.md"
  echo "  6. CHANGELOG.md            插入 $NEW_VER 骨架（正文需人工填）"
  echo "  7. 跑 tools/run_all_tests.sh（必须全绿）"
  echo "  8. 构建 release 包 + 校验无 debuggable"
  echo ""
  echo "不改任何文件。去掉 --dry-run 即真正执行。"
  exit 0
fi

# ---------------------------------------------------------------- ② 改 6 处
echo ""
echo "== ① 改版本号与文档 =="
python - "$NEW_VER" "$NEW_CODE" <<'PY'
import io, sys, os, re
ver, code = sys.argv[1], sys.argv[2]

def rw(path, pairs, required=True):
    s = io.open(path, encoding="utf-8").read()
    for a, b in pairs:
        if s.count(a) == 0:
            if required:
                print("  ! 未命中（跳过）：%s :: %r" % (path, a[:40]))
            continue
        s = s.replace(a, b, 1)
    io.open(path, "w", encoding="utf-8").write(s)

# 1) version.properties
s = io.open("version.properties", encoding="utf-8").read()
s = re.sub(r"(?m)^VERSION_NAME=.*$", "VERSION_NAME=" + ver, s)
s = re.sub(r"(?m)^VERSION_CODE=.*$", "VERSION_CODE=" + code, s)
io.open("version.properties", "w", encoding="utf-8").write(s)
print("  ✓ version.properties")

# 2) ReleaseNotes
s = io.open("app/src/io/github/okaidev/pickupcode/ReleaseNotes.java", encoding="utf-8").read()
s = re.sub(r"CURRENT_CODE\s*=\s*\d+", "CURRENT_CODE = " + code, s)
s = re.sub(r'CURRENT_VERSION\s*=\s*"V[^"]*"', 'CURRENT_VERSION = "V' + ver + '"', s)
s = re.sub(r"当前版本 V[\d.]+ 的要点", "当前版本 V" + ver + " 的要点", s)
io.open("app/src/io/github/okaidev/pickupcode/ReleaseNotes.java", "w", encoding="utf-8").write(s)
print("  ✓ ReleaseNotes.java")

# 3) README 版本段
s = io.open("README.md", encoding="utf-8").read()
s2 = re.sub(r"当前 \*\*V[\d.]+\*\*（`versionCode \d+`）",
            "当前 **V" + ver + "**（`versionCode " + code + "`）", s)
if s2 == s:
    print("  ! README 版本段未命中，请手工检查")
io.open("README.md", "w", encoding="utf-8").write(s2)
print("  ✓ README.md")

# 4) VERSION-MAP 当前标签
s = io.open("docs/VERSION-MAP.md", encoding="utf-8").read()
s2 = re.sub(r"- 当前版本标签：`[^`]*`[^\n]*",
            "- 当前版本标签：`v" + ver + "`（待打）", s)
io.open("docs/VERSION-MAP.md", "w", encoding="utf-8").write(s2)
print("  ✓ docs/VERSION-MAP.md")

# 5) release-notes 改名 + 头
src = "docs/release-notes-next.md"
dst = "docs/release-notes-%s.md" % ver
s = io.open(src, encoding="utf-8").read()
import datetime
today = datetime.date.today().isoformat()
new_head = (
 "> **V%s 发版说明（%s）**\n"
 "> 这是 v%s tag 里的正文。发布 GitHub Release / 镜像时**从 tag 里取**：\n"
 "> `git show v%s:docs/release-notes-%s.md`，不要贴工作区文件\n"
 "> ——4.1.0 就是这么把未发布的小组件改动带进镜像仓库的。\n"
 "> 发版后本文件冻结，下个版本的内容另起 `release-notes-next.md`。\n"
) % (ver, today, ver, ver, ver)
# 剥掉原来的草稿头（以 "> " 开头的连续行）
body_lines = []
skip = True
for line in s.split("\n"):
    if skip and (line.startswith(">") or line.strip() == ""):
        continue
    skip = False
    body_lines.append(line)
io.open(dst, "w", encoding="utf-8").write(new_head + "\n".join(body_lines))
os.remove(src)
print("  ✓ %s → %s" % (src, dst))

# 6) CHANGELOG 骨架
s = io.open("CHANGELOG.md", encoding="utf-8").read()
anchor = "\n## ["
if s.count(anchor) and "## [%s]" % ver not in s:
    entry = (
        "## [%s] - %s · （标题待填）\n\n"
        "> 正文待填。写「用户能感知什么」，不写改了哪个类。\n\n" % (ver, today)
    )
    i = s.index(anchor)
    s = s[:i] + "\n" + entry + s[i+1:]
    # 版本索引也加上，否则目录里的链接和正文对不上
    m = re.search(r"\*\*版本索引\*\*：", s)
    if m:
        # 锚点要和标题对得上：GitHub 会把 "## [4.5.0] - 2026-12-10 · （标题待填）"
        # 转成 "450---2026-12-10--标题待填"。先按这个生成，人工改标题时一起改。
        anchor_id = "%s---%s--标题待填" % (ver.replace(".", ""), today)
        s = s[:m.end()] + "[%s](#%s) ·\n" % (ver, anchor_id) + s[m.end():]
    io.open("CHANGELOG.md", "w", encoding="utf-8").write(s)
    print("  ✓ CHANGELOG.md（骨架已插入，正文需人工填）")
else:
    print("  ! CHANGELOG 未插入（可能已存在该版本条目）")
PY

echo ""
echo "== ② 校验版本号一致性（静态检查）=="
python test/check_backend_structure.py 2>&1 | grep -E "版本号两处一致|VERSION_CODE 为整数" || true

echo ""
echo "== ③ 全量回归 =="
bash tools/run_all_tests.sh > /tmp/pc-release-reg.log 2>&1 || {
  tr -d '\r' < /tmp/pc-release-reg.log | tail -20
  die "回归失败，先修好再发版。"
}
tr -d '\r' < /tmp/pc-release-reg.log | tail -2

echo ""
echo "== ④ 构建正式包 =="
[ -f "$KS" ] || die "找不到签名密钥：$KS"
[ -f "$KSPASS_FILE" ] || die "找不到密码文件：$KSPASS_FILE"
PASS="$(cat "$KSPASS_FILE")"
JAVA_HOME="$JDK" ./gradlew :app:assembleRelease -q --console=plain \
  -PPICKUP_KEYSTORE="$KS" -PPICKUP_KEYSTORE_PASS="$PASS" -PPICKUP_KEY_ALIAS="$ALIAS"

APK="app/build/outputs/apk/release/app-release.apk"
[ -f "$APK" ] || die "构建产物不存在：$APK"
BADGING="$("$BT/aapt2.exe" dump badging "$APK" 2>/dev/null | head -1)"
echo "  $BADGING"
if "$BT/aapt2.exe" dump badging "$APK" 2>/dev/null | grep -q debuggable; then
  die "产物带 debuggable，不是正式版！"
fi
echo "  ✓ 无 debuggable（正式版）"
echo "  SHA256: $(sha256sum "$APK" | cut -d' ' -f1)"

echo ""
echo "=============================================================="
echo " 发版准备已完成（本地）。以下【必须人工】做，脚本不代劳："
echo "=============================================================="
echo " 1. 填 CHANGELOG.md 正文（骨架已插入，内容要人写；改标题时同步改版本索引锚点）"
echo " 2. 重拍受影响的截图 —— 首页底部印着版本号，版本变了必须重拍"
echo " 3. 真机验收：装本机 + 三系统各一份诊断报告（8 项全绿）"
echo " 4. git commit（版本号与文档一个提交，业务改动另算）"
echo " 5. 合并 release/4.0 → main → push"
echo " 6. 打 tag：git tag -a v$NEW_VER -m \"V$NEW_VER\" && git push origin v$NEW_VER"
echo " 7. GitHub Release：正文从 tag 取"
echo "      git show v$NEW_VER:docs/release-notes-$NEW_VER.md"
echo " 8. 同步镜像仓库；SUMMARY / README 只在卖点变化时改"
echo " 9. 灰度：先私发 3~5 个活跃用户，观察 1~2 天再群公告"
echo ""
echo "版本：$NEW_VER / $NEW_CODE"
