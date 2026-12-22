# アマチュアミュージック（AmateurMusic）

配信に乗らない自作曲のための棚。
設計正本: `~/workspace/goals/ai-4/files/`（CONCEPT_v2 / FLOW_v1 / MOCK_v1 / SPEC_v1、いずれも承認済み）

## 変更履歴（要点）
- v0.14.0（versionCode 14）：最新の安定版への更新と、見た目の整理（機能の追加・削除なし）。①ビルド環境を更新：Gradle Wrapper 9.9.4（以前は Wrapper 無しで Gradle 8.9）、Android Gradle Plugin 8.7.3→9.5.3、Kotlin 2.4.0→2.5.0、compileSdk 35→37.2 / targetSdk 35→37、build-tools 35.0.0→37.0.0。AndroidX core 1.13.1→1.19.1、activity 1.9.3→1.13.0、recyclerview 1.3.2→1.4.0、coroutines 1.8.1→1.11.0、Media3 1.4.1→1.11.1、Robolectric 4.16.1→4.18.1、Roborazzi 1.40.0→1.82.0。AGP 9 の組み込み Kotlin に合わせ、アプリ側の Kotlin プラグイン指定は外した。②デザイン：赤を「選択・いちばんの操作・いまの状態」だけに限定。空の☆、止まっているスリープタイマー、コピー、件数バッジ、破棄・外す・削除の文字は補助色か本文色へ。押しやすい面積を 48dp に揃えた箇所と、読み上げ用の名前（設定、前の曲、次の曲、シャッフル、リピート、お気に入り、キューの上下）を足した。方針の不足分は `docs/ART_DIRECTION.md` 0.14 に追記。
- v0.13.0（versionCode 13）：接続制限の見直し・CI追加・整理（機能追加なし）。①再生サービスへの接続制限を緩和：再生操作（Playerの標準コマンド）と再生中メタデータはすべてのコントローラに許可（メーカー独自のBluetooth／イヤホン／ウォッチ／車載機が拒否されて操作不能になるのを避ける）。ライブラリのブラウズ（曲一覧）は自アプリ・システム信頼済み・通知・Android Auto・既知のシステムパッケージのみ、スリープタイマー等のカスタムコマンドは自アプリのみ。②スクリーンショットテストの日付依存を除去（サンプルデータの時計をテストで固定。本番は現在時刻のまま）。③変更履歴的なコメントを「現在の仕様とその理由」へ整理（挙動不変）。④GitHub Actions の CI を追加（push／PRで assembleDebug と testDebugUnitTest）。
- v0.12.0（versionCode 12）：一覧の差分更新化と MainActivity の責務分割（見た目・操作は v0.11.0 と同じ。内部構造のみ）。①棚・入れる・再生シートの「つぎ」を RecyclerView＋ListAdapter/DiffUtil 化：状態が変わるたびに全部作り直すのをやめ、変わった行だけ更新する。スクロール位置（タブごと）・検索欄のフォーカスとカーソル・大見出しの縮小はそのまま保たれる。1,000曲でも作られる行Viewは画面分程度②MainActivity（約2,650行）を責務ごとのクラスへ分割（約440行に）：再生制御（接続・Gate・フォールバック）／キュー／再生シート／タブバー・ミニプレイヤー／曲への操作とダイアログ／取り込み・権限・バックアップ／試聴／ジャケ読込③v0.11.0 を初めて実ビルド・実テストして検証（ビルド成功・テスト132件合格。コードの修正は不要だった）
- v0.11.0（versionCode 11）：毎日使える信頼性の底上げ（コードレビュー指摘の一括対応）。①スリープタイマー・続き位置・再生履歴・キューをサービス側へ移管（画面を閉じても正しく止まる／記録される）②ライブラリJSONの破損時は `.corrupt-<日時>` へ退避→`.bak`から復旧、書き込みは tmp→fsync→rename、自動バックアップ有効化、設定から書き出し／読み込み③削除・外す・消えたファイルはその曲のキュー項目だけを除去④「つぎ」をシャッフル順で表示⑤大量曲対策（ID索引・書き込み分離・ジャケットのLRU/縮小デコード・MediaItemにURI参照）⑥取り込み先に Music を追加、消えたファイルの掃除、MediaStore変更のデバウンス、別アーティスト同名曲を誤束ねしない安全策⑦通知・ロック画面のメタデータ拡充、日本語の曲名順、ウィジェットの再生/次へ、セッション接続の許可制
- v0.3.0（versionCode 3）：UX審査v2（UX_REVIEW_v2_IMPL）の重大3件を解消。①誤束ねを外す導線（いま画面「このバージョンを外す（入れるへ戻す）」→ Library.unbundleVersion で未確定に戻し、束ね直し／新規化できる。最後の1バージョンを外すと曲も消え、続き位置も消える）②許可の行き止まり解消（棚の右上に歯車＝取り込み設定、許可が無い間は棚に「取り込みは止まっています＋許可する」の行が残り、再要求不可の状態では端末設定への案内を出す）③棚の曲への歌詞・プロンプト後付け（いま画面「歌詞・プロンプトを編集」から歌詞／プロンプト／サービス／モデルを編集し setSongText で保存）

## デザイン
- v0.2.0（versionCode 2）で Apple Music 風に全面刷新（本人の指示）：アクセントは Apple Music レッド `#FA243C`、ライトは白基調／ダークは真っ黒基調、大きな太字タイトル、角丸アートワーク＋2段組みの曲行、「いま」は大きなアートワーク＋細いシークバー＋大きな丸い再生ボタン、タブバーは半透明＋選択中は赤。Apple のロゴ・商標アセットは不使用。機能・挙動は v0.1.0 から変更なし

## 画面（タブ2つ＋ミニプレイヤー＋展開シート）
- **棚**: 確定済み全曲＋「続き」1件＋絞り込み3種（最近作った／★だけ／まだ聞いてない）
- **入れる**: 自動で確定できなかった曲だけ。束ね先決定／歌詞・プロンプト貼り付け／棚へ送る。棚から外したバージョンもここに戻ってくる
- **ミニプレイヤー＋展開シート**: 再生の常設面はミニプレイヤー（曲名＋再生／停止）。タップで上に広がる展開シートに、再生・停止・シーク／バージョン切替（v1⇄v2聞き比べ）／歌詞・プロンプト表示／★（残すと決めた印）／スリープタイマー（5〜60分・この曲の終わり。再生サービス側で動くので画面を閉じても止まる）が入る
- **ウィジェット**: 最後に聞いた曲（ジャケットがあれば表示）＋再生/一時停止・次へ。残りの面をタップでアプリを開く

## 仕組み
- 取り込み: MediaStore で Download / Recordings / Music の音声を走査＋ContentObserver（1.5秒デバウンス）で新規を自動取り込み（初回に1回だけ許可、後回し可）。走査が成功したときだけ、MediaStoreから消えたファイルのバージョン／未確定を掃除する（読めないだけのものは消さない）。別端末への復元後は同名ファイルへ自動で張り直す。Musicフォルダ等でアーティストが既存バージョンと異なる同名曲は束ねず「入れる」へ
- 束ね判定: ファイル名・メタ情報ベースの分類のみ（AI評価なし）。決められないものは嘘で束ねず「入れる」へ
- 再生: Media3（ExoPlayer＋MediaSession）。バックグラウンド再生・ロック画面／イヤホン操作・続きから再生
- データ: 端末内のみ（アプリ内ストレージ）。クラウド同期・外部送信なし。`amateur-library.json`（曲・バージョン・未確定・無視リスト）と `amateur-library-state.json`（続き位置・履歴。再生中は数秒ごとに更新される小さなファイル）の2本。書き込みは tmp→fsync→rename、読めないファイルは `.corrupt-<日時>` に退避して `.bak` から復旧。Android の自動バックアップ対象はこの2ファイルだけ（ジャケットキャッシュ・サンプル・取り込みコピーは除外）。設定（歯車）から JSON の書き出し／読み込みもできる
- 再生サービスの責務: スリープタイマー／続き位置の保存／再生履歴／キューの永続化と復元／ウィジェットの再生状態。画面（Activity）はこれらを表示・指示するだけ。接続できるのは自アプリ・システムUI（通知・ロック画面・ヘッドセット）・Android Auto のみ
- 初回はサンプル曲（生成WAV・歌詞・プロンプト付き）で空でない棚から始まる

## コード構成
- `MainActivity`：組み立て（ビュー階層・コントローラの結線）、`render()` の指揮、`ScreenCallbacks` の委譲、ライフサイクルだけ
- `app/`：`AppState`（画面状態）／`AppEnv`（activity・library・io）／`PlaybackController`（再生サービス接続・PlaybackGate・ローカルフォールバック・トランスポート・スリープ）／`QueueController`／`SheetController`（展開シートの開閉・ドラッグ・描画）／`AppChrome`（タブバー・ミニプレイヤー・インセット）／`SongActions`（曲・入れるファイルへの操作と確認ダイアログ）／`ImportController`（権限・スキャン・手動追加・バックアップ）／`AuditionController`／`ArtworkLoader`
- `ui/`：`ShelfList`・`InboxList`・`SheetList`（それぞれ RecyclerView＋DiffUtil。行の組み立ては `*Items.build` の純粋関数）、`Screens.kt`（`Ui.*` 共通パーツとアイコン）、`SheetDragLayout`、`Motion`
- `playback/`：`PlaybackService` ほか、画面を持たない再生ロジック
- `data/`：ライブラリ・ストア・スキャナ

## ビルド（このVM）
```bash
./build.sh assembleDebug          # ビルド
./build.sh testDebugUnitTest      # JVM検証（単体＋状態遷移＋スクリーンショット）
ROBORAZZI_RECORD=1 ./build.sh testDebugUnitTest --tests "*ScreenScreenshotTest*"  # ゴールデン再記録
```
- Gradle Wrapper 9.9.4 / JDK 21 / in-process、依存はローカルミラー経由（build.sh が面倒を見る）。初回の `./gradlew` は Gradle 本体を services.gradle.org から取得する
- 署名はプロジェクト専用キーストア（`.local/amateur.keystore`、gitignore対象）を debug/release 両方に使用
- 交付APK: `dist/AmateurMusic_<versionCode>.apk`

## ビルド（build.sh が無い環境：CI・クラウド等）
```bash
export ANDROID_HOME=<Android SDK>      # platforms;android-37.2 / build-tools;37.0.0 / platform-tools。local.properties に sdk.dir=... でも可（コミットしない）
./gradlew assembleDebug                # 版は gradle/wrapper（Gradle 9.9.4）
AMATEUR_ROBOLECTRIC_ONLINE=1 ./gradlew testDebugUnitTest   # Robolectric の android-all を Maven Central から取得
```
- `AMATEUR_ROBOLECTRIC_ONLINE=1` を付けない場合は従来どおり（`.local/tmp`・`.local/robolectric-deps` のオフライン jar を使用）
- `.local/` のキーストアが無い環境では AGP の既定デバッグ署名になる（交付用の署名APKではない）
- **注意**：クラウド環境・CIで作るAPKはデバッグ署名で、プロジェクト専用鍵（`.local/amateur.keystore`）で署名された既存インストールには上書きできない（署名不一致）。実機配布用は手元VMの `./build.sh assembleDebug` で作る

## CI（GitHub Actions）
`.github/workflows/ci.yml`：main への push・pull_request・手動実行で JDK 21・Android SDK 37.2・build-tools 37.0.0・Gradle Wrapper 9.9.4 により `./gradlew assembleDebug testDebugUnitTest`（`AMATEUR_ROBOLECTRIC_ONLINE=1`）を実行。Robolectric が取りに行く jar は次の実行のために残す。失敗時はテストレポートを artifact（`test-reports`）に保存。署名鍵は CI に無いためデバッグ署名でビルドが通る。使う Actions は、Node.js 20 の廃止警告を避ける安定版（checkout v7、setup-java v6、setup-android v4、setup-gradle v6、cache v6、upload-artifact v7）。

## 未検証（実機待ち）
- v0.14.0 の見た目を実機とダークモードで見たとき（空の☆、止まっているスリープタイマー、コピー、件数バッジ、破棄・削除の文字が、赤い主ボタンより静かであること）。JVM のスクリーンショットはライトモードのみ
- 読み上げ（TalkBack）で「設定」「お気に入りにする」「前の曲」「次の曲」「シャッフル、オフ」「リピート、オフ」「入れる、未確定の曲あり」が意図どおり読まれるか
- targetSdk を 37 にしたあとの実機（戻る操作で再生シートが先に閉じるか、大きい画面での表示）
- ウィジェットの再生／次へのボタンは 44dp のまま。実機の押しやすさは未確認
- 実機での色の見え方・特大再生ボタンの押しやすさ・歌詞スクロール感
- Suno等の実ダウンロードファイルでの束ね判定の精度
- Android機種差（Scoped Storage周りのフォルダ許可）
- 長時間バックグラウンド再生の電池影響
