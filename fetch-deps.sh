#!/usr/bin/env bash
# 依存JAR/AARを deps/ に取得する (版固定)。sha256は README の表で確認すること。
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p deps
cd deps

dl() { echo "fetch $2"; curl -fsSL --max-time 180 -o "$2" "$1"; }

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

sha256sum ./*.jar ./*.aar
