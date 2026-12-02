# アマチュアミュージック（AmateurMusic）

配信に乗らない自作曲のための棚。自分の生成曲の棚。
設計正本: `~/workspace/goals/ai-4/files/`（CONCEPT_v2 / FLOW_v1 / MOCK_v1 / SPEC_v1、いずれも承認済み）

## デザイン
- v0.2.0（versionCode 2）で Apple Music 風に全面刷新（本人の指示）：アクセントは Apple Music レッド `#FA243C`、ライトは白基調／ダークは真っ黒基調、大きな太字タイトル、角丸アートワーク＋2段組みの曲行、「いま」は大きなアートワーク＋細いシークバー＋大きな丸い再生ボタン、タブバーは半透明＋選択中は赤。Apple のロゴ・商標アセットは不使用。機能・挙動は v0.1.0 から変更なし

## 画面（3つだけ）
- **棚**: 確定済み全曲＋「続き」1件＋絞り込み3種（最近作った／★だけ／まだ聞いてない）
- **いま**: 再生・停止（特大ボタン）・シーク／バージョン切替（v1⇄v2聞き比べ）／歌詞・プロンプト表示／★（残すと決めた印）／スリープタイマー（固定時間 15・30・60分）
- **入れる**: 自動で確定できなかった曲だけ。束ね先決定／歌詞・プロンプト貼り付け／棚へ送る

## 仕組み
- 取り込み: MediaStore で Downloads の音声を走査＋ContentObserver で新規を自動取り込み（初回に1回だけ許可、後回し可）
- 束ね判定: ファイル名・メタ情報ベースの分類のみ（AI評価なし）。決められないものは嘘で束ねず「入れる」へ
- 再生: Media3（ExoPlayer＋MediaSession）。バックグラウンド再生・ロック画面／イヤホン操作・続きから再生
- データ: 端末内のみ（アプリ内ストレージ）。クラウド同期・外部送信なし
- 初回はサンプル曲（生成WAV・歌詞・プロンプト付き）で空でない棚から始まる

## ビルド（このVM）
```bash
./build.sh assembleDebug          # ビルド
./build.sh testDebugUnitTest      # JVM検証（単体＋状態遷移＋スクリーンショット）
ROBORAZZI_RECORD=1 ./build.sh testDebugUnitTest --tests "*ScreenScreenshotTest*"  # ゴールデン再記録
```
- Gradle 8.9 / JDK 21 / in-process、依存はローカルミラー経由（build.sh が面倒を見る）
- 署名はプロジェクト専用キーストア（`.local/amateur.keystore`、gitignore対象）を debug/release 両方に使用
- 交付APK: `dist/AmateurMusic_<versionCode>.apk`

## 未検証（実機待ち）
- 実機での色の見え方・特大再生ボタンの押しやすさ・歌詞スクロール感
- Suno等の実ダウンロードファイルでの束ね判定の精度
- Android機種差（Scoped Storage周りのフォルダ許可）
- 長時間バックグラウンド再生の電池影響
