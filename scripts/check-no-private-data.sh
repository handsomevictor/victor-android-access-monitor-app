#!/usr/bin/env bash
# 检查 T-PRIVATE: 个人数据和密钥不能进仓库。每次 git commit 之前运行。
#
# 用法:
#   scripts/check-no-private-data.sh            检查暂存区（git add 之后、commit 之前）
#   scripts/check-no-private-data.sh --all      检查所有已跟踪的文件
#   scripts/check-no-private-data.sh --history  检查完整的 git 历史（公开仓库之前用）
#   scripts/check-no-private-data.sh --selftest 自测"近期时间"那条规则（不读任何文件）
#
# 检查内容:
#   1. 路径: fixtures/raw/ 下的任何文件、任何密钥类文件。
#   2. 内容（任何文件）: 私钥、GitHub token、邮箱地址、getprop 输出里的设备序列号、电脑上的家目录路径。
#      另外，Python 的缓存文件（__pycache__/、*.pyc）不能提交。
#   3. 内容（只查 fixtures/ 下的文件和 docs/M0_FINDINGS.md 这类摘录设备输出的文件）: MAC 地址、IMEI 样式的 15 位数字、IP 地址。
#      脱敏样本里这些都要删掉或换成保留给示例用的值。
#      另外，fixtures/sanitized/ 下不能有最近两年内的时间: 秒、毫秒、微秒、纳秒的时间戳（10、13、16、19 位数字），
#      以及 年-月-日、年/月/日、年.月.日、年月日连写 的日期。脱敏样本里的时间必须是编的，出现近期的时间说明有地方漏了。
#      认不出的写法: "多久以前"这种相对时间、不带年份的日期、英文月份。这些靠做样本时人工检查。
#   4. 内容: 如果本机有 fixtures/raw/（真机导出的原始数据），
#      把里面的设备序列号和第三方 App 包名取出来，确认它们没有出现在要提交的内容里。
#
# --history 会读历史上每一个版本的文件内容，不只是现在的版本。
# 退出码: 0 = 通过，1 = 发现问题。
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODE="${1:-staged}"
FAIL=0
TAB="$(printf '\t')"

fail() { echo "  FAIL: $*"; FAIL=1; }

# ---------- "近期时间"规则（只用在 fixtures/sanitized/ 上） ----------
# "最近两年"的起点。脱敏样本里的时间是编的，按约定都早于它。
NOW_S="$(date +%s)"
RECENT_S=$(( NOW_S - 730 * 86400 ))
# date_of <秒>: 输出 年-月-日。前一种写法是 macOS 的 date，后一种是 Linux 的。
date_of() { date -r "$1" +%Y-%m-%d 2>/dev/null || date -d "@$1" +%Y-%m-%d; }
RECENT_DATE="$(date_of "$RECENT_S")"

# recent_time_kind: 从标准输入读内容。发现近期的时间就输出它是哪一种（只输出第一个），没有就什么都不输出。
# 做法: 把每一串连续的数字单独拿出来看，所以两个紧挨着的时间戳（比如 JSON 数组）也都会查到。
recent_time_kind() {
  awk -v lo="$RECENT_S" -v lodate="$RECENT_DATE" '
    function run_kind(run,    n, secs, d, mo, da) {
      n = length(run)
      if (n == 10 || n == 13 || n == 16 || n == 19) {
        secs = substr(run, 1, 10) + 0
        if (secs >= lo + 0 && secs < 4000000000)
          return (n == 10 ? "秒" : n == 13 ? "毫秒" : n == 16 ? "微秒" : "纳秒") "时间戳"
      }
      if (n == 8) {
        mo = substr(run, 5, 2) + 0; da = substr(run, 7, 2) + 0
        d = substr(run, 1, 4) "-" substr(run, 5, 2) "-" substr(run, 7, 2)
        if (mo >= 1 && mo <= 12 && da >= 1 && da <= 31 && d >= lodate && substr(run, 1, 4) + 0 < 2100)
          return "连写的日期"
      }
      return ""
    }
    {
      s = $0
      while (match(s, /(19|20)[0-9][0-9][-\/.][01][0-9][-\/.][0-3][0-9]/)) {
        d = substr(s, RSTART, RLENGTH); gsub(/[\/.]/, "-", d)
        if (d >= lodate) { print "日期"; exit }
        s = substr(s, RSTART + RLENGTH)
      }
      s = $0
      while (match(s, /[0-9]+/)) {
        k = run_kind(substr(s, RSTART, RLENGTH))
        if (k != "") { print k; exit }
        s = substr(s, RSTART + RLENGTH)
      }
    }'
}

# check_sanitized_times <路径> <内容>: 路径在 fixtures/sanitized/ 下并且内容里有近期的时间，就报 FAIL。
check_sanitized_times() {
  local hits
  case "$1" in
    fixtures/sanitized/*)
      hits="$(recent_time_kind <<< "$2")"
      if [ -n "$hits" ]; then fail "脱敏样本里有真实的时间（最近两年内的${hits}）: $1"; fi ;;
  esac
}

# --selftest: 样例里的时间都是运行时算出来的，脚本里没有写死的值。
if [ "$MODE" = "--selftest" ]; then
  echo "T-PRIVATE 自测（近期时间规则）"
  OLD_S=$(( NOW_S - 1000 * 86400 ))
  TODAY="$(date_of "$NOW_S")"
  OLD_DAY="$(date_of "$OLD_S")"
  # expect <hit|none> <说明> <内容>
  expect() {
    local got
    got="$(printf '%s\n' "$3" | recent_time_kind)"
    if [ "$1" = "hit" ] && [ -z "$got" ]; then fail "该报的没报: $2"; fi
    if [ "$1" = "none" ] && [ -n "$got" ]; then fail "不该报的报了（${got}）: $2"; fi
  }
  expect hit "毫秒时间戳" "{\"lastAccess\":${NOW_S}123}"
  expect hit "转义 JSON 里的毫秒时间戳" "{\\\"lastAccess\\\":\\\"${NOW_S}123\\\"}"
  expect hit "数组里紧挨着的第二个时间戳" "[${OLD_S}000,${NOW_S}000]"
  expect hit "用空格隔开的第二个时间戳" "${OLD_S}000 ${NOW_S}000"
  expect hit "秒时间戳" "st=${NOW_S}"
  expect hit "微秒时间戳" "${NOW_S}000000"
  expect hit "纳秒时间戳" "${NOW_S}000000000"
  expect hit "年-月-日" "ACCESS_TIME|${TODAY} 10:00:00.000"
  expect hit "年/月/日" "$(printf '%s' "$TODAY" | tr '-' '/')"
  expect hit "年.月.日" "$(printf '%s' "$TODAY" | tr '-' '.')"
  expect hit "年月日连写" "$(printf '%s' "$TODAY" | tr -d '-')"
  expect hit "刚好在两年以内" "$(( RECENT_S + 86400 ))000"
  # 窗口宽度: 729 天前要报，731 天前不报。这两个值不从 RECENT_S 推出来，窗口被改宽或改窄都会发现。
  expect hit "729 天前的毫秒时间戳" "$(( NOW_S - 729 * 86400 ))000"
  expect none "731 天前的毫秒时间戳" "$(( NOW_S - 731 * 86400 ))000"
  expect hit "729 天前的日期" "$(date_of $(( NOW_S - 729 * 86400 )))"
  expect none "732 天前的日期" "$(date_of $(( NOW_S - 732 * 86400 )))"
  expect hit "同一行里旧日期后面还有近期日期" "${OLD_DAY} 10:00:00 ${TODAY} 10:00:00"
  expect hit "同一行里旧时间戳后面还有近期日期" "${OLD_S}000 ${TODAY}"
  expect none "1000 天前的毫秒时间戳" "{\"lastAccess\":${OLD_S}000}"
  expect none "1000 天前的日期" "ACCESS_TIME|${OLD_DAY} 10:00:00.000"
  expect none "11 位数字（前 10 位是现在的秒数）" "totalBytes=${NOW_S}1"
  expect none "12 位数字（前 10 位是现在的秒数）" "id=${NOW_S}12"
  expect none "超出时间范围的 10 位数字" "id=9999999999"
  expect none "版本号和 UID" "1.2.3 10101|com.example.app1|default:0"
  expect none "时长" "duration=+12s405ms"
  expect none "表示没有记录的 -1 和 0" "{\"lastAccess\":-1,\"lastReject\":0}"
  # 规则确实接在 fixtures/sanitized/ 上，命中时确实报 FAIL；别的路径不管。
  wired="$(check_sanitized_times "fixtures/sanitized/zz.txt" "${NOW_S}000")"
  case "$wired" in *FAIL*fixtures/sanitized/zz.txt*) ;; *) fail "fixtures/sanitized/ 下的近期时间没有报 FAIL" ;; esac
  wired="$(check_sanitized_times "fixtures/sanitized/sub/zz.json" "${TODAY}")"
  case "$wired" in *FAIL*) ;; *) fail "fixtures/sanitized/ 子目录下的近期日期没有报 FAIL" ;; esac
  [ -z "$(check_sanitized_times "other/zz.md" "${NOW_S}000")" ] || fail "fixtures/sanitized/ 以外的文件不该查时间"
  [ -z "$(check_sanitized_times "fixtures/sanitized/zz.txt" "${OLD_S}000")" ] || fail "编的旧时间不该报"
  if [ "$FAIL" -eq 0 ]; then echo "T-PRIVATE 自测: PASS"; exit 0; fi
  echo "T-PRIVATE 自测: FAIL"; exit 1
fi

# ---------- 要检查哪些文件 ----------
# 每行一条: <来源><制表符><路径>。来源决定从哪里读内容:
#   INDEX = 暂存区里的版本；WORK = 工作区的文件；其他 = git 里某个历史版本的对象编号。
case "$MODE" in
  staged)
    ENTRIES="$(git -C "$ROOT" diff --cached --name-only --diff-filter=ACMR | sed "s/^/INDEX${TAB}/")" ;;
  --all)
    ENTRIES="$(git -C "$ROOT" ls-files | sed "s/^/WORK${TAB}/")" ;;
  --history)
    ENTRIES="$(git -C "$ROOT" rev-list --all --objects \
      | git -C "$ROOT" cat-file --batch-check='%(objecttype) %(objectname) %(rest)' \
      | sed -n "s/^blob \\([0-9a-f]*\\) \\(.*\\)$/\\1${TAB}\\2/p" | sort -u)" ;;
  *) echo "未知参数: ${MODE}"; exit 2 ;;
esac

# content_of <来源> <路径>
content_of() {
  case "$1" in
    INDEX) git -C "$ROOT" show ":$2" 2>/dev/null ;;
    WORK)  [ -f "$ROOT/$2" ] && cat "$ROOT/$2" ;;
    *)     git -C "$ROOT" cat-file -p "$1" 2>/dev/null ;;
  esac
}

# 二进制文件不做内容检查。
is_text() {
  case "$1" in
    *.png|*.jpg|*.jpeg|*.webp|*.gif|*.jar|*.zip|*.apk|*.ttf|*.otf|*.ico|*.bin|*.pyc|*.class|*.dex|*.so) return 1 ;;
    *) return 0 ;;
  esac
}

echo "T-PRIVATE (mode: ${MODE})"

# ---------- 1. 路径 ----------
while IFS="$TAB" read -r src f; do
  [ -z "$f" ] && continue
  case "$f" in
    fixtures/raw/*) fail "原始数据不能提交: $f" ;;
    keystores/*|*.jks|*.keystore|*.p12|*.pem|*.pfx|keystore.properties) fail "密钥类文件不能提交: $f" ;;
    local.properties) fail "本机配置不能提交: $f" ;;
    __pycache__/*|*/__pycache__/*|*.pyc) fail "Python 缓存文件不能提交（里面有电脑上的绝对路径）: $f" ;;
  esac
done <<< "$ENTRIES"

# ---------- 2. 通用的内容模式 ----------
# 这里只有匹配规则，没有任何真实的值。
PAT_PRIVATE_KEY='-----BEGIN [A-Z ]*PRIVATE KEY-----'
PAT_GH_TOKEN='(gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{40,})'
PAT_EMAIL='[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
# 允许出现的邮箱: 提交署名用的 noreply 地址，以及保留给示例用的域名
# （example.com / example.org / example.net，和任何以 .example 结尾的域名）。
EMAIL_ALLOW='(@users\.noreply\.github\.com$|@([A-Za-z0-9.-]+\.)?example(\.(com|org|net))?$)'
# 电脑上的家目录路径（里面有系统用户名）。三种写法:
#   /Users/<名字>      macOS。前面是什么都算（比如 -I/Users/...）。
#   /home/<名字>       Linux（以及小写的 /users/、/export/home/）。前面不能是字母数字，
#                      这样 .android-home/home/.android/、docs/users/x 这种仓库内的相对路径不算。
#   C:\Users\<名字>    Windows。
# 名字后面有没有斜杠都算。名字里不能有空格、引号、尖括号（所以 /Users/<用户名>/ 这种占位写法不算）。
PAT_HOME='(/Users/|(^|[^A-Za-z0-9._-])/(users|(export/)?home)/|[A-Za-z]:\\[Uu]sers\\)[^][:space:]/\\"'"'"'<>()`$&;,]+'
# 允许的占位写法: example、GitHub Actions 的 runner、中文的"某人"，以及只由省略号组成的名字（… 或 ...）。
HOME_ALLOW='(/[Uu]sers/|/home/|\\[Uu]sers\\)(example|runner|某人|(…)+|\.\.\.+)$'
# getprop 输出里的设备序列号，例如 [ro.serialno]: [某个值]。
PAT_SERIAL='\[ro\.(boot\.)?serialno\]: \[[^]]+\]'
# 允许的占位值: example 开头（大小写都行）。
SERIAL_ALLOW='\]: \[(example[A-Za-z0-9_-]*|EXAMPLE[A-Za-z0-9_-]*)\]$'
# 下面三条只查会摘录设备输出的地方: fixtures/ 下的文件和 docs/M0_FINDINGS.md。
# 不查全仓库，因为源码和测试里会正常出现 IP（抓包的测试数据）和长数字（时间戳）。
PAT_MAC='([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}'
PAT_IMEI='(^|[^0-9])[0-9]{15}([^0-9]|$)'
PAT_IPV4='(^|[^0-9.])([0-9]{1,3}\.){3}[0-9]{1,3}([^0-9.]|$)'
# 允许的 IP: 全零、本机回环、广播，以及保留给文档示例用的三个网段。
IPV4_ALLOW='(^|[^0-9.])(0\.0\.0\.0|127\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}|255\.255\.255\.[0-9]{1,3}|192\.0\.2\.[0-9]{1,3}|198\.51\.100\.[0-9]{1,3}|203\.0\.113\.[0-9]{1,3})([^0-9.]|$)'

# 这个脚本自己和静态检查的测试样例里有匹配规则，跳过。
skip_content() {
  case "$1" in
    scripts/check-no-private-data.sh|scripts/testdata/*) return 0 ;;
    *) return 1 ;;
  esac
}

while IFS="$TAB" read -r src f; do
  [ -z "$f" ] && continue
  is_text "$f" || continue
  skip_content "$f" && continue
  body="$(content_of "$src" "$f")" || continue
  [ -z "$body" ] && continue

  if grep -qE -- "$PAT_PRIVATE_KEY" <<< "$body"; then fail "私钥内容: $f"; fi
  if grep -qE -- "$PAT_GH_TOKEN" <<< "$body"; then fail "GitHub token: $f"; fi
  hits="$(grep -oE -- "$PAT_EMAIL" <<< "$body" | grep -vE -- "$EMAIL_ALLOW" | sort -u | head -3)"
  if [ -n "$hits" ]; then fail "邮箱地址: $f"; fi
  hits="$(grep -aoE -- "$PAT_HOME" <<< "$body" | grep -avE -- "$HOME_ALLOW" | head -1)"
  if [ -n "$hits" ]; then fail "电脑上的家目录路径（含系统用户名）: $f"; fi
  # 存档的测试报告会引用故意构造的假序列号，这条规则对它们跳过。
  case "$f" in
    docs/acceptance/*) ;;
    *)
      hits="$(grep -oE -- "$PAT_SERIAL" <<< "$body" | grep -vE -- "$SERIAL_ALLOW" | head -1)"
      if [ -n "$hits" ]; then fail "设备序列号（getprop 的输出）: $f"; fi ;;
  esac
  case "$f" in
    fixtures/*|docs/M0_FINDINGS.md)
      if grep -qE -- "$PAT_MAC" <<< "$body"; then fail "MAC 地址: $f"; fi
      if grep -qE -- "$PAT_IMEI" <<< "$body"; then fail "IMEI 样式的 15 位数字: $f"; fi
      hits="$(grep -oE -- "$PAT_IPV4" <<< "$body" | grep -vE -- "$IPV4_ALLOW" | head -1)"
      if [ -n "$hits" ]; then fail "IP 地址（示例请用 192.0.2.x 这类保留网段）: $f"; fi ;;
  esac
  check_sanitized_times "$f" "$body"
done <<< "$ENTRIES"

# ---------- 3. 和本机的原始数据比对 ----------
RAW="$ROOT/fixtures/raw"
# 临时文件放在仓库内被忽略的 build/ 下，不用系统的临时目录。
mkdir -p "$ROOT/build"
NEEDLES="$(mktemp "$ROOT/build/t-private.XXXXXX")"
trap 'rm -f "$NEEDLES" "$NEEDLES.f"' EXIT
if [ -d "$RAW" ]; then
  # 设备序列号（getprop 的输出里）。
  grep -rhoE '\[ro\.(serialno|boot\.serialno)\]: \[[^]]+\]' "$RAW" 2>/dev/null \
    | sed -E 's/.*: \[([^]]+)\]/\1/' >> "$NEEDLES"
  # 第三方 App 的包名（pm list packages -3 的输出）。
  find "$RAW" -name 'pkgs_third_party.txt' -exec cat {} + 2>/dev/null \
    | sed -E 's/^package://' | sed -E 's/[[:space:]].*$//' >> "$NEEDLES"
  # 去掉太短的和明显公开的包名，避免误报。
  sort -u "$NEEDLES" | awk 'length($0) >= 8' \
    | grep -vE '^(com\.android\.|android$|com\.example\.|io\.github\.handsomevictor\.accessmonitor)' > "$NEEDLES.f" || true
  mv "$NEEDLES.f" "$NEEDLES"
  COUNT="$(wc -l < "$NEEDLES" | tr -d ' ')"
  if [ "$COUNT" -eq 0 ]; then
    echo "  fixtures/raw/ 里还没有真机数据，跳过和原始数据的比对。"
  else
    echo "  本机有原始数据，取出 ${COUNT} 个要比对的值（序列号和第三方包名）。"
  fi
  if [ "$COUNT" -gt 0 ]; then
    while IFS="$TAB" read -r src f; do
      [ -z "$f" ] && continue
      is_text "$f" || continue
      skip_content "$f" && continue
      body="$(content_of "$src" "$f")" || continue
      [ -z "$body" ] && continue
      n="$(grep -cFf "$NEEDLES" <<< "$body" || true)"
      if [ "${n:-0}" -gt 0 ]; then fail "含有本机原始数据里的值（$n 行）: $f"; fi
    done <<< "$ENTRIES"
  fi
else
  echo "  本机没有 fixtures/raw/，跳过和原始数据的比对。"
fi

if [ "$FAIL" -eq 0 ]; then
  echo "T-PRIVATE: PASS"
  exit 0
fi
echo "T-PRIVATE: FAIL"
exit 1
