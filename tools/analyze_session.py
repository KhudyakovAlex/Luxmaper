"""
Офлайн-анализ лога обхода Luxmaper (session_*.csv).

Переигрывает трек из сырых поз ARCore (строки POSE) несколькими способами
и считает ошибки контрольных точек. Рисует PNG с треками на плане.

Запуск: python tools/analyze_session.py logs/sessions/session_XXXX.csv
Геометрия плана — копия SampleFloorPlans.userSketchPlan() (user_sketch_v2).
"""
import csv
import math
import sys
from dataclasses import dataclass
from pathlib import Path

# ---------- План user_sketch_v2 ----------
WALLS = [
    ((0.05, 0.05), (3.55, 0.05)), ((0.05, 0.05), (0.05, 6.55)),
    ((3.55, 0.05), (3.55, 1.90)), ((3.55, 2.70), (3.55, 2.95)),
    ((3.55, 1.85), (6.45, 1.85)),
    ((6.45, 0.05), (10.55, 0.05)), ((10.55, 0.05), (10.55, 2.95)),
    ((6.45, 2.95), (10.55, 2.95)), ((6.45, 0.05), (6.45, 1.90)),
    ((0.05, 2.95), (4.95, 2.95)), ((0.05, 6.55), (4.95, 6.55)),
    ((4.95, 2.95), (4.95, 5.35)), ((4.95, 6.15), (4.95, 6.55)),
    ((6.45, 2.70), (6.45, 7.55)),
    ((4.75, 6.55), (4.75, 6.63)), ((0.75, 6.55), (0.75, 9.45)), ((0.75, 9.45), (4.75, 9.45)), ((4.75, 7.50), (4.75, 9.45)),
    ((4.75, 7.55), (5.20, 7.55)), ((6.00, 7.55), (6.45, 7.55)),
]
DOORS = [
    ((3.55, 1.90), (3.55, 2.70)), ((6.45, 1.90), (6.45, 2.70)),
    ((4.95, 5.35), (4.95, 6.15)), ((4.75, 6.63), (4.75, 7.50)),
    ((5.20, 7.55), (6.00, 7.55)),
]
CHECKPOINTS = {1: (0.10, 1.50), 2: (10.50, 1.50), 3: (0.10, 4.75), 4: (0.80, 8.00)}

# Эталонный маршрут: по центру коридора (X=5.70), из центров проёмов по прямой к контрольным точкам
CORRIDOR_X = 5.70
ROUTE = [
    ((5.60, 6.90), (CORRIDOR_X, 2.30)),
    ((CORRIDOR_X, 2.30), (3.55, 2.30)), ((3.55, 2.30), CHECKPOINTS[1]),
    ((CORRIDOR_X, 2.30), (6.45, 2.30)), ((6.45, 2.30), CHECKPOINTS[2]),
    ((CORRIDOR_X, 2.30), (CORRIDOR_X, 5.75)), ((CORRIDOR_X, 5.75), (4.95, 5.75)), ((4.95, 5.75), CHECKPOINTS[3]),
    ((CORRIDOR_X, 5.75), (CORRIDOR_X, 7.065)), ((CORRIDOR_X, 7.065), (4.75, 7.065)), ((4.75, 7.065), CHECKPOINTS[4]),
]


def dist_to_segment(p, a, b):
    ax, ay = a
    bx, by = b
    dx, dy = bx - ax, by - ay
    L2 = dx * dx + dy * dy
    t = 0.0 if L2 == 0 else max(0.0, min(1.0, ((p[0] - ax) * dx + (p[1] - ay) * dy) / L2))
    return math.hypot(p[0] - (ax + t * dx), p[1] - (ay + t * dy))


def route_deviation(track, t_from, t_to):
    """Отклонение трека от эталонного маршрута (до ближайшего отрезка): медиана, 90-й перцентиль, максимум."""
    d = sorted(min(dist_to_segment((x, y), a, b) for a, b in ROUTE)
               for t, x, y in track if t_from <= t <= t_to)
    if not d:
        return None
    return d[len(d) // 2], d[int(len(d) * 0.9)], d[-1]


@dataclass
class Transform:
    ar_x: float
    ar_z: float
    pl_x: float
    pl_y: float
    rot: float  # рад
    scale: float = 1.0

    def apply(self, x, z):
        dx = (x - self.ar_x) * self.scale
        dz = (z - self.ar_z) * self.scale
        c, s = math.cos(self.rot), math.sin(self.rot)
        return self.pl_x + dx * c - dz * s, self.pl_y + dx * s + dz * c


def parse_info(s):
    out = {}
    for kv in s.split(";"):
        if "=" in kv:
            k, v = kv.split("=", 1)
            out[k] = v
    return out


def load(path):
    poses, events = [], []
    with open(path, encoding="utf-8") as f:
        rows = [r for r in f if not r.startswith("#")]
    for r in csv.DictReader(rows):
        t = int(r["t_ms"])
        if r["kind"] == "POSE":
            poses.append((t, float(r["ar_x"]), float(r["ar_z"]), float(r["plan_x"]), float(r["plan_y"])))
        elif r["kind"] == "EVENT":
            info = parse_info(r["info"])
            pt = (float(r["plan_x"]), float(r["plan_y"])) if r["plan_x"] else None
            events.append((t, r["name"], info, pt))
    return poses, events


def transform_from_info(info):
    return Transform(float(info["ar_origin_x"]), float(info["ar_origin_z"]),
                     float(info["plan_origin_x"]), float(info["plan_origin_y"]),
                     math.radians(float(info["rot_deg"])), float(info["scale"]))


# ---------- Варианты переигрывания ----------
def replay_logged(poses, events):
    return [(t, px, py) for t, _, _, px, py in poses]


def replay_align_only(poses, events):
    """Только трансформации START/ALIGN/перепривязок — без поправок по дверям."""
    ts = [(t, transform_from_info(i)) for t, n, i, _ in events
          if n == "TRANSFORM" and i.get("reason") != "door"]
    out, k, cur = [], 0, None
    for t, ax, az, _, _ in poses:
        while k < len(ts) and ts[k][0] <= t:
            cur = ts[k][1]
            k += 1
        if cur:
            out.append((t, *cur.apply(ax, az)))
    return out


def absorb_jumps(poses, max_speed=2.5, min_jump=0.20):
    """Гасит скачки ARCore: AR-смещение быстрее max_speed (и > min_jump) считается нулевым.
    Возвращает позы с «склеенными» AR-координатами (накопленная поправка вычитается)."""
    out, off_x, off_z, prev = [], 0.0, 0.0, None
    for t, ax, az, px, py in poses:
        if prev:
            dt = max((t - prev[0]) / 1000, 0.016)
            d = math.hypot(ax - prev[1], az - prev[2])
            if d > max(min_jump, max_speed * dt):
                off_x += ax - prev[1]
                off_z += az - prev[2]
        prev = (t, ax, az)
        out.append((t, ax - off_x, az - off_z, px, py))
    return out


def door_crossing(prev, curr, door, tol=0.6):
    (x1, y1), (x2, y2) = door
    vertical = abs(x1 - x2) < 0.05
    line = x1 if vertical else y1
    a = prev[0] if vertical else prev[1]
    b = curr[0] if vertical else curr[1]
    if (a - line) * (b - line) > 0 or a == b:
        return None
    t = min(max((line - a) / (b - a), 0.0), 1.0)
    along = prev[1] + (curr[1] - prev[1]) * t if vertical else prev[0] + (curr[0] - prev[0]) * t
    lo, hi = (min(y1, y2), max(y1, y2)) if vertical else (min(x1, x2), max(x1, x2))
    if along < lo - tol or along > hi + tol:
        return None
    return t, along, lo, hi, vertical, line


def replay_doors_shift_only(poses, events, clearance=0.20, narrow_pull=0.5, tol=0.6):
    """Поправка по дверям только сдвигом (поворот фиксирован после «Конец кор.»)."""
    ts = [(t, transform_from_info(i)) for t, n, i, _ in events
          if n == "TRANSFORM" and i.get("reason") != "door"]
    out, k, cur = [], 0, None
    prev_pl, prev_ar = None, None
    last_snap = {}
    for t, ax, az, _, _ in poses:
        while k < len(ts) and ts[k][0] <= t:
            cur = ts[k][1]
            k += 1
            prev_pl = None
        if not cur:
            continue
        pl = cur.apply(ax, az)
        if prev_pl is not None:
            for di, door in enumerate(DOORS):
                c = door_crossing(prev_pl, pl, door, tol)
                if not c:
                    continue
                if t - last_snap.get(di, -10**9) < 2000:
                    continue
                last_snap[di] = t
                tt, along, lo, hi, vertical, line = c
                center, width = (lo + hi) / 2, hi - lo
                margin = max(width / 2 - clearance, 0.05)
                pull = narrow_pull if width <= 1.0 else 0.0
                corr_along = center + max(-margin, min(margin, along - center)) * (1 - pull)
                car = (prev_ar[0] + (ax - prev_ar[0]) * tt, prev_ar[1] + (az - prev_ar[1]) * tt)
                target = (line, corr_along) if vertical else (corr_along, line)
                cur = Transform(car[0], car[1], target[0], target[1], cur.rot, cur.scale)
                pl = cur.apply(ax, az)
                break
        prev_pl, prev_ar = pl, (ax, az)
        out.append((t, *pl))
    return out


# ---------- Отчёт ----------
def point_errors(track, events):
    res = []
    for t, name, info, _ in events:
        if name != "POINT" or not info.get("checkpoint"):
            continue
        cp = CHECKPOINTS[int(info["checkpoint"])]
        before = [p for p in track if p[0] <= t]
        if not before:
            continue
        _, x, y = before[-1]
        res.append((int(info["checkpoint"]), x, y, math.hypot(x - cp[0], y - cp[1])))
    return res


def main(path):
    poses, events = load(path)
    variants = {
        "Приложение (двери + поворот)": replay_logged(poses, events),
        "Только «Конец кор.»": replay_align_only(poses, events),
        "Двери, только сдвиг": replay_doors_shift_only(poses, events),
        "Гашение скачков": replay_align_only(absorb_jumps(poses), events),
        "Гашение скачков + двери (сдвиг)": replay_doors_shift_only(absorb_jumps(poses), events),
    }
    t_end = max(t for t, n, *_ in events if n == "POINT") + 1500
    t_align = next((t for t, n, *_ in events if n == "ALIGN"), 0)
    print(f"POSE rows: {len(poses)}, events: {len(events)}")
    for t, n, i, pt in events:
        if n in ("ALIGN", "OUTLIER_JUMP", "REANCHOR", "DIVERGENCE", "APP_PAUSE"):
            print(f"  {t/1000:7.1f}s {n} {i}")
    for name, tr in variants.items():
        errs = point_errors(tr, events)
        avg = sum(e[3] for e in errs) / len(errs) if errs else float("nan")
        line = ", ".join(f"К{cp}: {e*100:.0f}" for cp, _, _, e in errs)
        dev = route_deviation(tr, t_align, t_end)
        dev_s = f" | от маршрута: медиана {dev[0]*100:.0f}, p90 {dev[1]*100:.0f}, макс {dev[2]*100:.0f} см" if dev else ""
        print(f"{name:32s} средняя {avg*100:5.0f} см | {line}{dev_s}")

    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
    except ImportError:
        return
    cols = 3
    rows_n = (len(variants) + cols - 1) // cols
    fig, axes = plt.subplots(rows_n, cols, figsize=(6 * cols, 6.5 * rows_n))
    axes = list(axes.flat) if hasattr(axes, "flat") else [axes]
    for ax in axes[len(variants):]:
        ax.axis("off")
    for ax, (name, tr) in zip(axes, variants.items()):
        for (a, b) in WALLS:
            ax.plot([a[0], b[0]], [a[1], b[1]], color="black", lw=3)
        for (a, b) in DOORS:
            ax.plot([a[0], b[0]], [a[1], b[1]], color="deepskyblue", lw=3, ls="--")
        for (a, b) in ROUTE:
            ax.plot([a[0], b[0]], [a[1], b[1]], color="limegreen", lw=4, alpha=0.35)
        seg = [p for p in tr if p[0] <= t_end]
        ax.plot([p[1] for p in seg], [p[2] for p in seg], color="royalblue", lw=1.2)
        for cp, (x, y) in CHECKPOINTS.items():
            ax.plot(x, y, "o", color="green", ms=8)
            ax.annotate(f"К{cp}", (x, y), textcoords="offset points", xytext=(5, 5), color="green")
        errs = point_errors(tr, events)
        for cp, x, y, e in errs:
            tx, ty = CHECKPOINTS[cp]
            ax.plot([tx, x], [ty, y], color="red", lw=1)
            ax.plot(x, y, "o", color="orange", ms=7)
            ax.annotate(f"{e*100:.0f}", (x, y), textcoords="offset points", xytext=(4, -12), color="red")
        avg = sum(e[3] for e in errs) / len(errs) if errs else float("nan")
        ax.set_title(f"{name}\nсредняя ошибка {avg*100:.0f} см")
        ax.set_xlim(-1, 11.6)
        ax.set_ylim(10.3, -0.8)
        ax.set_aspect("equal")
        ax.grid(alpha=0.3)
    out = Path(path).with_suffix(".png")
    fig.tight_layout()
    fig.savefig(out, dpi=110)
    print(f"График: {out}")


if __name__ == "__main__":
    main(sys.argv[1])
