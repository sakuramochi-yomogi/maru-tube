# まるチューブ バージョン履歴

## 0.3 (2026-12-30) 診断強化+丸画面起動修正+再生停止対策

### 実機0.2.1の結果 (2026-12-30)
- 再生できたが途中で止まった (理由不明、エラー表示の有無も不明)。
- 丸画面はサブディスプレイに映らなかった。
- 要望: もっと診断情報を出せるように。

### 変更
- 診断ログ基盤 (`DiagLog`): 時刻付きイベントを直近200件リングバッファ+
  ファイル保存。記録対象はアプリ起動、検索開始/成功件数/失敗、動画情報取得
  (画質ラベル・ホスト名のみ。ストリームURL全体やトークンは記録しない)、
  プレイヤー prepared/buffering%/onInfo/onError/completion、再生・一時停止・
  シーク、surface生成/破棄、Activityライフサイクル、再生位置ハートビート
  (10秒ごと: 位置/長さ/buffering%)、丸画面起動の試行と結果、
  RoundActivity onCreate時のdisplayId・画面サイズ・density。
  メイン画面に「診断をコピー」ボタン (版・端末情報・直近ログ全文)。
  プレイヤーと丸画面にも小さな診断行 (タップでコピー)。
  エラー報告とクラッシュ記録にも直近診断ログを添付。
- 丸画面起動をまるチャーム実績パターンに変更: RoundActivityを
  `singleInstance` + `exported=true` + `showWhenLocked`/`turnScreenOn` +
  `configChanges`一式にし、起動時は `setLaunchDisplayId(2)` に加え
  `launchBounds=Rect(0,0,466,466)` と反射で `setLaunchWindowingMode(1)`、
  Intentに `NEW_TASK|CLEAR_TASK`。従来は単一タスクに引きずられて
  displayIdが無視されていた可能性が高い。起動前にdisplayId=2の有無と
  stateを診断ログとメイン画面ステータスに表示し、無い環境では理由を出して
  通常起動にフォールバック。プレイヤーも同パターンにし、丸画面から開いた
  ときは同じdisplayへ出す。
- 再生停止対策: `MediaPlayer.setWakeMode(PARTIAL_WAKE_LOCK)`
  (WAKE_LOCK権限追加、FLAG_KEEP_SCREEN_ON維持)。buffering%表示
  (「読み込み中… N%」)。停滞検知 (再生中なのに位置が10秒進まない) と
  onError時に自動復旧を最大2回試行: 1回目は同じURLで再prepareして
  同じ位置から、2回目は動画情報を取り直して新URLで再開。
  各段階を診断ログと画面表示に出し、駄目ならエラー表示 (コピー可能)。
- versionName 0.3 / versionCode 4。同じapplicationId・同じ署名鍵。
- 設計書で0.3予定だった720p分離型 (Media3移行) は後ろ倒し。
  本版は診断と安定化を優先した。

### 検証
- ローカルビルド成功、`apksigner verify` OK (証明書は0.2.1と同一)、
  `aapt2 dump badging` (versionCode 4 / versionName 0.3)、
  APK内リソース (publicsuffixes.gz等) 含有確認済み。
- CI拡張: 「診断をコピー」ボタンの存在確認と「丸画面で開く」タップ
  (エミュレータにdisplayId=2は無いのでフォールバック/通常起動を確認) を追加。
- エミュレータ run 52755193046 **成功** (commit 550ba7b): メイン画面に
  「診断をコピー」あり、丸画面ボタンでフォールバック通常起動し丸画面ホーム
  (音声検索+診断行 displayId=0) 表示、検索20件、1件目タップでプレイヤー到達、
  プロセス生存・FATALなし。再生自体はデータセンターIPのbot判定
  (SignInConfirmNotBotException) で動画情報取得段階で止まり、エラー表示と
  診断行の確認まで。停滞検知・自動復旧・丸画面実表示は実機確認が必要。

## 0.2.1 (2026-12-30) 再生クラッシュ修正版

### 実機0.2の結果 (2026-12-30)
- 検索までは行くが、再生しようとするとアプリが落ちる。
  エラーメッセージの出場所も分からない、との報告。

### 原因 (GitHub Actionsエミュレータで再現・特定)
- CIを「検索→1件目タップ→再生画面判定」まで拡張し、0.2 APKで実行
  (run 52750401058) したところクラッシュを再現。logcat:
  `PlayerActivity` 起動直後に `Ui.fullscreen` (Ui.kt:68) で
  `NullPointerException: DecorView.getWindowInsetsController() on a null object reference`。
- `setContentView` 前に `window.insetsController` を触ると DecorView 未生成で
  NPEになる。Kotlinの `?.` でも getter 自体が投げるため防げなかった。
  丸画面 (RoundActivity) も同じ順序で、開くと落ちる状態だった。

### 修正
- Player/Round両Activityで `Ui.fullscreen` を `setContentView` 後に移動。
  `Ui.fullscreen` 自体も例外を握って落とさないようにした。
- 未捕捉例外ハンドラ (`CrashLog`) を追加: クラッシュ内容 (例外チェーン+
  スタックトレース、アプリ版、画面名) をアプリ内ファイルに保存し、
  次回起動時にメイン画面上部へ「前回クラッシュしました」として
  選択・コピー可能な形で表示 (消去ボタン付き)。
- プレイヤーのエラー表示を不透明背景+前面化し、読み込み表示と重ならないように。
  MediaPlayerの開始例外・prepared時例外・エラーもエラー表示へ回す。
- versionName 0.2.1 / versionCode 3。同じapplicationId・同じ署名鍵
  (証明書SHA-256が0.2と同一、上書きインストール可能)。

### 検証
- ローカルビルド成功、`apksigner verify` OK、`aapt2 dump badging`
  (versionCode 3 / versionName 0.2.1)、APK内リソース含有確認済み。
- CI拡張 (検索→1件目タップ→再生画面判定) を0.2 APKで実行しクラッシュ再現
  (run 52750401058 失敗、logcatで上記NPEを特定)。
- 0.2.1で再実行: run 52751464802 はクラッシュ解消を確認したが、
  immersive確認ダイアログ (Viewing full screen / Got it) がUI判定を塞いで失敗。
  CI側でダイアログ抑止+自動で閉じる処理を追加。
- run 52752538906 **成功** (commit 86ecad6): 検索→1件目タップ→プレイヤー画面到達、
  プロセス生存、FATAL EXCEPTIONなし。ただし再生自体はエミュレータの
  データセンターIPがbot判定 (`SignInConfirmNotBotException`) に引っかかり、
  「再生できませんでした+理由+エラーをコピー/もう一度/戻る」のエラー表示までを確認。
  実際に映像が流れるかは実機 (通常回線) での確認が必要。

## 0.2 (2026-12-30) バグ修正版

### 実機0.1の結果 (2026-12-30)
- メイン画面の表示・検索入力はOK。ただし検索で
  「Unable to load publicsuffixes.gz resource from the classpath. [IllegalStateException]」。
- 原因: 手動ビルドが依存JAR内の非クラスリソースをAPKに入れていなかった。
  OkHttpの `publicsuffixes.gz` が無く、通信前のドメイン判定で落ちていた。
  Rhinoの `Messages*.properties`、protobufの `.proto`、`kotlin_builtins`、
  `META-INF/services/*` 等も同様に欠けていた。

### 修正
- `build-manual.sh`: 依存JAR内の非クラスリソースをAPKへ同梱
  (MANIFEST・署名ファイル・mavenメタデータは除外)。同梱36件、
  `publicsuffixes.gz` 含有をビルド時assertと `unzip -l` で確認。
- エラー表示のコピペ対応 (全画面: メイン/丸/プレイヤー):
  エラーテキストを選択可能にし、「エラーをコピー」ボタンを追加。
  コピー内容はアプリ版・Extractor版・displayId・画面サイズ・発生操作・
  例外の種類とメッセージ (causeチェーン含む)。診断表示も選択可能にした。
- GitHub Actionsエミュレータテストを追加
  (`.github/workflows/emulator-test.yml` + `ci/emulator-test.sh`)。
  push時にAPI 34エミュレータへ最新APKを入れて起動→検索まで自動操作し、
  スクリーンショット・UI階層・logcatをartifact保存。
  `publicsuffixes` エラーやクラッシュがあれば失敗判定。
- versionName 0.2 / versionCode 2。同じapplicationId・同じ署名鍵
  (証明書SHA-256が0.1と同一なのを確認、上書きインストール可能)。

### 検証
- ローカルビルド成功、`apksigner verify` OK、`aapt2 dump badging`
  (versionCode 2 / versionName 0.2)、APK内リソース含有確認済み。
- エミュレータテスト: GitHub Actions run 52748023253 (commit fa4a7ab) 成功。
  API 34エミュレータで起動→「test」検索→**20件の検索結果表示とサムネイル取得を確認**
  (スクリーンショット・UI階層・logcatをartifact保存、1,407,095 bytes)。
  `publicsuffixes` エラーなし、FATAL EXCEPTIONなし。bot判定にも引っかからなかった。
  再生・丸画面・音声検索はエミュレータ未確認 (実機待ち)。

## 0.1 (2026-12-30) 試作

設計書 (`../DESIGN.md`) §5 の 0.1 範囲。検索→再生の最短経路。

### 内容
- 新規アプリ `jp.maruclaude.marutube`、専用署名鍵を新規作成 (全版共通、配布物には含めない)
- NewPipeExtractor v0.27.2 (JitPack、最新安定版) + OkHttp Downloader自前実装、
  `NewPipe.init(downloader, Localization("ja","JP"), ContentCountry("JP"))`。
  Extractorの型は `YouTubeRepository` 内に閉じ、UIには自前データ型だけ渡す。
- メイン画面: キーワード検索 / 結果リスト / URL貼り付け / 共有・リンク受付 /
  「丸画面で開く」(`launchDisplayId=2`、失敗時フォールバック+理由表示)
- 丸画面: 音声検索 (権限処理含む) / 検索結果カルーセル (円形サムネイル、上下フリック、
  中央タップ再生、安全域内に文字・ボタン)
- プレイヤー: 一体型ストリーム (MP4優先・360p目安) を MediaPlayer+SurfaceView で
  フィット表示。中央タップ再生/停止、左右ダブルタップ±10秒、縁アーク表示+アークドラッグシーク。
  ライブはHLSフォールバック試行。音量キーは横取りしない。
- エラー表示 (理由+例外種別+再試行)、診断表示 (版/Extractor版/displayId/画面サイズ)
- GPL-3.0: `LICENSE` と README に明記

### ビルド環境の注意
- 手動ビルド (aapt2/kotlinc/d8/apksigner)。Extractor v0.27.2 が Kotlin 2.5 製のため
  kotlinc 2.5.0 を新規取得して使用 (既存の2.0.21/2.2.20ではコンパイル不可)。
  build-tools 37.0.0 も新規取得。d8のKotlinメタデータ警告は実行に影響なし。

### 検証済み
- APKビルド成功。`apksigner verify` OK (v3署名、CN=MaruTube)。
- `aapt2 dump badging`: package `jp.maruclaude.marutube`、versionCode 1 / versionName 0.1、
  minSdk 33 / targetSdk 35、ラベル「まるチューブ」。
- APK内 classes.dex にアプリ全Activity・Extractor・OkHttp・jsoup・Rhino・nanojson・
  protobuf の含有を確認。

### 未確認 (実機・ネットワーク)
- **JVM単体テストで現在のYouTubeへの検索/ストリーム取得は確認できていない。**
  開発環境の通信制限 (プロキシが youtube.com への直接接続を拒否:
  "Other TCP connections is turned off") により、Extractorの検索リクエスト
  (`youtube.com/sw.js_data` 等) と動画情報取得 (`youtubei/v1/visitor_id`) が
  どちらも接続段階で失敗した。Extractor自体の動作不良ではなく環境側の制限と判断。
  実機 (通常回線) での確認が必要。
- 実機未確認: 閉じた状態での丸画面表示・音声検索・カルーセル操作・再生・
  アークシーク・共有リンク受付・発熱/電池。
