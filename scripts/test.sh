#!/usr/bin/env bash
# 测试的唯一入口。四个档位，细节见 docs/TESTING.md。
#
#   scripts/test.sh quick       约 2 分钟。日常提交前跑。不需要手机。只跑 :core 和最近改动过的模块的测试。
#   scripts/test.sh quick all   同上，但跑每个模块的测试。GitHub Actions 的 ci.yml 用（那里看不出"最近改动过哪些模块"）。
#   scripts/test.sh extensive   约 15 分钟。全部电脑上的测试。发布前由 CI 跑，也可以在本地跑。
#   scripts/test.sh emulator    约 10 分钟。在仓库内的模拟器上跑。不需要手机。抓包的端到端检查要电脑能连上 github.com。
#   scripts/test.sh device      需要手机连 USB。开始前先告诉用户。
#
# 结束时打印一行汇总和 USB 状态。退出码 0 = 全部通过。
set -uo pipefail
. "$(dirname "$0")/env.sh"

TIER="${1:-}"
SCOPE="${2:-}"
GW="$AM_ROOT/scripts/gw"
ADB="$AM_ROOT/scripts/adb"
STATIC="$AM_ROOT/scripts/static_checks.py"
RELEASE_APK="$AM_ROOT/app/build/outputs/apk/release/app-release-unsigned.apk"
DEPS_FILE="$AM_ROOT/build/reports/deps-release.txt"

START=$(date +%s)
FAILED=()
USB="USB: 本次没用到手机"

step() {
  # step <名字> <命令...>: 跑一步，记下失败的。
  local name="$1"
  shift
  echo
  echo "=== $name"
  local began
  began="$(date +%s)"
  if "$@"; then
    echo "--- $name: 通过"
  else
    # 跑的是 Gradle 时，把失败的测试（名字、原因、property test 的随机种子）列出来。
    if [ "$1" = "gw" ]; then
      "$AM_ROOT/scripts/test_failures.py" --since "$began" || true
    fi
    echo "--- $name: 失败"
    FAILED+=("$name")
  fi
}

# 跑 Gradle，并去掉 Robolectric 和 JDK 打印的无关日志（它们不是警告，也不是错误）。
# 退出码仍然是 Gradle 自己的。
# 下载依赖时被服务器限流（429）或服务器暂时出错（502、503、504）的话，等一会儿再试，最多三次。别的失败不重试。
gw() {
  local log="$AM_ROOT/build/tmp/gw-last.log" attempt status=0
  mkdir -p "$AM_ROOT/build/tmp"
  for attempt in 1 2 3; do
    "$GW" "$@" --console=plain -q 2>&1 \
      | grep -v -E ' I HWUI  |^an unnamed module$|^WARNING: .*(sun\.misc\.Unsafe|terminally deprecated|Please consider reporting|will be removed in a future release|restricted method|Restricted methods will be blocked|java\.lang\.System::load|enable-native-access)' \
      | tee "$log"
    status="${PIPESTATUS[0]}"
    [ "$status" -ne 0 ] || break
    [ "$attempt" -lt 3 ] || break
    grep -q -E 'Received status code (429|502|503|504) from server' "$log" || break
    echo "下载依赖时服务器让等一等（第 ${attempt} 次）。$((attempt * 30)) 秒后重试。"
    sleep $((attempt * 30))
  done
  return "$status"
}

finish() {
  local secs=$(( $(date +%s) - START ))
  echo
  if [ "${#FAILED[@]}" -eq 0 ]; then
    echo "汇总: $TIER 档全部通过，用时 ${secs} 秒。"
  else
    echo "汇总: $TIER 档有 ${#FAILED[@]} 步失败（${FAILED[*]}），用时 ${secs} 秒。"
  fi
  echo "$USB"
  [ "${#FAILED[@]}" -eq 0 ]
  exit $?
}

# 最近改动过的 Android 模块（没提交的改动 + 最近一次提交）。quick 档只跑这些模块的单元测试。
changed_android_modules() {
  {
    git -C "$AM_ROOT" status --porcelain | awk '{print $NF}'
    git -C "$AM_ROOT" diff --name-only HEAD~1 HEAD 2>/dev/null
  } | awk -F/ 'NF > 1 {print $1}' | sort -u | while read -r m; do
    case "$m" in
      core) ;;  # :core 每次都跑，下面单独处理
      *) [ -f "$AM_ROOT/$m/build.gradle.kts" ] && echo "$m" ;;
    esac
  done
}

tier_quick() {
  step "静态检查（只看源码的四项）" "$STATIC" fast
  step "隐私检查的自测" "$AM_ROOT/scripts/check-no-private-data.sh" --selftest
  step "冒烟判定的自测" python3 "$AM_ROOT/scripts/smoke.py" selftest
  step "抓包端到端判定的自测" python3 "$AM_ROOT/scripts/capture_check.py" selftest
  step "稳定性检查的自测" python3 "$AM_ROOT/scripts/compose_stability.py" selftest
  step "版本号和更新日志检查的自测" python3 "$AM_ROOT/scripts/release_meta.py" selftest
  step "版本号和更新日志" python3 "$AM_ROOT/scripts/release_meta.py" check
  step "workflow 检查的自测" python3 "$AM_ROOT/scripts/workflow_check.py" selftest
  step "GitHub Actions 的两个 workflow 符合规则（T-WORKFLOWS）" python3 "$AM_ROOT/scripts/workflow_check.py" check
  # 可选的附加检查: 仓库里有 scripts/extra-checks 就跑，没有就跳过。
  if [ -x "$AM_ROOT/scripts/extra-checks" ]; then
    step "附加检查" "$AM_ROOT/scripts/extra-checks"
  fi
  # :core 的测试每次都真的重跑（--rerun 只作用于它前面的那个任务）。
  # 不重跑的话，输入没变时 Gradle 直接报成功，一条测试都不执行。
  local tasks=(":core:test" "--rerun" ":app:compileDebugKotlin")
  local m
  if [ "$SCOPE" = "all" ]; then
    # 每个 Android 模块的单元测试，加上确认性能基准模块还能编译。
    tasks+=("testDebugUnitTest" ":benchmark:compileBenchmarkKotlin")
  else
    for m in $(changed_android_modules); do
      case "$m" in
        # :benchmark 是装到设备上跑的性能基准，没有电脑上的单元测试。改了它就确认它还能编译。
        benchmark) tasks+=(":benchmark:compileBenchmarkKotlin") ;;
        *) tasks+=(":$m:testDebugUnitTest") ;;
      esac
    done
  fi
  local marker="$AM_ROOT/build/tmp/quick-start"
  mkdir -p "$AM_ROOT/build/tmp" && : > "$marker"
  step "单元测试和编译检查: ${tasks[*]}" gw "${tasks[@]}" -Pprop.iterations=100
  step ":core 的测试这次真的执行了" core_tests_ran "$marker"
}

# core_tests_ran <标记文件>: 标记文件之后有新的测试结果，并且里面的测试条数大于 0，才算执行过。
core_tests_ran() {
  local count
  count="$(find "$AM_ROOT/core/build/test-results/test" -name 'TEST-*.xml' -newer "$1" -exec grep -ho '<testcase ' {} + 2>/dev/null | wc -l | tr -d ' ')"
  echo ":core 这次执行了 ${count} 条测试。"
  [ "$count" -gt 0 ]
}

tier_extensive() {
  step "静态检查的自测" "$STATIC" selftest
  step "全部单元测试（property test 每条 10000 次）" gw test -Pprop.iterations=10000
  step ":core 的行覆盖率不低于 90%" gw :core:koverVerify
  step "截图比对" gw :app:verifyRoborazziDebug
  step "Android Lint" gw lint
  step "界面参数的稳定性（T-STABLE）" "$AM_ROOT/scripts/compose-stability.sh"
  step "发布版构建（R8）" gw :app:assembleRelease
  mkdir -p "$(dirname "$DEPS_FILE")"
  step "导出依赖清单" bash -c "'$GW' :app:dependencies --configuration releaseRuntimeClasspath --console=plain -q > '$DEPS_FILE'"
  step "静态检查（全部七项）" "$STATIC" all --apk "$RELEASE_APK" --deps-file "$DEPS_FILE" --strict
  step "隐私数据检查（所有已跟踪的文件）" "$AM_ROOT/scripts/check-no-private-data.sh" --all
}

tier_emulator() {
  step "启动模拟器" "$AM_ROOT/scripts/emu" start
  if [ "${#FAILED[@]}" -eq 0 ]; then
    # scripts/instrument 会先核对这是本项目自己的模拟器，再安装和运行。
    step "在模拟器上装调试版并跑仪器测试" "$AM_ROOT/scripts/instrument" emulator
    step "签名密钥轮换检查（RS-01 到 RS-03）" "$AM_ROOT/scripts/signer-rotation-check"
    step "数据源冒烟测试和耗电静态检查（BT-01 到 BT-05）" "$AM_ROOT/scripts/smoke" emulator
    step "抓包的端到端检查（CC-01 到 CC-17）" "$AM_ROOT/scripts/capture-check" emulator
  fi
  step "关闭模拟器" "$AM_ROOT/scripts/emu" stop
}

tier_device() {
  # 真机: 必须正好有一台已授权的、不是模拟器的设备。
  local serials
  serials="$("$ADB" devices | awk 'NR > 1 && $2 == "device" && $1 !~ /^emulator-/ {print $1}')"
  local count
  count="$(printf '%s' "$serials" | grep -c . || true)"
  if [ "$count" != "1" ]; then
    echo "需要正好 1 台已授权的手机，现在是 ${count} 台。"
    echo "请检查 USB 连接，并在手机上点「允许 USB 调试」。"
    FAILED+=("找不到手机")
    USB="USB: 可以拔"
    finish
  fi
  USB="USB: 先别拔 — device 档正在运行"
  echo "将在手机上安装调试版（包名带 .debug）和它的测试包。测试包跑完卸载；调试版原来就装着的话留着（授权和历史不动），原来没有的话跑完卸载。不会改动其他 App 和系统设置。"
  # 先只读地看屏幕: 必须亮着、已解锁，不然什么都不装就停下（冒烟要在解锁的手机上量；脚本不点亮、不解锁手机）。
  if ! "$AM_ROOT/scripts/smoke" screen "$serials"; then
    FAILED+=("手机的屏幕熄着或者锁着")
    USB="USB: 可以拔"
    finish
  fi
  step "在手机上装调试版并跑仪器测试" "$AM_ROOT/scripts/instrument" device "$serials"
  # 冒烟、耗电静态检查、PF-05 和 PF-06（约 6 分钟，其中 5 分钟是等本 App 在后台待着）。装的调试版跑完留着。
  # 不带 grant: pm grant 要用户先同意，同意后单独运行 scripts/smoke device <序列号> grant。
  echo "接着安装调试版（跑完留在手机上），打开诊断页，强制跑一次本 App 的定时任务，回到桌面等 5 分钟后读几项只读的系统状态。"
  step "数据源冒烟测试、耗电静态检查和刷新用时（真机版）" "$AM_ROOT/scripts/smoke" device "$serials"
  # 性能基准（PF-01 到 PF-04）不在这个档里: 它要装另外两个包，时间也长。单独运行 scripts/bench run device <序列号>（真机上默认不用，见 docs/DATA_SOURCES.md 的"性能基准用"）。
  USB="USB: 可以拔"
}

if [ -n "$SCOPE" ] && { [ "$TIER" != "quick" ] || [ "$SCOPE" != "all" ]; }; then
  echo "用法: scripts/test.sh quick [all]|extensive|emulator|device" >&2
  exit 2
fi

case "$TIER" in
  quick)     tier_quick ;;
  extensive) tier_extensive ;;
  emulator)  tier_emulator ;;
  device)    tier_device ;;
  *) echo "用法: scripts/test.sh quick [all]|extensive|emulator|device" >&2; exit 2 ;;
esac
finish
