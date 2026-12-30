# まるチューブ バージョン履歴

## 0.6.1 (2026-12-31) 丸画面メニュー位置+YouTube式タップ+シャッフル/リピート

### 要望 (2026-12-31、実機0.6「すごくいいです」の後)
- 丸画面のメニューが動画に被るので少し下げてほしい (上はそのままでいい)
- タップで止まるのを、YouTube式 (タップでメニュー表示、もう一度タップで
  一時停止) にしてほしい
- 再生リストのランダム再生・順番再生に対応してほしい

### 実装 (再生の核と画面移行セッション保持は不変)
- 丸画面メニュー位置: 下部メニュー群 (画質/戻る/＋リスト、音声のみ/
  シャッフル/リピート、時間表示) を丸画面のときだけ少し下げ、段の間隔も
  詰めて動画との被りを軽減した。円の縁で切れない範囲 (下げ幅14dpまで) に
  留め、ボタンは少し透かして表示する。上部のタイトル等は現状維持。
  フィット/フィル両表示で同じ位置。画面移行でdisplayが変わっても
  余白を寄せ直す。メイン全画面の直線バーはボタン段の上に移し、被りを解消。
- YouTube式タップ: メニュー非表示中のタップはメニュー表示のみで止めない。
  メニュー表示中のタップで一時停止/再生を切り替える。再生中は4秒で
  メニューが自動で隠れ、一時停止中・終了時は出し続ける。丸画面・
  メイン画面・メイン全画面で共通。ダブルタップ±10秒、アーク/直線シーク、
  上下フリック、長押しフィル切替は従来通り。
- シャッフル/リピート: プレイヤー下段「🔀 ON/OFF」「🔁 OFF/全曲/1曲」と
  再生リスト画面 (メインの再生リスト表示、丸画面の再生リスト選択) で
  切替でき、状態を保持する。シャッフルは現在と違う曲をランダムに選び
  同じ曲を連続させず、「前へ」は実際に辿ってきた履歴を戻る。
  リピート1曲は曲の終了時に同じ曲を繰り返し (手動の次へは次曲へ)、
  全曲は最後で先頭へ戻る。順番再生で最後まで来たらリピートOFFでは停止。
  モード切替と次曲の選択理由 (順番/シャッフル/リピート等) を診断ログへ。
- versionName 0.6.1 / versionCode 11。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、apksigner verify OK (証明書SHA-256は0.6と同一で
  上書き可)、badging versionCode 11 / 0.6.1 / minSdk 33 / targetSdk 35、
  APK内publicsuffixes.gz・dex含有確認。依存はfetch-deps.shでsha256照合済み
  (29件OK)。APK 5,681,257 bytes、
  sha256 `19f68b1f3623b32f5e32f978f97ef8d9bbfeae24ab609da7667449a07d4e4e60`。
- 非公開GitHub push済み (commit 91e75b2、private読み戻し確認済み)。
  GitHub Actionsエミュレータテスト成功 (run 52840509784): 起動、設定
  折りたたみ、履歴、再生リスト画面のシャッフル/リピート切替表示、丸画面
  フォールバック、検索20件 (次ページ有)、プレイヤー到達 (シャッフル/リピート
  ボタン表示確認)、FATALなし。再生はbot判定
  (SignInConfirmNotBotException) で情報取得前に止まりエラー表示確認まで。
  メニュー位置・タップ挙動・シャッフル/リピートの実効は実機確認待ち。

## 0.6 (2026-12-31) 画面移行で再生継続+検索追加読み込み+メイン画面改善

### 要望 (2026-12-31、実機0.5.2「かなりいい感じ」の後)
- メイン画面から外部画面 (丸画面) に移った時に再生動画を継続してほしい
- メイン画面で検索結果が20件しか出ないのが不便
- 検索結果が表示されるスペースが狭すぎる
- メイン画面で全画面表示したときの再生バーは通常の直線バーがいい

### 実装 (再生の核=ストリーム選択の優先順位/403対策UA/バッファ設定は不変)
- 画面移行で再生継続: ExoPlayerインスタンスと再生状態 (画質・音声のみ・
  関連動画・戻り履歴・復旧回数) を再生セッションとしてActivityの外に保持し、
  移行先の新しいPlayerActivityが引き継ぐ。情報取得・prepareをやり直さないため
  再バッファが無く、音声も映像も途切れず継続する想定。移行ボタンは
  メイン画面プレイヤー左上「● 丸画面へ」/丸画面プレイヤー左上「▣ メインへ」。
  メイン/丸画面で再生中の同じ動画をタップした場合も継続して開く。
  旧画面は移行中フラグで一時停止・プレイヤー解放・サービス停止をしない。
  引き継げない場合 (セッション無し/動画違い/IDLE) は通常開始にフォールバックし
  理由を診断ログへ。キュー (PlayQueue) は共有オブジェクトのためそのまま引き継ぐ。
- 検索の追加読み込み: Extractorの次ページ (SearchInfo.nextPage →
  SearchExtractor.getPage) で続きを取得。メイン画面はスクロール末尾で自動追加+
  リスト末尾「もっと見る」ボタン。音楽のみ検索 (MUSIC_SONGS) でも同様。
  重複URLは除去。取得件数・ページ数・次ページ有無を診断ログへ。
- メイン画面レイアウト: 設定・URL貼り付け・画質・音声継続・通知許可・診断表示を
  「⚙ 設定」折りたたみへ寄せ、常時表示は検索・音楽のみ・丸画面・表示切替と
  結果リストに絞った。結果リストが残り全部を使う。診断コピーはヘッダーに常時表示。
- メイン全画面の直線シークバー: 横向き没入の全画面中だけ下部に直線バー表示
  (アークは隠す)。ドラッグ中は目標時刻プレビュー、離した時点でシークし
  from→toを診断ログへ。丸画面のアークは従来通り。
- versionName 0.6 / versionCode 10。同じapplicationId・同じ署名鍵。
  通知許可ボタンは現状維持 (拒否は誤タップとのこと)。

### 検証
- ローカルビルド成功、apksigner verify OK (証明書は0.5.2と同一)、
  badging versionCode 10 / 0.6、APK内リソース含有確認。
  APK 5,673,065 bytes、
  sha256 `9511f249047b26b0b5ebf71a81ddc9e810eb3ccc2ae2eb6d9a9253dd3d56f5a5`。
  依存はfetch-deps.shでsha256照合済み (29件OK)。
- GitHub Actionsエミュレータテスト成功 (run 52789710776、commit 49fbd3b):
  起動、設定折りたたみの開閉と中身確認、履歴、丸画面フォールバック、
  検索20件 (診断ログで「次ページ=有」確認)、プレイヤー到達、FATALなし。
  再生はbot判定で情報取得前に止まりエラー表示確認まで。
  画面移行の実効 (singleInstanceタスクのdisplay移動挙動は端末依存) と
  追加読み込みの実取得は実機確認待ち。

## 0.5.2 (2026-12-31) 0.5.1実機ログの残課題修正+追加要望

### 実機0.5.1の結果 (2026-12-31)
- bounds=466x466に修正済み。開始時間は初回約3.1〜3.2秒、キャッシュ命中1.6秒。
- 動画モードでも閉じて音声継続成功、開き直して映像復帰。音量短押し正常。
  アークシークの記録も残るようになった。
- 残課題: 関連動画が常に0件、画質切替を続けると競合して長時間バッファ、
  通知許可なしログの繰り返し、裏再生中のバッファ停滞が1回、
  duration未確定値 (-9223372036854775807) のログ表示。

### 修正 (再生の核=ストリーム選択の優先順位/403対策UA/バッファ設定は不変)
- 関連動画0件の原因特定と修正: YoutubeStreamExtractorは
  getRelatedItems() (MultiInfoItemsCollector) だけを実装しており、基底クラスの
  getRelatedStreams() はcollectorがStreamInfoItemsCollectorでない場合に
  nullを返す。0.5.1で extractor.relatedStreams を読む形にしたため常に0件だった
  (0.5で20件取れていたのはStreamInfo.getInfoがgetRelatedItems経由だったため)。
  getRelatedItems() を読みStreamInfoItemに絞る形に修正。再生開始を遅らせない
  非同期取得は維持し、関連一覧はセッション内キャッシュして画質切替で
  取り直さない。取得経路 (relatedItems経由/キャッシュ/年齢制限等でnull) を
  診断ログに残す。
- 画質切替の競合対策: 情報取得に世代番号を付け、最新の切替の結果だけを
  有効にして古い取得結果は破棄する (破棄を診断ログに記録)。
  開始時間計測の起点も、初回はタップ時刻・切替/再試行はその操作時刻に修正。
- 通知まわり: 「通知許可なし」警告は1セッション1回だけ記録する。
  メイン画面に、許可が無いときだけ「通知を許可する
  (裏再生の通知・停止ボタン用)」ボタンを出す (ダイアログは押したときだけ)。
  許可結果も診断ログに残す。
- 裏再生中のバッファ停滞の切り分け: heartbeatと状態変化ログに
  先読み秒数と「裏再生中」フラグを追加。バッファ設定自体は変えていない。
- duration未確定時はログに「不明」と表示する。

### 追加要望 (2026-12-31)
- 音楽のみ検索: メイン画面と丸画面ホームに「🎵 音楽のみ」切替を追加
  (設定共通・保持、音声検索にも効く)。ExtractorのYouTube Music曲検索
  フィルタ (MUSIC_SONGS) を使うため、曲として登録されたものだけが並ぶ。
  Musicに無い動画は出てこないのが限界。方法は診断ログにも残す。
- 動画⇔音声のみ一発切替: プレイヤーに「🎵 音声のみ」/「🎬 動画に戻す」
  ボタンを追加し、現在位置を保って1タップで行き来できる。
  画質ボタンは動画画質 (720/480/360) だけの循環に変更
  (音声のみ中に押すと、動画に戻したときの画質設定だけ変わる)。
- メイン画面の全画面モード: 開いた状態のプレイヤーで「⛶ 全画面」を押すと
  横向き+没入表示で動画が画面いっぱいになる。戻る操作・「戻る」ボタン・
  「⛶ 全画面をやめる」で解除。丸画面ではボタンを出さない
  (丸画面のフィル表示とは別物)。出入りを診断ログに記録。
- versionName 0.5.2 / versionCode 9。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、apksigner verify OK、badging versionCode 9 / 0.5.2、
  APK内リソース含有確認。APK 5,660,777 bytes、
  sha256 `e34afa376b2ad19f97f994f6e2d373a7712401fdf3a0864f9f82e81bfda38f60`。
  依存はfetch-deps.shでsha256照合済み (29件OK)。
- GitHub Actionsエミュレータテスト成功 (run 52781532220、commit b601fad):
  起動、丸画面フォールバック、履歴、検索、プレイヤー到達、FATALなし。
  通知許可なしログが1回だけ出ることも確認。再生・関連動画・音楽のみ検索の
  実効はbot判定のためCIでは未確認で、実機確認待ち。

## 0.5.1 (2026-12-30) 0.5実機不具合の修正

### 実機0.5の結果 (2026-12-30)
- 「進歩してるけどなんかいろいろダメな気がする。再生開始遅くなったのと、
  画面消しての再生はできてないね。外部ディスプレイ効かないのかと
  思ったら再生開始が遅すぎるだけだった」
- タップからREADYまで約4〜6秒 (0.4.1は約3.8秒)。動画情報取得1.4〜2.7秒。
- 丸プレイヤーのboundsが466x466でなく552x1188。surfaceも不安定。
- 音量長押しは効くが、長押し中に音量も変わり続けた。
- アークシークと思われる位置ジャンプ (20秒→167秒)。シークのログなし。
- キーrepeatとストリーム在庫詳細で診断ログ200件がすぐ流れた。

### 修正 (再生の核=ストリーム選択の優先順位/403対策UA/バッファ設定は不変)
- 再生開始の高速化: 関連動画は再生開始後に後から取得 (フリックは取得完了後に
  有効化、読み込み中はその旨表示)。動画情報はセッション内キャッシュ
  (URL+画質、30分、最大20件) し、履歴再開・再表示では再取得しない。
  手動再試行・画質切替・403復旧ではキャッシュを捨てて取り直す。
  既存プレイヤーが残っている場合は終了させてから次を開き、二重生成と
  二重取得を防ぐ。開始までの段階別所要時間 (タップ→情報取得完了→
  再生開始→READY) を診断ログに1行で残す。
- bounds修正: 0.5で追加したレイアウト影響のあるウィンドウ指定
  (カットアウト短辺モード、decorFitsSystemWindows=false、LAYOUT_*フラグ) を
  外し、暗い帯対策は透明バー+暗幕無効化だけに戻した。丸画面では
  ウィンドウを466x466に明示し、onCreate/onResume/構成変更で寄せ直す。
  既存プレイヤーのタスク引きずりも上記の終了待ちで回避する。
- 画面OFF・閉じたときの音声継続: 動画モードでも、画面OFF/フリップ閉じ/
  裏へ回ったら音声だけ継続する (フォアグラウンドサービス+通知、停止ボタン付き。
  サービスは再生開始時に前面で開始し、Musicモードと統合して二重起動しない)。
  開き直したら映像面を付け直して復帰。メイン画面の設定
  「画面OFFでも音声継続」(既定ON) でOFFにできる。通知許可が無い場合は
  診断ログに記録する (通知は出ないが音声継続自体は有効)。
- 音量長押しの音量暴れ防止: 押し始めの音量を記録し、長押し発火時と
  離したときにその値へ戻す。短押しは離したときに押し始めから1段階だけ変える。
- アークシーク誤操作対策: 縁に触れただけでは飛ばない。ドラッグで一定量
  動いたらプレビュー表示し、指を離した時点で1回だけシークする。
  シーク実行は診断ログに from→to を記録する。縁への単なるタップは
  通常タップ (再生/一時停止) として扱う。
- 診断ログ短縮: キーrepeatは記録しない (DOWN/UP/長押し発火のみ)。
  ストリーム在庫は件数の要約1行だけにし、詳細列挙をやめた。
  再生開始・選択のログも1行に短縮した。
- versionName 0.5.1 / versionCode 8。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、apksigner verify OK、badging versionCode 8 / 0.5.1、
  APK内リソース含有確認。APK 5,656,681 bytes、sha256 `2bc39843d68338a437675b51c4ca555535770bcafbfb7fe666aab1a5a5ac28e9`。
- GitHub Actionsエミュレータテスト成功 (run 52777968543、commit 86e5871):
  0.5.1 UI存在 (画面OFFでも音声継続含む)、履歴画面、丸画面フォールバック、
  検索、プレイヤー到達、FATALなし。再生自体はbot判定
  (SignInConfirmNotBotException) で動画情報取得前に止まりエラー表示確認まで。
  初回run 52777068394はPixel LauncherのANRでアプリが前面に来ず失敗し、
  CIに起動時ANR回避リトライを追加して成功した。

## 0.5 (2026-12-30) 全部入り: UI作り込み+関連/履歴/画質/Music/再生リスト

### 実機0.4.1の結果 (2026-12-30)
- 403なし。client=VISIONOS / ua=VISIONOSで名乗り一致。
- メイン画面はタップから再生まで約3.8秒、丸画面も約3.7秒、停滞なし。
- 再生基盤は実用レベルに到達。字幕は不要とのこと。

### 変更 (再生の核=ストリーム選択/UA合わせ/バッファ設定には触っていない)
- 上部の暗い帯対策: システムバーを透明化し、コントラスト用暗幕を無効化、
  カットアウト領域まで描画、decorFitsSystemWindows=false、没入表示を強化。
- レターボックス上下の活用: 上帯タイトル、下帯に再生時間/残り時間/画質表示。
  情報帯は操作時に表示され、再生中は4秒で自動的に隠れる。
- フィル表示切替: 長押し/ピンチでフィット⇔フィル (上下を切って全画面)。
  設定として保持し、診断ログに記録。
- 物理ボタン長押し (600ms): プレイヤーでは音量上=次の動画 (キュー/関連)、
  音量下=一覧へ戻る。丸カルーセルでは音量上=次の候補、音量下=ホーム。
  短押しは音量調整のまま。キーイベントは診断ログに記録。
- 関連動画フリック: プレイヤーで上フリック=次 (キュー優先、無ければ関連動画)、
  下フリック=前。関連は動画情報取得時に合わせて取得。
- 履歴と続きから: 再生位置を端末内保存 (最大50件)。メイン画面「履歴・続きから」
  と丸画面ホーム「履歴」から続き位置で再生。長押しで削除/全削除。
- 画質選択: 720/480/360/音声のみ。メイン画面設定+プレイヤー内ボタンで切替、
  位置を保って再取得。分離型/一体型選択の上限として反映。
- Musicモード: 音声のみ再生+サムネイル大きく+曲名表示。フォアグラウンド
  サービス+通知 (停止ボタン付き) で画面OFF/裏でも継続。
- 再生リスト: 自作リスト (作成/追加/削除/連続再生) とYouTubeプレイリストURL
  読み込み。メイン画面で管理、丸画面ホーム「再生リスト」から選択・再生。
  リスト再生中は終了時に次へ自動遷移、フリック/長押しで次・前。
- 全機能に診断ログ (操作/成功/失敗/理由)。URLやトークンは記録しない。
- versionName 0.5 / versionCode 7。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、apksigner verify OK、badging versionCode 7 / 0.5、
  APK内リソース含有確認。APK 5,648,489 bytes、
  sha256 `e332fb78d02f043c41a8445261cfd781adc0805d4e14368576bbfdcb59ff1a7d`。
- GitHub Actionsエミュレータテスト成功 (run 52770654956、commit f119b63):
  0.5 UI存在確認 (履歴/再生リスト/画質/音声のみ)、履歴画面、丸画面
  フォールバック、検索20件、プレイヤー到達、FATALなし。
  再生自体はbot判定の影響で未確認の可能性がある。

## 0.4.1 (2026-12-30) 初回403対策

### 実機0.4の結果 (2026-12-30)
- ストリーム在庫は一体型0件・分離映像12件・音声5件・HLS有。
  720p分離型 (映像itag136 AVC + 音声itag140 AAC) の合体再生を選択。
- 初回再生で403 (`ERROR_CODE_IO_BAD_HTTP_STATUS`) が2回連続し
  (同じURLの再prepareでも403)、自動復旧2回目の動画情報再取得後に再生成功。
  以後はメイン画面で143秒、丸画面で25秒 (いずれも操作で終了まで) 停滞なし。
  bufferedは先行して増え続けた。再生自体は解決し、残る課題は
  初回403による開始まで約10秒の遅延。

### 変更
- User-AgentをストリームURLの発行クライアントに合わせるよう変更。
  0.4でも既定UA (Firefox系) はExtractor通信と共通だったが、Extractorは
  VisionOSクライアントでストリームURLを取得する経路を持ち、その通信では
  VisionOS用UAが使われる。googlevideoのURLは発行クライアントに紐付くことが
  あるため、再生側でもURLの `c=` を見て、VISIONOSならExtractor自身の
  `YoutubeParsingHelper.getVisionOsUserAgent` を、それ以外は既定UAを使う。
  `ResolvingDataSource` でリクエストごとに差し替えるため、分離型の映像/音声や
  HLS/DASHのセグメントで発行クライアントが混ざっても追従する。
  接続15秒/読み取り30秒タイムアウトとクロスプロトコルリダイレクト許可は明示を維持。
- 選択方式・再生開始の診断ログに発行クライアント (`c=`) と使用UA種別
  (`ua=VISIONOS` / `ua=default`)、itagを追加。
- HTTPエラー時は発生ストリームを診断ログへ記録する
  (`httpError status=403 role=映像/音声/主ストリーム itag=... client=... ua=...
  host=... mime=... source=...`)。URL全体やトークンは記録せず、
  安全なクエリ (`c`/`itag`/`mime`/`source`) だけを使う。
  エラー報告 (コピー用) にも同じ詳細を含める。
- 復旧の高速化: 403の場合は同じURLの再prepareを省略し、即座に動画情報を
  取り直して同じ位置から再開する。自動復旧の上限2回と位置保持、
  「再接続中… (n/2)」表示は維持。
- versionName 0.4.1 / versionCode 6。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、`apksigner verify` OK (証明書は0.4と同一)、
  `aapt2 dump badging` (versionCode 6 / versionName 0.4.1)、
  APK内リソース (publicsuffixes.gz、META-INF/services、dex) 含有確認済み。
- APKサイズ: 5,619,817 bytes、
  sha256 `f6b2cb908aa734916c345136de9ca86bdc1200a92180275bf8733ea5a214af4d`。
- GitHub Actionsエミュレータテスト成功 (run 52765029885)。
  診断コピー表示、丸画面フォールバック、検索20件、プレイヤー到達を確認。
  ただし動画情報取得がbot判定 (`SignInConfirmNotBotException`) で止まり
  正しいエラー表示になったため、403対策の実効は実機確認が必要。
  なお初回run 52763044842 はエミュレータのSystem UI応答なしダイアログ、
  次run 52764103132 はGmailプロセスのFATALを自アプリのクラッシュと
  誤判定して失敗したため、CIスクリプトにANRダイアログ回避と
  FATALのプロセス判定を追加した (アプリ本体の変更ではない)。

## 0.4 (2026-12-30) Media3 ExoPlayer移行+ストリーム選択改善

### 実機0.3の結果 (2026-12-30)
- サブディスプレイ表示成功 (RoundActivity/PlayerActivityともdisplayId=2、
  466x466)。検索結果カルーセル、音声検索、丸画面プレイヤー起動OK。
- 再生は「止まる、待つと再生、止まる」。診断ログでは一体型ではなく
  HLS (manifest.googlevideo.com、426x240、約27分の動画) が選ばれ、
  buffering 1〜3%、約14秒付近でBUFFERING_START→停滞検知→自動復旧を繰り返した。
- 原因は複合: (a) 一体型フィルタ (`isUrl && deliveryMethod==PROGRESSIVE_HTTP`)
  に当たる候補が選ばれていなかった、(b) Android標準MediaPlayerの
  HLS再生が弱くバッファが育たなかった。

### 変更
- ストリーム在庫の診断記録: 動画情報取得時に一体型/分離映像/音声の件数と、
  形式・解像度・deliveryMethod・コーデック・itag・直接URL可否の内訳、
  DASH/HLS有無を診断ログへ記録 (URLやトークンは記録しない)。
  診断ログはlogcat (`MaruTubeDiag`) にも出す。
- ストリーム選択の見直し: ライブ=HLS → 一体型URL (deliveryMethod条件を緩め、
  直接開けるURLを対象。720p以下で最大の高さ、MP4/AVC優先) →
  分離型 (映像720p上限・H.264優先、音声は原音トラック・AAC/m4a優先) →
  DASH → HLS (最後のフォールバック)。SABR等でURLでないもの、
  TORRENT/SS/HLS配信、.mpd/.m3u8 URLは直接再生候補から除外し、
  判断材料は在庫ログに残す。選んだ方式と画質を診断ログと
  プレイヤーのメタ表示に出す (例: 「720p 分離型」「360p 一体型」「HLS」)。
- Media3 ExoPlayer 1.11.2へ移行 (MediaPlayer依存コードは置き換え)。
  依存AARはGoogle Mavenから取得して `deps/` に固定
  (exoplayer/hls/dash/common/container/datasource/decoder/extractor/database
  + annotation-experimental/exifinterface、推移的JARはGuava等。media3-uiは未使用)。
  既存SurfaceViewへ接続し、分離型は `MergingMediaSource` で合体再生。
  手動ビルドでAARの `classes.jar`・`res`・`assets`・`jni`・`libs/*.jar` を
  展開同梱し、JAR/AAR内非クラスリソース、Media3 dex/リソース
  (`exo_download_*`) の含有をビルド時に確認。AAR Manifest相当の
  `ACCESS_NETWORK_STATE` をアプリManifestへ追加。
- バッファ設定: `DefaultLoadControl` で最小30秒/最大120秒、
  再生開始2.5秒・再バッファ後5秒。buffering表示は%+先読み秒数。
  診断ログはSTATE_READY/BUFFERING/ENDED、isPlaying/isLoading、
  エラーコード名、動画サイズ、最初のフレーム、位置ハートビートを記録。
  停滞検知は位置も先読みも10秒進まない場合に自動復旧 (最大2回、位置保持)。
  オーディオフォーカスは現時点では申請しない (まるチャーム合体時に検討)。
- versionName 0.4 / versionCode 5。同じapplicationId・同じ署名鍵。

### 検証
- ローカルビルド成功、`apksigner verify` OK (証明書は0.3と同一)、
  `aapt2 dump badging` (versionCode 5 / versionName 0.4)、
  APK内リソース (publicsuffixes.gz、META-INF/services、Media3リソース) と
  dex (ExoPlayer/MergingMediaSource/HlsMediaSource/DashMediaSource) 含有確認済み。
- APKサイズ: 0.3の2,895,455 bytesから0.4は5,615,721 bytes
  (+2,720,266 bytes、Media3+Guava等の追加による)。
- エミュレータ run 52759621753 **成功** (commit 0be76f4、private確認済み):
  APK内依存リソースとMedia3 dex/リソース含有確認、メイン画面の
  「診断をコピー」あり、丸画面ボタンでフォールバック通常起動し丸画面ホーム表示、
  検索20件、1件目タップでプレイヤー到達、FATALなし。
  ただし再生自体はデータセンターIPのbot判定
  (`SignInConfirmNotBotException`) で動画情報取得段階で止まり、
  ストリーム在庫ログとExoPlayer再生には到達しなかった。
  エラー表示と診断行の確認まで。分離型合体再生・在庫内容・
  止まらなくなるかは実機確認が必要。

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
