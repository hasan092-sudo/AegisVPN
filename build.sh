#!/bin/bash
# Aegis VPN build: manual javac/aapt2/d8 (same toolchain pattern as Shahriar Downloader)
set -eo pipefail
cd "$(dirname "$0")"
export JAVA_HOME=$HOME/workspace/toolchain/jdk
export PATH=$JAVA_HOME/bin:$PATH
SDK=$HOME/workspace/toolchain/android-sdk
BT=$SDK/build-tools/35.0.0
AJAR=$SDK/platforms/android-34/android.jar
VER=1.9.7; CODE=21
OUT=../AegisVPN-v$VER.apk

# Version truth must agree everywhere before building: MainActivity
# VERSION, AndroidManifest versionName/versionCode, and the TOP entry
# of Logic.CHANGELOG. Bumping a release means updating all of them
# (plus VER/CODE above) - a mismatch fails here, not on phones.
MAIN_VER=$(sed -n 's/.*public static final String VERSION = "\([0-9.]*\)".*/\1/p' \
  src/com/shahriar/vpn/MainActivity.java | head -1)
[ "$MAIN_VER" = "$VER" ] || { echo "VERSION MISMATCH: MainActivity VERSION=$MAIN_VER build VER=$VER"; exit 1; }
CHANGELOG_TOP=$(sed -n '/CHANGELOG =$/{n;p;}' src/com/shahriar/vpn/Logic.java \
  | grep -o 'v[0-9][0-9.]*' | head -1)
[ "$CHANGELOG_TOP" = "v$VER" ] || { echo "CHANGELOG MISMATCH: top entry=$CHANGELOG_TOP build VER=v$VER (add the new changelog entry at the top)"; exit 1; }
grep -q "android:versionName=\"$VER\"" AndroidManifest.xml \
  || { echo "MANIFEST MISMATCH: AndroidManifest versionName != $VER"; exit 1; }
grep -q "android:versionCode=\"$CODE\"" AndroidManifest.xml \
  || { echo "MANIFEST MISMATCH: AndroidManifest versionCode != $CODE"; exit 1; }
echo "version truth OK: VER=$VER CODE=$CODE changelog top=$CHANGELOG_TOP"

# Signing identity is PINNED. Android only installs an update over the
# old app when the signer certificate is identical, so silently
# regenerating a lost keystore would brick updates for every phone.
# Missing keystore/pass therefore FAILS the build: restore them from
# backup. A brand-new key is allowed only as an explicit, deliberate
# act (AEGIS_CREATE_SIGNING_KEY=1 AEGIS_ALLOW_NEW_SIGNING_KEY=1), and
# its fingerprint must then be pinned below in the same change.
EXPECTED_SIGNER_SHA256=050188c3ab9462e04fdd0f3a27229831425a57cd665e6b68f806d3caeb31e453
KEYDIR=$HOME/.shahriar-vpn-keys
KEYSTORE=$KEYDIR/shahriar-vpn.keystore
KEYPASS_FILE=$KEYDIR/.keystore-pass
mkdir -p "$KEYDIR"; chmod 700 "$KEYDIR"
if [ ! -f "$KEYSTORE" ] || [ ! -f "$KEYPASS_FILE" ]; then
  if [ "${AEGIS_CREATE_SIGNING_KEY:-}" != "1" ] || [ "${AEGIS_ALLOW_NEW_SIGNING_KEY:-}" != "1" ]; then
    echo "SIGNING KEY MISSING: $KEYSTORE and/or $KEYPASS_FILE not found."
    echo "Refusing to silently generate a new key - phones could not"
    echo "install this build over the current app. Restore the keystore"
    echo "and pass file from backup, or, for a deliberate new identity:"
    echo "  AEGIS_CREATE_SIGNING_KEY=1 AEGIS_ALLOW_NEW_SIGNING_KEY=1 ./build.sh"
    echo "and pin the new fingerprint in EXPECTED_SIGNER_SHA256."
    exit 1
  fi
  if [ -f "$KEYSTORE" ] || [ -f "$KEYPASS_FILE" ]; then
    echo "SIGNING KEY INCOMPLETE: only one of keystore/pass exists."
    echo "Refusing to overwrite either. Restore the missing file."
    exit 1
  fi
  PASS=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24)
  printf '%s' "$PASS" > "$KEYPASS_FILE"; chmod 600 "$KEYPASS_FILE"
  keytool -genkeypair -keystore "$KEYSTORE" -alias shahriar \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$PASS" -keypass "$PASS" \
    -dname "CN=Shahriar Hasan, O=Aegis VPN" >/dev/null 2>&1
  chmod 600 "$KEYSTORE"
  echo "WARNING: created a NEW signing keystore (new app identity)."
  echo "Pin its fingerprint in EXPECTED_SIGNER_SHA256 before publishing:"
  keytool -list -v -keystore "$KEYSTORE" -alias shahriar -storepass "$PASS" \
    | grep -i "SHA256:" || true
fi
chmod 600 "$KEYPASS_FILE" 2>/dev/null || true
PASS=$(cat "$KEYPASS_FILE")
[ -n "$PASS" ] || { echo "SIGNING KEY PASS EMPTY: $KEYPASS_FILE"; exit 1; }
KEYSTORE_FP=$(keytool -list -v -keystore "$KEYSTORE" -alias shahriar \
  -storepass "$PASS" 2>/dev/null | sed -n 's/.*SHA256: *//p' | head -1 \
  | tr -d ':' | tr 'A-F' 'a-f')
[ -n "$KEYSTORE_FP" ] || { echo "SIGNING KEY UNREADABLE: wrong pass or corrupt keystore"; exit 1; }
if [ "$KEYSTORE_FP" != "$EXPECTED_SIGNER_SHA256" ] \
   && [ "${AEGIS_ALLOW_NEW_SIGNING_KEY:-}" != "1" ]; then
  echo "SIGNER FINGERPRINT MISMATCH:"
  echo "  keystore: $KEYSTORE_FP"
  echo "  pinned:   $EXPECTED_SIGNER_SHA256"
  echo "Refusing to build an APK phones cannot install as an update."
  exit 1
fi
echo "signing key OK: sha256=$KEYSTORE_FP"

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
# 16 KB page alignment for stored .so files: build-tools 35 syntax is
# "-P 16" (page size in KiB) with the usual 4-byte alignment argument.
# The old "-p 4" only page-aligned to 4 KB, so .so zip offsets were
# not 16 KB-aligned on 16 KB-page devices. ("-p 16" would mean
# 4 KB pages + 16-byte alignment — not what we want.)
$BT/zipalign -P 16 -f 4 build/unsigned.apk build/aligned.apk

echo "== sign =="
$BT/apksigner sign --ks "$KEYSTORE" --ks-pass "pass:$PASS" \
  --key-pass "pass:$PASS" --out "$OUT" build/aligned.apk

echo "== verify =="
# Signed APK must still be 16 KB zip-aligned (apksigner preserves it;
# prove it rather than assume).
$BT/zipalign -c -P 16 4 "$OUT" \
  || { echo "ZIPALIGN 16KB CHECK FAILED"; rm -f "$OUT"; exit 1; }
echo "zipalign 16KB OK"
$BT/apksigner verify --verbose "$OUT" | sed -n "1,6p"
APK_SIGNER_FP=$($BT/apksigner verify --print-certs "$OUT" \
  | sed -n 's/.*certificate SHA-256 digest: *//p' | head -1 | tr 'A-F' 'a-f')
if [ "$APK_SIGNER_FP" != "$EXPECTED_SIGNER_SHA256" ] \
   && [ "${AEGIS_ALLOW_NEW_SIGNING_KEY:-}" != "1" ]; then
  echo "APK SIGNER MISMATCH: $APK_SIGNER_FP != pinned $EXPECTED_SIGNER_SHA256"
  rm -f "$OUT"
  exit 1
fi
echo "apk signer OK: sha256=$APK_SIGNER_FP"
BADGE=$($BT/aapt2 dump badging "$OUT" | sed -n "1,3p"); echo "$BADGE"
echo "$BADGE" | grep -q "name='com.shahriar.vpn' versionCode='$CODE' versionName='$VER'" \
  || { echo "BADGING MISMATCH"; exit 1; }
$BT/aapt2 dump badging "$OUT" | grep -E "native-code|launchable|sdkVersion|targetSdk" || true
python3 verify_apk.py "$OUT" --version-name "$VER" --version-code "$CODE" --min-sdk 26 --target-sdk 34
cp build/test-output.txt test-output.txt
rm -rf build
ls -lh "$OUT"
sha256sum "$OUT"
