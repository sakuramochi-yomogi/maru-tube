#!/usr/bin/env bash
# Gradleデーモンが使えない環境向けの手動ビルド (aapt2 / kotlinc / d8 / apksigner)。
# 依存は deps/ に取得済みの JAR/AAR を使う (版固定、取得元とsha256は README / fetch-deps.sh 参照)。
# AARは classes.jar・res・assets・jni(native)・libs/*.jar を展開して同梱する。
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
VERSION_NAME="0.9.8"
VERSION_CODE="24"
OUT="app/build/outputs/apk/maru-tube-${VERSION_NAME}.apk"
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
  # Media3 1.11.2 の推移的依存 (JAR)
  "$DEPS/androidx-annotation.jar"
  "$DEPS/concurrent-futures.jar"
  "$DEPS/guava.jar"
  "$DEPS/failureaccess.jar"
  "$DEPS/checker-qual.jar"
  "$DEPS/error-prone-annotations.jar"
  "$DEPS/j2objc-annotations.jar"
)
# 依存AAR (Media3本体+HLS+DASHと推移的依存。media3-uiは使わない)
AARS=(
  "$DEPS/media3-exoplayer-1.11.2.aar"
  "$DEPS/media3-exoplayer-hls-1.11.2.aar"
  "$DEPS/media3-exoplayer-dash-1.11.2.aar"
  "$DEPS/media3-common-1.11.2.aar"
  "$DEPS/media3-container-1.11.2.aar"
  "$DEPS/media3-datasource-1.11.2.aar"
  "$DEPS/media3-decoder-1.11.2.aar"
  "$DEPS/media3-extractor-1.11.2.aar"
  "$DEPS/media3-database-1.11.2.aar"
  "$DEPS/annotation-experimental-1.3.1.aar"
  "$DEPS/exifinterface-1.3.6.aar"
)
for dep in "${JARS[@]}" "${AARS[@]}"; do
  if [ ! -f "$dep" ]; then
    echo "依存がありません: $dep (./fetch-deps.sh で取得してください)" >&2
    exit 1
  fi
done

rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex" "$WORK/aar" "$(dirname "$OUT")"

echo "[1/7] AAR展開 (classes.jar / res / assets / jni)"
AAR_JARS=()
AAR_RES_ZIPS=()
for aar in "${AARS[@]}"; do
  name="$(basename "$aar" .aar)"
  dest="$WORK/aar/$name"
  mkdir -p "$dest"
  python3 - "$aar" "$dest" <<'PY'
import sys, zipfile
aar, dest = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(aar) as z:
    z.extractall(dest)
PY
  if [ -f "$dest/classes.jar" ]; then
    AAR_JARS+=("$dest/classes.jar")
  else
    echo "AARにclasses.jarがありません: $aar" >&2
    exit 1
  fi
  # AAR内 libs/*.jar があれば依存に加える (現行Media3には無いが将来用)
  while IFS= read -r libjar; do
    [ -n "$libjar" ] && AAR_JARS+=("$libjar")
  done < <(find "$dest/libs" -name '*.jar' 2>/dev/null | sort)
  if [ -d "$dest/res" ] && [ -n "$(find "$dest/res" -type f -print -quit)" ]; then
    "$BT/aapt2" compile --dir "$dest/res" -o "$WORK/res-$name.zip"
    AAR_RES_ZIPS+=("$WORK/res-$name.zip")
    echo "AARリソース: $name"
  fi
done

echo "[2/7] aapt2 compile (アプリ)"
"$BT/aapt2" compile --dir app/src/main/res -o "$WORK/res.zip"

echo "[3/7] aapt2 link"
sed "s|<manifest |<manifest package=\"$PKG\" |" \
  app/src/main/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
# AARリソースを持つライブラリのRクラスも生成する。
# media3-exoplayer: exo_download_* 文字列 / annotation-experimental: 空のvalues。
# AARのManifest権限は自動マージされないため、ACCESS_NETWORK_STATE/WAKE_LOCKは
# アプリManifestへ明記済み。
"$BT/aapt2" link -o "$WORK/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$WORK/AndroidManifest.xml" \
  --java "$WORK/gen" \
  --extra-packages androidx.media3.exoplayer:androidx.annotation.experimental \
  --min-sdk-version 33 --target-sdk-version 35 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$WORK/res.zip" "${AAR_RES_ZIPS[@]}"

CP="$ANDROID_JAR:$WORK/classes"
for jar in "${JARS[@]}" "${AAR_JARS[@]}"; do CP="$CP:$jar"; done

echo "[4/7] javac (R.java)"
find "$WORK/gen" -name '*.java' > "$WORK/java-sources.txt"
"$JAVA_HOME/bin/javac" -classpath "$ANDROID_JAR" -d "$WORK/classes" @"$WORK/java-sources.txt"

echo "[5/7] kotlinc"
"$KOTLINC_HOME/bin/kotlinc" \
  app/src/main/java/jp/maruclaude/marutube/*.kt \
  -classpath "$CP" \
  -jvm-target 17 \
  -d "$WORK/classes"

echo "[6/7] d8"
# shellcheck disable=SC2046
"$BT/d8" --lib "$ANDROID_JAR" --min-api 33 --output "$WORK/dex" \
  $(find "$WORK/classes" -name '*.class') \
  "${JARS[@]}" "${AAR_JARS[@]}"

cp "$WORK/base.apk" "$WORK/unsigned.apk"
# 依存JAR/AAR内の非クラスリソース、AARのassets/nativeもAPKへ同梱する。
# 0.1ではJAR内リソースが無く、OkHttpのpublicsuffixes.gzが読めず検索が落ちた (0.2修正)。
# 除外: MANIFEST・署名ファイル・mavenメタデータ。それ以外 (publicsuffixes.gz,
# *.properties, *.proto, *.kotlin_builtins, META-INF/services/*,
# *.kotlin_module 等) は入れる。同名は先勝ち。
python3 - "$WORK/unsigned.apk" "$WORK" "${JARS[@]}" "${AAR_JARS[@]}" <<'PY'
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
    # AARのassets/ と jni/ (native library)
    aar_root = os.path.join(work, "aar")
    for aar_name in sorted(os.listdir(aar_root)):
        aar_dir = os.path.join(aar_root, aar_name)
        assets_dir = os.path.join(aar_dir, "assets")
        if os.path.isdir(assets_dir):
            for root, _dirs, files in os.walk(assets_dir):
                for filename in sorted(files):
                    full = os.path.join(root, filename)
                    arc = "assets/" + os.path.relpath(full, assets_dir)
                    if arc not in existing:
                        z.write(full, arc)
                        existing.add(arc)
                        added[arc] = aar_name
        jni_dir = os.path.join(aar_dir, "jni")
        if os.path.isdir(jni_dir):
            for root, _dirs, files in os.walk(jni_dir):
                for filename in sorted(files):
                    if not filename.endswith(".so"):
                        continue
                    full = os.path.join(root, filename)
                    arc = "lib/" + os.path.relpath(full, jni_dir)
                    if arc not in existing:
                        z.write(full, arc)
                        existing.add(arc)
                        added[arc] = aar_name
for name in sorted(added):
    print(f"resource: {name} (from {added[name]})")
assert "okhttp3/internal/publicsuffix/publicsuffixes.gz" in added, \
    "publicsuffixes.gz がAPKに入っていない"
print(f"resources added: {len(added)}")
PY

# Media3がdexとリソースへ入ったことを確認 (同梱漏れの早期検出)
python3 - "$WORK/unsigned.apk" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    names = z.namelist()
    assert "okhttp3/internal/publicsuffix/publicsuffixes.gz" in names
    assert any(n.startswith("META-INF/services/") for n in names), "META-INF/services が無い"
    dex = b"".join(z.read(n) for n in names if n.endswith(".dex"))
    for needle in (b"androidx/media3/exoplayer/ExoPlayer",
                   b"androidx/media3/exoplayer/source/MergingMediaSource",
                   b"androidx/media3/exoplayer/hls/HlsMediaSource",
                   b"androidx/media3/exoplayer/dash/DashMediaSource"):
        assert needle in dex, f"dexに {needle.decode()} が無い"
print("APK同梱確認OK: publicsuffixes.gz / META-INF/services / Media3 dex")
PY
"$BT/aapt2" dump resources "$WORK/unsigned.apk" > "$WORK/resources-dump.txt"
grep -q "exo_download_" "$WORK/resources-dump.txt" || {
  echo "Media3のリソース (exo_download_*) がAPKに入っていません" >&2
  exit 1
}
echo "APK同梱確認OK: Media3リソース (exo_download_*)"

"$BT/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

echo "[7/7] apksigner (maru-tube専用鍵)"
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

cp "$OUT" "../maru-tube-${VERSION_NAME}.apk"
echo "done: $OUT (と ../maru-tube-${VERSION_NAME}.apk)"
