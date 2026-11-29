#!/usr/bin/env python3
"""يحوّل لقطات التطبيق (jpg + json) إلى صيغة YOLO ويقسمها train/val.
الاستخدام:
  adb pull /sdcard/Android/data/com.gili.billiards/files/dataset ./dataset
  python3 tools/make_yolo_dataset.py ./dataset ./yolo_data
ثم راجع التصنيفات (خصوصاً solid/stripe) بأداة مثل labelImg أو Roboflow قبل التدريب.
"""
import json, random, shutil, sys
from pathlib import Path

CLASSES = ["cue", "solid", "stripe", "eight"]  # unknown تُتجاهل

def main(src, dst):
    src, dst = Path(src), Path(dst)
    items = sorted(src.glob("*.json"))
    random.Random(0).shuffle(items)
    cut = max(1, int(len(items) * 0.85))
    for split, subset in (("train", items[:cut]), ("val", items[cut:])):
        (dst / "images" / split).mkdir(parents=True, exist_ok=True)
        (dst / "labels" / split).mkdir(parents=True, exist_ok=True)
        for j in subset:
            d = json.loads(j.read_text())
            W, H = d["w"], d["h"]
            lines = []
            for b in d["balls"]:
                if b["cls"] not in CLASSES:
                    continue
                s = 2 * b["r"]
                lines.append(f'{CLASSES.index(b["cls"])} {b["x"]/W:.6f} {b["y"]/H:.6f} {s/W:.6f} {s/H:.6f}')
            shutil.copy(j.with_suffix(".jpg"), dst / "images" / split / (j.stem + ".jpg"))
            (dst / "labels" / split / (j.stem + ".txt")).write_text("\n".join(lines))
    (dst / "data.yaml").write_text(
        f"path: {dst.resolve()}\ntrain: images/train\nval: images/val\nnames:\n" +
        "".join(f"  {i}: {c}\n" for i, c in enumerate(CLASSES)))
    print(f"{len(items)} صورة -> {dst}")
    print("تدريب:  yolo detect train data=data.yaml model=yolov8n.pt imgsz=960 epochs=80")
    print("تصدير:  yolo export model=runs/detect/train/weights/best.pt format=tflite imgsz=960")

if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
