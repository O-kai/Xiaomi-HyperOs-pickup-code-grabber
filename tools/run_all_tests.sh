#!/bin/bash
# 全量脱机回归：一次跑完 4.0 的全部离线测试。
#
#   bash tools/run_all_tests.sh
#
# 覆盖：
#   FullReg          全量规则回归（码 + 地点，20 项）
#   ChannelParity    短信/通知双通道一致性（7 项）
#   PkgInputTest     包名/发送方输入校验（8 项）
#   TierExclusionTest 语义排除红线（21 项）
#   CallerPolicyTest IPC 调用方白名单（11 项）
#   UserRulesTest    用户自定义规则安全（45 项）
#   RulesRegression  内置规则副本回归（39 码 + 13 地点）
#   RuleLab          规则源 rules/rules.json 直跑（39 项）
#   FeatureTest      4.0 新功能单测（配色/提醒/导入解析）
#   规则单源一致性    三副本逐字段比对
#
# 退出码非 0 表示有失败项。
set -u

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
export MSYS2_ARG_CONV_EXCL='*'

JDK="${JAVA_HOME:-D:/develop/Java/jdk-21.0.13.1+2}"
SDK="${ANDROID_JAR:-D:/develop/android-sdk/platforms/android-34/android.jar}"
export JAVA_HOME="$JDK"
export ANDROID_HOME="${PICKUP_ANDROID_HOME:-$(cd "$(dirname "$(dirname "$(dirname "$SDK")")")" && pwd)}"
export PATH="$JDK/bin:$PATH"
SRC="app/src/io/github/okaidev/pickupcode"
# 构建目录由 Gradle 决定（中文路径会重定向到系统临时目录下的 ASCII 目录）。
# 不硬编码 app/build 或 D 盘，避免读到旧类造成「假绿」。
GRADLE_OUT="$(./gradlew -q :app:printBuildDir :app:compileDebugJavaWithJavac --offline 2>/dev/null || true)"
BD="$(echo "$GRADLE_OUT" | sed -n 's/^PICKUP_BUILD_DIR=//p' | tail -1)"
if command -v cygpath >/dev/null 2>&1 && [ -n "$BD" ]; then
  BD="$(cygpath -m "$BD")"
fi
APPCLS=""
if [ -n "$BD" ] && [ -d "$BD/intermediates/javac/debug/compileDebugJavaWithJavac/classes/io" ]; then
  APPCLS="$BD/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
elif [ -n "$BD" ] && [ -d "$BD/intermediates/javac/debug/classes/io" ]; then
  APPCLS="$BD/intermediates/javac/debug/classes"
fi
# 必须用 Windows 可见的路径：RulesRegression 会在 test/ 目录下执行
# （它把结果写进当前的 reg-result.txt），相对路径在 cd 之后就找不到了；
# 而 Git Bash 的 /c/... 形式 javac.exe 也不认，要转成 C:/...。
if command -v cygpath >/dev/null 2>&1; then
  WINROOT="$(cygpath -m "$ROOT")"
else
  WINROOT="$ROOT"
fi
OUT="$WINROOT/test/out-all"

export PATH="$JDK/bin:$PATH"

if [ -z "$APPCLS" ]; then
  echo "app classes missing, run: gradlew.bat assembleDebug first"
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT/testclasses" "$OUT/src"

FAILED=0
SUMMARY=""

# org.json 必须排在 android.jar 前面：android.jar 里的 org.json 只是空壳
# （调用即抛 Stub!），真实现放在 test/libs 里，供导出/导入的格式逻辑离线验证。
# 这个 jar 只用于离线测试，不会打进 APK。
JSONJAR="$WINROOT/test/libs/org.json.jar"
if [ -f "$JSONJAR" ]; then
  CP="$OUT/testclasses;$APPCLS;$JSONJAR;$SDK"
else
  CP="$OUT/testclasses;$APPCLS;$SDK"
fi

run_java() {
  # run_java <class> [args...]
  local cls="$1"; shift
  local out
  # stdout.encoding=UTF-8：Windows 默认 GBK，否则中文断言名在日志里是乱码，
  # grep 也可能把输出当二进制丢掉。
  out=$("$JDK/bin/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 \
        -cp "$CP" "$cls" "$@" 2>&1)
  local code=$?
  echo "$out" | tail -6
  local last
  last=$(echo "$out" | grep -aEi 'TOTAL|总计|PASS=' | tail -1)
  if [ $code -ne 0 ]; then
    FAILED=1
    SUMMARY="$SUMMARY\n  [FAIL] $cls  ${last:-exit=$code}"
  else
    SUMMARY="$SUMMARY\n  [ OK ] $cls  ${last:-ok}"
  fi
}

echo "=============================================="
echo " 全量脱机回归  $(date '+%Y-%m-%d %H:%M:%S')"
echo "=============================================="

echo ""
echo "===== javac：测试源码 ====="
"$JDK/bin/javac.exe" -encoding UTF-8 -nowarn \
  -classpath "$CP" -d "$OUT/testclasses" \
  test/FullReg.java test/ChannelParity.java test/PkgInputTest.java \
  test/TierExclusionTest.java test/CallerPolicyTest.java \
  test/UserRulesTest.java test/FeatureTest.java test/DataTest.java test/V401Test.java \
  test/WidgetTest.java test/NotiEventWindowTest.java test/HonorSqlTest.java \
  test/BackendDispatchTest.java test/ObsidianTextTest.java test/NubiaXmlTest.java \
  test/DiagnosticsSanitizeTest.java test/RecordTextTest.java test/ComboDataShapeTest.java 2> "$OUT/javac.log"
if [ $? -ne 0 ]; then
  echo "javac FAILED:"
  head -30 "$OUT/javac.log"
  exit 1
fi
echo "javac OK"

echo ""
echo "===== RulesRegression（内置规则副本） ====="
# 规则回归需要自己编译依赖链（含 GeneratedRules），单独一个输出目录。
# 注意：GeneratedRules 必须放成「包目录」结构（io/github/okaidev/pickupcode/），
# 否则 javac 找不到类（之前把 .class 拷到源目录根，编译直接失败）。
mkdir -p "$OUT/src/io/github/okaidev/pickupcode" "$OUT/cls"
# v4.0.3：不再手工维护依赖链清单。
# 原来这里列了一长串文件，test/RulesRegression.java 里还有第二份一模一样的清单——
# 「同一份内容散在两处」意味着新增一个类只要忘了改其中一处，编译就失败
# （这轮加 RootShell 就又踩了一次）。
# 现在改用 javac 的 -sourcepath：javac 会沿源码路径自动找出并隐式编译真正的依赖，
# 依赖链永远与源码同步，不再可能漏。
for f in ExtractorRules PickupExtractor UserRules TodoWriter MissedSmsStore DiagEvents SmsAudit HookTrace \
         RuntimePaths NotesBackend Repair Diagnostics NotesFormat PkgInput NetPolicy AppVersion; do
  cp "$SRC/$f.java" "$OUT/src/io/github/okaidev/pickupcode/" 2>/dev/null
done
# 测试替身：真实 NotiHook 依赖 Xposed API（compileOnly，离线没有 jar）。
# ProcessSync 引用了 NotiHook.BUILTIN_PKGS，-sourcepath 自动推导会把它拖进来，
# 于是「规则依赖链」整条编译失败。这里放一个只保留常量的替身，
# 并把拷贝目录放在 sourcepath 最前面，让它优先命中。
cat > "$OUT/src/io/github/okaidev/pickupcode/NotiHook.java" <<'PICKUP_STUB_EOF'
package io.github.okaidev.pickupcode;

public final class NotiHook {
    public static final String[] BUILTIN_PKGS = new String[0];
    public static final java.util.Map<String, String> PKG_LABELS = new java.util.HashMap<>();
    private NotiHook() { }
}
PICKUP_STUB_EOF

# 测试替身（v4.3.1，Obsidian/nubia 后端引入）：TodoWriter 在「Obsidian 读失败」时
# 会调 Notifier.notifyWriteFailed 提醒用户。真实 Notifier 里 new Intent(ctx, LauncherActivity.class)
# 会把整条 UI 依赖链拖进来（LauncherActivity → PickupRepository → Room 实体 → androidx），
# 而离线回归只有 android.jar，于是「规则依赖链」编译失败。
# 这里给一个只保留该方法的替身：规则回归关心的是提取与 SQL/文本生成，不关心通知长什么样。
cat > "$OUT/src/io/github/okaidev/pickupcode/Notifier.java" <<'PICKUP_STUB_EOF'
package io.github.okaidev.pickupcode;

import android.content.Context;

public final class Notifier {
    public static void notifyWriteFailed(Context ctx, String reason) { }
    private Notifier() { }
}
PICKUP_STUB_EOF

GEN="$ROOT/app/build/generated/rules/java/io/github/okaidev/pickupcode/GeneratedRules.java"
if [ ! -f "$GEN" ]; then
  echo "GeneratedRules.java 缺失，先跑 generateRules："
  echo "  ./gradlew.bat :app:generateRules"
  FAILED=1
else
  cp "$GEN" "$OUT/src/io/github/okaidev/pickupcode/GeneratedRules.java"

  # v4.4.x / PR #21：依赖链引入了 FrameworkClient（libxposed service）、RearScreen（R）、
  # Room 实体等；离线回归只拿 android.jar + 已由 Gradle 编好的 APPCLS 解析依赖，
  # 不再用 sourcepath 把 app/src 整条 UI/Room 链拖进来。
  "$JDK/bin/javac.exe" -encoding UTF-8 -nowarn \
    -sourcepath "$OUT/src" \
    -classpath "$APPCLS;$SDK" -d "$OUT/cls" \
    "$OUT/src/io/github/okaidev/pickupcode/"*.java 2> "$OUT/javac-reg.log"
  if [ $? -ne 0 ]; then
    echo "规则依赖链 javac FAILED:"
    head -30 "$OUT/javac-reg.log"
    FAILED=1
  else
    "$JDK/bin/javac.exe" -encoding UTF-8 -nowarn \
      -classpath "$OUT/cls;$SDK" -d "$OUT/testclasses" test/RulesRegression.java 2>> "$OUT/javac-reg.log"
    if [ $? -ne 0 ]; then
      echo "RulesRegression javac FAILED:"
      tail -20 "$OUT/javac-reg.log"
      FAILED=1
    else
      cd "$ROOT/test"
      out=$("$JDK/bin/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT/testclasses;$OUT/cls;$SDK" RulesRegression "$WINROOT" "$SDK" 2>&1)
      code=$?
      echo "$out" | tail -4
      if [ $code -ne 0 ]; then FAILED=1; SUMMARY="$SUMMARY\n  [FAIL] RulesRegression"; else
        SUMMARY="$SUMMARY\n  [ OK ] RulesRegression  $(grep -E 'TOTAL (CODES|PLACE)' reg-result.txt | tr '\n' ' ')"; fi
      cd "$ROOT"
    fi
  fi
fi

echo ""
echo "===== RuleLab（rules/rules.json 源） ====="
"$JDK/bin/javac.exe" -encoding UTF-8 -nowarn \
  -classpath "$CP" -d "$OUT/testclasses" test/RuleLab.java 2>> "$OUT/javac.log"
if [ $? -ne 0 ]; then
  echo "RuleLab javac FAILED"; FAILED=1
else
  out=$("$JDK/bin/java.exe" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$CP" RuleLab "$WINROOT" 2>&1)
  code=$?
  echo "$out" | tail -4
  if [ $code -ne 0 ]; then FAILED=1; SUMMARY="$SUMMARY\n  [FAIL] RuleLab"; else
    SUMMARY="$SUMMARY\n  [ OK ] RuleLab  $(echo "$out" | grep -Ei 'TOTAL' | tail -1)"; fi
fi

echo ""
echo "===== 各测试 ====="
for T in FullReg ChannelParity PkgInputTest; do
  echo "----- $T -----"
  run_java "$T"
done

for T in TierExclusionTest CallerPolicyTest UserRulesTest; do
  echo "----- $T -----"
  run_java "io.github.okaidev.pickupcode.$T"
done

echo "----- FeatureTest -----"
run_java "FeatureTest"

echo "----- DataTest -----"
run_java "DataTest"

echo "----- V401Test -----"
run_java "V401Test"

echo "----- WidgetTest -----"
run_java "WidgetTest"

echo "----- NotiEventWindowTest -----"
run_java "io.github.okaidev.pickupcode.NotiEventWindowTest"

echo "----- HonorSqlTest（荣耀表结构自适应 SQL）-----"
run_java "HonorSqlTest"

echo "----- BackendDispatchTest（新后端分派，纯 JVM）-----"
run_java "BackendDispatchTest"

echo "----- ObsidianTextTest（Obsidian 纯文本函数）-----"
run_java "ObsidianTextTest"

echo "----- DiagnosticsSanitizeTest（诊断报告脱敏，隐私）-----"
run_java "DiagnosticsSanitizeTest"

echo "----- RecordTextTest (meta line / event time) -----"
run_java "RecordTextTest"

echo "----- NubiaXmlTest（nubia XML/schema 纯函数）-----"
run_java "NubiaXmlTest"

echo "----- ComboDataShapeTest（D3–D12 数据形态边界）-----"
run_java "io.github.okaidev.pickupcode.ComboDataShapeTest"

echo ""
echo "===== 规则单源一致性 ====="
# 注意：这里不能用 `python ... | tail -6` 再看 PIPESTATUS——
# 管道里的 PIPESTATUS 在不同 bash 下取到的位置不一样，会误判成失败。
# 改成先落盘再取退出码。
_RULE_OUT="$OUT/_rule_consistency.txt"
if command -v python >/dev/null 2>&1; then
  python test/check_rules_consistency.py > "$_RULE_OUT" 2>&1
  _RULE_RC=$?
else
  python3 test/check_rules_consistency.py > "$_RULE_OUT" 2>&1
  _RULE_RC=$?
fi
tail -6 "$_RULE_OUT"
rm -f "$_RULE_OUT"
if [ $_RULE_RC -ne 0 ]; then
  FAILED=1
  SUMMARY="$SUMMARY\n  [FAIL] 规则单源一致性"
else
  SUMMARY="$SUMMARY\n  [ OK ] 规则单源一致性"
fi

echo ""
echo "===== 新后端结构静态检查 ====="
_BE_OUT="$OUT/_backend_structure.txt"
if command -v python >/dev/null 2>&1; then
  python test/check_backend_structure.py > "$_BE_OUT" 2>&1
  _BE_RC=$?
else
  python3 test/check_backend_structure.py > "$_BE_OUT" 2>&1
  _BE_RC=$?
fi
tail -8 "$_BE_OUT"
rm -f "$_BE_OUT"
if [ $_BE_RC -ne 0 ]; then
  FAILED=1
  SUMMARY="$SUMMARY\n  [FAIL] 新后端结构静态检查"
else
  SUMMARY="$SUMMARY\n  [ OK ] 新后端结构静态检查"
fi

# ---- Python 侧：Obsidian 写入命令的「真 shell 行为」测试 ----
# 只保留「把 Java 生成出来的命令丢进真 POSIX shell 执行、再断言落盘结果」这一类用例：
# 路径校验 / 标签 / 任务行 / 勾选 / purge / 去重等纯逻辑已由 test/ObsidianTextTest.java、
# test/NubiaXmlTest.java 覆盖，Python 不再复刻 Java 逻辑（复刻出来的副本必然漂移）。
# 本机没有可用 POSIX shell 时该脚本会打印 SKIP 并以 0 退出（不计入 PASS，也不算失败）；
# 需要把「无 shell」当失败时设 PICKUP_REQUIRE_SHELL=1。
# PYTHONIOENCODING/PYTHONUTF8：Windows 默认 cp936 控制台下，断言名与夹具里的
# emoji（📦 📅）会让 print 直接 UnicodeEncodeError 崩掉 —— 那与代码对错无关。
export PYTHONIOENCODING=utf-8
export PYTHONUTF8=1
for _FT in test/obsidian_shell_test.py; do
  echo "----- $_FT -----"
  if command -v python >/dev/null 2>&1; then
    (cd test && python "$(basename "$_FT")")
  else
    (cd test && python3 "$(basename "$_FT")")
  fi
  _FT_RC=$?
  if [ $_FT_RC -ne 0 ]; then
    echo "[ FAIL ] $_FT"
    FAILED=1
    SUMMARY="$SUMMARY\n  [FAIL] $_FT"
  else
    SUMMARY="$SUMMARY\n  [ OK ] $_FT"
  fi
done

echo ""
echo "=============================================="
echo " 汇总:"
echo -e "$SUMMARY"
echo "=============================================="
if [ $FAILED -ne 0 ]; then
  echo "RESULT: 有失败项"
  exit 1
fi
echo "RESULT: 全部通过"
exit 0

