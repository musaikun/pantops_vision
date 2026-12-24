"""写真で、アプリと同じ計算（Kotlin）と本物のモデルをつないで確かめる。

使い方: python3 tools/check_model.py <モデルのフォルダ> <写真のフォルダ>
要る物: pip install ai-edge-litert pillow numpy、Android SDK（ANDROID_HOME）
Kotlin の前処理 → モデル1段目 → Kotlin の候補選び → モデル2段目 → Kotlin の後処理 の順に往復する。
"""
import os, pathlib, subprocess, sys, tempfile
import numpy as np
from ai_edge_litert.interpreter import Interpreter
from PIL import Image

models, photos = map(pathlib.Path, sys.argv[1:3])
android = pathlib.Path(__file__).resolve().parent.parent / "android"
work = pathlib.Path(tempfile.mkdtemp())
first, second = (Interpreter(str(models / f"rfdetr_graph{x}_fp16.tflite"), num_threads=4) for x in "AB")
for m in (first, second):
    m.allocate_tensors()


def kotlin():
    extra = os.environ.get("GRADLE_ARGS", "").split()
    subprocess.run(
        ["./gradlew", "-q", *extra, "testDebugUnitTest", "--rerun", "--tests", "*RfDetrTest.realModel"],
        cwd=android, env={**os.environ, "VISION_FIXTURE": str(work)}, check=True,
    )


def run(model, arrays):
    for d in model.get_input_details():
        n = int(np.prod(d["shape"]))
        model.set_tensor(d["index"], next(a for a in arrays if a.size == n).reshape(d["shape"]))
    model.invoke()
    return {model.get_tensor(d["index"]).size: model.get_tensor(d["index"]) for d in model.get_output_details()}


names = []
for p in sorted(photos.glob("*.jpg")):
    im = Image.open(p).convert("RGBA")
    im.thumbnail((640, 640))
    (work / f"{p.stem}.rgba").write_bytes(im.tobytes())
    (work / f"{p.stem}.size").write_text(f"{im.width} {im.height}")
    names.append(p.stem)
load = lambda n: np.fromfile(work / n, "<f4")
kotlin()
memory = {}
for n in names:
    out = run(first, [load(f"{n}.input")])
    out[576 * 91].tofile(work / f"{n}.cls"); out[576 * 4].tofile(work / f"{n}.coord"); memory[n] = out[576 * 256]
kotlin()
for n in names:
    out = run(second, [memory[n], load(f"{n}.top")])
    out[300 * 4].tofile(work / f"{n}.boxes"); out[300 * 91].tofile(work / f"{n}.logits")
kotlin()
for n in names:
    print(n, (work / f"{n}.txt").read_text())
