#!/usr/bin/env bash
# '당근 보내기' APK 빌드 (Gradle 없이 Android SDK 기본 도구만 사용)
# 필요: JDK 17+, ANDROID_HOME(build-tools 35.0.0, platforms;android-35)
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
OUT=build
rm -rf "$OUT"; mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
# DroidDeck 당근 폴더를 앱이 고칠 때 쓰는 최신 실행기
mkdir -p "$OUT/assets"; cp ../deck/CarrotLauncher.exe "$OUT/assets/CarrotLauncher.exe"; cp ../carrot.sh "$OUT/assets/carrot.sh"; cp ../inbox/inbox_server.py "$OUT/assets/inbox_server.py"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" --manifest AndroidManifest.xml -A "$OUT/assets" \
  --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 35 "$OUT/res.zip"

javac -encoding UTF-8 --release 11 -nowarn -classpath "$JAR" -d "$OUT/classes" \
  $(find src "$OUT/gen" -name '*.java')
"$BT/d8" --min-api 26 --release --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

# 서명 키: 이 저장소에 공개된 키입니다(누구나 같은 키로 서명 가능). 개인용 사이드로딩 전용.
KS=carrot-send.keystore
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass carrotsend -keypass carrotsend -alias carrotsend \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=carrot-droiddeck, O=carrot-droiddeck" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:carrotsend --key-pass pass:carrotsend --ks-key-alias carrotsend \
  --out "$OUT/CarrotSend.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/CarrotSend.apk"
echo "완료: $(pwd)/$OUT/CarrotSend.apk"

# 저장소의 apk/ 에 복사하고, 앱 안 업데이트 확인용 version.json 작성
mkdir -p ../apk
cp "$OUT/CarrotSend.apk" ../apk/CarrotSend.apk
VC=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' AndroidManifest.xml)
VN=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)
NOTES=$(cat release-notes.txt 2>/dev/null | head -c 500 | python3 -c 'import json,sys; print(json.dumps(sys.stdin.read().strip(), ensure_ascii=False))')
printf '{"versionCode": %s, "versionName": "%s", "notes": %s}\n' "$VC" "$VN" "${NOTES:-\"\"}" > ../apk/version.json
echo "apk/version.json: $(cat ../apk/version.json)"
