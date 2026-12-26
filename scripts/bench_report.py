#!/usr/bin/env python3
"""把 Macrobenchmark 的结果文件读成一张表，对照 docs/TESTING.md 的性能预算。

用法: scripts/bench_report.py <结果.json> <emulator|device>

由 scripts/bench 调用。模拟器上只列数字，不判通过与否（模拟器上的数字不算数）。
退出码: 0 = 全部达标，或者是模拟器；1 = 真机上有没达标的，或者缺了某一项。
"""
import json
import sys

# (编号, 基准的名字, 指标, 取哪个数, 预算怎么写, 判断)
BUDGETS = [
    ("PF-01", "coldStart", "timeToInitialDisplayMs", "median", "中位数不超过 500 毫秒", lambda v: v <= 500),
    ("PF-02", "coldStart", "timeToFullDisplayMs", "median", "中位数不超过 800 毫秒", lambda v: v <= 800),
    ("PF-03", "appListFling", "frameOverrunMs", "P90", "P90 小于 0", lambda v: v < 0),
    ("PF-03", "appListFling", "frameOverrunMs", "P99", "P99 小于 4 毫秒", lambda v: v < 4),
    ("PF-04", "detailOpenAndReturn", "frameOverrunMs", "P90", "P90 小于 0", lambda v: v < 0),
    # 进出详情页的 P99 预算是 8 毫秒，比列表滑动的 4 毫秒宽: 转场那半秒里系统要同时画两个页面。
    ("PF-04", "detailOpenAndReturn", "frameOverrunMs", "P99", "P99 小于 8 毫秒", lambda v: v < 8),
]


def find(benchmarks, name, metric, stat):
    """找不到就返回 None。"""
    for bench in benchmarks:
        if bench.get("name") != name:
            continue
        for group in ("metrics", "sampledMetrics"):
            value = bench.get(group, {}).get(metric, {}).get(stat)
            if value is not None:
                return float(value)
    return None


def report(data, mode):
    """返回 (要打印的行, 是否全部达标)。"""
    benchmarks = data.get("benchmarks", [])
    judged = mode == "device"
    lines = []
    all_ok = True
    for code, name, metric, stat, budget, ok in BUDGETS:
        value = find(benchmarks, name, metric, stat)
        if value is None:
            lines.append(f"{code}  {name}.{metric} {stat}: 没有这个数  （预算: {budget}）  缺")
            all_ok = False
            continue
        if judged:
            verdict = "达标" if ok(value) else "没达标"
            all_ok = all_ok and ok(value)
        else:
            verdict = "不判（模拟器）"
        lines.append(f"{code}  {name}.{metric} {stat}: {value:.1f}  （预算: {budget}）  {verdict}")
    rounds = sorted({len(b.get("metrics", {}).get("timeToInitialDisplayMs", {}).get("runs", [])) for b in benchmarks} - {0})
    if rounds:
        lines.append(f"冷启动跑了 {rounds[0]} 轮。")
    if not judged:
        lines.append("这是模拟器上的数字，只说明流程是通的，不能用来判断快慢。")
        return lines, find(benchmarks, "coldStart", "timeToInitialDisplayMs", "median") is not None
    return lines, all_ok


def main(argv):
    if len(argv) != 3 or argv[2] not in ("emulator", "device"):
        print(__doc__, file=sys.stderr)
        return 2
    with open(argv[1], encoding="utf-8") as handle:
        data = json.load(handle)
    lines, all_ok = report(data, argv[2])
    print("\n".join(lines))
    if all_ok:
        print("结果: 通过。")
        return 0
    print("结果: 没有全部达标（见上面）。", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
