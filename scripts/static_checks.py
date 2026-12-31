#!/usr/bin/env python3
"""静态检查: 用程序保证项目的几条硬性规则没有被破坏（只读、不轮询、只连白名单里的主机等）。检查编号见 docs/TESTING.md。

用法（从仓库根目录运行）:
  scripts/static_checks.py fast                 只看源码的检查: T-PURE T-NOROLL T-READONLY T-HOSTS
  scripts/static_checks.py all --apk <发布版 APK> --deps-file <依赖清单>
                                                全部检查，另加 T-DEPS T-MANIFEST T-SIZE
  scripts/static_checks.py pure noroll          只跑指定的检查
  scripts/static_checks.py selftest             自测: 故意放违规样例，确认每个检查都能报错

每个检查输出一行 PASS / FAIL / SKIP。有 FAIL 时退出码是 1。
加 --strict 时，SKIP（缺少输入）也算失败。

只用 Python 标准库，不联网，不写仓库外的任何位置。
"""

from __future__ import annotations

import argparse
import ipaddress
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

APP_ID = "io.github.handsomevictor.accessmonitor"
MAX_APK_BYTES = 60 * 1024 * 1024  # T-SIZE 的上限
WARN_APK_BYTES = 15 * 1024 * 1024

# 不算"会装到手机上的代码"的源码目录。
TEST_SOURCE_SETS = ("test", "androidTest", "testFixtures", "testDebug", "testRelease")


class Result:
    """一个检查的结果。"""

    def __init__(self, name: str):
        self.name = name
        self.status = "PASS"
        self.lines: list[str] = []

    def fail(self, msg: str) -> None:
        self.status = "FAIL"
        self.lines.append(msg)

    def skip(self, msg: str) -> None:
        if self.status == "PASS":
            self.status = "SKIP"
        self.lines.append(msg)

    def note(self, msg: str) -> None:
        self.lines.append(msg)

    def show(self) -> None:
        print(f"{self.name}: {self.status}")
        for line in self.lines:
            print(f"  {line}")


# ---------------------------------------------------------------- 源码读取


def modules(root: Path) -> list[Path]:
    """仓库里的 Gradle 模块目录（有 build.gradle.kts 的一级子目录）。"""
    return sorted(p.parent for p in root.glob("*/build.gradle.kts"))


def shipped_sources(root: Path, only_module: str | None = None) -> list[Path]:
    """会装到手机上的 Kotlin / Java 源码。测试代码不算。"""
    files: list[Path] = []
    for mod in modules(root):
        if only_module and mod.name != only_module:
            continue
        src = mod / "src"
        if not src.is_dir():
            continue
        for source_set in sorted(src.iterdir()):
            if not source_set.is_dir() or source_set.name in TEST_SOURCE_SETS:
                continue
            files += sorted(source_set.rglob("*.kt")) + sorted(source_set.rglob("*.java"))
    return files


def strip_comments(text: str, blank_strings: bool = False) -> str:
    """去掉 Kotlin / Java 的注释，保留字符串和换行（行号不变）。

    这样注释里提到 "不用 WorkManager" 之类的话不会被当成违规。
    blank_strings=True 时把字符串的内容也抹掉（只留引号），用于只想看代码本身的检查。
    """
    out: list[str] = []
    i, n = 0, len(text)
    while i < n:
        if text.startswith('"""', i):
            end = text.find('"""', i + 3)
            end = n if end == -1 else end + 3
            out.append('""' + "\n" * text.count("\n", i, end) if blank_strings else text[i:end])
            i = end
        elif text[i] == '"':
            j = i + 1
            while j < n and text[j] != '"' and text[j] != "\n":
                j += 2 if text[j] == "\\" else 1
            out.append('""' if blank_strings else text[i : j + 1])
            i = j + 1
        elif text.startswith("//", i):
            end = text.find("\n", i)
            i = n if end == -1 else end
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            end = n if end == -1 else end + 2
            out.append("\n" * text.count("\n", i, end))
            i = end
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def rel(path: Path, root: Path) -> str:
    try:
        return str(path.relative_to(root))
    except ValueError:
        return str(path)


def scan(files: list[Path], root: Path, patterns: list[tuple[str, str]]) -> list[tuple[Path, int, str, str]]:
    """在去掉注释的源码里找模式。返回 (文件, 行号, 说明, 原始行)。"""
    hits = []
    compiled = [(re.compile(p), why) for p, why in patterns]
    for f in files:
        raw = f.read_text(encoding="utf-8", errors="replace")
        raw_lines = raw.splitlines()
        for idx, line in enumerate(strip_comments(raw).splitlines()):
            for regex, why in compiled:
                if regex.search(line):
                    original = raw_lines[idx] if idx < len(raw_lines) else line
                    hits.append((f, idx + 1, why, original.strip()))
    return hits


# ---------------------------------------------------------------- T-PURE


def check_pure(root: Path) -> Result:
    """:core 是纯 Kotlin: 不依赖 Android。"""
    r = Result("T-PURE")
    core = root / "core"
    if not core.is_dir():
        r.fail("找不到 core/ 模块")
        return r
    for f in sorted(core.rglob("*.kt")) + sorted(core.rglob("*.java")):
        if "build" in f.relative_to(core).parts:
            continue
        raw = f.read_text(encoding="utf-8", errors="replace")
        raw_lines = raw.splitlines()
        # 把注释和字符串内容去掉再看: 字符串里的权限名（如 "android.permission.CAMERA"）是数据，不算依赖。
        for idx, line in enumerate(strip_comments(raw, blank_strings=True).splitlines()):
            if re.match(r"\s*import\s+(android|androidx|dalvik)\.", line) or re.search(
                r"(?<![\w.])(android|androidx|dalvik)\.[a-z]\w*\.", line
            ):
                original = raw_lines[idx] if idx < len(raw_lines) else line
                r.fail(f"{rel(f, root)}:{idx + 1}: {original.strip()}")
    build = core / "build.gradle.kts"
    if build.is_file():
        text = strip_comments(build.read_text(encoding="utf-8"))
        if re.search(r"com\.android\.|plugins\.android\.|androidx\.", text):
            r.fail("core/build.gradle.kts 里出现了 Android 插件或 AndroidX 依赖")
    return r


# ---------------------------------------------------------------- T-NOROLL

NOROLL_PATTERNS = [
    (r"\bAlarmManager\b", "不允许用 AlarmManager"),
    (r"\bWakeLock\b|\bnewWakeLock\b", "不允许用 wakelock"),
    (r"\bWorkManager\b|androidx\.work\.", "不允许用 WorkManager"),
    (r"java\.util\.Timer\b|\bTimerTask\b|\bfixedRateTimer\b|\bscheduleAtFixedRate\b|\bTimer\s*\(", "不允许用 Timer"),
    (r"\bscheduleWithFixedDelay\b|\bScheduledExecutorService\b|\bnewScheduledThreadPool\b", "不允许用定时线程池"),
    (r"\bpostDelayed\b|\bpostAtTime\b|\bsend(Empty)?MessageDelayed\b|\bsend(Empty)?MessageAtTime\b", "不允许用 Handler 做延时或周期任务"),
    (r"\bticker\s*\(|\bsetRepeating\b|\bsetInexactRepeating\b|\bsetExact\w*\b|\bsetAlarmClock\b|\bCountDownTimer\b", "不允许用周期触发器或闹钟"),
]
LOOP_PATTERN = (
    r"\bwhile\s*\(\s*(true|[\w.()]*isActive)\s*\)|\bfor\s*\(\s*;\s*;\s*\)",
    "不允许轮询式的死循环",
)
LOOP_MARKER = "NOROLL-OK:"
LOOP_START = re.compile(r"\b(while\s*\(|do\s*\{|for\s*\(|repeat\s*\(|forEach\w*\s*\{|generateSequence\s*[({])")
LOOP_WAIT = re.compile(r"\bdelay\s*\(|\bsleep\s*\(|\bawait\w*\s*\(\s*\d|\bparkNanos\b|\.wait\s*\(")


def _matching(code: str, start: int, open_ch: str, close_ch: str) -> int:
    """code[start] 是开括号，返回和它配对的闭括号的位置（找不到就返回末尾）。"""
    depth = 0
    for i in range(start, len(code)):
        if code[i] == open_ch:
            depth += 1
        elif code[i] == close_ch:
            depth -= 1
            if depth == 0:
                return i
    return len(code) - 1


def loops_that_wait(code: str) -> list[int]:
    """找出循环体里有等待（delay、sleep 等）的循环，返回它们的行号。这就是轮询。

    code 是去掉注释和字符串内容之后的源码。循环体按括号配对来定:
    循环头的圆括号结束后，紧跟着的花括号块就是循环体；没有花括号时，循环体是这一行剩下的部分。
    """
    lines: list[int] = []
    for m in LOOP_START.finditer(code):
        # "} while (条件)" 是 do-while 的结尾，不是一个新循环（它的循环体已经按 do 算过了）。
        if m.group(0).startswith("while") and re.search(r"\}[ \t]*$", code[:m.start()]):
            continue
        pos = m.end() - 1  # 指向循环头最后的 "(" 或 "{"
        if code[pos] == "(":
            pos = _matching(code, pos, "(", ")") + 1
            while pos < len(code) and code[pos] in " \t\n":
                pos += 1
        if pos < len(code) and code[pos] == "{":
            body = code[pos:_matching(code, pos, "{", "}") + 1]
        else:
            end = code.find("\n", pos)
            body = code[pos:len(code) if end == -1 else end]
        if LOOP_WAIT.search(body):
            lines.append(code.count("\n", 0, m.start()) + 1)
    return lines


def check_noroll(root: Path) -> Result:
    """没有闹钟、wakelock、WorkManager、Timer 和轮询循环。"""
    r = Result("T-NOROLL")
    files = shipped_sources(root)
    for f, line, why, original in scan(files, root, NOROLL_PATTERNS):
        r.fail(f"{rel(f, root)}:{line}: {why}: {original}")
    # 死循环和"循环里等待"（轮询）: 只有抓包模块的事件循环可以有，并且要用注释写明原因。
    # 这两项只看代码本身，字符串里的文字不算。
    loop_hits: list[tuple[Path, int, str]] = []
    loop_regex = re.compile(LOOP_PATTERN[0])
    for f in files:
        code = strip_comments(f.read_text(encoding="utf-8", errors="replace"), blank_strings=True)
        loop_hits += [(f, idx + 1, LOOP_PATTERN[1]) for idx, line in enumerate(code.splitlines()) if loop_regex.search(line)]
        loop_hits += [(f, line, "不允许在循环里等待（轮询）") for line in loops_that_wait(code)]
    for f, line, why in sorted(set(loop_hits), key=lambda h: (str(h[0]), h[1], h[2])):
        raw_lines = f.read_text(encoding="utf-8", errors="replace").splitlines()
        nearby = " ".join(raw_lines[max(0, line - 2) : line])
        in_capture = rel(f, root).startswith("capture/")
        if in_capture and LOOP_MARKER in nearby:
            continue
        hint = f"（抓包模块里的事件循环要在同一行或上一行加注释 // {LOOP_MARKER} 原因）" if in_capture else ""
        original = raw_lines[line - 1].strip() if line <= len(raw_lines) else ""
        r.fail(f"{rel(f, root)}:{line}: {why}{hint}: {original}")
    return r


# ---------------------------------------------------------------- T-READONLY

READONLY_PATTERNS = [
    (r"\bdeletePackage\b|\buninstall\s*\(|ACTION_DELETE\b|ACTION_UNINSTALL_PACKAGE\b", "不允许卸载 App"),
    (r"\bsetApplicationEnabledSetting\b|\bsetComponentEnabledSetting\b", "不允许停用 App 或组件"),
    (r"\brevokeRuntimePermission\b|\bgrantRuntimePermission\b|\brevokeSelfPermission", "不允许改权限"),
    (r"\bclearApplicationUserData\b|\bdeleteApplicationCacheFiles\b", "不允许清数据"),
    (r"\.setMode\s*\(|\bsetUidMode\b|\bsetRestriction\b|\bresetAllModes\b", "不允许改 AppOps 模式"),
    (r"\b(Secure|Global|System)\.put(Int|Long|Float|String|Configuration)?(ForUser)?\s*\(", "不允许改系统设置"),
    (r"\bkillBackgroundProcesses\b|\bforceStopPackage\b", "不允许停止其他 App"),
    (r"\bsetPackagesSuspended\b|\bsetApplicationHidden\w*\b|\bsetDistractingPackageRestrictions\b", "不允许挂起或隐藏 App"),
    (
        r"\bpm\s+(uninstall|disable|disable-user|enable|clear|revoke|grant|hide|unhide|suspend|unsuspend|install\S*|set-\S+|reset-permissions)\b"
        r"|\bappops\s+(set|reset|write-settings)\b|\bsettings\s+(put|delete|reset)\b|\bam\s+(force-stop|kill|kill-all|stop-app)\b"
        r"|\bcmd\s+package\s+(uninstall|compile|suspend|unsuspend|clear|disable\S*|enable|install\S*|set-\S+|reset-permissions)\b"
        r"|\bcmd\s+appops\s+(set|reset|write-settings)\b|\bsvc\s+\w+\s+(enable|disable)\b|\bdevice_config\s+(put|delete|reset)\b"
        r"|\bsetprop\s+\S|\bbatterystats\s+--reset\b|\bcontent\s+(insert|update|delete|call|write)\b.*--uri\b",
        "不允许执行会改状态的 shell 命令",
    ),
    (r"\bsetWifiEnabled\b|\bsetBluetoothEnabled\b|\bsetAirplaneMode\b|\bsetDataEnabled\b", "不允许改系统的开关"),
    (
        # App 现在没有任何地方需要执行外部命令（数据都是通过系统接口读的）。
        # 有了这一条，界面上显示给用户看的命令文字（引导里那条 adb 命令，放在文字资源里）不可能被 App 自己运行。
        # 以后真要用（比如 Shizuku），先想清楚再改这一条。
        r"\bRuntime\s*\.\s*getRuntime\b|\bProcessBuilder\b",
        "不允许执行外部命令",
    ),
    (
        # 命令被拆成参数列表的写法，比如 listOf("pm", "uninstall", ...)。
        r"\"(pm|appops|settings|am|svc|device_config|package)\"\s*,\s*(\"[\w-]+\"\s*,\s*)?"
        r"\"(uninstall|disable|disable-user|enable|clear|revoke|grant|hide|unhide|suspend|unsuspend|set|reset|put|delete|force-stop|kill|kill-all)\""
        r"|\"content\"\s*,\s*\"(insert|update|delete|call|write)\"",
        "不允许执行会改状态的 shell 命令（参数列表写法）",
    ),
]


def check_readonly(root: Path) -> Result:
    """App 的代码里没有任何会改变其他 App 或系统状态的调用。"""
    r = Result("T-READONLY")
    for f, line, why, original in scan(shipped_sources(root), root, READONLY_PATTERNS):
        r.fail(f"{rel(f, root)}:{line}: {why}: {original}")
    return r


# ---------------------------------------------------------------- T-HOSTS

# 任何位置出现的网址（不要求在字符串开头）。只关心会联网的协议。
URL_ANYWHERE = re.compile(r"""\b([A-Za-z][A-Za-z0-9+.-]*)://([^/"'\s<>?#\\]*)""")
NETWORK_SCHEMES = {"http", "https", "ws", "wss", "ftp", "ftps", "tcp", "udp", "ssl", "tls", "rtsp", "mqtt", "mqtts"}
# 协议头单独成串再拼接主机的写法，比如 "https://" + host。
SCHEME_CONCAT = re.compile(r"""\b(https?|wss?|ftps?)://["']""")
# 不经过网址、直接按主机名建连接的写法。
DIRECT_HOST = re.compile(r"""\b(Socket|SSLSocket|InetSocketAddress|getByName|getAllByName|createUnresolved)\s*\(\s*"([^"]*)\"""")
LOOPBACK_HOSTS = {"127.0.0.1", "::1", "localhost", "0.0.0.0", "::"}


def is_private_ip_literal(host: str) -> bool:
    """整串是一个 IP 地址，并且在私有或链路本地网段里。回环地址不在这里，它由 LOOPBACK_HOSTS 管。

    "10.evil.example" 这种以数字开头的主机名不是 IP 地址，不算。IPv6 可以带方括号。
    """
    bracketed = host.startswith("[") and host.endswith("]")
    if bracketed:
        host = host[1:-1]
    try:
        ip = ipaddress.ip_address(host)
    except ValueError:
        return False
    if bracketed and ip.version != 6:
        return False
    return any(ip.version == net.version and ip in net for net in PRIVATE_NETWORKS)


# 明确列出网段，不用 ipaddress 的 is_private: 它把文档示例网段这类公网上不存在的地址也算进去。
PRIVATE_NETWORKS = [ipaddress.ip_network(n) for n in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "fc00::/7", "fe80::/10",
)]


# 把网址拆成几个参数来写的写法。
HOST_AS_ARGUMENT = re.compile(
    r"""\bUR[LI]\s*\(\s*("[^"]*"|[\w.]+)\s*,\s*"([^"]+)"(?!\s*\))|\.\s*(?:authority|encodedAuthority|host)\s*\(\s*"([^"]+)\""""
)
# 主机用字符串拼出来的写法，比如 .authority("api.github.com" + suffix)。
HOST_CONCAT = re.compile(
    r"""\.\s*(?:authority|encodedAuthority|host)\s*\(\s*"[^"]*"\s*\+|\bUR[LI]\s*\(\s*(?:"[^"]*"|[\w.]+)\s*,\s*"[^"]*"\s*[+.]"""
)
SCHEME_CALL = re.compile(r"""\.\s*scheme\s*\(\s*(?:"([^"]*)"|[\w.]*\bSCHEME_(CONTENT|FILE|ANDROID_RESOURCE)\b)""")
# 确定不联网的协议。不在这里的（包括空串和不认识的）都按联网协议查。
LOCAL_SCHEMES = {"content", "file", "package", "android.resource"}
# 找 .scheme(…) 时往前往后各看几行: Kotlin 常把链式调用一行写一个。
SCHEME_WINDOW = 3
BINARY_SUFFIXES = {".png", ".jpg", ".jpeg", ".webp", ".gif", ".ttf", ".otf", ".ico", ".bin", ".jar", ".so", ".dex", ".mp3", ".ogg", ".wav", ".mp4"}
HOSTS_DOC = "docs/ARCHITECTURE.md"
ALLOWLIST_FILE = "core/src/main/kotlin/io/github/handsomevictor/accessmonitor/core/update/HostAllowlist.kt"
ALLOWLIST_TEST = "core/src/test/kotlin/io/github/handsomevictor/accessmonitor/core/update/HostAllowlistTest.kt"
# XML 的命名空间不是要连接的地址。
XML_NAMESPACE_HOSTS = {"schemas.android.com", "www.w3.org"}


def packaged_verbatim(f: Path) -> bool:
    """res/raw、assets 和 resources 下的文件会原样打进 APK。"""
    parts = f.parts
    return "assets" in parts or "resources" in parts or any(a == "res" and b.startswith("raw") for a, b in zip(parts, parts[1:]))


def allowed_hosts(root: Path) -> set[str]:
    """从 HostAllowlist.kt 读出白名单。它是唯一的定义处。"""
    path = root / ALLOWLIST_FILE
    if not path.is_file():
        return set()
    text = strip_comments(path.read_text(encoding="utf-8"))
    block = re.search(r"HOSTS\s*:\s*Set<String>\s*=\s*setOf\((.*?)\)", text, re.S)
    return set(re.findall(r'"([^"]+)"', block.group(1))) if block else set()


def check_hosts(root: Path) -> Result:
    """代码和资源里写死的网址，主机都必须在白名单里，并且是 https。"""
    r = Result("T-HOSTS")
    allowed = allowed_hosts(root)
    if not allowed:
        r.fail(f"读不到白名单: {ALLOWLIST_FILE}")
        return r
    if not (root / ALLOWLIST_TEST).is_file():
        r.fail(f"缺少白名单的单元测试: {ALLOWLIST_TEST}")

    # 会装到手机上的所有文本文件: 源码、清单、资源（包括 res/raw 和 assets）。
    files: list[Path] = []
    for mod in modules(root):
        for source_set in sorted((mod / "src").glob("*")):
            if source_set.is_dir() and source_set.name not in TEST_SOURCE_SETS:
                files += sorted(p for p in source_set.rglob("*") if p.is_file() and p.suffix.lower() not in BINARY_SUFFIXES)
    for f in files:
        try:
            raw = f.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue  # 二进制文件
        in_capture = rel(f, root).startswith("capture/")
        if f.suffix in (".kt", ".java"):
            text = strip_comments(raw)
        elif f.suffix == ".xml" and not packaged_verbatim(f):
            # 编译型资源和清单里的 XML 注释不会进 APK，去掉（保留换行，行号不变）。
            # res/raw 和 assets 下的文件原样打包，注释也会进 APK，所以不去掉。
            text = re.sub(r"<!--.*?-->", lambda m: "\n" * m.group(0).count("\n"), raw, flags=re.S)
        else:
            text = raw
        lines = text.splitlines()
        for idx, line in enumerate(lines):
            where = f"{rel(f, root)}:{idx + 1}"
            for scheme, authority in URL_ANYWHERE.findall(line):
                scheme, authority = scheme.lower(), authority.lower()
                if scheme not in NETWORK_SCHEMES:
                    continue  # content://、file://、package: 这类不联网
                if f.suffix == ".xml" and authority in XML_NAMESPACE_HOSTS:
                    continue
                if scheme != "https":
                    r.fail(f"{where}: 只允许 https: {scheme}://{authority}")
                elif "@" in authority:
                    r.fail(f"{where}: 网址里不允许带用户信息: {authority}")
                elif authority not in allowed:
                    # 带端口（host:8443）或带模板（$host）的写法也落在这里。
                    r.fail(f"{where}: 主机不在白名单里（也不允许带端口或用变量拼主机）: {authority or '（空）'}")
            if SCHEME_CONCAT.search(line):
                r.fail(f"{where}: 不允许把协议头和主机分开拼接: {line.strip()[:100]}")
            if f.suffix in (".kt", ".java"):
                for call, host in DIRECT_HOST.findall(line):
                    host = host.lower()
                    if host in allowed or host in LOOPBACK_HOSTS:
                        continue
                    # 私有网段的地址字面量只有抓包模块可以用（虚拟网卡和本机代理的地址）。
                    if in_capture and is_private_ip_literal(host):
                        continue
                    r.fail(f"{where}: 不允许直接按主机名建连接: {call}(\"{host}\")")
                matches = HOST_AS_ARGUMENT.findall(line)
                if matches:
                    # 附近几行写明的协议全都是不联网的协议（比如 content）时，authority 不是联网主机。
                    nearby = "\n".join(lines[max(0, idx - SCHEME_WINDOW) : idx + SCHEME_WINDOW + 1])
                    schemes = [(a or b.replace("ANDROID_RESOURCE", "android.resource")).lower() for a, b in SCHEME_CALL.findall(nearby)]
                    local_uri = bool(schemes) and all(x in LOCAL_SCHEMES for x in schemes)
                for url_scheme, url_host, builder_host in matches:
                    host = (url_host or builder_host).lower()
                    if builder_host and local_uri:
                        continue
                    if host not in allowed:
                        r.fail(f"{where}: 主机不在白名单里: {host}")
                    elif (url_host and url_scheme.startswith('"') and url_scheme.lower() != '"https"') or (builder_host and any(x != "https" for x in schemes)):
                        r.fail(f"{where}: 只允许 https: {host}")
                if HOST_CONCAT.search(line):
                    r.fail(f"{where}: 不允许用字符串拼接主机: {line.strip()[:100]}")

    # 文档和代码要一致: docs/ARCHITECTURE.md 的"联网的主机"一节列的主机和代码里的白名单相同。
    doc = root / HOSTS_DOC
    if doc.is_file():
        section = re.search(r"## 联网的主机(.*?)(\n## |\Z)", doc.read_text(encoding="utf-8"), re.S)
        if section:
            first_bullet = section.group(1).strip().splitlines()[0]
            documented = set(re.findall(r"`([a-z0-9.-]+\.[a-z]+)`", first_bullet))
            if documented != allowed:
                r.fail(f"{HOSTS_DOC} 的主机白名单和代码不一致: 文档 {sorted(documented)}，代码 {sorted(allowed)}")
        else:
            r.fail(f"{HOSTS_DOC} 里找不到 '## 联网的主机' 一节")
    else:
        r.fail(f"找不到 {HOSTS_DOC}")
    return r


# ---------------------------------------------------------------- T-DEPS

FORBIDDEN_DEPS = [
    (r"com\.google\.android\.gms", "Google Play 服务（GMS）"),
    (r"com\.google\.firebase", "Firebase"),
    (r"com\.google\.android\.play\b|com\.android\.installreferrer", "Google Play 库"),
    (r"com\.google\.android\.(ads|datatransport)", "Google 广告 / 数据上报"),
    (r"io\.sentry|com\.bugsnag|crashlytics|com\.microsoft\.appcenter|org\.acra\b|com\.tencent\.bugly", "崩溃上报"),
    (r"com\.mixpanel|com\.amplitude|com\.segment\.|com\.flurry|com\.umeng|com\.appsflyer|com\.adjust\.sdk", "统计"),
    (r"com\.facebook\.android|com\.applovin|com\.unity3d\.ads|com\.ironsource|com\.mbridge|com\.bytedance\.sdk", "广告"),
    (r"androidx\.work\b", "WorkManager（会带入 WAKE_LOCK 权限）"),
]


# 发布版带着的库 → 关于页"用到的开源库"里对应的那一行（app 的文字资源名）。
# 按顺序匹配，写得具体的放前面。新增依赖时: 核对它的许可，在关于页加一行（或归到已有的一行），再在这里登记。
ABOUT_LIBRARIES = [
    ("org.jetbrains.androidx.", "about_lib_compose_mp"),
    ("org.jetbrains.compose.", "about_lib_compose_mp"),
    ("org.jetbrains.kotlinx", "about_lib_kotlin"),
    ("org.jetbrains.kotlin", "about_lib_kotlin"),
    ("org.jetbrains", "about_lib_kotlin"),
    ("androidx.", "about_lib_androidx"),
    ("io.coil-kt.coil3", "about_lib_coil"),
    ("com.squareup.okio", "about_lib_okio"),
    ("com.google.accompanist", "about_lib_accompanist"),
    ("com.google.guava", "about_lib_guava"),
    ("org.jspecify", "about_lib_jspecify"),
]
ABOUT_STRINGS = "app/src/main/res/values/strings.xml"


def check_about_libraries(root: Path, deps_text: str, r: Result) -> None:
    """发布版带着的每个库都能在关于页的开源库清单里找到出处。"""
    groups = sorted(set(re.findall(r"--- ([\w.\-]+):[\w.\-]+:", deps_text)))
    if not groups:
        return
    strings = root / ABOUT_STRINGS
    listed = set(re.findall(r'<string name="(about_lib_\w+)"', strings.read_text(encoding="utf-8"))) if strings.is_file() else set()
    for group in groups:
        name = next((key for prefix, key in ABOUT_LIBRARIES if group == prefix.rstrip(".") or group.startswith(prefix)), None)
        if name is None:
            r.fail(f"关于页的开源库清单里没有 {group}: 核对许可后在关于页加上，并登记到 ABOUT_LIBRARIES")
        elif name not in listed:
            r.fail(f"{group} 登记的是 {name}，但 {ABOUT_STRINGS} 里没有这一行")


def check_deps(root: Path, deps_file: Path | None) -> Result:
    """依赖里没有 GMS、Firebase、统计、广告、崩溃上报；发布版带的库都列在关于页里。"""
    r = Result("T-DEPS")
    sources: list[tuple[str, str]] = []
    for f in [root / "gradle/libs.versions.toml", *sorted(root.glob("*/build.gradle.kts")), root / "build.gradle.kts"]:
        if f.is_file():
            sources.append((rel(f, root), strip_comments(f.read_text(encoding="utf-8")) if f.suffix == ".kts" else
                            "\n".join(l for l in f.read_text(encoding="utf-8").splitlines() if not l.lstrip().startswith("#"))))
    if deps_file is not None:
        if deps_file.is_file():
            deps_text = deps_file.read_text(encoding="utf-8", errors="replace")
            sources.append((rel(deps_file, root), deps_text))
            check_about_libraries(root, deps_text, r)
        else:
            r.fail(f"依赖清单不存在: {deps_file}")
    for name, text in sources:
        for pattern, why in FORBIDDEN_DEPS:
            for line in text.splitlines():
                if re.search(pattern, line):
                    r.fail(f"{name}: {why}: {line.strip()[:120]}")
    if deps_file is None:
        r.skip("只检查了构建脚本里直接声明的依赖。完整检查（含间接依赖）需要 --deps-file。")
    return r


# ---------------------------------------------------------------- T-MANIFEST


def documented_permissions(root: Path) -> set[str]:
    """从 docs/ARCHITECTURE.md 的权限表读出允许的权限。那张表是唯一的定义处。"""
    doc = root / "docs/ARCHITECTURE.md"
    if not doc.is_file():
        return set()
    section = re.search(r"## 权限清单.*?\n(.*?)(\n## |\Z)", doc.read_text(encoding="utf-8"), re.S)
    if not section:
        return set()
    names = set()
    for line in section.group(1).splitlines():
        if line.startswith("| `"):
            names.add(re.match(r"\| `([A-Z_]+)`", line).group(1))
    return names


def judge_manifest(permissions: list[str], services: list[tuple[str, bool]], allowed_short: set[str], r: Result) -> None:
    """纯判断逻辑，方便自测。services 是 (类名, 是否声明了前台服务类型)。"""
    for perm in permissions:
        if perm.startswith(APP_ID + "."):
            continue  # androidx 自动加的、只属于本 App 的内部权限
        if not perm.startswith("android.permission."):
            r.fail(f"不认识的权限: {perm}")
            continue
        short = perm[len("android.permission."):]
        if short == "WAKE_LOCK":
            r.fail("出现了 WAKE_LOCK")
        elif short.startswith("FOREGROUND_SERVICE_") and "FOREGROUND_SERVICE" in allowed_short:
            continue
        elif short not in allowed_short:
            r.fail(f"权限不在 docs/ARCHITECTURE.md 的权限表里: {perm}")
    fgs = [name for name, is_fgs in services if is_fgs]
    for name in fgs:
        if not name.endswith("CaptureVpnService"):
            r.fail(f"只有抓包可以有前台服务，但发现: {name}")
    if len(fgs) > 1:
        r.fail(f"前台服务多于一个: {fgs}")


UPDATE_PERMISSIONS = ("android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES")


def judge_update_permissions(permissions: list[str], r: Result) -> None:
    """发布版必须带着应用内更新要用的两项权限: 少了任何一项，装上的这一版就没法更新自己。"""
    for perm in UPDATE_PERMISSIONS:
        if perm not in permissions:
            r.fail(
                f"发布版缺少应用内更新要用的权限: {perm}"
                "（INTERNET 在 capture/src/main/AndroidManifest.xml 里，REQUEST_INSTALL_PACKAGES 在 app/src/release/AndroidManifest.xml 里）"
            )


def find_aapt2(root: Path) -> Path | None:
    """先找仓库内的 SDK，再找系统的（CI 上 SDK 不在仓库里，位置在 ANDROID_HOME）。"""
    sdks = [root / ".android-sdk"]
    for name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(name):
            sdks.append(Path(os.environ[name]))
    for sdk in sdks:
        candidates = sorted((sdk / "build-tools").glob("*/aapt2"))
        if candidates:
            return candidates[-1]
    found = shutil.which("aapt2")
    return Path(found) if found else None


def parse_xmltree_services(xmltree: str) -> list[tuple[str, bool]]:
    """清单里的每个服务: (类名, 是否声明了前台服务类型)。

    只认 service 元素自己的属性。它里面的子元素（intent-filter 的 action、meta-data）也有 name 属性，
    那些不是服务的名字: 算进来的话，服务的名字会被最后一个子元素的 name 盖掉。
    """
    services: list[tuple[str, bool]] = []
    current: list | None = None
    depth = -1
    own = False  # 现在读到的属性是不是 service 元素自己的（还没进到它的子元素里）
    for line in xmltree.splitlines():
        indent = len(line) - len(line.lstrip())
        stripped = line.strip()
        if stripped.startswith("E: "):
            if current is not None and indent <= depth:
                services.append((current[0], current[1]))
                current = None
            own = False
            if stripped.startswith("E: service"):
                current, depth, own = ["?", False], indent, True
        elif current is not None and own and stripped.startswith("A: "):
            if ":name(" in stripped:
                m = re.search(r'="([^"]*)"', stripped)
                current[0] = m.group(1) if m else "?"
            if "foregroundServiceType" in stripped:
                current[1] = True
    if current is not None:
        services.append((current[0], current[1]))
    return services


def parse_permissions(dump_permissions: str, xmltree: str) -> list[str]:
    """APK 申请和定义的全部权限。两个来源取并集，哪个都不漏。

    包括 uses-permission、uses-permission-sdk-23（以及以后可能出现的同类写法）和 permission。
    """
    found = re.findall(r"^\s*(?:uses-permission[\w-]*|permission): name='([^']+)'", dump_permissions, re.M)
    current = False
    for line in xmltree.splitlines():
        stripped = line.strip()
        if stripped.startswith("E: "):
            current = bool(re.match(r"E: (uses-permission[\w-]*|permission)\b", stripped))
        elif current and stripped.startswith("A: ") and ":name(" in stripped:
            m = re.search(r'="([^"]*)"', stripped)
            if m:
                found.append(m.group(1))
    return sorted(set(found))


def check_manifest(root: Path, apk: Path | None) -> Result:
    """发布版 APK 的清单: 权限都在权限表里，没有 WAKE_LOCK，前台服务只有抓包。"""
    r = Result("T-MANIFEST")
    allowed_short = documented_permissions(root)
    if not allowed_short:
        r.fail("读不到 docs/ARCHITECTURE.md 的权限表")
        return r
    if apk is None:
        r.skip("需要 --apk <发布版 APK>。")
        return r
    if not apk.is_file():
        r.fail(f"APK 不存在: {apk}")
        return r
    aapt2 = find_aapt2(root)
    if aapt2 is None:
        r.fail("找不到 aapt2（应在仓库内的 .android-sdk/build-tools/ 或 ANDROID_HOME 的 build-tools/ 里）")
        return r
    perms_out = subprocess.run([str(aapt2), "dump", "permissions", str(apk)], capture_output=True, text=True, check=False)
    tree_out = subprocess.run(
        [str(aapt2), "dump", "xmltree", str(apk), "--file", "AndroidManifest.xml"],
        capture_output=True, text=True, check=False,
    )
    if perms_out.returncode != 0 or tree_out.returncode != 0:
        r.fail(f"aapt2 读不了这个 APK: {perms_out.stderr.strip() or tree_out.stderr.strip()}")
        return r
    permissions = parse_permissions(perms_out.stdout, tree_out.stdout)
    services = parse_xmltree_services(tree_out.stdout)
    judge_manifest(permissions, services, allowed_short, r)
    judge_update_permissions(permissions, r)
    r.note(f"APK 里的权限: {sorted(set(permissions)) or '无'}；服务: {[n for n, _ in services] or '无'}")
    return r


# ---------------------------------------------------------------- T-SIZE


def judge_size(size: int, r: Result) -> None:
    mb = size / 1024 / 1024
    if size > MAX_APK_BYTES:
        r.fail(f"发布版 APK {mb:.1f} MB，超过上限 {MAX_APK_BYTES // 1024 // 1024} MB")
    elif size > WARN_APK_BYTES:
        r.note(f"提醒: 发布版 APK {mb:.1f} MB，超过了 {WARN_APK_BYTES // 1024 // 1024} MB（不算失败）")
    else:
        r.note(f"发布版 APK {mb:.2f} MB")


def check_size(apk: Path | None) -> Result:
    r = Result("T-SIZE")
    if apk is None:
        r.skip("需要 --apk <发布版 APK>。")
    elif not apk.is_file():
        r.fail(f"APK 不存在: {apk}")
    else:
        judge_size(apk.stat().st_size, r)
    return r


# ---------------------------------------------------------------- 自测


def selftest() -> int:
    """故意放违规样例，确认每个检查都会 FAIL；再确认干净的样例会 PASS。"""
    work = ROOT / "build" / "static-selftest"
    if work.exists():
        shutil.rmtree(work)
    pkg = "src/main/kotlin/x"
    ok = True

    def tree(files: dict[str, str]) -> Path:
        nonlocal_counter[0] += 1
        root = work / f"case{nonlocal_counter[0]}"
        base = {
            "core/build.gradle.kts": "plugins { }\n",
            "app/build.gradle.kts": "plugins { }\n",
            "capture/build.gradle.kts": "plugins { }\n",
            ALLOWLIST_FILE: 'object HostAllowlist { val HOSTS: Set<String> = setOf("api.github.com", "github.com") }\n',
            ALLOWLIST_TEST: "class HostAllowlistTest\n",
            "docs/ARCHITECTURE.md": "## 权限清单（x）\n\n| 权限 | 用途 |\n|---|---|\n| `INTERNET` | x |\n| `FOREGROUND_SERVICE` 和类型 | x |\n\n## 联网的主机\n\n- 只允许 `api.github.com`、`github.com`。\n\n## 下一节\n",
            "gradle/libs.versions.toml": "[versions]\n",
        }
        base.update(files)
        for name, content in base.items():
            path = root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding="utf-8")
        return root

    nonlocal_counter = [0]

    def expect(label: str, result: Result, want: str) -> None:
        nonlocal ok
        good = result.status == want
        ok = ok and good
        print(f"  {'ok  ' if good else 'BAD '} {label}: 期望 {want}，实际 {result.status}")
        if not good:
            for line in result.lines:
                print(f"         {line}")

    print("自测: 干净的样例应该 PASS")
    clean = tree({f"app/{pkg}/A.kt": '// 这里提到 WorkManager 和 AlarmManager 只是注释\nval u = "https://api.github.com/x"\n'})
    expect("T-PURE 干净", check_pure(clean), "PASS")
    expect("T-NOROLL 干净（注释里的词不算）", check_noroll(clean), "PASS")
    expect("T-READONLY 干净", check_readonly(clean), "PASS")
    expect("T-HOSTS 干净", check_hosts(clean), "PASS")

    print("自测: 违规样例应该 FAIL")
    expect("T-PURE: core 里 import android", check_pure(tree({f"core/{pkg}/A.kt": "import android.content.Context\n"})), "FAIL")
    expect("T-PURE: core 用了 Android 插件", check_pure(tree({"core/build.gradle.kts": 'plugins { id("com.android.library") }\n'})), "FAIL")
    for snippet in ["val a: AlarmManager? = null", "pm.newWakeLock(1, \"x\")", "WorkManager.getInstance(c)",
                    "java.util.Timer().schedule(t, 0, 1000)", "while (true) { delay(1000) }"]:
        expect(f"T-NOROLL: {snippet[:30]}", check_noroll(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ["while (!stopped) { delay(1000) }", "while (currentCoroutineContext().isActive) { delay(1000) }",
                    "do {\n  Thread.sleep(500)\n} while (x)", "executor.scheduleWithFixedDelay(r, 0, 1, unit)",
                    "handler.postDelayed(r, 1000)", "while (x)\n  delay(5)"]:
        expect(f"T-NOROLL: {snippet[:34]!r}", check_noroll(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    expect("T-NOROLL: CountDownTimer", check_noroll(tree({f"app/{pkg}/A.kt": "val t = object : CountDownTimer(60000, 1000) {}\n"})), "FAIL")
    for snippet in ["while (i < n) { i++ }\ndelay(100)", "for (x in xs) { sum += x }", 'val s = "while (true) { delay(1) }"',
                    "do { i++ } while (i < n)\nrun { delay(1) }"]:
        expect(f"T-NOROLL 不误报: {snippet[:34]!r}", check_noroll(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-NOROLL: 抓包模块的循环没写原因", check_noroll(tree({f"capture/{pkg}/A.kt": "while (true) { read() }\n"})), "FAIL")
    expect("T-NOROLL: 抓包模块的循环写了原因", check_noroll(tree({f"capture/{pkg}/A.kt": f"// {LOOP_MARKER} 读 VPN 网卡的阻塞循环\nwhile (true) {{ read() }}\n"})), "PASS")
    for snippet in ["pm.setApplicationEnabledSetting(p, 2, 0)", "appOps.setMode(op, uid, p, 1)",
                    'Settings.Secure.putInt(cr, "x", 1)', 'exec("pm uninstall com.example.app")',
                    "am.killBackgroundProcesses(p)", "pm.revokeRuntimePermission(p, n, u)"]:
        expect(f"T-READONLY: {snippet[:30]}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ["import android.provider.Settings.Secure\nfun f() { Secure.putInt(cr, \"x\", 1) }", 'exec("cmd appops reset com.example.app")',
                    'exec("svc wifi disable")', 'exec("cmd package suspend com.example.app")',
                    'run(listOf("pm", "uninstall", "com.example.app"))', "pm.setPackagesSuspended(a, true, null, null, null)",
                    'exec("settings delete global x")']:
        expect(f"T-READONLY: {snippet[-40:]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['run(arrayOf("cmd", "package", "uninstall", "com.example.app"))', 'exec("dumpsys batterystats --reset")',
                    'exec("content insert --uri content://settings/secure --bind name:s:x")', "wifi.setWifiEnabled(false)"]:
        expect(f"T-READONLY: {snippet[:40]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['Runtime.getRuntime().exec("id")', 'val p = ProcessBuilder("sh", "-c", text).start()',
                    'java.lang.Runtime.getRuntime().exec(arrayOf("ls"))', 'val text = "adb shell pm grant com.example.app android.permission.X"']:
        expect(f"T-READONLY: {snippet[:40]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['exec("pm list packages -3")', 'exec("appops get com.example.app")', 'exec("settings get secure x")',
                    "val m = map.put(k, v)", 'exec("dumpsys package com.example.app")', "val r = runtimeOf(x)"]:
        expect(f"T-READONLY 不误报: {snippet[:36]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    for snippet in ['val u = "GET https://example.org/x"', 'val u = "https://" + host', 'val u = "wss://api.github.com/x"',
                    'val s = Socket("example.org", 443)', 'val u = "https://api.github.com:8443/x"', 'val u = "https://$host/x"',
                    'val u = "https://api.github.com@evil.example/x"', 'val a = InetAddress.getByName("example.org")']:
        expect(f"T-HOSTS: {snippet[:40]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['val u = URL("https", "example.org", "/x")', 'val u = Uri.Builder().scheme("https").authority("example.org").build()']:
        expect(f"T-HOSTS: {snippet[:40]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    expect("T-HOSTS 不误报: XML 注释里的链接", check_hosts(tree({"app/src/main/res/values/a.xml": "<resources>\n<!-- 参考 https://example.org/doc -->\n</resources>\n"})), "PASS")
    expect("T-HOSTS 不误报: 虚拟网卡的私有地址", check_hosts(tree({f"capture/{pkg}/A.kt": 'val a = InetAddress.getByName("10.215.0.2")\n'})), "PASS")
    for snippet in ['val s = Socket("10.evil.example", 443)', 'val a = InetSocketAddress("172.16.example.org", 443)',
                    'val a = InetAddress.getByName("192.168.example.net")', 'val s = Socket("127.evil.example", 443)',
                    'val s = Socket("169.254.example.org", 443)']:
        expect(f"T-HOSTS: 以私有网段数字开头的主机名 {snippet[-28:]!r}", check_hosts(tree({f"capture/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    expect("T-HOSTS: 抓包以外的模块连私有地址", check_hosts(tree({f"app/{pkg}/A.kt": 'val s = Socket("192.168.1.20", 8080)\n'})), "FAIL")
    expect("T-HOSTS: 抓包模块连公网地址", check_hosts(tree({f"capture/{pkg}/A.kt": 'val s = Socket("203.0.113.9", 443)\n'})), "FAIL")
    expect("T-HOSTS 不误报: 抓包模块的 IPv6 私有地址", check_hosts(tree({f"capture/{pkg}/A.kt": 'val a = InetAddress.getByName("fd00::2")\n'})), "PASS")
    for snippet in ['val u = Uri.Builder().scheme("content").authority("com.example.provider").build()',
                    'val u = Uri.Builder().scheme("content").authority("settings").build()']:
        expect(f"T-HOSTS 不误报: 本地 content 地址 {snippet[-30:]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-HOSTS: 没写协议的 authority", check_hosts(tree({f"app/{pkg}/A.kt": 'val b = builder.authority("example.org")\n'})), "FAIL")
    expect("T-HOSTS: res/raw 的 XML 注释里的网址", check_hosts(tree({"app/src/main/res/raw/a.xml": "<a>\n<!-- https://evil.example/api -->\n</a>\n"})), "FAIL")
    expect("T-HOSTS: assets 的 XML 注释里的网址", check_hosts(tree({"app/src/main/assets/a.xml": "<a>\n<!-- https://evil.example/api -->\n</a>\n"})), "FAIL")
    expect("T-READONLY 不误报: 普通句子里的 content update", check_readonly(tree({f"app/{pkg}/A.kt": 'val s = "content update finished"\n'})), "PASS")
    expect("T-READONLY: content update 命令", check_readonly(tree({f"app/{pkg}/A.kt": 'exec("content update --uri content://settings/secure --bind value:s:1")\n'})), "FAIL")
    for snippet in ['exec("content insert --user 0 --uri content://settings/secure --bind name:s:x")',
                    'exec("content delete --where \\"name=x\\" --uri content://settings/system")',
                    'exec("content update --bind value:i:0 --uri content://settings/global")',
                    'exec("content call --uri content://settings/secure --method PUT_secure")',
                    'run(listOf("content", "insert", "--uri", "content://settings/secure"))']:
        expect(f"T-READONLY: content 写命令的其他写法 {snippet[:44]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['exec("content query --uri content://settings/secure")', 'val s = "content delete is not supported"']:
        expect(f"T-READONLY 不误报: {snippet[:44]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-HOSTS: 抓包模块连 127.0.0.1 以外的回环地址", check_hosts(tree({f"capture/{pkg}/A.kt": 'val s = Socket("127.0.0.2", 80)\n'})), "FAIL")
    expect("T-HOSTS 不误报: 抓包模块带方括号的 IPv6 私有地址", check_hosts(tree({f"capture/{pkg}/A.kt": 'val a = InetAddress.getByName("[fd00::2]")\n'})), "PASS")
    expect("T-HOSTS: 带方括号的公网 IPv6", check_hosts(tree({f"capture/{pkg}/A.kt": 'val a = InetAddress.getByName("[2001:db8::1]")\n'})), "FAIL")
    expect("T-HOSTS: resources 目录的 XML 注释里的网址", check_hosts(tree({"app/src/main/resources/a.xml": "<a>\n<!-- https://evil.example/api -->\n</a>\n"})), "FAIL")
    for snippet in ['val u = Uri.Builder().scheme("http").authority("api.github.com").build()', 'val u = URL("http", "api.github.com", "/x")',
                    'val u = Uri.Builder().scheme("").authority("example.org").build()', 'val u = Uri.Builder().scheme("rtmp").authority("example.org").build()',
                    'val u = Uri.Builder() . scheme ( "https" ) . authority ( "example.org" ).build()',
                    'val u = Uri.Builder().scheme("content").authority("example.org")\n    .scheme("https").build()',
                    'val u = Uri.Builder()\n    .scheme("https")\n    .authority("example.org")\n    .build()']:
        expect(f"T-HOSTS: 拆开写的网址 {snippet[:52]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['val u = Uri.Builder()\n    .scheme("content")\n    .authority("com.example.provider")\n    .build()',
                    'val u = Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("com.example.provider").build()',
                    'val u = Uri.Builder()\n    .scheme("https")\n    .authority("api.github.com")\n    .build()']:
        expect(f"T-HOSTS 不误报: 拆开写的合法地址 {snippet[:52]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    for snippet in ['val u = URL(proto, "example.org", "/x")', 'val u = URL(old.protocol, "example.org", old.port, old.file)',
                    'val u = URL(SCHEME, "example.org", "/x")', 'val u = java.net.URI("https", "example.org", "/x", null)',
                    'val u = Uri.Builder().scheme("https").authority("api.github.com" + suffix).build()']:
        expect(f"T-HOSTS: 多参数写法 {snippet[:52]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for snippet in ['val u = URL(base, "releases/latest")', 'val u = URL(old.protocol, "api.github.com", old.port, old.file)',
                    'val u = URL("https", "api.github.com", "/x")']:
        expect(f"T-HOSTS 不误报: 多参数写法 {snippet[:52]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-HOSTS: 多参数写法里的空协议", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = URL("", "api.github.com", "/x")\n'})), "FAIL")
    expect("T-HOSTS: 抓包模块带方括号的 IPv4", check_hosts(tree({f"capture/{pkg}/A.kt": 'val s = Socket("[10.0.0.1]", 443)\n'})), "FAIL")
    expect("T-HOSTS 不误报: 回环地址不分大小写", check_hosts(tree({f"app/{pkg}/A.kt": 'val s = Socket("LOCALHOST", 80)\n'})), "PASS")
    for snippet in ['val u = "https://localhost/x"', 'val u = URL("https", "127.0.0.1", "/x")']:
        expect(f"T-HOSTS: 网址形式的回环地址 {snippet[:40]!r}", check_hosts(tree({f"capture/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    expect("T-READONLY: content write 命令", check_readonly(tree({f"app/{pkg}/A.kt": 'exec("content write --uri content://settings/system/x")\n'})), "FAIL")
    # 下面这一组对应 docs/TESTING.md 细则里写明的每一种调用、地址、协议和动词。
    for snippet in ['val s = SSLSocket("example.org", 443)', 'val a = InetAddress.getAllByName("example.org")',
                    'val a = InetSocketAddress.createUnresolved("example.org", 443)']:
        expect(f"T-HOSTS: 直接建连接 {snippet[:48]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for host in ["::1", "0.0.0.0", "::", "localhost"]:
        expect(f"T-HOSTS 不误报: 回环地址 {host}", check_hosts(tree({f"app/{pkg}/A.kt": f'val s = Socket("{host}", 1)\n'})), "PASS")
    for host in ["172.16.0.1", "172.31.255.254", "192.168.0.1", "169.254.1.1", "fe80::1", "fc00::1"]:
        expect(f"T-HOSTS 不误报: 抓包模块的私有地址 {host}", check_hosts(tree({f"capture/{pkg}/A.kt": f'val s = Socket("{host}", 1)\n'})), "PASS")
    for host in ["100.64.0.1", "172.32.0.1", "172.15.255.255", "192.169.0.1", "169.253.1.1", "11.0.0.1", "fec0::1"]:
        expect(f"T-HOSTS: 抓包模块连私有网段以外的地址 {host}", check_hosts(tree({f"capture/{pkg}/A.kt": f'val s = Socket("{host}", 1)\n'})), "FAIL")
    expect("T-HOSTS 不误报: 大写的 HTTPS", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = URL("HTTPS", "api.github.com", "/x")\n'})), "PASS")
    for snippet in ['val u = b.scheme("https").host("example.org")', 'val u = b.scheme("https").encodedAuthority("example.org")',
                    'val u = b.scheme("rtsp").authority("example.org")', 'val u = URL("$scheme", "api.github.com", "/x")',
                    'val u = URL("https", "example.org" + suffix, "/x")', 'val u = URL("https", "api.github.com" + suffix, "/x")',
                    'val u = URL("https", "example.org".lowercase(), "/x")']:
        expect(f"T-HOSTS: 拆开写 {snippet[:52]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "FAIL")
    for scheme in ['"file"', '"package"', '"android.resource"', "ContentResolver.SCHEME_FILE", "ContentResolver.SCHEME_ANDROID_RESOURCE"]:
        expect(f"T-HOSTS 不误报: 本地协议 {scheme}", check_hosts(tree({f"app/{pkg}/A.kt": f'val u = b.scheme({scheme}).authority("x")\n'})), "PASS")
    for call in ["host", "encodedAuthority"]:
        expect(f"T-HOSTS 不误报: 本地协议配 .{call}", check_hosts(tree({f"app/{pkg}/A.kt": f'val u = b.scheme("content").{call}("x")\n'})), "PASS")
    expect("T-HOSTS 不误报: 协议在 3 行以外的边界内（前）", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = b\n  .scheme("content")\n\n\n  .authority("x")\n'})), "PASS")
    expect("T-HOSTS 不误报: 协议在 3 行以外的边界内（后）", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = b\n  .authority("x")\n\n\n  .scheme("content")\n'})), "PASS")
    expect("T-HOSTS: 协议在 4 行以外（前）", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = b\n  .scheme("content")\n\n\n\n  .authority("x")\n'})), "FAIL")
    expect("T-HOSTS: 协议在 4 行以外（后）", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = b\n  .authority("x")\n\n\n\n  .scheme("content")\n'})), "FAIL")
    expect("T-HOSTS 不误报: 清单里的 XML 注释", check_hosts(tree({"app/src/main/AndroidManifest.xml": "<manifest>\n<!-- https://example.org/doc -->\n</manifest>\n"})), "PASS")
    for scheme in ["rtmp", "sip", "ldap"]:
        expect(f"T-HOSTS 不误报: 字符串网址里不在联网协议名单的协议 {scheme}", check_hosts(tree({f"app/{pkg}/A.kt": f'val u = "{scheme}://example.org/x"\n'})), "PASS")
    for scheme in sorted(NETWORK_SCHEMES - {"https"}):
        expect(f"T-HOSTS: 字符串网址里的联网协议 {scheme}", check_hosts(tree({f"app/{pkg}/A.kt": f'val u = "{scheme}://api.github.com/x"\n'})), "FAIL")
    for verb in ["update", "delete", "call", "write"]:
        expect(f"T-READONLY: 参数列表写法的 content {verb}", check_readonly(tree({f"app/{pkg}/A.kt": f'run(listOf("content", "{verb}", "--uri", "x"))\n'})), "FAIL")
    for snippet in ['exec("content read --uri content://x")', 'run(listOf("content", "read", "--uri", "x"))', 'run(listOf("content", "query", "--uri", "x"))']:
        expect(f"T-READONLY 不误报: {snippet[:44]!r}", check_readonly(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-HOSTS 不误报: 白名单主机作参数", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = Uri.Builder().scheme("https").authority("api.github.com").build()\n'})), "PASS")
    expect("T-HOSTS: res/raw 里的文本文件", check_hosts(tree({"app/src/main/res/raw/config.json": '{"u": "https://example.org/x"}\n'})), "FAIL")
    for snippet in ['val u = "https://api.github.com/repos/$owner/$repo/releases/latest"', 'val u = Uri.parse("content://x/y")',
                    'val a = InetSocketAddress("127.0.0.1", 0)', 'val u = "package:" + name']:
        expect(f"T-HOSTS 不误报: {snippet[:40]!r}", check_hosts(tree({f"app/{pkg}/A.kt": snippet + "\n"})), "PASS")
    expect("T-PURE: 不带 import 的全名用法", check_pure(tree({f"core/{pkg}/A.kt": "val c: android.content.Context? = null\n"})), "FAIL")
    expect("T-PURE 不误报: 字符串里的权限名", check_pure(tree({f"core/{pkg}/A.kt": 'val p = "android.permission.CAMERA"\n'})), "PASS")
    expect("T-HOSTS: 白名单外的主机", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = "https://example.com/x"\n'})), "FAIL")
    expect("T-HOSTS: 不是 https", check_hosts(tree({f"app/{pkg}/A.kt": 'val u = "http://github.com/x"\n'})), "FAIL")
    expect("T-HOSTS: 资源文件里的网址", check_hosts(tree({"app/src/main/res/values/strings.xml": "<resources><string name=\"a\">https://evil.example/</string></resources>\n"})), "FAIL")
    expect("T-HOSTS: 文档和代码不一致", check_hosts(tree({"docs/ARCHITECTURE.md": "## 联网的主机\n\n- 只允许 `api.github.com`。\n"})), "FAIL")
    expect("T-HOSTS: 文档里没有主机那一节", check_hosts(tree({"docs/ARCHITECTURE.md": "## 别的\n"})), "FAIL")
    expect("T-DEPS: 构建脚本里有 Firebase", check_deps(tree({"app/build.gradle.kts": 'dependencies { implementation("com.google.firebase:firebase-analytics:1") }\n'}), None), "FAIL")
    deps_root = tree({"deps.txt": "+--- com.google.android.gms:play-services-base:18.0.0\n"})
    expect("T-DEPS: 间接依赖里有 GMS", check_deps(deps_root, deps_root / "deps.txt"), "FAIL")
    about = '<resources><string name="about_lib_androidx">AndroidX</string><string name="about_lib_kotlin">Kotlin</string></resources>'
    clean_deps = tree({"deps.txt": "+--- androidx.core:core-ktx:1.0.0\n|    \\--- org.jetbrains.kotlin:kotlin-stdlib:2.0.0\n", ABOUT_STRINGS: about})
    expect("T-DEPS: 干净的依赖清单", check_deps(clean_deps, clean_deps / "deps.txt"), "PASS")
    unknown_lib = tree({"deps.txt": "+--- androidx.core:core-ktx:1.0.0\n+--- com.example.newlib:newlib:1.0\n", ABOUT_STRINGS: about})
    expect("T-DEPS: 发布版里有关于页没列的库", check_deps(unknown_lib, unknown_lib / "deps.txt"), "FAIL")
    unlisted = tree({"deps.txt": "+--- com.squareup.okio:okio:3.0.0\n", ABOUT_STRINGS: about})
    expect("T-DEPS: 登记了但关于页里没有那一行", check_deps(unlisted, unlisted / "deps.txt"), "FAIL")
    no_about = tree({"deps.txt": "+--- androidx.core:core-ktx:1.0.0\n"})
    expect("T-DEPS: 关于页的清单整个没了", check_deps(no_about, no_about / "deps.txt"), "FAIL")

    allowed = documented_permissions(clean)
    for label, perms, services, want in [
        ("表里的权限", ["android.permission.INTERNET", APP_ID + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"], [], "PASS"),
        ("WAKE_LOCK", ["android.permission.WAKE_LOCK"], [], "FAIL"),
        ("表外的权限", ["android.permission.CAMERA"], [], "FAIL"),
        ("抓包的前台服务", ["android.permission.FOREGROUND_SERVICE_SPECIAL_USE"], [("a.b.CaptureVpnService", True)], "PASS"),
        ("别的前台服务", [], [("a.b.SyncService", True)], "FAIL"),
        ("普通服务（不是前台服务）", [], [("a.b.SnapshotJobService", False)], "PASS"),
    ]:
        res = Result("T-MANIFEST")
        judge_manifest(perms, services, allowed, res)
        expect(f"T-MANIFEST: {label}", res, want)

    for label, perms, want in [
        ("发布版带着更新要用的两项权限", list(UPDATE_PERMISSIONS), "PASS"),
        ("发布版没有联网权限", ["android.permission.REQUEST_INSTALL_PACKAGES"], "FAIL"),
        ("发布版没有安装更新的权限", ["android.permission.INTERNET"], "FAIL"),
        ("发布版两项都没有", ["android.permission.POST_NOTIFICATIONS"], "FAIL"),
    ]:
        res = Result("T-MANIFEST")
        judge_update_permissions(perms, res)
        expect(f"T-MANIFEST: {label}", res, want)

    for label, dump, tree_text in [
        ("uses-permission-sdk-23（aapt2 的权限输出）", "package: x\nuses-permission-sdk-23: name='android.permission.CAMERA'\n", ""),
        ("uses-permission-sdk-23（清单树）", "", "E: manifest\n  E: uses-permission-sdk-23 (line=3)\n    A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"android.permission.CAMERA\" (Raw: \"android.permission.CAMERA\")\n"),
        ("普通的 uses-permission", "uses-permission: name='android.permission.CAMERA'\n", ""),
    ]:
        res = Result("T-MANIFEST")
        judge_manifest(parse_permissions(dump, tree_text), [], allowed, res)
        expect(f"T-MANIFEST: {label}", res, "FAIL")

    xml = "E: manifest\n  E: application\n    E: service (line=1)\n      A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"a.b.S\" (Raw: \"a.b.S\")\n      A: http://schemas.android.com/apk/res/android:foregroundServiceType(0x1)=0x400\n    E: activity (line=2)\n      A: http://schemas.android.com/apk/res/android:name(0x01010003)=\"a.b.Main\"\n"
    parsed = parse_xmltree_services(xml)
    good = parsed == [("a.b.S", True)]
    ok = ok and good
    print(f"  {'ok  ' if good else 'BAD '} T-MANIFEST: 能从清单里读出服务和前台服务类型: {parsed}")

    # 服务里面的子元素也有 name 属性: 不能把它们当成服务的名字。
    attr = "http://schemas.android.com/apk/res/android"
    children = (
        f'      E: intent-filter (line=3)\n        E: action (line=4)\n          A: {attr}:name(0x01010003)="android.net.VpnService" (Raw: "android.net.VpnService")\n'
        f'      E: meta-data (line=5)\n        A: {attr}:name(0x01010003)="x.y.CaptureVpnService" (Raw: "x.y.CaptureVpnService")\n'
    )
    for label, name, want_services, want in [
        ("带子元素的抓包服务: 名字是服务自己的", "a.b.CaptureVpnService", [("a.b.CaptureVpnService", True)], "PASS"),
        ("别的前台服务不能靠子元素的名字混过去", "a.b.Other", [("a.b.Other", True)], "FAIL"),
    ]:
        xml = (
            "E: manifest\n  E: application\n    E: service (line=1)\n"
            f'      A: {attr}:name(0x01010003)="{name}" (Raw: "{name}")\n'
            f"      A: {attr}:foregroundServiceType(0x01010599)=0x400\n" + children + "    E: activity (line=9)\n"
        )
        parsed = parse_xmltree_services(xml)
        res = Result("T-MANIFEST")
        judge_manifest([], parsed, allowed, res)
        good = parsed == want_services and res.status == want
        ok = ok and good
        print(f"  {'ok  ' if good else 'BAD '} T-MANIFEST: {label}: {parsed}，{res.status}")

    for label, size, want in [("小 APK", 2 * 1024 * 1024, "PASS"), ("超过上限", MAX_APK_BYTES + 1, "FAIL")]:
        res = Result("T-SIZE")
        judge_size(size, res)
        expect(f"T-SIZE: {label}", res, want)

    shutil.rmtree(work)
    print("自测: " + ("全部符合预期" if ok else "有检查没有按预期工作"))
    return 0 if ok else 1


# ---------------------------------------------------------------- 入口

FAST = ["pure", "noroll", "readonly", "hosts"]
ALL = FAST + ["deps", "manifest", "size"]


def main() -> int:
    parser = argparse.ArgumentParser(description="静态检查（见 docs/TESTING.md）")
    parser.add_argument("checks", nargs="+", help="fast / all / selftest，或者 " + " ".join(ALL))
    parser.add_argument("--apk", type=Path, help="发布版 APK 的路径（T-MANIFEST 和 T-SIZE 用）")
    parser.add_argument("--deps-file", type=Path, help="依赖清单的路径（T-DEPS 用）")
    parser.add_argument("--strict", action="store_true", help="SKIP 也算失败")
    args = parser.parse_args()

    if args.checks == ["selftest"]:
        return selftest()

    names: list[str] = []
    for c in args.checks:
        names += FAST if c == "fast" else ALL if c == "all" else [c]
    unknown = [n for n in names if n not in ALL]
    if unknown:
        parser.error(f"不认识的检查: {unknown}")

    runners = {
        "pure": lambda: check_pure(ROOT),
        "noroll": lambda: check_noroll(ROOT),
        "readonly": lambda: check_readonly(ROOT),
        "hosts": lambda: check_hosts(ROOT),
        "deps": lambda: check_deps(ROOT, args.deps_file),
        "manifest": lambda: check_manifest(ROOT, args.apk),
        "size": lambda: check_size(args.apk),
    }
    bad = False
    for name in dict.fromkeys(names):
        result = runners[name]()
        result.show()
        if result.status == "FAIL" or (args.strict and result.status == "SKIP"):
            bad = True
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
