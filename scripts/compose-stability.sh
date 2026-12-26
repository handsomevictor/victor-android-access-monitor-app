#!/usr/bin/env bash
# 界面参数的稳定性检查。约 1 分钟，不需要设备。
#
# 做两件事:
#   1. 让 Compose 编译器对发布版的代码生成稳定性报告（build/compose-reports/，只在这里生成，平时的构建不生成）。
#   2. 读报告: 有不稳定的参数，或者有不能跳过的界面函数，就失败并列出来。判断规则见 scripts/compose_stability.py。
#
# 报了问题怎么办: 是本模块的类就改成不可变的并标 @Immutable；是别的模块的不可变数据类，加进 app/compose-stability.conf。
set -euo pipefail
. "$(dirname "$0")/env.sh"

REPORT="$AM_ROOT/app/build/compose-reports/app-composables.txt"
rm -f "$REPORT"
# --rerun: 输入没变时编译任务会被跳过，报告就不会重新生成。
"$AM_ROOT/scripts/gw" :app:compileReleaseKotlin -Pcompose.reports=true --rerun --console=plain -q
if [ ! -s "$REPORT" ]; then
  echo "T-STABLE: FAIL — 没有生成报告: app/build/compose-reports/app-composables.txt" >&2
  exit 1
fi
python3 "$AM_ROOT/scripts/compose_stability.py" "$REPORT"
