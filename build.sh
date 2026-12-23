#!/bin/bash
# 手动构建（无 Gradle）：aapt2 + javac + d8 + zipalign + apksigner
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/android-toolchain/jdk-17.0.21.1+2}"
SDK="${ANDROID_HOME:-$HOME/workspace/android-toolchain/sdk}"
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
export PATH="$JAVA_HOME/bin:$PATH"
rm -rf build && mkdir -p build/classes build/gen
# 资源+清单
"$BT/aapt2" compile --dir app/src/main/res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$AJAR" -R build/res.zip \
  --manifest app/src/main/AndroidManifest.xml \
  --java build/gen --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 23 --version-name 0.4.14
# 编译
find app/src/main/java -name '*.java' > build/sources.txt
javac -encoding UTF-8 -source 17 -target 17 -cp "$AJAR:app/libs/webkit.jar" \
  -d build/classes @build/sources.txt $(find build/gen -name '*.java' 2>/dev/null)
# dex
"$BT/d8" --lib "$AJAR" --output build $(find build/classes -name '*.class') app/libs/webkit.jar
# 组包：base.apk + classes.dex + sing-box 内核（jniLibs 形式）
cp build/base.apk build/app.apk
cd build && zip -q app.apk classes.dex && cd ..
mkdir -p build/lib/arm64-v8a
cp app/src/main/jniLibs/arm64-v8a/libsingbox.so build/lib/arm64-v8a/
cd build && zip -q -0 app.apk lib/arm64-v8a/libsingbox.so && cd ..
# 对齐+签名（debug key）
"$BT/zipalign" -f 4 build/app.apk build/app-aligned.apk
if [ ! -f debug.keystore ]; then
  keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Xiaojia,C=CN" >/dev/null 2>&1
fi
mkdir -p "$HOME/workspace/your_files"
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out "$HOME/workspace/your_files/ova-android-v0.4.14.apk" build/app-aligned.apk
"$BT/apksigner" verify "$HOME/workspace/your_files/ova-android-v0.4.14.apk" && echo SIGN_OK
"$BT/aapt2" dump badging "$HOME/workspace/your_files/ova-android-v0.4.14.apk" | head -5
ls -lh "$HOME/workspace/your_files/ova-android-v0.4.14.apk"
