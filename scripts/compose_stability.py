#!/usr/bin/env python3
"""读 Compose 编译器的稳定性报告，查界面参数里有没有"不稳定"的。

用法:
  scripts/compose_stability.py <app-composables.txt>
  scripts/compose_stability.py selftest

为什么要查: 一段界面的参数都"稳定"时，参数没变它就不用重画。参数里有不稳定的类型，就只能靠
"是不是同一个对象"来判断，数据刷新一次（内容一样但对象是新的）整段都要重画，列表滑动时会掉帧。

判为问题的:
  - 标着 unstable 的参数。
  - 能重组却不能跳过的函数（restartable 但不是 skippable）。
  - 没标稳定性的参数（编译器要到运行时才知道），除了下面两种本来就定不了、也没有害处的:
    泛型参数（稳不稳定取决于调用的地方传什么），和挂起函数类型（函数类型本身是稳定的，报告里只是没标）。
退出码: 0 = 没有问题；1 = 有问题；2 = 用法不对或者报告是空的。
"""
import re
import sys

PREFIX = "io.github.handsomevictor.accessmonitor."
ALLOWED_UNCERTAIN = (
    re.compile(r":\s*T\b"),            # selected: T
    re.compile(r"<T[,>]"),             # List<Pair<T, String>>
    re.compile(r":\s*SuspendFunction\d+<"),
)


def parse(text):
    """返回 [(函数名, 第一行, [参数行])]。"""
    functions = []
    current = None
    for line in text.split("\n"):
        if line and not line[0].isspace() and " fun " in " " + line:
            match = re.search(r"fun ([\w.$<>-]+)\(", line)
            current = (match.group(1) if match else line, line, [])
            functions.append(current)
        elif current is not None and line.startswith("  "):
            current[2].append(line.strip())
    return functions


def problems(text):
    """返回 (函数个数, [问题])。"""
    found = []
    functions = parse(text)
    for name, head, params in functions:
        short = name.replace(PREFIX, "")
        if head.startswith("restartable") and "skippable" not in head.split(" fun ")[0]:
            found.append(f"{short}: 能重组但不能跳过")
        for param in params:
            if param.startswith("unstable "):
                found.append(f"{short}: 不稳定的参数 {param[len('unstable '):]}")
            elif not param.startswith(("stable ", "unused ", ")")):
                if not any(rule.search(param) for rule in ALLOWED_UNCERTAIN):
                    found.append(f"{short}: 稳定性没定的参数 {param}")
    return len(functions), found


def selftest():
    clean = (
        "restartable skippable fun a.Good(\n  stable title: String\n  unused extra: Int\n)\n"
        "restartable skippable fun a.Generic(\n  options: List<Pair<T, String>>\n  selected: T\n  run: SuspendFunction0<Report>\n)\n"
        "fun a.helper(\n  stable value: Boolean\n): String\n"
    )
    cases = [
        ("干净的报告", clean, 0),
        ("不稳定的参数", clean + "restartable skippable fun a.Bad(\n  unstable app: AppRecord\n)\n", 1),
        ("不能跳过", clean + "restartable fun a.Heavy(\n  stable x: Int\n)\n", 1),
        ("没定的参数", clean + "restartable skippable fun a.Unknown(\n  items: Collection<Thing>\n)\n", 1),
        ("两个问题", clean + "restartable fun a.Two(\n  unstable a: A\n)\n", 2),
    ]
    failed = False
    for title, text, expected in cases:
        _, found = problems(text)
        if len(found) != expected:
            failed = True
            print(f"自测没过: {title}: 应该报 {expected} 个，报了 {len(found)} 个: {found}", file=sys.stderr)
    if failed:
        return 1
    print(f"稳定性检查自测: 通过（{len(cases)} 种报告）")
    return 0


def main(argv):
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    if argv[1] == "selftest":
        return selftest()
    with open(argv[1], encoding="utf-8") as handle:
        count, found = problems(handle.read())
    if count == 0:
        print("报告里一个函数都没有。报告没生成对？", file=sys.stderr)
        return 2
    if found:
        print("\n".join(found), file=sys.stderr)
        print(f"T-STABLE: FAIL（{count} 个函数里有 {len(found)} 个问题）", file=sys.stderr)
        return 1
    print(f"T-STABLE: PASS（查了 {count} 个函数，没有不稳定的参数）")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
