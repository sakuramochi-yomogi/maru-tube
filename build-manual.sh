#!/usr/bin/env bash
# Gradleデーモンが使えない環境向けの手動ビルド (aapt2 / kotlinc / d8 / apksigner)。
# 依存は deps/ に取得済みの JAR を使う (版固定、取得元とsha256は README / fetch-deps.sh 参照)。
# 使い方:
#   JAVA_HOME=~/workspace/tools/jdk ANDROID_HOME=~/workspace/tools/android-sdk \
#   KOTLINC_HOME=~/workspace/tools/kotlinc-2.5.0/kotlinc ./build-manual.sh
set -euo pipefail
cd "$(dirname "$0")"

: "${JAVA_HOME:?JAVA_HOME (JDK 17) を設定してください}"
: "${ANDROID_HOME:?ANDROID_HOME (Android SDK) を設定してください}"
: "${KOTLINC_HOME:?KOTLINC_HOME (Kotlinコンパイラ) を設定してください}"

export PATH="$JAVA_HOME/bin:$PATH"
# Kotlin 2.5 のメタデータを読むため build-tools 37 を優先 (無ければ35でもビルドは通るが警告が出る)
if [ -d "$ANDROID_HOME/build-tools/37.0.0" ]; then
  BT="$ANDROID_HOME/build-tools/37.0.0"
else
  BT="$ANDROID_HOME/build-tools/35.0.0"
fi
ANDROID_JAR="$ANDROID_HOME/platforms/android-35/android.jar"
WORK="app/build/manual"
OUT="app/build/outputs/apk/maru-tube-0.2.1.apk"
PKG="jp.maruclaude.marutube"
DEPS="deps"

# 依存JAR (版は README の表と一致させること)
JARS=(
  "$DEPS/newpipe-extractor-v0.27.2.jar"
  "$DEPS/nanojson.jar"
  "$DEPS/jsoup.jar"
  "$DEPS/jsr305.jar"
  "$DEPS/protobuf-javalite.jar"
  "$DEPS/rhino.jar"
  "$DEPS/rhino-engine.jar"
  "$DEPS/okhttp.jar"
  "$DEPS/okio.jar"
  "$DEPS/kotlin-stdlib.jar"
  "$DEPS/annotations.jar"
)
for jar in "${JARS[@]}"; do
  if [ ! -f "$jar" ]; then
    echo "依存がありません: $jar (./fetch-deps.sh で取得してください)" >&2
    exit 1
  fi
done

rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex" "$(dirname "$OUT")"

echo "[1/6] aapt2 compile"
"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"

echo "[2/6] aapt2 link"
sed "s|<manifest |<manifest package=\"$PKG\" |" \
  app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
"$BT/aapt2" link -o "$WORK/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" \
  --java "$WORK/gen" \
  --min-sdk-version 33 --target-sdk-version 35 \
  --version-code 3 --version-name 0.2.1 \
  "$WORK/res.zip"

CP="$ANDROID_JAR:$WORK/classes"
for jar in "${JARS[@]}"; do CP="$CP:$jar"; done

echo "[3/6] javac (R.java)"
find "$WORK/gen" -name '*.java' > "$WORK/java-sources.txt"
"$JAVA_HOME/bin/javac" -classpath "$ANDROID_JAR" -d "$WORK/classes" @"$WORK/java-sources.txt"

echo "[4/6] kotlinc"
"$KOTLINC_HOME/bin/kotlinc" \
  app/src/main/java/jp/maruclaude/marutube/*.kt \
  -classpath "$CP" \
  -jvm-target 17 \
  -d "$WORK/classes"

echo "[5/6] d8"
# shellcheck disable=SC2046
"$BT/d8" --lib "$ANDROID_JAR" --min-api 33 --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class') \
  "${JARS[@]}"

cp "$WORK/base.apk" "$WORK/unsigned.apk"
# 依存JAR内の非クラスリソースもAPKへ同梱する (0.2修正)。
# 0.1ではこれが無く、OkHttpのpublicsuffixes.gzが読めず検索が落ちた。
# 除外: MANIFEST・署名ファイル・mavenメタデータ。それ以外 (publicsuffixes.gz,
# *.properties, *.proto, *.kotlin_builtins, META-INF/services/*,
# *.kotlin_module 等) は入れる。同名は先勝ち。
python3 - "$WORK/unsigned.apk" "$WORK" "${JARS[@]}" <<'PY'
import os, sys, zipfile
apk, work, jars = sys.argv[1], sys.argv[2], sys.argv[3:]
def excluded(name):
    if name.endswith("/") or name.endswith(".class"):
        return True
    if name == "META-INF/MANIFEST.MF":
        return True
    if name.startswith("META-INF/maven/"):
        return True
    upper = name.upper()
    if upper.startswith("META-INF/") and upper.rsplit(".", 1)[-1] in ("SF", "RSA", "DSA", "EC"):
        return True
    return False
added = {}
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    existing = set(z.namelist())
    dex_dir = os.path.join(work, "dex")
    for name in sorted(os.listdir(dex_dir)):
        if name.endswith(".dex"):
            z.write(os.path.join(dex_dir, name), name)
            existing.add(name)
    for jar in jars:
        with zipfile.ZipFile(jar) as jz:
            for info in jz.infolist():
                name = info.filename
                if excluded(name) or name in existing:
                    continue
                z.writestr(name, jz.read(name))
                existing.add(name)
                added[name] = jar
for name in sorted(added):
    print(f"resource: {name} (from {added[name]})")
assert "okhttp3/internal/publicsuffix/publicsuffixes.gz" in added, \
    "publicsuffixes.gz がAPKに入っていない"
print(f"resources added: {len(added)}")
PY
"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "[6/6] apksigner (maru-tube専用鍵)"
# このアプリ専用の署名鍵。全バージョンで同じ鍵を使う (上書きインストールでデータ保持)。
# 鍵ファイルは配布物・スナップショットに入れないこと。
if [ ! -f "maru-tube.keystore" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "maru-tube.keystore" \
    -storepass android -keypass android -alias marutube \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=MaruTube,O=MaruTube,C=JP" >/dev/null 2>&1
  echo "署名鍵を新規作成しました: maru-tube.keystore"
fi
"$BT/apksigner" sign --ks "maru-tube.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$WORK/aligned.apk"

cp "$OUT" "../maru-tube-0.2.1.apk"
echo "done: $OUT (と ../maru-tube-0.2.1.apk)"
