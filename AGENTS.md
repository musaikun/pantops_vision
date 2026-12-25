# AGENTS.md — Pantops Vision（全agent共通の指示）

スマホのカメラで棚卸を進める、[pantops](https://github.com/musaikun/inventory) の拡張（Android・Kotlin）。今は**検証の段階**。

迷ったら次を優先する: **測れたものだけを出す（推し量って数や形を作らない）**、**手入力・音声より速い**、**映像を外へ出さない**。

開発の基準は inventory の `AGENTS.md` を元に、Android に合う物だけを選んだ（→ [V-001](docs/decisions.md)）。
このファイルが共通の指示の正本。`CLAUDE.md` は差分だけを持つ。

## 読む順番

1. このファイルと `node scripts/status.mjs`（残っているタスク・直近の作業・古い文書の候補）
2. 作業に関係する物だけ

| 作業 | 読むもの |
|---|---|
| 機能の追加・仕様変更 | [設計](docs/design.md) の関係する節、[チェックリスト](docs/feature-checklist.md) |
| 精度・速さを測る | [検証計画](docs/verification-plan.md) |
| コード・テスト・CI・配布 | [Android の基準](docs/standards/android.md) |
| 事故・ハマりどころ | [学び](docs/lessons.md) |
| 決めたことの根拠 | [判断](docs/decisions.md) |

状態の正本は [`docs/task-list.md`](docs/task-list.md)。

## 作業の進め方

- 始める前に `git status -sb` で branch と既存の差分を見る。ほかの人の差分を上書きしない
- 着手するタスクは `task-list.md` の状態を `進行中` にする。終わったら行を消す
- User が明示していない設計の判断は、実装の前に User に確かめる。決まったら `decisions.md` に1行足す
- 動作・画面・送る情報・費用を変えたら、README と設計も同じタスクで直す
- 移す・直す・機能を足すは別の commit。直すのは通ったところだけ
- 前の commit の不具合を直すときは、本文に元の commit の SHA（7文字以上）を書く
- 認識の数字（しきい値・見つけた割合）を文書に書くときは、何の写真で何件測ったかも書く。測っていない数字には【仮】を付ける
- 通過の基準は、結果を見てから緩めない。関門を緩める変更は User の承認を得る
- pantops 側（Worker・データの形）を変える案は、inventory の `docs/proposals.md` に出す

## 文書

- `docs/` の文書（sessions を除く）は、先頭に `summary`（1行）と `status`（現行／規範／記録）を持つ
- 現行の文書は `covers`（説明しているコード）と `reviewed`（コードと突き合わせた日）も持つ。突き合わせていないのに `reviewed` を書かない
- 本文に「最終更新:」を書かない
- 作業の記録は [`docs/sessions/`](docs/sessions/README.md) に1件1ファイル。役目を終えた文書は消す（git で読める）

## push の前の検証

実行していない検査を成功と報告しない。

- 毎回: `node scripts/check.mjs`（関門・数秒）
- **一旦、テストと CI は回さない（V-003）**。戻すまで、下の「コードを触ったら」と「CI の結果を確かめて」は止める。報告には「テスト未実行」と書く
- コードを触ったら: `cd android && ./gradlew testDebugUnitTest lintDebug assembleDebug`（関門）
- 認識の前後の計算・モデルを変えたら: `tools/check_model.py`（写真とモデルをつないで確かめる）
- カメラ・AR・GPU の動きは実機でしか確かめられない。未確認ならそう書き、`task-list.md` に残す
- **push したら CI の結果を確かめてから終える。赤なら、新しい作業より先に直す**

## branch・版・配布

- **`main` への push は、そのまま利用者への配布になる**（`release.yml`）。作業は別の branch で行い、`main` へ入れるのは User の明示依頼があるとき
- `main` の履歴を書き換えない。アプリは commit を固定してモデルを取りに来る
- **アプリの中身（`android/app/src/main`）を変えて `main` へ入れるときは、`versionCode` を +1 し、`versionName` も上げる**。修正 = patch、機能 = minor。
  上げる前に `git fetch origin main` で今の値を見る
- 文書・テスト・CI だけの変更では上げない。上げると、利用者に約50MBの更新が出る
- `main` の最後の commit の本文は、そのまま配布の説明になる。利用者に分かる言葉で書く
- commit・PR・コードに AI の model の ID を書かない（アプリが使うモデルの指定は除く）

## 公開リポジトリ

店の映像・写真・測定結果・品目の一覧・鍵を入れない。issue・PR・作業の記録にも書かない。
