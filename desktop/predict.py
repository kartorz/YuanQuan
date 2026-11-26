"""Run the exported phone model on a new image on the computer."""
import argparse
import hashlib
import json
import os
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description="用导出的 LiteRT 模型识别一张新照片")
    parser.add_argument("image", type=Path)
    parser.add_argument("--runs", type=Path, default=Path("runs"))
    parser.add_argument("--run", help="指定实验 ID；默认使用已发布的最新模型")
    args = parser.parse_args()
    os.environ["CUDA_VISIBLE_DEVICES"] = "-1"
    os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "2")
    import numpy as np
    import tensorflow as tf
    from PIL import Image, ImageOps

    run_id = args.run or json.loads((args.runs / "current.json").read_text())["run_id"]
    directory = args.runs / run_id
    metadata = json.loads((directory / "metadata.json").read_text())
    model = (directory / "model.tflite").read_bytes()
    if hashlib.sha256(model).hexdigest() != metadata["sha256"]:
        parser.error("模型文件校验失败")
    size = metadata["image_size"]
    with Image.open(args.image) as source:
        rgb = ImageOps.exif_transpose(source).convert("RGB")
        pixels = np.asarray(rgb.resize((size, size), Image.Resampling.NEAREST), dtype=np.float32)[None]
    interpreter = tf.lite.Interpreter(model_content=model, num_threads=2)
    interpreter.allocate_tensors()
    interpreter.set_tensor(interpreter.get_input_details()[0]["index"], pixels)
    interpreter.invoke()
    scores = interpreter.get_tensor(interpreter.get_output_details()[0]["index"])[0]
    result = [{"label": metadata["labels"][int(i)], "score": float(scores[i])}
              for i in np.argsort(-scores)[:3]]
    print(json.dumps({"run_id": run_id, "predictions": result}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
