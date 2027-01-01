"""
OSIV 측정 3단계(before / 1차 / 2차)의 HikariCP 커넥션 지표를 한 장으로 그린다.
입력: 측정/ 폴더의 CSV 3개 (time,active,pending,idle, 1초 간격)
출력: 측정/figures/osiv-3stage.png
가로축은 각 CSV의 첫 행을 0초로 맞춘 경과 시간이다.
"""
import csv
import os
from datetime import datetime

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

plt.rcParams["font.family"] = "AppleGothic"      # macOS 기본 한글 폰트
plt.rcParams["axes.unicode_minus"] = False

BASE = "측정"
OUT_DIR = os.path.join(BASE, "figures")
POOL_MAX = 10

# (파일, 제목, 관심 종목 p95: k6 결과에서 옮김)
STAGES = [
    ("1229-osiv-n5-before.csv", "before",             "3.64초"),
    ("1230-osiv-n5-after1.csv", "1차: 트랜잭션 분리",   "3.64초"),
    ("1230-osiv-n5-after2.csv", "2차: OSIV 끔",        "17.1ms"),
]


def load(path):
    secs, active, pending = [], [], []
    with open(path, newline="") as f:
        rows = list(csv.DictReader(f))
    t0 = datetime.strptime(rows[0]["time"], "%H:%M:%S")
    for r in rows:
        t = datetime.strptime(r["time"], "%H:%M:%S")
        secs.append((t - t0).total_seconds())
        active.append(float(r["active"]))
        pending.append(float(r["pending"]))
    return secs, active, pending


def saturated_runs(secs, active):
    """active가 풀 최대에 붙어 있던 구간들 [(시작초, 끝초), ...]"""
    runs, start = [], None
    for s, a in zip(secs, active):
        if a >= POOL_MAX and start is None:
            start = s
        elif a < POOL_MAX and start is not None:
            runs.append((start, s))
            start = None
    if start is not None:
        runs.append((start, secs[-1]))
    return runs


def main():
    os.makedirs(OUT_DIR, exist_ok=True)
    data = [load(os.path.join(BASE, f)) for f, _, _ in STAGES]
    y_max = max(max(a + p) for _, a, p in data) + 4
    x_max = max(s[-1] for s, _, _ in data)

    fig, axes = plt.subplots(1, 3, figsize=(15, 4.8), sharey=True, sharex=True)
    for ax, (secs, active, pending), (_, title, p95) in zip(axes, data, STAGES):
        # 풀이 꽉 찬 구간 (구간이 있을 때만 음영 + 라벨)
        for start, end in saturated_runs(secs, active):
            ax.axvspan(start, end, color="#185FA5", alpha=0.10, linewidth=0)
            ax.text((start + end) / 2, 3.5, f"풀 꽉 참\n약 {end - start:.0f}초",
                    ha="center", fontsize=9, color="#0C447C",
                    bbox=dict(facecolor="white", edgecolor="none", alpha=0.85, pad=1.5))

        ax.axhline(POOL_MAX, color="#888888", linestyle=":", linewidth=1)
        ax.text(x_max, POOL_MAX - 1.6, "풀 최대 10", ha="right", fontsize=9, color="#666666")
        ax.plot(secs, active,  color="#185FA5", linewidth=2,   label="active (사용 중)")
        ax.plot(secs, pending, color="#D85A30", linewidth=2, linestyle="--", label="pending (대기)")

        ax.set_title(f"{title}\n대기 최대 {max(pending):.0f} · 관심 종목 p95 {p95}", fontsize=12)
        ax.set_xlabel("경과 시간 (초)")
        ax.set_ylim(0, y_max)
        ax.set_xlim(0, x_max)
        ax.set_xticks(range(0, int(x_max) + 1, 10))
        ax.grid(alpha=0.25)

    axes[0].set_ylabel("커넥션 수")
    axes[0].legend(loc="upper right", fontsize=9)
    fig.suptitle("같은 부하(사용자 5명 동시 첫 조회 + 관심 종목 초당 10건)에서 HikariCP 커넥션", fontsize=13)
    fig.text(0.5, 0.01,
             "1초 간격 수집. 바닥의 작은 1은 관심 종목 요청이 찍힌 순간이고, 2차의 8은 1초보다 짧게 지나간 점유가 찍힌 값이다.",
             ha="center", fontsize=9, color="#666666")
    fig.tight_layout(rect=(0, 0.04, 1, 1))

    out = os.path.join(OUT_DIR, "osiv-3stage.png")
    fig.savefig(out, dpi=200)
    print("저장:", out)
    for (f, title, _), (secs, a, p) in zip(STAGES, data):
        runs = saturated_runs(secs, a)
        sat = sum(e - s for s, e in runs)
        print(f"  {title:<14} active 최대 {max(a):.0f}, pending 최대 {max(p):.0f}, 풀 꽉 참 {sat:.0f}초  ({f})")


if __name__ == "__main__":
    main()