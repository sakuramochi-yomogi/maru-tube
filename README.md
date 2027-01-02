# まるチューブ (MaruTube)

Libero Flip の丸いサブディスプレイ (466x466) 向け YouTube ビューア。
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) を部品として使い、
画面と再生は自前実装。Googleアカウント・APIキー不要。

> 本アプリは YouTube / Google および NewPipe プロジェクトとは無関係の
> 非公式クライアントです。ライセンスは GPL-3.0-or-later (`LICENSE` 参照)。
> NewPipeExtractor (GPL-3.0-or-later) を利用しています。
>
> 最新APK: [`releases/maru-tube-0.9.8.apk`](releases/maru-tube-0.9.8.apk)

- applicationId: `jp.maruclaude.marutube`
- 現在の版: 0.9.8 (「開く」でプレイヤーが前に出ない不具合と診断の長さの修正)
- minSdk 33 / target・compileSdk 35 / Kotlin / Java 17

## できること (0.1〜)

- メイン画面: キーワード検索、検索結果リスト、URL貼り付け再生、
  共有・リンク受付 (`youtube.com/watch`, `youtu.be`, `/shorts/`, ACTION_SEND)、
  「丸画面で開く」ボタン (まるチャーム実績パターン: singleInstance +
  launchDisplayId=2 + 466x466 bounds + 全画面モード。displayId=2が無い環境では
  理由を表示して通常起動にフォールバック)、「診断をコピー」ボタン
  (版・端末情報・直近90件・重複をまとめた診断ログ)
- 丸画面: 音声検索 (SpeechRecognizer)、検索結果カルーセル
  (中央1件大きく円形サムネイル+上下に前後候補、上下フリック/タップで送る、中央タップで再生)
- プレイヤー (0.4〜): Media3 ExoPlayer + SurfaceView。ストリーム選択は
  ライブ=HLS → 一体型URL (720p以下で最大) → 分離型 (映像720p上限・H.264優先
  +音声AAC/m4a優先を `MergingMediaSource` で合体) → DASH → HLS。
  選んだ方式と画質 (例: 「720p 分離型」) を画面と診断ログに表示。
  フィット表示、タップはYouTube式 (メニュー非表示中は表示のみ、
  表示中は再生/一時停止。0.6.1)、左右ダブルタップで10秒送り/戻し、
  円の縁の進捗アーク表示+アークドラッグでシーク。音量キーは通常通り。
- エラー時は理由を表示+再試行。エラー文は選択可能で「エラーをコピー」ボタン付き
  (版・displayId・画面サイズ・操作・例外チェーン込み)。診断表示も選択可能。
- クラッシュした場合は内容を保存し、次回起動時にメイン画面上部へ
  「前回クラッシュしました」として表示 (コピー・消去可能)。
- 診断ログ (0.3): 検索・動画情報・プレイヤーイベント・buffering・停滞・
  丸画面起動などを時刻付きで直近200件記録 (ストリームURL全体は記録せず
  ホスト名のみ)。メイン画面の「診断をコピー」、プレイヤー/丸画面の
  診断行タップで全文コピー可能。
- 再生が途中で止まった場合: buffering%+先読み秒数表示、WakeLock、
  停滞検知 (位置も先読みも10秒進まない) とエラー時の自動復旧。
  403の場合は復旧はしご (0.6.3): 少し待って同じ画質で再取得→
  画質を落とす (720→480→360)→音声のみ→HLS、と段階的に代替を試し、
  段階を画面 (「再接続中… 画質を落として再試行 (2/5)」等) と
  診断ログに出す。設定画質は変えず、その動画の復旧中だけ代替を使う。
  全段階失敗時のみエラー表示し、「もう一度試す」で最初から再試行できる。
  403以外はまず同じストリームで作り直し、駄目なら同じはしごへ入る。
  復旧後に10秒以上再生が進んだら復旧成功として試行回数を戻す。
  バッファは最小30秒/最大120秒、開始2.5秒・再バッファ後5秒で再開。
- ストリーム取得時のUser-Agent (0.4.1): URLの発行クライアント (`c=`) に合わせ、
  VISIONOS発行ならExtractorと同じVisionOS用UA、それ以外は既定UAを使う
  (UA不一致による403対策)。HTTPエラー時は発生ストリーム
  (映像/音声・itag・発行クライアント・UA種別) を診断ログに残す。
- 動画情報取得時はストリーム在庫の件数要約と選択結果を診断ログへ
  1行ずつ記録する (URLやトークンは記録しない。0.5.1で短縮)。
- 履歴・続きから、画質選択 (720/480/360/音声のみ)、関連動画フリック、
  再生リスト (自作+YouTubeプレイリストURL読み込み)、フィル表示切替、
  音量キー長押し割り当て (上=次、下=戻る/ホーム。短押しは音量1段階)。
- 画面OFFでも音声継続 (0.5.1、既定ON): 動画モードでも画面OFF/フリップを
  閉じる/裏へ回ると音声だけ再生を続け、開き直すと映像が復帰する。
- 画面移行で再生継続 (0.6): プレイヤー左上の「● 丸画面へ」/「▣ メインへ」で
  メイン画面⇔丸画面を移っても、ExoPlayerを引き継いで再バッファなしで継続する。
  再生中の同じ動画をもう一方の画面でタップした場合も継続して開く。
- 検索の追加読み込み (0.6): メイン画面でスクロール末尾まで行くと自動で続きを
  読み込む (リスト末尾「もっと見る」でも可)。音楽のみ検索でも同様。
  設定・URL・画質等は「⚙ 設定」折りたたみに寄せ、結果リストを大きく表示。
- メイン画面の直線シークバー (0.6、0.6.2で下部バーへ): メイン画面
  (縦・横向き全画面とも) は下部コントロールバー内の直線バーで
  シークできる (丸画面は従来通り縁のアーク)。
- プレイヤーメニュー配置 (0.6.2): 下部は時間表示→シークバー→ボタン段の
  1つのバーとして画面下部にまとめた。メイン全画面はボタン6個を1段に
  並べ、タイトルは左右の上部ボタンと被らない中央の帯に収める。
  丸画面は上部現状維持、下部は小さなチップ2段 (🎵音声/🔀/🔁、画質/⌂/＋)
  を円の下部に置き、動画への被りを最小化した。
- シャッフル/リピート (0.6.1): プレイヤー下段と再生リスト画面
  (メインの再生リスト表示・丸画面の再生リスト選択) で切替でき、状態を保持する。
  シャッフルは同じ曲を連続させず、「前へ」は実際に辿ってきた履歴を戻る。
  リピートはOFF/全曲/1曲 (1曲は曲の終了時に同じ曲を繰り返す。
  手動の次へは通常通り次曲)。順番再生で最後まで来たら、リピートOFFでは
  そこで停止する。モード切替と次曲の選択理由は診断ログに記録する。
  フォアグラウンドサービス+通知 (停止ボタン付き) で生存を保証する。
  メイン画面の設定でOFFにできる。**電池への影響**: 継続中は通信と
  音声デコードが続くため、画面OFFでも電池を消費する。長時間の
  バックグラウンド再生では音声のみ (Musicモード) の方が消費は少ない。
  通知許可が無いと通知は表示されないが、音声継続自体は動作する。
- 再生開始の高速化 (0.5.1): 関連動画は再生開始後に取得し、動画情報は
  セッション内キャッシュ (30分) する。開始までの段階別所要時間を
  診断ログに残す。
- 音楽のみ検索 (0.5.2): メイン画面と丸画面ホームの「🎵 音楽のみ」切替で、
  YouTube Musicの曲検索フィルタ (ExtractorのMUSIC_SONGS) を使う。
  曲として登録されたものだけが並ぶ代わり、Musicに無い動画は出てこない。
  音声検索にも効く。設定は両画面で共通・保持される。
- 音声のみ一発切替 (0.5.2): プレイヤーの「🎵 音声のみ」/「🎬 動画に戻す」
  ボタンで1タップで行き来できる (現在位置保持)。画質ボタンは動画画質
  (720/480/360) だけを循環する。
- メイン画面の全画面 (0.5.2): 開いた状態のプレイヤーで「⛶ 全画面」を押すと
  横向き+没入表示で動画が画面いっぱいになる。戻る操作・「戻る」ボタン・
  「⛶ 全画面をやめる」で解除。丸画面のフィル表示とは別物。
- 通知許可の導線 (0.5.2): 許可が無いときだけメイン画面に
  「通知を許可する」ボタンを出す。許可が無いと裏再生の通知と停止ボタンが
  出ない (音声継続自体は動作する)。

- チャンネル登録 (0.7): ログインなし・端末内保存。プレイヤーの
  「🔔 チャンネル登録」ボタンと、メイン画面の検索結果・履歴・チャンネル動画・
  新着の長押しから登録/解除できる。メイン画面「登録」タブに一覧が出て、
  タップでそのチャンネルの動画一覧 (追加読み込み対応) を表示・再生できる。
  「🆕 新着まとめ」で各チャンネルの最新数件を集めて
  投稿日時の新しい順に表示する (並列取得、登録30チャンネルまで、
  失敗したチャンネルは飛ばす)。登録チャンネルの長押しや動画一覧の
  「▶ このチャンネルを再生」で、選んだチャンネルの動画/曲を続けて
  再生できる (シャッフル・リピート・次曲送り対応)。補助として
  「▶ 登録を全部再生」で全登録チャンネル直近20件ずつを新着順に
  まとめて再生もできる。丸画面ホームにも「🔔 登録」「🆕 新着」
  「▶ 全部」の入口があり、登録からチャンネルを選ぶと
  「▶ このチャンネルを再生」/「動画一覧」を選べる。
  動画タブが無いアーティスト/トピック系チャンネルでも、他の動画系タブ、
  アップロード再生リスト、直接タブ、リリース内再生リスト、チャンネル名検索の
  代替経路で動画一覧を取得する (0.9.4)。Googleアカウントとは同期しない。
- 再生リスト編集 (0.7): リスト一覧の長押しで名前変更・削除、
  リスト内動画の長押しで上へ/下へ移動・個別削除ができる。
- 検索履歴 (0.7): 検索キーワードを端末内保存 (最大30件、音楽のみ検索の
  別も保持)。メイン画面の検索欄横「🕘」から一覧を開き、タップで再検索
  (音楽のみ設定も復元)、長押しで個別削除・全削除。丸画面の音声検索も
  履歴に入る。

- まるチャーム連携 (0.8): 別アプリ「まるチャーム」から明示Intentで
  丸画面を呼び出せる。extras は `query` (検索ワード、200文字まで) /
  `mode` (`video`|`music`、musicは音楽のみ検索+音声のみ再生) /
  `autoplay` (trueで検索結果1件目をすぐ再生) / `source` (診断用)。
  丸画面ホームとプレイヤーに「チャームに戻る」ボタンを追加
  (まるチャームが入っていない端末では出ない)。コードは共有せず、
  Intentの宛名と項目名という約束だけを共有する (ライセンス分離)。
- 外部操作 (0.9): MediaSession (framework APIのみ) を持ち、まるチャームの
  音声コマンド (一時停止/再開/次へ/前へ/再生中確認) やイヤホンの
  メディアボタンで操作できる。曲名・アーティスト・キュー・再生状態を
  外部へ出す。リピート/シャッフルはカスタムアクション
  `jp.maruclaude.marutube.action.SET_REPEAT_MODE`
  (extras `repeat_mode` = `off`|`all`|`one`) /
  `...SET_SHUFFLE_MODE` (extras `shuffle_mode` = true|false) で受け、
  現在のモードはPlaybackStateのextras
  `jp.maruclaude.marutube.REPEAT_MODE` / `...SHUFFLE_MODE` に出す。
  画面移行・裏再生中もセッションは生き続ける。

## 制限 (正直なところ)

- 再生エンジンは Media3 ExoPlayer 1.11.2 + `SurfaceView` (media3-uiは未使用)。
  一体型/分離型/DASH/HLSに対応。0.4実機では720p分離型で停滞なく再生できたが、
  初回403が出たため0.4.1でUA合わせと即再取得を入れた (実効は実機確認待ち)。
  SABR等で直接URLが返らない動画はDASH/HLSフォールバックになる。
- 音の優先権 (オーディオフォーカス) に従う (0.8): 通話などが始まると
  自動で一時停止し、終わると自動再開する想定 (実機確認待ち)。
- 年齢制限・地域制限・bot判定 (reCAPTCHA/429) の動画は再生できない場合がある。
- YouTube側の変更で検索・再生が突然壊れることがある。その場合は通常
  NewPipeExtractor の版を上げて再ビルドすれば直る (版は `Model.kt` の `Versions` と
  `deps/` の jar、`fetch-deps.sh` の3か所を揃えて更新)。
- 字幕は入れない方針。

## ビルド

Gradleデーモンが使えない環境向けの手動ビルド (aapt2 / kotlinc / d8 / apksigner)。

必要なもの:
- JDK 17
- Android SDK (platform 35、build-tools 37 推奨。35でも通るがKotlinメタデータ警告が出る)
- Kotlinコンパイラ 2.5.0 (NewPipeExtractor v0.27.2 が Kotlin 2.5 製のため。
  2.2系ではメタデータを読めずコンパイルできない)

```sh
./fetch-deps.sh   # 依存JAR/AARを deps/ に取得 (初回のみ)
JAVA_HOME=~/workspace/tools/jdk \
ANDROID_HOME=~/workspace/tools/android-sdk \
KOTLINC_HOME=~/workspace/tools/kotlinc-2.5.0/kotlinc \
./build-manual.sh
# -> app/build/outputs/apk/maru-tube-0.5.1.apk と ../maru-tube-0.5.1.apk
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
| media3-*.aar (exoplayer / exoplayer-hls / exoplayer-dash / common / container / datasource / decoder / extractor / database) | 1.11.2 | Google Maven |
| annotation-experimental-1.3.1.aar | 1.3.1 | Google Maven |
| exifinterface-1.3.6.aar | 1.3.6 | Google Maven |
| androidx-annotation.jar | 1.6.0 | Google Maven |
| concurrent-futures.jar | 1.2.0 | Google Maven |
| guava.jar | 33.3.1-android | Maven Central |
| failureaccess.jar | 1.0.2 | Maven Central |
| checker-qual.jar | 3.43.0 | Maven Central |
| error-prone-annotations.jar | 2.28.0 | Maven Central |
| j2objc-annotations.jar | 3.0.0 | Maven Central |

Media3の推移的依存のうち `listenablefuture` はGuava本体に含まれるため別途入れない
(クラス重複防止)。AARは手動ビルドで `classes.jar`・`res`・`assets`・`jni`・
`libs/*.jar` を展開して同梱し、Media3リソース (`exo_download_*`) とdex含有を
ビルド時に確認する。AAR Manifestの権限は自動マージされないため
`ACCESS_NETWORK_STATE` / `WAKE_LOCK` はアプリManifestへ明記している。

`fetch-deps.sh` は期待sha256を埋め込み、取得後に自動照合する
(不一致ならエラーで停止。既存ファイルが一致すれば再取得を省略)。
依存の版を上げるときは `fetch-deps.sh` の期待値と下の表を両方更新すること。

sha256:

```
fbc64f5c44a7added8b6eab517cf7d70555e25153bf5d44a6ed9b0e5312f7de9  androidx-annotation.jar
ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478  annotations.jar
3fbc2e98f05854c3df16df9abaa955b91b15b3ecac33623208ed6424640ef0f6  checker-qual.jar
4810315a798690b5d3bb40c92bcd41c045fd2c36bbfc50b27cbac3d6a0eda190  concurrent-futures.jar
f3fc8a3a0a4020706a373b00e7f57c2512dd26d1f83d28c7d38768f8682b231e  error-prone-annotations.jar
8a8f81cf9b359e3f6dfa691a1e776985c061ef2f223c9b2c80753e1b458e8064  failureaccess.jar
2c3e41d1b380f2044d257947a3aa82dabf3ae4b978622745254aa18b6cf89ab0  guava.jar
88241573467ddca44ffd4d74aa04c2bbfd11bf7c17e0c342c94c9de7a70a7c64  j2objc-annotations.jar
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
e4d49dc3880b7b7437ea54ce71461e02897faa4e1ecc53e63ecadb1a14c20c9c  annotation-experimental-1.3.1.aar
1804105e9e05fdd8f760413bad5de498c381aa329f4f9d94c851bc891ac654c6  exifinterface-1.3.6.aar
0a0a63a7b8a04373dcec765d9172c3b5013f3945ffe5dc98192bbadc4f9f6d8e  media3-common-1.11.2.aar
930fca2f018f06f1d08c12599f8c97f31eddbd728edee5de06eb53a882f8fc54  media3-container-1.11.2.aar
520e6f814e42a7d428db187ac073b453c0fcba0f4f5f4edd1cf33fafd2cfb740  media3-database-1.11.2.aar
490fd23c7562a6a1183d63bf854b291ae3a77dce5a151450aa1937148c80c60b  media3-datasource-1.11.2.aar
c3bcd704959026e0d644b0260f9e682a2e26e7357c2cf82d990bcb323f800d49  media3-decoder-1.11.2.aar
80f9c174ffd0fbdda8aa0078cd48c756a1954ec11b289a1e6fac41f6d02c8f17  media3-exoplayer-1.11.2.aar
eda5ca5879d1016b2f6cb7a79fd8bef864017a3e62e8ece8c25b3a595373920c  media3-exoplayer-dash-1.11.2.aar
bd7aeac8dc60b3ee926eddbe05e29f27dc53c81514cae3271b2edab693f34262  media3-exoplayer-hls-1.11.2.aar
6b2d58d23a0c53425249d8b7c945600019d61a8b404c8fb8cd9ca860c5738508  media3-extractor-1.11.2.aar
```

## 動作テスト (GitHub Actions)

pushのたびに `.github/workflows/emulator-test.yml` がAPI 34エミュレータへ
`releases/` の最新APKをインストールし、起動→「診断をコピー」確認→
「丸画面で開く」(displayId=2が無いのでフォールバック確認)→検索("test")→
1件目タップ→再生画面到達まで自動操作する。
スクリーンショット・UI階層・logcatはartifactに保存される。
`publicsuffixes` エラー (0.1のバグ) やクラッシュがあれば失敗。
APK内の依存リソースとMedia3 dex/リソース含有も確認し、動画情報取得まで
進んだ場合は診断ログ (logcat) のストリーム在庫も確認する。
エミュレータはデータセンターIPのため、YouTubeのbot判定で検索だけ失敗する
場合がある (その場合は内容を表示し、テスト自体は失敗にしない)。

## ライセンス

GPL-3.0-or-later (`LICENSE` 参照)。
NewPipeExtractor (GPL-3.0-or-later) を利用しているため、このアプリの配布には
ソース公開と GPL-3.0 適用が必要。

本アプリは YouTube / Google および NewPipe プロジェクトとは無関係の非公式クライアント。
