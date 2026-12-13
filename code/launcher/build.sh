#!/usr/bin/env bash
# Builds deckhome.apk with the portable tools in ./tools (no Gradle, nothing installed system-wide).
set -euo pipefail
cd "$(dirname "$0")"
JDK=$(ls -d tools/jdk/*/ | head -1); BT=$(ls -d tools/bt/*/ | head -1); PF=$(ls -d tools/pf/*/ | head -1)
export JAVA_HOME="$PWD/$JDK"; export PATH="$JAVA_HOME/bin:$PATH"
AJAR="$PF/android.jar"
rm -rf build && mkdir -p build/obj build/dex
"$BT/aapt2.exe" compile --dir res -o build/res.zip
"$BT/aapt2.exe" link -I "$AJAR" --manifest AndroidManifest.xml --min-sdk-version 23 --target-sdk-version 28 \
  --version-code 17 --version-name 2.6 -o build/unsigned.apk build/res.zip
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" -nowarn -Xlint:-options -d build/obj $(find src -name '*.java')
"$BT/d8.bat" --lib "$AJAR" --min-api 23 --release --output build/dex $(find build/obj -name '*.class')
(cd build/dex && jar uf ../unsigned.apk classes.dex)
"$BT/zipalign.exe" -f 4 build/unsigned.apk build/aligned.apk
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias deckhome -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Deck Home" >/dev/null 2>&1
"$BT/apksigner.bat" sign --ks debug.keystore --ks-pass pass:android --key-pass pass:android --out deckhome.apk build/aligned.apk
echo "built: $PWD/deckhome.apk"
