#!/usr/bin/env bash
# 依存JARを deps/ に取得する (版固定)。sha256は README の表で確認すること。
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p deps
cd deps

dl() { echo "fetch $2"; curl -sL --max-time 180 -o "$2" "$1"; }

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

sha256sum ./*.jar
