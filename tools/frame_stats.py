"""
Статистика сырых кадров ARCore из лога: потери трекинга, скачки позы, частота кадров.
Запуск: python tools/frame_stats.py logs/sessions/session_XXXX.csv [t_end_s]
"""
import csv
import math
import sys


def main(path, t_end_s=None):
    with open(path, encoding="utf-8") as f:
        rows = [r for r in f if not r.startswith("#")]
    frames, events = [], []
    for r in csv.DictReader(rows):
        t = int(r["t_ms"])
        if t_end_s is not None and t > t_end_s * 1000:
            break
        if r["kind"] == "FRAME":
            p = None
            if r["ar_x"]:
                p = (float(r["ar_x"]), float(r["ar_y"]), float(r["ar_z"]))
            frames.append((t, int(r["ar_ts_ns"]), r["state"], p))
        elif r["kind"] == "EVENT" and r["name"] in ("POINT", "ALIGN", "DOOR_SNAP"):
            events.append((t, r["name"], r["info"]))

    print(f"кадров: {len(frames)}, длительность {(frames[-1][0] - frames[0][0]) / 1000:.1f} c")

    # Потери трекинга (интервалы не-TRACKING)
    lost_start, lost = None, []
    for t, _, state, _ in frames:
        if state != "TRACKING" and lost_start is None:
            lost_start = (t, state)
        elif state == "TRACKING" and lost_start is not None:
            lost.append((lost_start[0], t, lost_start[1]))
            lost_start = None
    if lost_start:
        lost.append((lost_start[0], frames[-1][0], lost_start[1]))
    print(f"потерь трекинга: {len(lost)}")
    for a, b, s in lost:
        print(f"  {a / 1000:7.1f}–{b / 1000:7.1f} c ({(b - a) / 1000:.1f} c) {s}")

    # Скачки: скорость > 2.5 м/с между соседними кадрами с трекингом
    print("скачки позы (> 2.5 м/с или > 15 см за кадр):")
    prev = None
    for t, ts, state, p in frames:
        if p is None:
            prev = None
            continue
        if prev:
            dt = (ts - prev[0]) / 1e9
            d = math.dist((p[0], p[2]), (prev[1][0], prev[1][2]))
            dy = p[1] - prev[1][1]
            if dt > 0 and (d / dt > 2.5 or d > 0.15):
                print(f"  {t / 1000:7.1f} c  {d * 100:5.1f} см за {dt * 1000:.0f} мс (dY {dy * 100:+.1f} см)")
        prev = (ts, p)

    # Высота телефона (Y) — признак дрейфа по вертикали
    ys = [(t, p[1]) for t, _, _, p in frames if p]
    for t_ev, name, info in events:
        y = min(ys, key=lambda v: abs(v[0] - t_ev))[1]
        print(f"  {t_ev / 1000:7.1f} c {name:9s} высота Y={y:+.2f} м  {info}")


if __name__ == "__main__":
    main(sys.argv[1], float(sys.argv[2]) if len(sys.argv) > 2 else None)
