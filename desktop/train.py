"""CPU image classification → float32 LiteRT model + reproducible experiment."""
import argparse
import hashlib
import html
import json
import os
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path

from data import Dataset


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description="训练图片分类器并导出手机模型")
    parser.add_argument("--data", default="data")
    parser.add_argument("--runs", default="runs")
    parser.add_argument("--architecture", choices=["transfer", "tiny"], default="transfer")
    parser.add_argument("--epochs", type=int, default=12)
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--threads", type=int, default=2)
    parser.add_argument("--evaluate-test", action="store_true", help="最终评估时才查看测试集")
    args = parser.parse_args()
    if min(args.epochs, args.batch_size, args.threads) < 1:
        parser.error("epochs、batch-size、threads 必须大于 0")
    os.environ["CUDA_VISIBLE_DEVICES"] = "-1"
    os.environ.setdefault("TF_CPP_MIN_LOG_LEVEL", "2")
    os.environ.setdefault("KERAS_HOME", str(Path(args.data).resolve() / "keras-cache"))
    import numpy as np
    import tensorflow as tf
    from PIL import Image

    tf.config.threading.set_intra_op_parallelism_threads(args.threads)
    tf.config.threading.set_inter_op_parallelism_threads(1)
    tf.keras.utils.set_random_seed(42)
    ds = Dataset(args.data)
    try:
        ds.assign_splits()
    except ValueError as exc:
        parser.error(str(exc))
    rows = ds.rows()  # Freeze membership for this experiment while the server can keep accepting photos.
    all_labels = ds.labels()
    used_labels = {row["label"] for row in rows}
    labels = [label for label in all_labels if label in used_labels]
    reserved = [label for label in all_labels if label not in used_labels]
    if reserved:
        print(f"跳过尚无照片的预留标签：{', '.join(reserved)}", flush=True)
    if len(labels) < 2:
        parser.error("至少需要两个已有照片的类别")
    for label in labels:
        for split in ("train", "val", "test"):
            if not any(r["label"] == label and r["split"] == split for r in rows):
                parser.error(f"{label} 在 {split} 中没有照片，请继续补充数据后重试")
    run_id = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:6]
    run = Path(args.runs).resolve() / run_id
    run.mkdir(parents=True)
    size = 160
    label_ids = {label: i for i, label in enumerate(labels)}
    write_json(run / "dataset.json", rows)
    write_json(run / "config.json", {**vars(args), "labels": labels, "seed": 42,
                                    "tensorflow": tf.__version__, "image_size": size})

    def pixels(row):
        # Identical contract on Android: EXIF-normalized RGB, stretch to square,
        # nearest-neighbor resize, float32 values in [0,255]. Scaling lives in model.
        with Image.open(ds.root / row["path"]) as image:
            return np.asarray(image.convert("RGB").resize((size, size), Image.Resampling.NEAREST),
                              dtype=np.float32)

    def batches(split, training=False):
        selected = [r for r in rows if r["split"] == split]
        def generate():
            for row in selected:
                yield pixels(row), np.int32(label_ids[row["label"]])
        result = tf.data.Dataset.from_generator(generate, output_signature=(
            tf.TensorSpec((size, size, 3), tf.float32), tf.TensorSpec((), tf.int32)))
        result = result.apply(tf.data.experimental.assert_cardinality(len(selected)))
        if training:
            result = result.shuffle(min(len(selected), 256), seed=42)
        return result.batch(args.batch_size).prefetch(1)

    inputs = tf.keras.Input(shape=(size, size, 3), name="rgb_0_255")
    if args.architecture == "transfer":
        x = tf.keras.layers.Rescaling(1 / 127.5, offset=-1)(inputs)
        base = tf.keras.applications.MobileNetV2(input_shape=(size, size, 3), alpha=.35,
                                                 include_top=False, weights="imagenet")
        base.trainable = False
        x = base(x, training=False)
    else:
        x = tf.keras.layers.Rescaling(1 / 255)(inputs)
        for filters in (16, 32, 64):
            x = tf.keras.layers.Conv2D(filters, 3, padding="same", activation="relu")(x)
            x = tf.keras.layers.MaxPooling2D()(x)
    x = tf.keras.layers.GlobalAveragePooling2D()(x)
    x = tf.keras.layers.Dropout(.2)(x)
    outputs = tf.keras.layers.Dense(len(labels), activation="softmax")(x)
    model = tf.keras.Model(inputs, outputs)
    model.compile(optimizer=tf.keras.optimizers.Adam(1e-3),
                  loss="sparse_categorical_crossentropy", metrics=["accuracy"])
    history = model.fit(batches("train", True), validation_data=batches("val"), epochs=args.epochs,
                        callbacks=[tf.keras.callbacks.EarlyStopping(
                            monitor="val_loss", patience=3, restore_best_weights=True)])
    model.save(run / "model.keras")
    converter = tf.lite.TFLiteConverter.from_keras_model(model)
    converter.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS]
    tflite = converter.convert()
    (run / "model.tflite").write_bytes(tflite)
    # Exercise the actual exported artifact and record agreement with Keras.
    interpreter = tf.lite.Interpreter(model_content=tflite, num_threads=args.threads)
    interpreter.allocate_tensors()
    input_info, output_info = interpreter.get_input_details()[0], interpreter.get_output_details()[0]
    example = pixels(next(r for r in rows if r["split"] == "val"))[None, ...]
    interpreter.set_tensor(input_info["index"], example)
    interpreter.invoke()
    mobile_output = interpreter.get_tensor(output_info["index"])
    desktop_output = model(example, training=False).numpy()
    np.testing.assert_allclose(mobile_output, desktop_output, rtol=1e-3, atol=1e-4)
    metadata = {"schema_version": 1, "run_id": run_id, "labels": labels,
                "image_size": size, "input": "float32_rgb_0_255", "resize": "nearest_stretch",
                "sha256": hashlib.sha256(tflite).hexdigest()}
    write_json(run / "metadata.json", metadata)
    report = {"run_id": run_id, "architecture": args.architecture,
              "counts": {s: sum(r["split"] == s for r in rows) for s in ("train", "val", "test")},
              "history": history.history, "labels": labels, "evaluations": {}}
    for split in (["val", "test"] if args.evaluate_test else ["val"]):
        selected = [r for r in rows if r["split"] == split]
        probabilities = model.predict(batches(split), verbose=0)
        truth = np.array([label_ids[r["label"]] for r in selected])
        predictions = probabilities.argmax(axis=1)
        confusion = np.zeros((len(labels), len(labels)), dtype=int)
        mistakes = []
        for i, row in enumerate(selected):
            confusion[truth[i], predictions[i]] += 1
            if truth[i] != predictions[i]:
                mistakes.append({**row, "predicted": labels[predictions[i]],
                                 "confidence": float(probabilities[i, predictions[i]])})
        report["evaluations"][split] = {"accuracy": float(np.mean(truth == predictions)),
                                          "confusion_matrix": confusion.tolist(), "mistakes": mistakes}
    write_json(run / "report.json", report)
    lines = ["<!doctype html><meta charset='utf-8'><title>家庭图片识别实验</title>",
             "<style>body{font:16px sans-serif;max-width:960px;margin:32px auto}"
             "img{width:160px}td,th{padding:8px;border:1px solid #ddd}table{border-collapse:collapse}</style>",
             f"<h1>实验 {html.escape(run_id)}</h1>", "<p>混淆矩阵：行是真实标签，列是预测标签。</p>"]
    (run / "mistakes").mkdir()
    for split, evaluation in report["evaluations"].items():
        lines += [f"<h2>{split} 准确率：{evaluation['accuracy']:.1%}</h2>",
                  "<table><tr><th>真实 / 预测</th>" + "".join(f"<th>{html.escape(s)}</th>" for s in labels) + "</tr>"]
        for label, counts in zip(labels, evaluation["confusion_matrix"]):
            lines.append(f"<tr><th>{html.escape(label)}</th>" + "".join(f"<td>{n}</td>" for n in counts) + "</tr>")
        lines.append("</table><h3>错误样本</h3>")
        for mistake in evaluation["mistakes"]:
            thumb = f"mistakes/{mistake['id']}.jpg"
            with Image.open(ds.root / mistake["path"]) as image:
                image.thumbnail((320, 320))
                image.save(run / thumb)
            lines.append(f"<p><img src='{thumb}'><br>{html.escape(mistake['label'])} → "
                         f"{html.escape(mistake['predicted'])}（{mistake['confidence']:.1%}）"
                         f"<br>照片 ID：{mistake['id']}</p>")
    (run / "report.html").write_text("\n".join(lines), encoding="utf-8")
    with zipfile.ZipFile(run / "bundle.zip", "w", zipfile.ZIP_DEFLATED) as archive:
        for name in ("model.tflite", "metadata.json"):
            archive.write(run / name, name)
    # Publish only after conversion, validation and reports all succeed.
    pointer = run.parent / f".{run_id}.json"
    write_json(pointer, {"run_id": run_id})
    os.replace(pointer, run.parent / "current.json")
    print(f"\n已发布模型：{run_id}\n实验报告：{run / 'report.html'}")
    for split, evaluation in report["evaluations"].items():
        print(f"{split} 准确率：{evaluation['accuracy']:.1%}")


if __name__ == "__main__":
    main()
