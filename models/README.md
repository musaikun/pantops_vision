アプリが最初に1回だけ取りに来る認識モデル。

[D-FINE-S](https://huggingface.co/ustc-community/dfine-small-obj365)（Objects365 で学習、Apache License 2.0。元は [Peterande/D-FINE](https://github.com/Peterande/D-FINE)）を `tools/export_dfine.py` で LiteRT に変換した物。
変えた所: 入力を480×480に固定、前半（GPU）と後半（CPU）に分割、後半の計算の形。

中身を変えるときは別の名前で足す。アプリは commit とハッシュを固定して取りに来る（`Models.kt`）。
