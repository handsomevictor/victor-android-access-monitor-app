#!/usr/bin/env python3
"""把失败的单元测试列出来: 哪个模块、哪条测试、为什么失败。

scripts/test.sh 在某一步失败后调用它。Gradle 用安静模式运行时只说"有几条失败"，
具体是哪条、property test 的随机种子是多少，都在结果文件里。这个脚本把它们读出来。

用法: scripts/test_failures.py [--since <时间戳>]
  --since  只看这个时间（Unix 秒）之后生成的结果文件，避免把以前的旧结果也列出来。

只读仓库内各模块的 build/test-results/ 。只用 Python 标准库。
"""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAX_LINES = 25  # 每条失败最多显示多少行。完整内容在 HTML 报告里。


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--since", type=float, default=0.0)
    args = parser.parse_args()

    shown = 0
    for xml_file in sorted(ROOT.glob("*/build/test-results/**/TEST-*.xml")):
        if xml_file.stat().st_mtime < args.since:
            continue
        try:
            suite = ET.parse(xml_file).getroot()
        except ET.ParseError:
            print(f"  读不了结果文件: {xml_file.relative_to(ROOT)}")
            continue
        module = xml_file.relative_to(ROOT).parts[0]
        for case in suite.iter("testcase"):
            problems = list(case.findall("failure")) + list(case.findall("error"))
            if not problems:
                continue
            shown += 1
            print(f"  失败: [{module}] {case.get('classname', '?').split('.')[-1]} › {case.get('name', '?')}")
            text = (problems[0].text or problems[0].get("message") or "").strip().splitlines()
            # 自己代码里的行和种子信息最有用，框架内部的调用栈不显示。
            useful = [
                line for line in text
                if not line.lstrip().startswith(("at org.junit", "at java.base", "at jdk.", "at org.gradle", "at kotlinx.coroutines", "at io.kotest", "at org.robolectric", "at worker."))
            ]
            for line in useful[:MAX_LINES]:
                print(f"      {line}")
            if len(useful) > MAX_LINES:
                print(f"      …（还有 {len(useful) - MAX_LINES} 行，见 {module}/build/reports/tests/）")
    if shown == 0:
        print("  结果文件里没有找到失败的测试。可能是编译错误或别的任务失败，看上面的输出。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
