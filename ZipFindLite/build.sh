#!/bin/bash
# 无 Gradle 的构建脚本：aapt2 + javac + d8 + apksigner
set -e
cd "$(dirname "$0")"

SDK=${ANDROID_SDK:-/home/user/android-sdk}
BT="$SDK/build-tools/35.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
JAVA_HOME=${JDK17:-/home/user/jdk17}
export PATH="$JAVA_HOME/bin:$BT:$PATH"

APP_NAME=ZipFindLite
VER=1.6
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

LIBCP=$(ls libs/*.jar | tr '\n' ':')

echo "[1/7] aapt2 compile"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

echo "[2/7] aapt2 link"
"$BT/aapt2" link -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --auto-add-overlay \
  "$OUT/res.zip"

echo "[3/7] javac"
find src "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" -nowarn -encoding UTF-8 -source 11 -target 11 \
  -classpath "$PLATFORM:$LIBCP" -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/7] jar"
"$JAVA_HOME/bin/jar" cf "$OUT/app.jar" -C "$OUT/classes" .

echo "[5/7] d8（含第三方压缩库）"
"$BT/d8" --lib "$PLATFORM" --min-api 26 --release \
  --output "$OUT/dex" "$OUT/app.jar" libs/*.jar

echo "[6/7] package + align"
cp "$OUT/base.apk" "$OUT/unaligned.apk"
(cd "$OUT/dex" && zip -q -X "../unaligned.apk" *.dex)
"$BT/zipalign" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

echo "[7/7] sign"
if [ ! -f keystore.jks ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -v -keystore keystore.jks \
    -storepass zipfind123 -keypass zipfind123 -alias zipfind \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ZipFind, OU=dev, O=dev, L=SZ, S=GD, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks keystore.jks --ks-pass pass:zipfind123 \
  --key-pass pass:zipfind123 --ks-key-alias zipfind \
  --min-sdk-version 26 --out "$APP_NAME-$VER.apk" "$OUT/aligned.apk"

# verify 输出行数不定，| head 可能撞上 SIGPIPE（pipefail 下会让脚本失败），忽略
("$BT/apksigner" verify --print-certs "$APP_NAME-$VER.apk" | head -4) || true

echo "OK -> $APP_NAME-$VER.apk"
ls -lh "$APP_NAME-$VER.apk"
