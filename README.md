# pantops_vision

スマホのカメラで棚卸を進める、pantops の拡張機能（Pantops Vision）の設計と検証。
今は **検証の段階**。カメラに写った物の名前と個数をその場で出すところまで動く。

- [調査・設計・技術選定](docs/design.md)
- [検証計画](docs/verification-plan.md)

## アプリ（Android）

開くとすぐカメラが動く。確定の操作は無い。

- 見つけた物を枠で囲み、とらえている間だけ枠の上に名前を出す
- 画面の上に、**今写っている物**の名前と個数を出す。写っていない分は足さない
- 認識は端末の中だけで行う。映像は保存も送信もしない
- 名前は「瓶・ボトル」「カップ」などの大まかな種類。**店の品目名はまだ出ない。缶と箱は学習済みの種類に無い**
- 右下の「位置の測定」が段階A（下）

認識モデルは [RF-DETR Nano の LiteRT 版](https://huggingface.co/litert-community/RF-DETR-Nano-LiteRT)（Apache 2.0）。ビルドのときに取ってきて、中身をハッシュで確かめる。
写真でアプリの計算とモデルをつないで確かめるには `tools/check_model.py`。

## 位置の測定（段階A）

隣り合う缶を、空間の位置だけで区別できるかを測る。画像認識はまだ無い。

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
