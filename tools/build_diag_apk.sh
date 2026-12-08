#!/usr/bin/env bash
# 生成「诊断包」：debug 构建 + 正式密钥签名。
#
# 为什么不是普通 debug 包：debug 包用的是 ~/.android/debug.keystore，
# 和用户手机上已装的正式版签名不一致，直接装会报「与已安装 APK 签名不一致」。
# 而用户不可能为了测试去卸载重装（会丢 Magisk 授权与 LSPosed 作用域）。
# 所以：构建用 debug（可调试、设置页有「诊断模式」入口、版本信息显示 debug 版），
# 签名用正式密钥（能覆盖安装）。
#
# 用法：bash tools/build_diag_apk.sh [场景名]
#   bash tools/build_diag_apk.sh nubia
#   bash tools/build_diag_apk.sh vivo
#   bash tools/build_diag_apk.sh            （场景名省略 = 不带后缀）
# 文件名自动带【真实构建时间】，来自 APK 内 assets/build_info.properties，
# 不再手工改名——前几次「文件名时间和实际构建时间差一分钟」就是手工造成的。
set -e

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
export MSYS2_ARG_CONV_EXCL='*'

JDK="${JAVA_HOME:-D:/develop/Java/jdk-21.0.13.1+2}"
SDK="${ANDROID_SDK:-D:/develop/android-sdk}"
BT="$SDK/build-tools/34.0.0"
KS="${PICKUP_KEYSTORE:-D:/project/sms-pickup-module/release/pickup-release.keystore}"
KSPASS_FILE="${PICKUP_KEYSTORE_PASS_FILE:-D:/project/sms-pickup-module/release/keystore-pass.txt}"
ALIAS="${PICKUP_KEY_ALIAS:-pickupcode}"
VER="$(grep -E '^VERSION_NAME' version.properties | cut -d= -f2 | tr -d ' \r')"
SCENE="${1:-}"

[ -f "$KS" ] || { echo "找不到签名密钥：$KS"; exit 1; }
[ -f "$KSPASS_FILE" ] || { echo "找不到密码文件：$KSPASS_FILE"; exit 1; }
PASS="$(cat "$KSPASS_FILE")"

echo "== 1/3 构建 debug 包 =="
JAVA_HOME="$JDK" ./gradlew :app:assembleDebug -q --console=plain

echo "== 2/3 用正式密钥重签 =="
# 先签到一个固定临时名，再从 APK 里读出真实构建时间生成最终文件名
STAGED="artifacts/.diag-staging.apk"
mkdir -p artifacts
rm -f "$STAGED" "$STAGED.idsig"
"$BT/apksigner.bat" sign \
    --ks "$KS" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --ks-key-alias "$ALIAS" \
    --out "$STAGED" app/build/outputs/apk/debug/app-debug.apk

# 构建时间从 APK 内的 assets 读（唯一事实源），转成文件名用的 YYYYMMDD-HHmm
BUILT_AT="$(python - "$STAGED" <<'PY'
import sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
print(z.read("assets/build_info.properties").decode().strip().split("=", 1)[1].strip())
PY
)"
STAMP="$(python - "$BUILT_AT" <<'PY'
import sys
from datetime import datetime
print(datetime.strptime(sys.argv[1], "%Y-%m-%d %H:%M:%S").strftime("%Y%m%d-%H%M"))
PY
)"
if [ -n "$SCENE" ]; then
    OUT="artifacts/pickup-code-grabber-$VER-debug-$SCENE-$STAMP.apk"
else
    OUT="artifacts/pickup-code-grabber-$VER-debug-$STAMP.apk"
fi
mv "$STAGED" "$OUT"
rm -f "$STAGED.idsig"

echo "== 3/3 校验 =="
"$BT/apksigner.bat" verify --print-certs "$OUT" | grep -E "DN|Verified"
"$BT/aapt2.exe" dump badging "$OUT" | grep -E "^package:|application-debuggable"
"$BT/zipalign.exe" -c 4 "$OUT" && echo "对齐 OK"
python - "$OUT" <<'PY'
import sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
print("构建时间:", z.read("assets/build_info.properties").decode().strip())
PY
sha256sum "$OUT"
echo
echo "完成：$OUT"
echo "构建时间：$BUILT_AT"
echo "提醒：这是 debug 构建 + 正式签名，可覆盖用户已装的正式版；装完必须重启手机。"
