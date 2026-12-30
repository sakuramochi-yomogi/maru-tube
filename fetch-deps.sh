#!/usr/bin/env bash
# 依存JAR/AARを deps/ に取得する (版固定)。
# 期待sha256を埋め込み、取得後に自動照合する。不一致ならエラーで止まる。
# 既存ファイルが一致すれば再取得を省略する。
# 依存の版を上げるときは、ここの期待sha256とREADMEの表を両方更新すること。
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p deps
cd deps

declare -A EXPECTED=(
  [androidx-annotation.jar]=fbc64f5c44a7added8b6eab517cf7d70555e25153bf5d44a6ed9b0e5312f7de9
  [annotations.jar]=ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478
  [checker-qual.jar]=3fbc2e98f05854c3df16df9abaa955b91b15b3ecac33623208ed6424640ef0f6
  [concurrent-futures.jar]=4810315a798690b5d3bb40c92bcd41c045fd2c36bbfc50b27cbac3d6a0eda190
  [error-prone-annotations.jar]=f3fc8a3a0a4020706a373b00e7f57c2512dd26d1f83d28c7d38768f8682b231e
  [failureaccess.jar]=8a8f81cf9b359e3f6dfa691a1e776985c061ef2f223c9b2c80753e1b458e8064
  [guava.jar]=2c3e41d1b380f2044d257947a3aa82dabf3ae4b978622745254aa18b6cf89ab0
  [j2objc-annotations.jar]=88241573467ddca44ffd4d74aa04c2bbfd11bf7c17e0c342c94c9de7a70a7c64
  [jsoup.jar]=fabbb4aaf7fb5340aed0613826ecd110427999d765d8e0367cedde2950d7097c
  [jsr305.jar]=766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7
  [kotlin-stdlib.jar]=6163cdd7e635d01bf9f0329f9b4e7f67bb46454497c235e82d129fee470183a7
  [nanojson.jar]=d495881a322b3c72e5d43284afd7d7021520028ca8b7c6ba861e3fd8d90614d5
  [newpipe-extractor-v0.27.2.jar]=5550a096003a43b8030fd08a7f3fe7e29c4e6a70e9ae857e4984f61a7b730e3f
  [okhttp.jar]=b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0
  [okio.jar]=67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412
  [protobuf-javalite.jar]=6f3b270f8d5ce252328c62d103f180bb3f8ca02528652288e4536fc059f890f8
  [rhino-engine.jar]=ff38ad60aa32a23942f60242a433a2583a5407841745510754a43e0e61dd95cf
  [rhino.jar]=98a06d42bdd69da15bf9c2a7812b4cfe648ca9e64fe8baaeb502a32b0ed2c8ac
  [annotation-experimental-1.3.1.aar]=e4d49dc3880b7b7437ea54ce71461e02897faa4e1ecc53e63ecadb1a14c20c9c
  [exifinterface-1.3.6.aar]=1804105e9e05fdd8f760413bad5de498c381aa329f4f9d94c851bc891ac654c6
  [media3-common-1.11.2.aar]=0a0a63a7b8a04373dcec765d9172c3b5013f3945ffe5dc98192bbadc4f9f6d8e
  [media3-container-1.11.2.aar]=930fca2f018f06f1d08c12599f8c97f31eddbd728edee5de06eb53a882f8fc54
  [media3-database-1.11.2.aar]=520e6f814e42a7d428db187ac073b453c0fcba0f4f5f4edd1cf33fafd2cfb740
  [media3-datasource-1.11.2.aar]=490fd23c7562a6a1183d63bf854b291ae3a77dce5a151450aa1937148c80c60b
  [media3-decoder-1.11.2.aar]=c3bcd704959026e0d644b0260f9e682a2e26e7357c2cf82d990bcb323f800d49
  [media3-exoplayer-1.11.2.aar]=80f9c174ffd0fbdda8aa0078cd48c756a1954ec11b289a1e6fac41f6d02c8f17
  [media3-exoplayer-dash-1.11.2.aar]=eda5ca5879d1016b2f6cb7a79fd8bef864017a3e62e8ece8c25b3a595373920c
  [media3-exoplayer-hls-1.11.2.aar]=bd7aeac8dc60b3ee926eddbe05e29f27dc53c81514cae3271b2edab693f34262
  [media3-extractor-1.11.2.aar]=6b2d58d23a0c53425249d8b7c945600019d61a8b404c8fb8cd9ca860c5738508
)

sha_of() { sha256sum "$1" | awk '{print $1}'; }

dl() {
  local url="$1" file="$2"
  local expected="${EXPECTED[$file]:-}"
  if [[ -z "$expected" ]]; then
    echo "ERROR: $file の期待sha256が未登録です。fetch-deps.shとREADMEを更新してください" >&2
    exit 1
  fi
  if [[ -f "$file" && "$(sha_of "$file")" == "$expected" ]]; then
    echo "ok (既存・照合済み) $file"
    return 0
  fi
  echo "fetch $file"
  local tmp="$file.tmp.$$"
  rm -f "$tmp"
  curl -fsSL --max-time 180 -o "$tmp" "$url"
  local actual
  actual="$(sha_of "$tmp")"
  if [[ "$actual" != "$expected" ]]; then
    echo "ERROR: $file のsha256が不一致です" >&2
    echo "  期待: $expected" >&2
    echo "  実際: $actual" >&2
    echo "  取得元: $url" >&2
    rm -f "$tmp"
    exit 1
  fi
  mv "$tmp" "$file"
  echo "ok (取得・照合済み) $file"
}

# NewPipeExtractor v0.27.2 (JitPack) と、その推移的依存 (POM記載の版)
dl "https://jitpack.io/com/github/TeamNewPipe/NewPipeExtractor/v0.27.2/NewPipeExtractor-v0.27.2.jar" "newpipe-extractor-v0.27.2.jar"
dl "https://jitpack.io/com/github/TeamNewPipe/nanojson/e9d656ddb49a412a5a0a5d5ef20ca7ef09549996/nanojson-e9d656ddb49a412a5a0a5d5ef20ca7ef09549996.jar" "nanojson.jar"
dl "https://repo1.maven.org/maven2/org/jsoup/jsoup/1.24.1/jsoup-1.24.1.jar" "jsoup.jar"
dl "https://repo1.maven.org/maven2/com/google/code/findbugs/jsr305/3.0.2/jsr305-3.0.2.jar" "jsr305.jar"
dl "https://repo1.maven.org/maven2/com/google/protobuf/protobuf-javalite/4.37.0/protobuf-javalite-4.37.0.jar" "protobuf-javalite.jar"
dl "https://repo1.maven.org/maven2/org/mozilla/rhino/1.8.1/rhino-1.8.1.jar" "rhino.jar"
dl "https://repo1.maven.org/maven2/org/mozilla/rhino-engine/1.8.1/rhino-engine-1.8.1.jar" "rhino-engine.jar"

# アプリ側の依存
dl "https://repo1.maven.org/maven2/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar" "okhttp.jar"
dl "https://repo1.maven.org/maven2/com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar" "okio.jar"
dl "https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.5.0/kotlin-stdlib-2.5.0.jar" "kotlin-stdlib.jar"
dl "https://repo1.maven.org/maven2/org/jetbrains/annotations/13.0/annotations-13.0.jar" "annotations.jar"

# Media3 ExoPlayer 1.11.2 (Google Maven)。必要なモジュールだけ:
# 本体+HLS+DASHと、その推移的依存 (common/container/datasource/decoder/
# extractor/database、annotation-experimental、exifinterface、Guava等)。
# media3-ui は使わない (既存SurfaceViewへ直接接続)。
MEDIA3_VERSION="1.11.2"
GOOGLE_MAVEN="https://dl.google.com/dl/android/maven2"
for module in \
  media3-exoplayer media3-exoplayer-hls media3-exoplayer-dash \
  media3-common media3-container media3-datasource media3-decoder \
  media3-extractor media3-database; do
  dl "$GOOGLE_MAVEN/androidx/media3/$module/$MEDIA3_VERSION/$module-$MEDIA3_VERSION.aar" \
     "$module-$MEDIA3_VERSION.aar"
done
dl "$GOOGLE_MAVEN/androidx/annotation/annotation-experimental/1.3.1/annotation-experimental-1.3.1.aar" \
   "annotation-experimental-1.3.1.aar"
dl "$GOOGLE_MAVEN/androidx/exifinterface/exifinterface/1.3.6/exifinterface-1.3.6.aar" \
   "exifinterface-1.3.6.aar"
dl "$GOOGLE_MAVEN/androidx/annotation/annotation/1.6.0/annotation-1.6.0.jar" \
   "androidx-annotation.jar"
dl "$GOOGLE_MAVEN/androidx/concurrent/concurrent-futures/1.2.0/concurrent-futures-1.2.0.jar" \
   "concurrent-futures.jar"
# Guava (media3-commonの推移的依存) と、その依存。
# listenablefuture は Guava本体に含まれるため別途入れない (クラス重複防止)。
dl "https://repo1.maven.org/maven2/com/google/guava/guava/33.3.1-android/guava-33.3.1-android.jar" "guava.jar"
dl "https://repo1.maven.org/maven2/com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar" "failureaccess.jar"
dl "https://repo1.maven.org/maven2/org/checkerframework/checker-qual/3.43.0/checker-qual-3.43.0.jar" "checker-qual.jar"
dl "https://repo1.maven.org/maven2/com/google/errorprone/error_prone_annotations/2.28.0/error_prone_annotations-2.28.0.jar" "error-prone-annotations.jar"
dl "https://repo1.maven.org/maven2/com/google/j2objc/j2objc-annotations/3.0.0/j2objc-annotations-3.0.0.jar" "j2objc-annotations.jar"

# 最終照合: 登録済み全ファイルが存在し、一致すること
fail=0
for file in "${!EXPECTED[@]}"; do
  if [[ ! -f "$file" ]]; then
    echo "ERROR: $file がありません" >&2
    fail=1
  elif [[ "$(sha_of "$file")" != "${EXPECTED[$file]}" ]]; then
    echo "ERROR: $file のsha256が不一致です" >&2
    fail=1
  fi
done
if [[ "$fail" -ne 0 ]]; then
  exit 1
fi
echo "全依存 ${#EXPECTED[@]}件 sha256照合OK"
