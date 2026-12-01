#!/usr/bin/env python3
"""تدريب نموذج نجاح الضربة من بيانات التطبيق (shots.jsonl).

الاستعمال:
  python train_shots.py 8ball_shots_*.jsonl --out shotmodel.json
  python train_shots.py --selftest            # اختبار ذاتي ببيانات تركيبية

كل سطر = ضربة حقيقية: الضربات المقترحة (مع ميزاتها f) + أيّها اتبعه اللاعب (chosen) + الكرات التي دخلت (out.potted).
التسمية: نجحت إن كانت الكرة الهدف للضربة المتَّبَعة ضمن الكرات الداخلة. نستعمل ميزات f كما سجّلها التطبيق (مصدر واحد للحقيقة).
الناتج shotmodel.json يُستورد من الشاشة الرئيسية في التطبيق (انحدار لوجستي، مرتّب الترتيب فقط، بلا شبكة عصبية ولا ONNX).
"""
import argparse, glob, json, math, random, sys
import numpy as np

N = 6  # يجب أن يطابق ShotModel.N في التطبيق


def load_records(paths):
    recs = []
    for pat in paths:
        for p in glob.glob(pat):
            with open(p, encoding="utf-8") as fh:
                for line in fh:
                    line = line.strip()
                    if not line:
                        continue
                    try:
                        recs.append(json.loads(line))
                    except json.JSONDecodeError:
                        pass
    return recs


def build(recs):
    X, y = [], []
    for r in recs:
        ch = r.get("chosen", -1)
        shots = r.get("shots", [])
        out = r.get("out")
        if ch is None or ch < 0 or ch >= len(shots) or not out:
            continue
        s = shots[ch]
        f = s.get("f", [])
        if len(f) != N:
            continue
        X.append(f)
        y.append(1.0 if s["t"] in out.get("potted", []) else 0.0)
    return np.array(X, float), np.array(y, float)


def auc(y, p):
    pos, neg = p[y == 1], p[y == 0]
    if len(pos) == 0 or len(neg) == 0:
        return float("nan")
    wins = (pos[:, None] > neg[None, :]).sum() + 0.5 * (pos[:, None] == neg[None, :]).sum()
    return wins / (len(pos) * len(neg))


def fit(X, y, l2=1e-2, iters=4000, lr=0.2):
    mean, std = X.mean(0), X.std(0)
    std[std < 1e-9] = 1.0
    Z = (X - mean) / std
    w, b = np.zeros(X.shape[1]), 0.0
    for _ in range(iters):
        p = 1 / (1 + np.exp(-(Z @ w + b)))
        g = p - y
        w -= lr * (Z.T @ g / len(y) + l2 * w)
        b -= lr * g.mean()
    return mean, std, w, b


def predict(X, mean, std, w, b):
    return 1 / (1 + np.exp(-(((X - mean) / std) @ w + b)))


def train(recs, out_path, min_n=150, seed=1):
    X, y = build(recs)
    print(f"ضربات مسجّلة: {len(recs)} | ضربات مُسمّاة (اتُّبع اقتراح): {len(y)} | نجاح: {int(y.sum())}")
    if len(y) < min_n:
        print(f"عدد العيّنات أقل من {min_n}: النموذج لن يكون موثوقاً. اجمع المزيد.")
        return False
    rng = np.random.RandomState(seed)
    idx = rng.permutation(len(y))
    cut = int(0.8 * len(y))
    tr, te = idx[:cut], idx[cut:]
    m, s, w, b = fit(X[tr], y[tr])
    p = predict(X[te], m, s, w, b)
    base = max(y[te].mean(), 1 - y[te].mean())
    acc = ((p > 0.5) == (y[te] > 0.5)).mean()
    ll = -np.mean(y[te] * np.log(p + 1e-9) + (1 - y[te]) * np.log(1 - p + 1e-9))
    print(f"اختبار: دقة {acc:.3f} (الأساس {base:.3f}) | AUC {auc(y[te], p):.3f} | خسارة {ll:.3f}")
    m, s, w, b = fit(X, y)   # النموذج النهائي على كل البيانات
    json.dump({"v": 1, "n": int(len(y)), "mean": m.tolist(), "std": s.tolist(), "w": w.tolist(), "b": float(b)},
              open(out_path, "w"), indent=1)
    print("كُتب", out_path)
    return True


def selftest():
    rng = random.Random(0)
    true_w = np.array([-1.6, -0.9, -1.2, -0.8, 0.3, -0.5]); true_b = 1.0
    recs = []
    for _ in range(1200):
        cut = rng.uniform(0, 1.2); d1 = rng.uniform(0.1, 0.9); d2 = rng.uniform(0.1, 0.9)
        f = [cut, d1, d2, float(rng.random() < 0.2), float(rng.random() < 0.3), cut * d2]
        z = true_b + float(np.dot(true_w, f))
        ok = rng.random() < 1 / (1 + math.exp(-z))
        recs.append({"chosen": 0, "shots": [{"t": 7, "f": f}], "out": {"potted": [7] if ok else []}})
    recs.append({"chosen": -1, "shots": [], "out": {"potted": []}})   # يجب تجاهله
    ok = train(recs, "/tmp/selftest_model.json")
    m = json.load(open("/tmp/selftest_model.json"))
    X, y = build(recs)
    p = predict(X, np.array(m["mean"]), np.array(m["std"]), np.array(m["w"]), m["b"])
    a = auc(y, p)
    assert ok and len(m["w"]) == N and a > 0.7, f"selftest failed (auc={a})"
    print("SELFTEST OK, AUC", round(a, 3))


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("files", nargs="*")
    ap.add_argument("--out", default="shotmodel.json")
    ap.add_argument("--min", type=int, default=150)
    ap.add_argument("--selftest", action="store_true")
    a = ap.parse_args()
    if a.selftest:
        selftest()
    elif a.files:
        sys.exit(0 if train(load_records(a.files), a.out, a.min) else 1)
    else:
        ap.print_help()
