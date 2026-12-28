#!/usr/bin/env bash
# Builds JARVIS.apk from this folder using only the tools on the pen drive (no Gradle).
set -e
cd "$(dirname "$0")"
T=E:/JARVIS/android_tools
export JAVA_HOME=$T/jdk
export PATH="/e/JARVIS/android_tools/jdk/bin:$PATH"
BT=$T/sdk/build-tools/36.1.0
JAR=$T/sdk/platforms/android-36/android.jar

rm -rf build && mkdir -p build/res build/gen build/obj build/dex
echo "1/6 resources"
"$BT/aapt2.exe" compile --dir res -o build/res/res.zip
"$BT/aapt2.exe" link -I "$JAR" --manifest AndroidManifest.xml -o build/base.apk \
    --java build/gen --min-sdk-version 26 --target-sdk-version 34 build/res/res.zip
echo "2/6 java"
SHERPA=libs/sherpa/java   # V8c: sherpa-onnx Java wrapper (speaker model)
javac -nowarn -Xlint:none -source 17 -target 17 -encoding UTF-8 -cp "$JAR;libs/face/java_jar/classes.jar;libs/zxing/core-3.5.3.jar" -d build/obj \
    $(find src build/gen $SHERPA -name '*.java') 2>&1 | grep -v "^warning\|bootstrap class path\|^1 warning" || true
[ "${PIPESTATUS[0]}" = 0 ] && [ -f build/obj/com/shreyas/jarvis/MainActivity.class ] || { echo "JAVA COMPILE FAILED"; exit 1; }
echo "3/6 dex"
(cd build/obj && "$JAVA_HOME/bin/jar.exe" -cf ../classes.jar .)   # V8c: one jar keeps the command short
"$BT/d8.bat" --release --min-api 26 --lib "$JAR" --output build/dex build/classes.jar libs/face/java_jar/classes.jar libs/zxing/core-3.5.3.jar   # OWNER_V1: + face engine
echo "4/6 package"
cp build/base.apk build/unsigned.apk
(cd build/dex && "$JAVA_HOME/bin/jar.exe" -uf ../unsigned.apk classes.dex)
# V8: native speech library and the speaker model go into the APK
mkdir -p build/lib/arm64-v8a && cp libs/sherpa/jniLibs/arm64-v8a/*.so libs/face/arm64-v8a/*.so build/lib/arm64-v8a/
(cd build && "$JAVA_HOME/bin/jar.exe" -uf unsigned.apk lib/arm64-v8a/*.so)
"$JAVA_HOME/bin/jar.exe" -uf build/unsigned.apk assets/speaker.onnx assets/jarvis assets/face assets/agents
"$BT/zipalign.exe" -f -p 4 build/unsigned.apk build/aligned.apk
echo "5/6 key"
if [ ! -f jarvis-key.jks ]; then
    PW=$(head -c 18 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 20)
    echo "$PW" > jarvis-key-password.txt
    keytool -genkeypair -keystore jarvis-key.jks -alias jarvis -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$PW" -keypass "$PW" -dname "CN=JARVIS, O=Personal" >/dev/null 2>&1
fi
PW=$(cat jarvis-key-password.txt)
echo "6/6 sign"
"$BT/apksigner.bat" sign --ks jarvis-key.jks --ks-key-alias jarvis --ks-pass "pass:$PW" --key-pass "pass:$PW" \
    --out JARVIS.apk build/aligned.apk
"$BT/apksigner.bat" verify JARVIS.apk && ls -la JARVIS.apk
