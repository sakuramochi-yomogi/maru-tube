# まるチューブ (MaruTube)

Libero Flip の丸いサブディスプレイ (466x466) 向け YouTube ビューア。
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) を部品として使い、
画面と再生は自前実装。Googleアカウント・APIキー不要。

- applicationId: `jp.maruclaude.marutube`
- 現在の版: 0.3 (診断強化+丸画面起動修正+再生停止対策)
- minSdk 33 / target・compileSdk 35 / Kotlin / Java 17

## できること (0.1〜)

- メイン画面: キーワード検索、検索結果リスト、URL貼り付け再生、
  共有・リンク受付 (`youtube.com/watch`, `youtu.be`, `/shorts/`, ACTION_SEND)、
  「丸画面で開く」ボタン (まるチャーム実績パターン: singleInstance +
  launchDisplayId=2 + 466x466 bounds + 全画面モード。displayId=2が無い環境では
  理由を表示して通常起動にフォールバック)、「診断をコピー」ボタン
  (版・端末情報・直近200件の診断ログ全文)
- 丸画面: 音声検索 (SpeechRecognizer)、検索結果カルーセル
  (中央1件大きく円形サムネイル+上下に前後候補、上下フリック/タップで送る、中央タップで再生)
- プレイヤー: 一体型 (プログレッシブ) ストリーム再生 (MP4優先・360p目安)、
  フィット表示、中央タップで再生/一時停止、左右ダブルタップで10秒送り/戻し、
  円の縁の進捗アーク表示+アークドラッグでシーク。音量キーは通常通り。
- エラー時は理由を表示+再試行。エラー文は選択可能で「エラーをコピー」ボタン付き
  (版・displayId・画面サイズ・操作・例外チェーン込み)。診断表示も選択可能。
- クラッシュした場合は内容を保存し、次回起動時にメイン画面上部へ
  「前回クラッシュしました」として表示 (コピー・消去可能)。
- 診断ログ (0.3): 検索・動画情報・プレイヤーイベント・buffering・停滞・
  丸画面起動などを時刻付きで直近200件記録 (ストリームURL全体は記録せず
  ホスト名のみ)。メイン画面の「診断をコピー」、プレイヤー/丸画面の
  診断行タップで全文コピー可能。
- 再生が途中で止まった場合 (0.3): buffering%表示、WakeLock、
  停滞検知 (10秒進まない) とエラー時の自動復旧を最大2回
  (同じURLで再prepare→動画情報取り直し) 試行し、段階を画面とログに出す。

## 制限 (正直なところ)

- 再生エンジンは Android標準 `MediaPlayer` + `SurfaceView`。
  720p分離型 (映像と音声が別URL) に対応する Media3 ExoPlayer への移行は
  設計書の0.3予定から後ろ倒し (0.3は診断と安定化を優先)。
- 一体型ストリームが無い動画は再生できない (ライブは HLS フォールバックを試みるが未確認)。
- 年齢制限・地域制限・bot判定 (reCAPTCHA/429) の動画は再生できない場合がある。
- YouTube側の変更で検索・再生が突然壊れることがある。その場合は通常
  NewPipeExtractor の版を上げて再ビルドすれば直る (版は `Model.kt` の `Versions` と
  `deps/` の jar、`fetch-deps.sh` の3か所を揃えて更新)。
- 履歴・お気に入り・登録チャンネル・バックグラウンド再生は未実装 (今後の版で予定)。

## ビルド

Gradleデーモンが使えない環境向けの手動ビルド (aapt2 / kotlinc / d8 / apksigner)。

必要なもの:
- JDK 17
- Android SDK (platform 35、build-tools 37 推奨。35でも通るがKotlinメタデータ警告が出る)
- Kotlinコンパイラ 2.5.0 (NewPipeExtractor v0.27.2 が Kotlin 2.5 製のため。
  2.2系ではメタデータを読めずコンパイルできない)

```sh
./fetch-deps.sh   # 依存JARを deps/ に取得 (初回のみ)
JAVA_HOME=~/workspace/tools/jdk \
ANDROID_HOME=~/workspace/tools/android-sdk \
KOTLINC_HOME=~/workspace/tools/kotlinc-2.5.0/kotlinc \
./build-manual.sh
# -> app/build/outputs/apk/maru-tube-0.3.apk と ../maru-tube-0.3.apk
```

署名鍵 `maru-tube.keystore` はこのアプリ専用で、全バージョン共通。
初回ビルド時に無ければ自動生成される。**配布物・公開リポジトリ・スナップショットには入れないこと**
(鍵を失うと上書きインストールできなくなる)。

d8 が「Kotlinメタデータの版が新しい」警告を大量に出すが、これは
build-tools 同梱 R8 が Kotlin 2.5 のメタデータを読めないためで、
実行時には影響しない (kotlin-reflect は使っていない)。

## 依存 (版固定)

| ファイル | 版 | 取得元 |
|---|---|---|
| newpipe-extractor-v0.27.2.jar | v0.27.2 | JitPack `com.github.TeamNewPipe:NewPipeExtractor` |
| nanojson.jar | e9d656dd (commit) | JitPack `com.github.TeamNewPipe:nanojson` |
| jsoup.jar | 1.24.1 | Maven Central |
| jsr305.jar | 3.0.2 | Maven Central |
| protobuf-javalite.jar | 4.37.0 | Maven Central |
| rhino.jar / rhino-engine.jar | 1.8.1 | Maven Central |
| okhttp.jar | 4.12.0 | Maven Central |
| okio.jar | 3.6.0 (okio-jvm) | Maven Central |
| kotlin-stdlib.jar | 2.5.0 | Maven Central |
| annotations.jar | 13.0 | Maven Central |

sha256:

```
ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478  annotations.jar
fabbb4aaf7fb5340aed0613826ecd110427999d765d8e0367cedde2950d7097c  jsoup.jar
766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7  jsr305.jar
6163cdd7e635d01bf9f0329f9b4e7f67bb46454497c235e82d129fee470183a7  kotlin-stdlib.jar
d495881a322b3c72e5d43284afd7d7021520028ca8b7c6ba861e3fd8d90614d5  nanojson.jar
5550a096003a43b8030fd08a7f3fe7e29c4e6a70e9ae857e4984f61a7b730e3f  newpipe-extractor-v0.27.2.jar
b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0  okhttp.jar
67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412  okio.jar
6f3b270f8d5ce252328c62d103f180bb3f8ca02528652288e4536fc059f890f8  protobuf-javalite.jar
ff38ad60aa32a23942f60242a433a2583a5407841745510754a43e0e61dd95cf  rhino-engine.jar
98a06d42bdd69da15bf9c2a7812b4cfe648ca9e64fe8baaeb502a32b0ed2c8ac  rhino.jar
```

## 動作テスト (GitHub Actions)

pushのたびに `.github/workflows/emulator-test.yml` がAPI 34エミュレータへ
`releases/` の最新APKをインストールし、起動→「診断をコピー」確認→
「丸画面で開く」(displayId=2が無いのでフォールバック確認)→検索("test")→
1件目タップ→再生画面到達まで自動操作する。
スクリーンショット・UI階層・logcatはartifactに保存される。
`publicsuffixes` エラー (0.1のバグ) やクラッシュがあれば失敗。
エミュレータはデータセンターIPのため、YouTubeのbot判定で検索だけ失敗する
場合がある (その場合は内容を表示し、テスト自体は失敗にしない)。

## ライセンス

GPL-3.0-or-later (`LICENSE` 参照)。
NewPipeExtractor (GPL-3.0-or-later) を利用しているため、このアプリの配布には
ソース公開と GPL-3.0 適用が必要。

本アプリは YouTube / Google および NewPipe プロジェクトとは無関係の非公式クライアント。
