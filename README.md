# pantops_vision

スマホのカメラで棚卸を進める、pantops の拡張機能（Pantops Vision）の設計と検証。
今は **検証の段階**。カメラに写った物の名前と個数をその場で出すところまで動く。

- [調査・設計・技術選定](docs/design.md)
- [検証計画](docs/verification-plan.md)

## アプリ（Android）

開くとすぐ数え始める。モードの切り替えも、確定の操作も無い。

- 棚に沿ってゆっくり動かす。空間の位置で物を覚えるので、写らなくなった物も合計に残り、戻ってきても足さない
- 見つけた物を枠で囲み、品目名を出す。同じ物が並んでいたら1つに囲み、「醤油　5」のように出す
- **物に触れて品目を選ぶと覚える。** 似た見た目の物すべてに名前が付く。数えたくない物は「数えない」で外す（もう一度選ぶと戻る）
- 名前がまだの物は白い点。薄い点は位置を測っている途中で、まだ数えていない。小さな点は数え終えた場所、灰色の点は数えない物
- 左上に品目ごとの合計。触れるとコピーできる
- 「メニュー」に、合計・最初から数える・品目の一覧を読み込む・位置の測定・診断
- 品目の一覧は、pantops の棚卸で書き出した CSV を開くか、品目名を1行に1つずつ貼り付ける。使うのは品目名だけ
- 奥に隠れた物は入らない。数えた後に物を動かすと、二重に数える。合計はアプリを終了すると消える
- 認識は端末の中だけで行う。映像は保存も送信もしない。覚えた品目は、名前と見た目を表す数字だけを端末に置く
- ARCore に対応していない機種では、今写っている物だけを数える

物を見つけるのは [D-FINE-S](https://huggingface.co/ustc-community/dfine-small-obj365)（Objects365 で学習。`tools/export_dfine.py` で変換し、`models/` に置いた）、品目を見分けるのは [SigLIP 2 base](https://huggingface.co/litert-community/SigLIP2-base-patch16-224)（どちらも Apache 2.0）。アプリには入れず、最初に開いたとき1回だけ取ってきて（約228MB）、中身をハッシュで確かめる。
写真でアプリの計算とモデルをつないで確かめるには `tools/check_model.py`。

### 遅いとき

「メニュー」→「診断」で、認識の速さ、機種、GPU を使えない理由が分かる。コピーできる（自動では送らない）。
GPU は設定を変えて3通り試し、だめなら CPU で動く。GPU の答えが CPU と違うときも、次の方法に替える。

### 更新

新しい版があると、画面の下に「0.4.1 に更新」と出る。押すと取ってきて入れる（約18MB。覚えた品目と認識モデルは残る）。
確認の画面が出るのは最初だけ。Android 12 以降なら2回目からは省かれることがある。

出す側は、`android/app/build.gradle.kts` の `versionCode` と `versionName` を上げて `main` に push するだけ。
[release.yml](.github/workflows/release.yml) がテストしてから [Releases](https://github.com/musaikun/pantops_vision/releases) に出す。
署名の鍵は GitHub の secret `SIGNING_KEY_BASE64`（鍵のファイルを base64 にした物）。**鍵が変わると上書きできなくなるので、なくさないこと。**

## 位置の測定（段階A）

隣り合う缶を、空間の位置だけで区別できるかを測る。画像認識は使わない。

1. 缶20本以上に小さな目印（点やシール）を付け、1番から順番を決める
2. 1周目: 中央の＋を目印に合わせて「記録」。全部終わったら「次の周へ」
3. 「離れて戻る」を選び、3m以上歩いて、別の角度から同じ順番で記録する
4. 「結果」で判定を見て、CSVを送る

「その場で」の周は、手ぶれとねらいのずれだけを知るためのもの。判定には入らない。
測定は1件ごとに端末へ保存する（`Android/data/app.pantops.vision/files/`。アプリを消すと一緒に消える）。

### 要るもの

Android 7.0 以上（64ビット）。位置の測定だけは ARCore 対応の機種が要る。[対応一覧](https://developers.google.com/ar/devices)で Supports Depth API の付いた機種がよい。

### ビルド

JDK 17 以上と Android SDK（platform 36）。

```bash
cd android && ./gradlew testDebugUnitTest lintDebug assembleDebug
```

APK は `android/app/build/outputs/apk/debug/app-debug.apk`。
デバッグ用の署名はビルドした環境ごとに違う。別の環境で作った APK を入れるときは、CSVを送ってから前のアプリを消す。

## 公開リポジトリの注意

店の映像・測定結果・鍵は入れない。
