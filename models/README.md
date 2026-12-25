アプリが最初に1回だけ取りに来る認識モデル。

[D-FINE-S](https://huggingface.co/ustc-community/dfine-small-obj365)（Objects365 で学習、Apache License 2.0。元は [Peterande/D-FINE](https://github.com/Peterande/D-FINE)）を `tools/export_dfine.py` で LiteRT に変換した物。
変えた所: 入力を480×480に固定、前半（GPU）と後半（CPU）に分割、後半の計算の形。

[SlimSAM-77](https://huggingface.co/nielsr/slimsam-77-uniform)（Apache License 2.0。元は [czg1225/SlimSAM](https://github.com/czg1225/SlimSAM)、さらに元は Segment Anything）を `tools/export_slimsam.py` で変換した物。枠を渡すと物の輪郭を返す。
変えた所: 入力を 1024 から 512 に縮小、重みを半精度に。

中身を変えるときは別の名前で足す。アプリは commit とハッシュを固定して取りに来る（`Models.kt`）。
