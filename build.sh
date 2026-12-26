#!/usr/bin/env bash
# GPSHP Tracker 构建脚本
# 流程：aapt2 compile/link -> javac -> d8 -> zipalign -> apksigner
# 依赖：JDK（含 javac / keytool）、Android SDK（platforms/android-36 与 build-tools 36.0.0）
#
# 用法：
#   ./build.sh
# 可用环境变量：
#   ANDROID_HOME / ANDROID_SDK_ROOT    Android SDK 路径（二选一）
#   BUILD_TOOLS_VERSION                默认 36.0.0
#   GPSHP_KEYSTORE                     默认 keystore/gpshp-release.jks
#   GPSHP_KEY_ALIAS                    默认 gpshp
#   GPSHP_KEYSTORE_PASS                签名密码；留空时首次运行自动随机生成并写入 keystore/*.pass
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$APP_DIR"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -z "$SDK" ] || [ ! -d "$SDK" ]; then
  echo "错误：未找到 Android SDK，请设置 ANDROID_HOME 或 ANDROID_SDK_ROOT" >&2
  exit 1
fi

BT_VERSION="${BUILD_TOOLS_VERSION:-36.0.0}"
BT="$SDK/build-tools/$BT_VERSION"
JAR="$SDK/platforms/android-36/android.jar"
for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$JAR"; do
  [ -e "$f" ] || { echo "错误：缺少 $f（需要 platform android-36 与 build-tools $BT_VERSION）" >&2; exit 1; }
done
command -v javac >/dev/null || { echo "错误：未找到 javac，请安装 JDK 8 或更高版本" >&2; exit 1; }
command -v keytool >/dev/null || { echo "错误：未找到 keytool" >&2; exit 1; }

VERSION="$(grep -o 'android:versionName="[^"]*"' AndroidManifest.xml | head -1 | sed 's/.*="//;s/"//')"
VERSION="${VERSION:-unknown}"
OUT="$APP_DIR/build"

# ---------- 签名密钥（本地生成，不入库、不随源码分发）----------
KS="${GPSHP_KEYSTORE:-$APP_DIR/keystore/gpshp-release.jks}"
KS_ALIAS="${GPSHP_KEY_ALIAS:-gpshp}"
KS_PASS="${GPSHP_KEYSTORE_PASS:-}"
if [ -z "$KS_PASS" ] && [ -f "$KS.pass" ]; then
  KS_PASS="$(cat "$KS.pass")"
fi
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  if [ -z "$KS_PASS" ]; then
    KS_PASS="$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)"
  fi
  echo "$KS_PASS" > "$KS.pass"
  chmod 600 "$KS.pass"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$KS_ALIAS" \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=GPSHP Tracker, O=GPSHP, C=CN" >/dev/null 2>&1
  echo "已生成本地签名密钥：$KS"
  echo "密码保存在：$KS.pass（已加入 .gitignore，请自行备份；丢失后无法覆盖升级已安装的旧版本）"
fi
if [ -z "$KS_PASS" ]; then
  echo "错误：已有签名密钥 $KS 但未提供密码，请设置 GPSHP_KEYSTORE_PASS" >&2
  exit 1
fi

# ---------- 1. 资源编译与链接 ----------
rm -rf "$OUT/classes" "$OUT/dex" "$OUT/gen"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" \
  --manifest AndroidManifest.xml -R "$OUT/res.zip" --java "$OUT/gen" \
  --auto-add-overlay --min-sdk-version 24 --target-sdk-version 36

# ---------- 2. Java 编译 ----------
find "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
find src -name '*.java' >> "$OUT/sources.txt"
javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
  -bootclasspath "$JAR" -cp "$JAR" -d "$OUT/classes" @"$OUT/sources.txt"

# ---------- 3. DEX ----------
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --min-api 24 --output "$OUT/dex" @"$OUT/classes.txt"
cp "$OUT/dex/classes.dex" "$OUT/classes.dex"
(cd "$OUT" && zip -q -u base.apk classes.dex)

# ---------- 4. 对齐与签名 ----------
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/unsigned.apk"
APK="$OUT/GPSHP_Tracker_v${VERSION}.apk"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --out "$APK" "$OUT/unsigned.apk"
"$BT/apksigner" verify "$APK"

echo "构建完成：$APK"
ls -lh "$APK"
