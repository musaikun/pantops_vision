# pantops_vision

棚の缶・瓶・箱をスマホのカメラで数え、人が確定した数を在庫サービスへ渡すアプリ。
pantops とは別の製品で、Android と iPhone のネイティブ対応を目指す。今は **Android の段階A（位置の精度の検証）**。

- [要件定義](docs/requirements.md)
- [検証計画](docs/verification-plan.md)

## 段階A のアプリ

隣り合う缶を、空間の位置だけで区別できるかを測る。画像認識はまだ無い。

1. 缶20本以上に小さな目印（点やシール）を付け、1番から順番を決める
2. 1周目: 中央の＋を目印に合わせて「記録」。全部終わったら「次の周へ」
3. 「離れて戻る」を選び、3m以上歩いて、別の角度から同じ順番で記録する
4. 「結果」で判定を見て、CSVを送る

「その場で」の周は、手ぶれとねらいのずれだけを知るためのもの。判定には入らない。
測定は1件ごとに端末へ保存する（`Android/data/app.pantops.vision/files/`。アプリを消すと一緒に消える）。

### 要るもの

ARCore 対応の Android。[対応一覧](https://developers.google.com/ar/devices)で Supports Depth API の付いた機種がよい。

### ビルド

JDK 17 以上と Android SDK（platform 36）。

```bash
cd android && ./gradlew testDebugUnitTest lintDebug assembleDebug
```

APK は `android/app/build/outputs/apk/debug/app-debug.apk`。
デバッグ用の署名はビルドした環境ごとに違う。別の環境で作った APK を入れるときは、CSVを送ってから前のアプリを消す。

## 公開リポジトリの注意

店の映像・測定結果・鍵は入れない。
