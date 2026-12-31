# 被其他脚本用 `.` 引入，不要直接运行。
# 作用: 把所有工具的缓存、配置和密钥都指到仓库文件夹里面，不碰仓库外。
#
# - Gradle 的缓存        -> .gradle-home/
# - Android 的用户目录    -> .android-home/      （临时调试密钥、模拟器数据都在这里）
# - 工具眼里的 "家目录"   -> .android-home/home/  （有些工具只认 HOME，所以给它一个仓库内的；adb 密钥在这里）
# - adb 用单独的端口 5038 -> 不和电脑上别的 adb 服务互相影响
# - JDK 和 Android SDK    -> 仓库内有就用仓库内的（本机开发）；没有就用系统的（CI）

# 找到仓库根目录。bash 用 BASH_SOURCE，zsh 用 $0。
AM_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/.." && pwd)"

# 安全检查: 根目录算错的话，下面的 mkdir 会建到仓库外面去。宁可在这里停下。
# （在 zsh 里引入本文件时，根目录会被算成上一级。）
if [ ! -f "$AM_ROOT/scripts/env.sh" ] || [ ! -f "$AM_ROOT/settings.gradle.kts" ]; then
  echo "scripts/env.sh: 算出来的仓库根目录不对: $AM_ROOT" >&2
  echo "请从仓库根目录用 scripts/gw、scripts/adb 等脚本，不要手动引入这个文件。" >&2
  return 1 2>/dev/null || exit 1
fi
export AM_ROOT

export GRADLE_USER_HOME="$AM_ROOT/.gradle-home"
export ANDROID_USER_HOME="$AM_ROOT/.android-home"
export ANDROID_AVD_HOME="$AM_ROOT/.android-home/avd"
export ANDROID_ADB_SERVER_PORT=5038
export HOME="$AM_ROOT/.android-home/home"
mkdir -p "$HOME" "$ANDROID_AVD_HOME"

if [ -d "$AM_ROOT/.android-sdk/platform-tools" ]; then
  export ANDROID_HOME="$AM_ROOT/.android-sdk"
fi

if [ -x "$AM_ROOT/.jdk/temurin-25/Contents/Home/bin/java" ]; then
  export JAVA_HOME="$AM_ROOT/.jdk/temurin-25/Contents/Home"
fi

# 给 Gradle 客户端进程的 JVM 参数。守护进程的参数在 scripts/gw 里传。
export GRADLE_OPTS="-Duser.home=$HOME"

# 本项目的 adb 不自动扫描电脑上的模拟器。
# 原因: 电脑上可能还开着别的模拟器（默认端口 5554 起）。adb 默认会把它们全部连上，
# 测试就可能装到别的模拟器上。把扫描上限设到 5555 以下就等于关掉扫描；
# 本项目自己的模拟器开机时会主动向本项目的 adb 报到，不靠扫描。
export ADB_LOCAL_TRANSPORT_MAX_PORT=5553

# 本项目的 adb 服务默认不接管 USB 设备，只连模拟器。
# 原因: 一台 USB 手机同一时间只归一个 adb 服务。服务一启动就会把插着的手机占住，
# 电脑上别的 adb 服务就用不了它，而用模拟器根本不需要手机。
# 要用真实手机时运行 scripts/adb phone-on（它会重启服务并打开 USB）。
export ADB_USB=0

# 本项目的模拟器: 名字、系统镜像（原生 Android 37，不带 Google 服务）和端口。
# 端口特意选在默认扫描范围（5554 到 5585）之外，别的 adb 服务也不会自动连上它。
export AM_AVD_NAME="am-api37"
export AM_AVD_IMAGE="system-images;android-37.0;default;arm64-v8a"
export AM_EMU_PORT=5610
export AM_EMU_SERIAL="emulator-5610"
