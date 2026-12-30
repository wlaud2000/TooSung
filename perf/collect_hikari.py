# 실행: python3 perf/collect_hikari.py 측정/1229-osiv-n5-before.csv
# Ctrl+C로 멈출 때까지 1초마다 active / pending / idle을 기록한다.
import csv, json, sys, time, urllib.request
from datetime import datetime

BASE = "http://localhost:8080/actuator/metrics/hikaricp.connections"
out = sys.argv[1] if len(sys.argv) > 1 else f"측정/hikari-{datetime.now():%m%d-%H%M%S}.csv"

def read(name):
    try:
        with urllib.request.urlopen(f"{BASE}.{name}", timeout=1) as r:
            return int(json.load(r)["measurements"][0]["value"])
    except Exception:
        return -1

with open(out, "w", newline="") as f:
    w = csv.writer(f)
    w.writerow(["time", "active", "pending", "idle"])
    print(f"기록 중 → {out} (Ctrl+C로 멈춤)")
    try:
        while True:
            row = [datetime.now().strftime("%H:%M:%S"), read("active"), read("pending"), read("idle")]
            w.writerow(row); f.flush()
            print(*row, sep="\t")
            time.sleep(1)
    except KeyboardInterrupt:
        print("\n저장 완료")