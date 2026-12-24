#!/bin/bash
# Shahriar VPN build: manual javac/aapt2/d8 (same toolchain pattern as Shahriar Downloader)
set -eo pipefail
cd "$(dirname "$0")"
export JAVA_HOME=$HOME/workspace/toolchain/jdk
export PATH=$JAVA_HOME/bin:$PATH
SDK=$HOME/workspace/toolchain/android-sdk
BT=$SDK/build-tools/35.0.0
AJAR=$SDK/platforms/android-34/android.jar
VER=1.7.0; CODE=11
OUT=../ShahriarVPN-v$VER.apk

rm -rf build && mkdir -p build/classes build/dex build/gen build/aar build/test-classes
echo "== extract tunnel AAR (arm64 + x86_64) =="
unzip -oq libs/tunnel-1.0.20260102.aar -d build/aar/tunnel
mkdir -p build/lib/arm64-v8a build/lib/x86_64
cp build/aar/tunnel/jni/arm64-v8a/*.so build/lib/arm64-v8a/
cp build/aar/tunnel/jni/x86_64/*.so build/lib/x86_64/
ls -lh build/lib/arm64-v8a/

echo "== unit tests (incl. real WireGuard config parser) =="
javac -encoding UTF-8 -cp build/aar/tunnel/classes.jar -d build/test-classes \
  src/com/shahriar/vpn/Logic.java tests/TestMain.java
java -cp build/test-classes:build/aar/tunnel/classes.jar:$AJAR com.shahriar.vpn.TestMain | tee build/test-output.txt

echo "== resources =="
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/unsigned.apk -I "$AJAR" --manifest AndroidManifest.xml build/res.zip -0 mp4 \
  --min-sdk-version 26 --target-sdk-version 34 --version-code $CODE --version-name $VER \
  --java build/gen

echo "== compile =="
CP="$AJAR:build/aar/tunnel/classes.jar:libs/annotation-1.9.1.jar:libs/collection-jvm-1.5.0.jar:libs/kotlin-stdlib-1.9.24.jar:libs/zxing-core-3.5.3.jar"
find src build/gen -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 17 -target 17 -nowarn -cp "$CP" -d build/classes @build/sources.txt

echo "== dex =="
$BT/d8 --min-api 26 --lib "$AJAR" --output build/dex \
  $(find build/classes -name '*.class') \
  build/aar/tunnel/classes.jar libs/annotation-1.9.1.jar \
  libs/collection-jvm-1.5.0.jar libs/kotlin-stdlib-1.9.24.jar libs/zxing-core-3.5.3.jar
cd build/dex && zip -q ../unsigned.apk classes*.dex && cd ../..
cd build && zip -q -0 unsigned.apk lib/arm64-v8a/*.so lib/x86_64/*.so && cd ..
$BT/zipalign -f -p 4 build/unsigned.apk build/aligned.apk

echo "== sign =="
KEYDIR=$HOME/.shahriar-vpn-keys
mkdir -p "$KEYDIR"; chmod 700 "$KEYDIR"
if [ ! -f "$KEYDIR/shahriar-vpn.keystore" ]; then
  PASS=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)
  printf '%s' "$PASS" > "$KEYDIR/.keystore-pass"; chmod 600 "$KEYDIR/.keystore-pass"
  keytool -genkeypair -keystore "$KEYDIR/shahriar-vpn.keystore" -alias shahriar \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=Shahriar Hasan, O=Shahriar VPN" >/dev/null 2>&1
  echo "created signing keystore"
fi
PASS=$(cat "$KEYDIR/.keystore-pass")
$BT/apksigner sign --ks "$KEYDIR/shahriar-vpn.keystore" --ks-pass "pass:$PASS" \
  --key-pass "pass:$PASS" --out "$OUT" build/aligned.apk

echo "== verify =="
$BT/apksigner verify --verbose "$OUT" | sed -n "1,6p"
BADGE=$($BT/aapt2 dump badging "$OUT" | sed -n "1,3p"); echo "$BADGE"
echo "$BADGE" | grep -q "name='com.shahriar.vpn' versionCode='$CODE' versionName='$VER'" \
  || { echo "BADGING MISMATCH"; exit 1; }
$BT/aapt2 dump badging "$OUT" | grep -E "native-code|launchable|sdkVersion|targetSdk" || true
python3 verify_apk.py "$OUT"
cp build/test-output.txt test-output.txt
rm -rf build
ls -lh "$OUT"
sha256sum "$OUT"
