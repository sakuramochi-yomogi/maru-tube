#!/usr/bin/env bash
# GitHub Actions エミュレータ上でのスモークテスト。
# 最新APKをインストールし、メイン画面起動→検索("test")までを自動操作する。
# 判定: publicsuffixes エラーや FATAL EXCEPTION が出たら失敗。
# YouTube側要因 (bot判定等) の検索失敗は、内容を表示した上で失敗にはしない
# (エミュレータはデータセンターIPのため弾かれる可能性がある)。
set -u
mkdir -p artifacts
PKG="jp.maruclaude.marutube"
APK=$(ls releases/maru-tube-*.apk | sort -V | tail -n 1)
echo "Testing APK: $APK"

dump_ui() {
  adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1
  adb pull /sdcard/window_dump.xml "artifacts/$1" >/dev/null 2>&1
}
shot() {
  adb exec-out screencap -p > "artifacts/$1" 2>/dev/null || true
}
# UI階層XMLから、指定テキスト (完全一致) またはクラスの要素中心座標を出す
center_of() {
  python3 - "$1" "$2" <<'PY'
import re, sys
path, target = sys.argv[1], sys.argv[2]
xml = open(path, encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node[^>]*>", xml):
    text = re.search(r'text="([^"]*)"', node)
    cls = re.search(r'class="([^"]*)"', node)
    bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if not bounds:
        continue
    if (text and text.group(1) == target) or (cls and cls.group(1) == target):
        x1, y1, x2, y2 = map(int, bounds.groups())
        print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
        break
PY
}

adb wait-for-device
adb shell settings put global window_animation_scale 0 || true
adb install -r "$APK" || { echo "::error::APK install failed"; exit 1; }
adb logcat -c || true
adb shell am start -n "$PKG/.MainActivity"
sleep 5
shot "01-launch.png"
dump_ui "01-launch.xml"

# 検索欄 (最初のEditText) をタップして "test" を入力
POS=$(center_of artifacts/01-launch.xml "android.widget.EditText")
if [ -z "$POS" ]; then
  echo "::error::search input not found in UI hierarchy"
  cat artifacts/01-launch.xml || true
  exit 1
fi
adb shell input tap $POS
sleep 1
adb shell input text test
sleep 1
adb shell input keyevent 4   # キーボードを閉じる (BACK)
sleep 1
dump_ui "02-typed.xml"
shot "02-typed.png"

POS=$(center_of artifacts/02-typed.xml "検索")
if [ -z "$POS" ]; then
  echo "::error::search button not found in UI hierarchy"
  cat artifacts/02-typed.xml || true
  exit 1
fi
adb shell input tap $POS

# 検索完了を待つ (最大90秒)。結果件数か失敗表示が出たら抜ける
OUTCOME="timeout"
for i in $(seq 1 9); do
  sleep 10
  dump_ui "03-search.xml"
  if grep -q "件 (タップで再生)" artifacts/03-search.xml; then OUTCOME="results"; break; fi
  if grep -q "検索に失敗" artifacts/03-search.xml; then OUTCOME="search-error"; break; fi
  echo "waiting for search... ($i)"
done
shot "03-search.png"
adb logcat -d > artifacts/logcat.txt 2>/dev/null || true

echo "=== search outcome: $OUTCOME ==="
grep -o 'text="[^"]*件 (タップで再生)"' artifacts/03-search.xml || true
grep -o 'text="検索に失敗[^"]*"' artifacts/03-search.xml || true

FAIL=0
if grep -qi "publicsuffixes" artifacts/03-search.xml artifacts/logcat.txt; then
  echo "::error::publicsuffixes error still present (0.1 bug not fixed)"
  FAIL=1
fi
if grep -q "FATAL EXCEPTION" artifacts/logcat.txt; then
  echo "::error::app crashed (FATAL EXCEPTION in logcat)"
  grep -A 20 "FATAL EXCEPTION" artifacts/logcat.txt | head -40
  FAIL=1
fi
if ! adb shell pidof "$PKG" >/dev/null 2>&1; then
  echo "::error::app process is not running after search"
  FAIL=1
fi
if [ "$OUTCOME" = "timeout" ]; then
  echo "::warning::search did not finish within 90s (outcome unknown)"
fi
echo "artifacts:"; ls -l artifacts/
exit $FAIL
