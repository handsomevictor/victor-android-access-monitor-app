#!/usr/bin/env bash
# 探针（第一部分）：只读的 ADB 命令。
# - 不安装任何东西，不修改设备上的任何设置。
# - 输出写到 fixtures/raw/<目标>-<时间>/ 。这个目录含个人数据，已被 .gitignore 忽略，绝不提交。
#
# 用法（在仓库根目录运行）:
#   scripts/probe.sh emulator          对本项目的模拟器运行（先用 scripts/emu start 开机）
#   scripts/probe.sh device <序列号>   对指定的真机运行
#
# 只对明确指定、并且核对过身份的那一台设备运行，每条命令都带 -s <序列号>。
# 电脑上可能有别的模拟器，绝不碰它们。

set -u
. "$(dirname "$0")/env.sh"

ADB="$AM_ROOT/scripts/adb"
TARGET="${1:-}"
case "$TARGET" in
  emulator)
    SERIAL="$AM_EMU_SERIAL"
    if ! "$AM_ROOT/scripts/emu" verify; then
      echo "USB: 本次没用到手机"
      exit 1
    fi
    DONE_USB="USB: 本次没用到手机"
    ;;
  device)
    SERIAL="${2:-}"
    if [ -z "$SERIAL" ]; then
      echo "用法: scripts/probe.sh device <序列号>   （序列号用 scripts/adb devices 查看）"
      echo "USB: 可以拔"
      exit 2
    fi
    case "$SERIAL" in
      emulator-*) echo "停下: ${SERIAL} 是模拟器，不是真机。"; echo "USB: 可以拔"; exit 1 ;;
    esac
    if [ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null | tr -d '\r')" != "device" ]; then
      echo "找不到已授权的设备（序列号后 4 位 ${SERIAL: -4}）。"
      echo "请检查 USB 连接，并在手机上点「允许 USB 调试」。"
      echo "USB: 可以拔"
      exit 1
    fi
    if [ "$("$ADB" -s "$SERIAL" shell getprop ro.kernel.qemu 2>/dev/null | tr -d '\r')" = "1" ]; then
      echo "停下: 这台设备（序列号后 4 位 ${SERIAL: -4}）报告自己是模拟器。"
      echo "USB: 可以拔"
      exit 1
    fi
    DONE_USB="USB: 可以拔"
    ;;
  *)
    echo "用法: scripts/probe.sh emulator | device <序列号>"
    echo "USB: 本次没用到手机"
    exit 2
    ;;
esac

OUT="$AM_ROOT/fixtures/raw/$TARGET-$(date +%Y%m%d-%H%M%S)"

mkdir -p "$OUT"
INDEX="$OUT/_index.txt"
: > "$INDEX"

# run <输出名> <在设备 shell 里执行的命令>
run() {
  name="$1"
  shift
  "$ADB" -s "$SERIAL" shell "$*" > "$OUT/$name.txt" 2> "$OUT/$name.err" < /dev/null
  code=$?
  size="$(wc -c < "$OUT/$name.txt" | tr -d ' ')"
  echo "exit=$code bytes=$size $name :: $*" >> "$INDEX"
  echo "  [$code] $name (${size} 字节)"
}

echo "目标设备: 序列号后 4 位 ${SERIAL: -4}"
echo "输出目录: $OUT"
echo "开始（约 1 到 3 分钟）..."

# --- 设备和系统 ---
run props                 "getprop"
run users                 "pm list users"

# --- S1 已装 App ---
run pkgs_all              "pm list packages -f -U -i"
run pkgs_system           "pm list packages -s"
run pkgs_third_party      "pm list packages -3"
run pkgs_disabled         "pm list packages -d"
run pkgs_vendor           "pm list packages | grep -iE '${AM_PROBE_VENDOR_WORDS:+$AM_PROBE_VENDOR_WORDS|}regservice|carrier|telemetry|analytics|diag|devicereg'"
run dump_package_shell    "dumpsys package com.android.shell"
run dump_package_settings "dumpsys package com.android.settings"
run dump_package_all      "dumpsys package packages"
run permissions           "pm list permissions -g -f"

# --- S2 特殊权限 ---
run accessibility         "settings get secure enabled_accessibility_services"
run notif_listeners       "settings get secure enabled_notification_listeners"
run device_policy         "dumpsys device_policy"
run ime_list              "ime list -s"
run roles                 "dumpsys role"
run sensor_privacy        "dumpsys sensor_privacy"

# --- S3 / S4 AppOps（P6、P8）---
run appops_help           "cmd appops help"
run appops_get_settings   "appops get com.android.settings"
run appops_get_gms        "appops get com.google.android.gms"
run dumpsys_appops        "dumpsys appops"
run dumpsys_appops_help   "dumpsys appops -h"
run dumpsys_appops_history "dumpsys appops --history"

# --- S5 流量（P10）---
run netstats              "dumpsys netstats"
run netstats_detail       "dumpsys netstats detail"

# --- S6 使用情况 ---
run usagestats            "dumpsys usagestats"

# --- S7 抓包相关 ---
run private_dns_mode      "settings get global private_dns_mode"
run dnsresolver           "dumpsys dnsresolver"
run connectivity          "dumpsys connectivity"

# --- 检查命令的输出格式（写检查时对照用）---
run batterystats_sample   "dumpsys batterystats --charged com.android.settings"
run gfxinfo_sample        "dumpsys gfxinfo com.android.settings"
run jobscheduler_sample   "dumpsys jobscheduler com.android.settings"

echo
echo "完成。索引: $INDEX"
echo "注意: 这个目录里有你的 App 列表和设备标识，不要提交，不要发给别人。"
echo "$DONE_USB"
