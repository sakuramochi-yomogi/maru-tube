#!/usr/bin/env bash
# GitHub Actions エミュレータ上でのスモークテスト。
# 最新APKをインストールし、メイン画面起動→診断コピー確認→丸画面ボタン
# (エミュレータにdisplayId=2は無いのでフォールバック確認)→検索("test")→
# 1件目タップ→再生画面到達までを自動操作する (0.3で診断/丸画面フェーズ追加)。
# 0.4では診断ログ (logcatのMaruTubeDiag) にストリーム在庫が出るかも確認する。
# 0.9では起動ログの版表示がAPKの版と一致するかと、MediaSessionが
# dumpsys media_session に出るかも確認する。
# 判定: publicsuffixes エラー / FATAL EXCEPTION / プロセス死亡 /
#       再生画面に到達しない場合は失敗。
# YouTube側要因 (bot判定等) の検索・再生失敗は、エラー表示が正しく
# 出ていれば内容を表示した上で失敗にはしない
# (エミュレータはデータセンターIPのため弾かれる可能性がある)。
set -u
mkdir -p artifacts
PKG="jp.maruclaude.marutube"
APK=$(ls releases/maru-tube-*.apk | sort -V | tail -n 1)
echo "Testing APK: $APK"

# 0.9.1: 丸画面履歴タップ無反応の再発防止 (静的チェック)。
# 続き位置ラムダがトレーリングラムダで onSelect に誤束縛されると
# タップしても再生しない。履歴は resumeFor 名前付き、選択専用は
# showCarouselSelect 経由であることをソースで確認する
# (エミュレータは履歴が空になりやすく実タップ検証が不安定なため)。
ROUND_KT="app/src/main/java/jp/maruclaude/marutube/RoundActivity.kt"
if [ -f "$ROUND_KT" ]; then
  if grep -q "resumeFor = { item ->" "$ROUND_KT" && \
     grep -q "showCarouselSelect(items, queueName = \"登録チャンネル\")" "$ROUND_KT"; then
    echo "history carousel resumeFor wiring OK (static check)"
  else
    echo "::error::history carousel resumeFor wiring check failed"
    exit 1
  fi
  # 0.9.2: 連携autoplayで「検索中」画面のまま再生すると、プレイヤーから
  # 戻ったときに古い検索中画面が残る。再発防止として、autoplay再生前に
  # 戻り先カルーセルを用意していることをソースで確認する
  # (エミュレータでは連携Intent経路の実操作が不安定なため)。
  if grep -q "戻り先カルーセル用意済み" "$ROUND_KT" && \
     grep -q "showCarousel(items, audioOnly = mode == \"music\")" "$ROUND_KT"; then
    echo "autoplay return carousel wiring OK (static check)"
  else
    echo "::error::autoplay return carousel wiring check failed"
    exit 1
  fi
  # 0.9.3: タスク復元で古い起動Intentが再生され、突然音楽が鳴る問題の
  # 再発防止。明示操作の新しさ判定・復元時は一時停止で開くこと・
  # 復元時に連携検索を再実行しないことをソースで確認する
  # (エミュレータではタスク復元の再現が不安定なため)。
  PLAYER_KT="app/src/main/java/jp/maruclaude/marutube/PlayerActivity.kt"
  if grep -q "開始経路=" "$PLAYER_KT" && \
     grep -q "isFreshExplicit" "$PLAYER_KT" && \
     grep -q "復元のため連携検索は再実行しない" "$ROUND_KT"; then
    echo "restore no-autoplay wiring OK (static check)"
  else
    echo "::error::restore no-autoplay wiring check failed"
    exit 1
  fi
  # 0.9.4: 動画タブが無いチャンネル (アーティスト/トピック系) の代替取得と、
  # チャンネル単位の連続再生入口の再発防止をソースで確認する
  # (エミュレータではYouTube側判定で実チャンネル取得が不安定なため)。
  REPO_KT="app/src/main/java/jp/maruclaude/marutube/YouTubeRepository.kt"
  MAIN_KT="app/src/main/java/jp/maruclaude/marutube/MainActivity.kt"
  if grep -q "アップロード再生リスト" "$REPO_KT" && \
     grep -q "タブ一覧=\[" "$REPO_KT" && \
     grep -q "allChannelVideos" "$REPO_KT" && \
     grep -q "このチャンネルを再生" "$MAIN_KT" && \
     grep -q "このチャンネルを再生" "$ROUND_KT" && \
     grep -q "showChannelActions" "$ROUND_KT"; then
    echo "channel fallback and per-channel play wiring OK (static check)"
  else
    echo "::error::channel fallback and per-channel play wiring check failed"
    exit 1
  fi
  # 0.9.5: メイン/丸の再生中表示と停止の連動、丸画面の文字縮小の
  # 再発防止をソースで確認する (エミュレータでは丸画面が無いため)。
  if grep -q "nowPlaying" "$PLAYER_KT" && \
     grep -q "stopFromBar" "$PLAYER_KT" && \
     grep -q "refreshNowPlayingBar" "$MAIN_KT" && \
     grep -q "refreshNowPlayingStrip" "$ROUND_KT"; then
    echo "now-playing sync wiring OK (static check)"
  else
    echo "::error::now-playing sync wiring check failed"
    exit 1
  fi
  # 0.9.7: 再生中表示の「開く」で再生が止まる不具合の再発防止。
  # 明示タップ時に移行準備 (prepareContinueOpen) をしてから開くことと、
  # 開く前に再生中だった印 (EXTRA_PLAY_ON_OPEN) を渡すことを確認する
  # (エミュレータでは丸画面・裏再生の再現が不安定なため)。
  if grep -q "prepareContinueOpen" "$PLAYER_KT" && \
     grep -q "explicitOpen = true" "$ROUND_KT" && \
     grep -q "explicitOpen = true" "$MAIN_KT" && \
     grep -q "putExtra(EXTRA_PLAY_ON_OPEN, wasPlaying)" "$PLAYER_KT"; then
    echo "open-now-playing continue wiring OK (static check)"
  else
    echo "::error::open-now-playing continue wiring check failed"
    exit 1
  fi
  # 0.9.8: 「開く」で既存タスクを前面へ出すことと診断短縮を確認する。
  if grep -q "FLAG_ACTIVITY_REORDER_TO_FRONT" "$PLAYER_KT" && \
     grep -q "bringPlayerTaskToFront" "$PLAYER_KT" && \
     grep -q "shouldAcceptOpen" "$ROUND_KT" && \
     grep -q "MAX_LINES = 90" app/src/main/java/jp/maruclaude/marutube/DiagLog.kt; then
    echo "open-to-front and short diag wiring OK (static check)"
  else
    echo "::error::open-to-front and short diag wiring check failed"
    exit 1
  fi
  # 0.9.6: 丸画面プレイヤーの操作ラベル (Toast巨大化対策) を確認する。
  if grep -q "showPlayerMessage" "$PLAYER_KT" && \
     grep -q "statusLabel" "$PLAYER_KT" && \
     grep -q "シャッフルON" "$PLAYER_KT"; then
    echo "round player status label wiring OK (static check)"
  else
    echo "::error::round player status label wiring check failed"
    exit 1
  fi
fi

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

# 検索結果リスト1件目のタップ座標 (ListView上端+少し下)
first_result_pos() {
  python3 - "$1" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node[^>]*>", xml):
    cls = re.search(r'class="([^"]*)"', node)
    bounds = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
    if cls and cls.group(1) == "android.widget.ListView" and bounds:
        x1, y1, x2, y2 = map(int, bounds.groups())
        print(f"{(x1 + x2) // 2} {y1 + min(120, max(40, (y2 - y1) // 10))}")
        break
PY
}
# プレイヤー画面の状態をUI階層から判定: playing:<時刻> / player-error /
# loading / player (到達したが時刻なし) / other
player_state() {
  python3 - "$1" <<'PY'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
texts = re.findall(r'text="([^"]*)"', xml)
joined = "\n".join(texts)
if "再生できませんでした" in joined:
    print("player-error")
    sys.exit()
for t in texts:
    m = re.fullmatch(r"(\d+:\d+(?::\d+)?) / (.+)", t.strip())
    if m:
        print(f"playing:{m.group(1)}")
        sys.exit()
if "読み込み中" in joined:
    print("loading")
elif "戻る" in joined:
    print("player")
else:
    print("other")
PY
}

# System UI等の「isn't responding」ダイアログが出ていたら Wait を押して閉じる
# (0.4.1のCI run 52763044842 はこのダイアログで検索欄が見つからず失敗した)
dismiss_anr() {
  if grep -q "isn't responding" "$1" 2>/dev/null; then
    # WaitだとランチャーがANRのまま再表示されることがある (0.6.3 run
    # 52861140107)。Close appでランチャー側を終了させる方が確実。
    CLOSE_POS=$(center_of "$1" "Close app")
    if [ -n "$CLOSE_POS" ]; then
      echo "dismissing ANR dialog (Close app) at $CLOSE_POS"
      adb shell input tap $CLOSE_POS
      sleep 5
      return 0
    fi
    WAIT_POS=$(center_of "$1" "Wait")
    if [ -n "$WAIT_POS" ]; then
      echo "dismissing ANR dialog (Wait) at $WAIT_POS"
      adb shell input tap $WAIT_POS
      sleep 5
      return 0
    fi
  fi
  return 1
}

adb wait-for-device
adb shell settings put global window_animation_scale 0 || true
# 全画面 (immersive) 初回確認ダイアログ "Viewing full screen / Got it" を抑止
adb shell settings put secure immersive_mode_confirmations confirmed || true
# Pixel Launcher等のANRダイアログ自体を出さない (0.6.3 run 52861140107で
# ダイアログが居座ってメイン画面判定に失敗したため)
adb shell settings put global hide_error_dialogs 1 || true
adb install -r "$APK" || { echo "::error::APK install failed"; exit 1; }
adb logcat -c || true
adb shell am start -n "$PKG/.MainActivity"
sleep 5
shot "01-launch.png"
dump_ui "01-launch.xml"
# Pixel Launcher等のANRダイアログでアプリが前面に来ないことがあるため、
# 診断ボタンが見えるまでANRを閉じて再起動を最大3回試す (0.5.1 CIで発生)
for i in 1 2 3 4 5; do
  if grep -q "診断をコピー" artifacts/01-launch.xml; then break; fi
  echo "main screen not visible yet (attempt $i), dismissing ANR and relaunching"
  dismiss_anr artifacts/01-launch.xml || true
  adb shell am start -n "$PKG/.MainActivity"
  sleep 5
  shot "01-launch.png"
  dump_ui "01-launch.xml"
done

# --- 診断/丸画面フェーズ (0.3) ---
DIAG_OK=0
if grep -q "診断をコピー" artifacts/01-launch.xml; then DIAG_OK=1; fi
echo "diagnostics copy button present: $DIAG_OK"

# --- 0.5/0.6 UI存在確認: 履歴/再生リストは常時表示、画質等は設定折りたたみ内 ---
UI05_OK=1
for label in "履歴・続きから" "再生リスト" "⚙ 設定" "登録"; do
  if grep -q "$label" artifacts/01-launch.xml; then
    echo "main UI present: $label"
  else
    echo "::error::main UI missing: $label"
    UI05_OK=0
  fi
done
# 設定を開いて画質・音声継続・通知導線を確認し、閉じて戻す (0.6)
SETTINGS_POS=$(center_of artifacts/01-launch.xml "⚙ 設定")
if [ -n "$SETTINGS_POS" ]; then
  # タップが効かないことがある (0.6.2 run 52851622536) ため、
  # 設定の中身が見えるまで最大3回タップし直す
  for i in 1 2 3; do
    adb shell input tap $SETTINGS_POS
    sleep 3
    dump_ui "01e-settings.xml"
    if grep -q "画質:" artifacts/01e-settings.xml; then break; fi
    echo "settings not opened yet (try $i), retapping"
    SETTINGS_POS=$(center_of artifacts/01e-settings.xml "⚙ 設定")
    [ -n "$SETTINGS_POS" ] || break
  done
  shot "01e-settings.png"
  for label in "画質:" "音声のみ" "画面OFFでも音声継続"; do
    if grep -q "$label" artifacts/01e-settings.xml; then
      echo "settings UI present: $label"
    else
      echo "::error::settings UI missing: $label"
      UI05_OK=0
    fi
  done
  CLOSE_POS=$(center_of artifacts/01e-settings.xml "⚙ 設定を閉じる")
  if [ -n "$CLOSE_POS" ]; then
    adb shell input tap $CLOSE_POS
    sleep 2
    dump_ui "01-launch.xml"
  fi
else
  echo "::error::settings toggle not found"
  UI05_OK=0
fi
# 履歴画面を開いて確認して戻る
HIST_POS=$(center_of artifacts/01-launch.xml "履歴・続きから")
if [ -n "$HIST_POS" ]; then
  adb shell input tap $HIST_POS
  sleep 3
  dump_ui "01d-history.xml"
  shot "01d-history.png"
  grep -o 'text="履歴[^"]*"' artifacts/01d-history.xml | head -3 || true
fi

# 再生リスト画面を開いてシャッフル/リピート切替の表示を確認 (0.6.1)
LIST_POS=$(center_of artifacts/01-launch.xml "再生リスト")
if [ -n "$LIST_POS" ]; then
  # 設定変更でActivityが再生成されタップが消えることがある (0.7 run
  # 52868992133) ため、シャッフル表示が出るまで最大3回タップし直す
  for i in 1 2 3; do
    adb shell input tap $LIST_POS
    sleep 3
    dump_ui "01f-playlists.xml"
    if grep -q "シャッフル" artifacts/01f-playlists.xml; then break; fi
    echo "playlist screen not opened yet (try $i), retapping"
    LIST_POS=$(center_of artifacts/01f-playlists.xml "再生リスト")
    [ -n "$LIST_POS" ] || break
  done
  shot "01f-playlists.png"
  for label in "シャッフル" "リピート"; do
    if grep -q "$label" artifacts/01f-playlists.xml; then
      echo "playlist mode UI present: $label"
    else
      echo "::error::playlist mode UI missing: $label"
      UI05_OK=0
    fi
  done
else
  echo "::error::playlist button not found"
  UI05_OK=0
fi

# 登録チャンネル画面と検索履歴画面の表示確認 (0.7)
CHAN_POS=$(center_of artifacts/01f-playlists.xml "登録")
if [ -n "$CHAN_POS" ]; then
  adb shell input tap $CHAN_POS
  sleep 3
  dump_ui "01g-channels.xml"
  shot "01g-channels.png"
  if grep -q "登録チャンネル" artifacts/01g-channels.xml; then
    echo "channel subscriptions UI present"
  else
    echo "::error::channel subscriptions UI missing"
    UI05_OK=0
  fi
else
  echo "::error::channel subscriptions button not found"
  UI05_OK=0
fi
# 検索履歴ボタン (content-desc=検索履歴) を押して履歴画面を確認
HISTORY_BTN_POS=$(python3 - artifacts/01g-channels.xml <<'PYEOF'
import re, sys
xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for node in re.findall(r"<node[^>]*>", xml):
    if 'content-desc="検索履歴"' in node:
        m = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node)
        if m:
            x1, y1, x2, y2 = map(int, m.groups())
            print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
        break
PYEOF
)
if [ -n "$HISTORY_BTN_POS" ]; then
  adb shell input tap $HISTORY_BTN_POS
  sleep 3
  dump_ui "01h-search-history.xml"
  shot "01h-search-history.png"
  if grep -q "検索履歴" artifacts/01h-search-history.xml; then
    echo "search history UI present"
  else
    echo "::error::search history UI missing"
    UI05_OK=0
  fi
else
  echo "::error::search history button not found"
  UI05_OK=0
fi

ROUND_OUTCOME="not-tried"
POS=$(center_of artifacts/01-launch.xml "● 丸画面で開く")
if [ -z "$POS" ]; then
  echo "::error::round button not found in UI hierarchy"
  ROUND_OUTCOME="no-button"
else
  echo "tapping round button at $POS"
  adb shell input tap $POS
  sleep 6
  dump_ui "01b-round.xml"
  shot "01b-round.png"
  # immersive確認ダイアログが出ていたら閉じる
  GOTIT=$(center_of artifacts/01b-round.xml "Got it")
  if [ -n "$GOTIT" ]; then
    adb shell input tap $GOTIT
    sleep 2
    dump_ui "01b-round.xml"
    shot "01b-round.png"
  fi
  if grep -q "見つからないため通常起動" artifacts/01b-round.xml; then
    ROUND_OUTCOME="fallback-status"
  elif grep -q "音声検索" artifacts/01b-round.xml; then
    ROUND_OUTCOME="round-opened"
  elif grep -q "丸画面へ起動を投げました" artifacts/01b-round.xml; then
    ROUND_OUTCOME="launched-status"
  else
    ROUND_OUTCOME="unknown"
  fi
  echo "=== round outcome: $ROUND_OUTCOME ==="
  grep -o 'text="[^"]*"' artifacts/01b-round.xml | head -20 || true
  # ANRダイアログ等で判定できなかった場合は閉じて一度だけ再試行
  if [ "$ROUND_OUTCOME" = "unknown" ]; then
    dismiss_anr artifacts/01b-round.xml || true
    adb shell am start -n "$PKG/.MainActivity"
    sleep 4
    dump_ui "01c-main.xml"
    POS2=$(center_of artifacts/01c-main.xml "● 丸画面で開く")
    if [ -n "$POS2" ]; then
      echo "retrying round button at $POS2"
      adb shell input tap $POS2
      sleep 6
      dump_ui "01b-round.xml"
      shot "01b-round.png"
      if grep -q "見つからないため通常起動" artifacts/01b-round.xml; then
        ROUND_OUTCOME="fallback-status"
      elif grep -q "音声検索" artifacts/01b-round.xml; then
        ROUND_OUTCOME="round-opened"
      elif grep -q "丸画面へ起動を投げました" artifacts/01b-round.xml; then
        ROUND_OUTCOME="launched-status"
      fi
      echo "=== round outcome after retry: $ROUND_OUTCOME ==="
    fi
  fi
  # メイン画面へ戻して検索フェーズへ
  adb shell input keyevent 4
  sleep 2
  adb shell am start -n "$PKG/.MainActivity"
  sleep 4
  dump_ui "01c-main.xml"
  if dismiss_anr artifacts/01c-main.xml; then
    adb shell am start -n "$PKG/.MainActivity"
    sleep 4
    dump_ui "01c-main.xml"
  fi
  shot "01c-main.png"
fi

# 検索欄 (最初のEditText) をタップして "test" を入力
# ANRダイアログ等で見つからない場合は閉じて数回リトライする
POS=""
for i in 1 2 3 4 5; do
  POS=$(center_of artifacts/01c-main.xml "android.widget.EditText")
  if [ -n "$POS" ]; then break; fi
  echo "search input not found (try $i), checking for ANR dialog"
  # Pixel Launcher ANRが前面に居座ることがある (0.6.2 run 52850568617)。
  # Waitで閉じてからアプリを再起動し、診断ボタンが見えるまで繰り返す。
  dismiss_anr artifacts/01c-main.xml || true
  adb shell am start -n "$PKG/.MainActivity"
  sleep 5
  dump_ui "01c-main.xml"
  if grep -q "診断をコピー" artifacts/01c-main.xml; then
    DIAG_OK=1
  fi
done
POS=$(center_of artifacts/01c-main.xml "android.widget.EditText")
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
adb logcat -d > artifacts/logcat-search.txt 2>/dev/null || true

echo "=== search outcome: $OUTCOME ==="
# 0.6: 追加読み込みUI (もっと見る) が出ていれば記録する (次ページ有無はYouTube側依存のため警告のみ)
if grep -q "もっと見る" artifacts/03-search.xml; then
  echo "load-more UI present (もっと見る)"
else
  echo "::warning::load-more UI not shown (no next page or search failed)"
fi
grep -o 'text="[^"]*件 (タップで再生)"' artifacts/03-search.xml || true
grep -o 'text="検索に失敗[^"]*"' artifacts/03-search.xml || true

# --- 再生フェーズ: 検索結果1件目をタップして再生画面を待つ (最大90秒) ---
PLAY_OUTCOME="skipped"
PLAY_TIME=""
if [ "$OUTCOME" = "results" ]; then
  POS=$(first_result_pos artifacts/03-search.xml)
  if [ -z "$POS" ]; then
    echo "::error::result list not found in UI hierarchy"
    PLAY_OUTCOME="no-list"
  else
    echo "tapping first result at $POS"
    adb shell input tap $POS
    PLAY_OUTCOME="timeout"
    for i in $(seq 1 9); do
      sleep 10
      dump_ui "04-player.xml"
      # immersive確認ダイアログが出ていたら閉じる
      GOTIT=$(center_of artifacts/04-player.xml "Got it")
      if [ -n "$GOTIT" ]; then
        echo "dismissing immersive dialog at $GOTIT"
        adb shell input tap $GOTIT
        sleep 2
        dump_ui "04-player.xml"
      fi
      STATE=$(player_state artifacts/04-player.xml)
      echo "waiting for playback... ($i) state=$STATE"
      case "$STATE" in
        playing:*)
          PLAY_TIME="${STATE#playing:}"
          if [ "$PLAY_TIME" != "0:00" ]; then PLAY_OUTCOME="playing"; break; fi
          PLAY_OUTCOME="playing-zero"
          ;;
        player-error) PLAY_OUTCOME="player-error"; break ;;
        loading) PLAY_OUTCOME="loading" ;;
        player) PLAY_OUTCOME="player" ;;
        other)
          if ! adb shell pidof "$PKG" >/dev/null 2>&1; then
            PLAY_OUTCOME="crashed"; break
          fi
          ;;
      esac
    done
    shot "04-player.png"
    # 時刻が進むかもう一度見る
    sleep 6
    dump_ui "05-player.xml"
    shot "05-player.png"
    echo "player state after +6s: $(player_state artifacts/05-player.xml)"
  fi
fi
# MediaSessionのdumpsysは、履歴フェーズでプレイヤーを閉じる前に取る
# (閉じるとセッションも破棄されるのが正しい挙動のため、0.9)
adb shell dumpsys media_session > artifacts/media-session.txt 2>/dev/null || true

# --- 0.9: 履歴タップ→続きから再生の確認 ---
# 再生フェーズで動画情報まで取れていれば履歴に1件入っているはず。
# bot判定等で履歴が空なら警告のみ (YouTube側要因と切り分けられないため)。
HISTORY_OUTCOME="skipped"
if [ "$PLAY_OUTCOME" != "skipped" ]; then
  adb shell input keyevent 4
  sleep 2
  adb shell am start -n "$PKG/.MainActivity"
  sleep 4
  dump_ui "06-main.xml"
  dismiss_anr artifacts/06-main.xml || true
  HIST_POS=$(center_of artifacts/06-main.xml "履歴・続きから")
  if [ -n "$HIST_POS" ]; then
    adb shell input tap $HIST_POS
    sleep 3
    dump_ui "06-history.xml"
    shot "06-history.png"
    if grep -q "履歴 0件\|履歴はまだありません" artifacts/06-history.xml; then
      HISTORY_OUTCOME="empty"
      echo "::warning::history is empty (video info may have been blocked)"
    else
      POS=$(first_result_pos artifacts/06-history.xml)
      if [ -n "$POS" ]; then
        echo "tapping first history item at $POS"
        adb shell input tap $POS
        HISTORY_OUTCOME="timeout"
        for i in $(seq 1 6); do
          sleep 10
          dump_ui "06-history-player.xml"
          STATE=$(player_state artifacts/06-history-player.xml)
          echo "waiting for history playback... ($i) state=$STATE"
          case "$STATE" in
            playing:*) HISTORY_OUTCOME="playing"; break ;;
            player-error) HISTORY_OUTCOME="player-error"; break ;;
            loading|player) HISTORY_OUTCOME="player-reached" ;;
          esac
        done
        shot "06-history-player.png"
      fi
    fi
  else
    echo "::warning::history button not found after playback phase"
  fi
fi
echo "=== history outcome: $HISTORY_OUTCOME ==="

adb logcat -d > artifacts/logcat.txt 2>/dev/null || true
grep "MaruTubeDiag" artifacts/logcat.txt > artifacts/diag-logcat.txt 2>/dev/null || true

# --- 0.9: 版表示 (実バージョン) とMediaSessionの確認 ---
APK_VERSION=$(basename "$APK" | sed -E 's/maru-tube-(.*)\.apk/\1/')
echo "APK version: $APK_VERSION"
VERSION_OK=0
if grep -q "起動 v$APK_VERSION" artifacts/diag-logcat.txt; then VERSION_OK=1; fi
echo "startup log version matches APK: $VERSION_OK"
grep -o "起動 v[^ ]*" artifacts/diag-logcat.txt | head -1 || true
# プレイヤー画面に到達していればMediaSessionが作られているはず。
# dumpsys media_session に自パッケージのセッションが出るか見る。
MEDIA_SESSION_OK=0
if grep -q "$PKG" artifacts/media-session.txt; then MEDIA_SESSION_OK=1; fi
echo "media session present in dumpsys: $MEDIA_SESSION_OK"
grep -i -A3 -B3 "$PKG" artifacts/media-session.txt | head -30 || true
echo "=== stream inventory in diagnostics ==="
grep -E "ストリーム在庫|在庫\[|選択方式=" artifacts/diag-logcat.txt || echo "(no stream inventory log)"
echo "=== playback outcome: $PLAY_OUTCOME (time=$PLAY_TIME) ==="
grep -o 'text="[^"]*"' artifacts/04-player.xml 2>/dev/null | head -20 || true
# 0.6.2: プレイヤー下部コントロールバー (音声のみ/画質/シャッフル/シークバー) の存在確認
PLAYER_UI_OK=1
for label in "音声のみ" "画質:" "シャッフル" "チャンネル登録" "android.widget.SeekBar"; do
  if grep -q "$label" artifacts/04-player.xml artifacts/05-player.xml 2>/dev/null; then
    echo "player controls present: $label"
  else
    echo "player controls missing: $label"
    PLAYER_UI_OK=0
  fi
done

FAIL=0
if [ "$DIAG_OK" != "1" ]; then
  echo "::error::diagnostics copy button (診断をコピー) not found on main screen"
  FAIL=1
fi
if [ "${UI05_OK:-0}" != "1" ]; then
  echo "::error::0.5 UI (履歴/再生リスト/画質) missing on main screen"
  FAIL=1
fi
if [ "${VERSION_OK:-0}" != "1" ]; then
  echo "::error::startup log version does not match APK version $APK_VERSION"
  FAIL=1
fi
if [ "$PLAY_OUTCOME" != "skipped" ] && [ "${MEDIA_SESSION_OK:-0}" != "1" ]; then
  echo "::error::media session not found in dumpsys media_session"
  FAIL=1
fi
if [ "$PLAY_OUTCOME" != "skipped" ] && [ "${PLAYER_UI_OK:-0}" != "1" ]; then
  echo "::error::player controls (音声のみ/画質/シャッフル/SeekBar) missing"
  FAIL=1
fi
if [ "$HISTORY_OUTCOME" != "skipped" ] && [ "$HISTORY_OUTCOME" != "empty" ]; then
  if grep -q "続きから再生" artifacts/diag-logcat.txt; then
    echo "history tap reached player (続きから再生 log confirmed)"
  else
    echo "::error::history tap did not reach player (no 続きから再生 in diag log)"
    FAIL=1
  fi
  case "$HISTORY_OUTCOME" in
    playing) echo "history playback confirmed" ;;
    *) echo "::warning::history playback outcome=$HISTORY_OUTCOME (may be emulator/YouTube-side factor)" ;;
  esac
fi
case "$ROUND_OUTCOME" in
  fallback-status|round-opened|launched-status)
    echo "round button outcome OK: $ROUND_OUTCOME" ;;
  *)
    echo "::error::round button did not reach fallback/round state: $ROUND_OUTCOME"
    FAIL=1 ;;
esac
if grep -qi "publicsuffixes" artifacts/03-search.xml artifacts/logcat.txt; then
  echo "::error::publicsuffixes error still present (0.1 bug not fixed)"
  FAIL=1
fi
# FATALは自アプリのプロセスのものだけ失敗にする (エミュレータ同梱アプリの
# クラッシュ、例: GmailのFATALで0.4.1 run 52764103132 が落ちたため)
if grep -A 1 "FATAL EXCEPTION" artifacts/logcat.txt | grep -q "Process: $PKG"; then
  echo "::error::app crashed (FATAL EXCEPTION in logcat)"
  grep -A 20 "FATAL EXCEPTION" artifacts/logcat.txt | head -40
  FAIL=1
elif grep -q "FATAL EXCEPTION" artifacts/logcat.txt; then
  echo "::warning::FATAL EXCEPTION in another process (not $PKG), ignored:"
  grep -A 1 "FATAL EXCEPTION" artifacts/logcat.txt | grep "Process:" | sort -u || true
fi
if ! adb shell pidof "$PKG" >/dev/null 2>&1; then
  echo "::error::app process is not running after playback phase"
  FAIL=1
fi
if [ "$OUTCOME" = "timeout" ]; then
  echo "::warning::search did not finish within 90s (outcome unknown)"
fi
# 動画情報取得まで進んだ場合は、在庫ログが必ず出ているはず。
# bot判定等で情報取得前に止まった場合は警告のみ (実機/通常回線で確認)。
if grep -q "ストリーム在庫" artifacts/diag-logcat.txt 2>/dev/null; then
  echo "stream inventory log confirmed"
elif [ "$PLAY_OUTCOME" = "playing" ] || [ "$PLAY_OUTCOME" = "playing-zero" ] || \
     grep -q "選択方式=" artifacts/diag-logcat.txt 2>/dev/null; then
  echo "::error::stream inventory log missing although video info was loaded"
  FAIL=1
else
  echo "::warning::stream inventory log not reached (video info may have been blocked)"
fi
case "$PLAY_OUTCOME" in
  playing)
    echo "playback confirmed: time label reached $PLAY_TIME" ;;
  playing-zero)
    echo "::warning::player reached and time label shown but stayed 0:00 (buffering?)" ;;
  player-error)
    echo "::warning::player showed error screen (see 04-player.xml; may be emulator/YouTube-side factor)" ;;
  skipped)
    echo "::warning::playback phase skipped (search outcome=$OUTCOME)" ;;
  *)
    echo "::error::playback did not reach playing/error state: $PLAY_OUTCOME"
    FAIL=1 ;;
esac
echo "artifacts:"; ls -l artifacts/
exit $FAIL
