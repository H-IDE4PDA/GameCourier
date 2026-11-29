#!/bin/bash
# Builds GameCourier.apk: javac (against android.jar) -> D8 -> zip with binary manifest -> zipalign + sign.
# Tools (override with environment variables):
#   SDK    folder with android.jar (API 33+) and uber-apk-signer.jar
#   D8JAR  a jar that contains com.android.tools.r8.D8 (for example jadx-*-all.jar or r8.jar)
# Release signing: GAMECOURIER_KS (keystore), GAMECOURIER_KS_PASS, GAMECOURIER_KS_ALIAS (default gamecourier),
#   GAMECOURIER_KEY_PASS (default = store password), APKSIGNER (the SDK's apksigner; else uber-apk-signer).
# Without a keystore the APK is debug-signed with uber-apk-signer, if it is there.
set -e
cd "$(dirname "$0")"
SDK=${SDK:-/home/claude/tools/sdk}
D8JAR=${D8JAR:-/home/claude/tools/jadx/lib/jadx-1.5.3-all.jar}
rm -rf build/lmf build/cls build/dex build/pk build/out
mkdir -p build/lmf build/cls build/dex build/pk build/out
python3 tools/gen_strings.py i18n/strings.txt src/com/h_ide4pda/gamecourier/core/S.java patchtool/apply.cs
python3 patchtool/gen_patchtool.py src/com/h_ide4pda/gamecourier/core/PatchTool.java
if command -v mcs >/dev/null; then mcs -langversion:5 -warnaserror -r:System.dll -out:build/out/apply_check.exe patchtool/apply.cs; fi
javac -nowarn -source 8 -target 8 -bootclasspath $SDK/android.jar -d build/lmf lmf/src/java/lang/invoke/LambdaMetafactory.java 2>&1 | grep -v "JAVA_TOOL\|_JAVA_OPTIONS\|warning: \[options\]\|^1 warning\|^3 warnings" || true
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath build/lmf:$SDK/android.jar -Xlint:-options -d build/cls $(find src -name "*.java") 2>&1 | grep -v "JAVA_TOOL\|_JAVA_OPTIONS\|^Note:" || true
test -f build/cls/com/h_ide4pda/gamecourier/app/MainActivity.class
java -cp $D8JAR com.android.tools.r8.D8 --release --min-api 30 --lib $SDK/android.jar --output build/dex $(find build/cls -name "*.class") 2>&1 | grep -v "JAVA_TOOL\|_JAVA_OPTIONS" || true
python3 tools/make_manifest.py apk/AndroidManifest.xml apk/AndroidManifest.bin
cp apk/AndroidManifest.bin build/pk/AndroidManifest.xml
cp build/dex/classes*.dex build/pk/
python3 tools/make_icon.py build/pk/res
python3 tools/make_arsc.py com.h_ide4pda.gamecourier build/pk/resources.arsc
# resources.arsc must be stored uncompressed and 4-byte aligned (targetSdk >= 30); the PNGs are stored too, as aapt2 does.
(cd build/pk && zip -q -X ../out/gamecourier-unsigned.apk AndroidManifest.xml classes*.dex && zip -q -X -0 ../out/gamecourier-unsigned.apk resources.arsc res/mipmap-*/ic_launcher.png)
python3 tools/zipalign.py build/out/gamecourier-unsigned.apk build/GameCourier-unsigned-aligned.apk
python3 tools/zipalign.py --check build/GameCourier-unsigned-aligned.apk
if [ -n "$GAMECOURIER_KS" ] && [ -n "$APKSIGNER" ]; then
  # release key with the SDK's apksigner (passwords come from the environment, never from the command line)
  export GAMECOURIER_KEY_PASS=${GAMECOURIER_KEY_PASS:-$GAMECOURIER_KS_PASS}
  "$APKSIGNER" sign --ks "$GAMECOURIER_KS" --ks-key-alias "${GAMECOURIER_KS_ALIAS:-gamecourier}" \
    --ks-pass env:GAMECOURIER_KS_PASS --key-pass env:GAMECOURIER_KEY_PASS \
    --out build/GameCourier.apk build/GameCourier-unsigned-aligned.apk
  "$APKSIGNER" verify build/GameCourier.apk
elif [ -n "$GAMECOURIER_KS" ]; then
  java -jar $SDK/uber-apk-signer.jar -a build/out/gamecourier-unsigned.apk -o build/out/signed \
    --ks "$GAMECOURIER_KS" --ksAlias "${GAMECOURIER_KS_ALIAS:-gamecourier}" --ksPass "$GAMECOURIER_KS_PASS" --ksKeyPass "${GAMECOURIER_KEY_PASS:-$GAMECOURIER_KS_PASS}" 2>&1 | grep -E "verified|Successfully|ERROR|FAIL" || true
  cp build/out/signed/gamecourier-aligned-signed.apk build/GameCourier.apk
elif [ -f "$SDK/uber-apk-signer.jar" ]; then
  java -jar $SDK/uber-apk-signer.jar -a build/out/gamecourier-unsigned.apk -o build/out/signed 2>&1 | grep -E "verified|Successfully|ERROR|FAIL" || true
  cp build/out/signed/gamecourier-aligned-debugSigned.apk build/GameCourier.apk
else
  echo "No signer: only build/GameCourier-unsigned-aligned.apk was made."
  exit 0
fi
ls -la build/GameCourier.apk
