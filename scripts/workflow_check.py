#!/usr/bin/env python3
"""核对 GitHub Actions 的两个 workflow 符合 docs/RELEASE.md 的规则（T-WORKFLOWS）。

用法:
  scripts/workflow_check.py check      核对 .github/workflows/
  scripts/workflow_check.py selftest   自测

规则:
  - 只有 ci.yml 和 release.yml 两个文件。
  - 触发条件: ci.yml 只有 pull_request 和 workflow_dispatch；release.yml 只有"推送 v* tag"和 workflow_dispatch。
    推送到分支不触发，没有定时触发，不用 pull_request_target。
  - 每个文件只有一个 job，跑在 ubuntu-latest 上，不用矩阵。
  - 有 concurrency，新的运行取消旧的。
  - 超时: ci.yml 15 分钟，release.yml 30 分钟。
  - permissions 只在文件最外层写一次: ci.yml 是 contents: read，release.yml 是 contents: write。
  - 每个 action 都用完整的提交哈希固定版本。
  - ci.yml 不用任何 Secrets；release.yml 只用发布密钥的那 4 个。
  - Secrets 只出现在 env: 里，不直接写进命令（写进命令会被展开到脚本文本里）。

只读 .github/workflows/ 下的文件。不联网，不碰 git。
这两个文件的写法很固定，所以按行核对，不引入 YAML 解析库。写法超出这里认识的范围时，宁可报错。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WORKFLOWS = os.path.join(ROOT, ".github", "workflows")

RULES = {
    "ci.yml": {
        "triggers": {"pull_request": None, "workflow_dispatch": None},
        "permissions": {"contents": "read"},
        "timeout": 15,
        "secrets": set(),
    },
    "release.yml": {
        "triggers": {"push": {"tags": ["v*"]}, "workflow_dispatch": None},
        "permissions": {"contents": "write"},
        "timeout": 30,
        "secrets": {"ANDROID_KEYSTORE_BASE64", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD"},
    },
}

USES = re.compile(r"^\s*(?:- )?uses:\s*(\S+)")
PINNED = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_./-]+@[0-9a-f]{40}$")
KEY = re.compile(r"^( *)(?:- )?([A-Za-z_][A-Za-z0-9_-]*):(?:\s+(.*))?$")
SECRET = re.compile(r"secrets\.([A-Za-z0-9_]+)")


def strip_comment(line):
    """去掉行尾的注释（这两个文件里 # 不出现在引号里的值中间，除了 action 版本的注释）。"""
    out = []
    quote = None
    for index, char in enumerate(line):
        if quote:
            if char == quote:
                quote = None
        elif char in "'\"":
            quote = char
        elif char == "#" and (index == 0 or line[index - 1] in " \t"):
            break
        out.append(char)
    return "".join(out).rstrip()


def block(lines, name):
    """最外层的 `name:` 下面缩进着的那些行（不含它自己）。没有这个键返回 None。"""
    start = None
    for index, line in enumerate(lines):
        if re.match(r"^%s:\s*$" % re.escape(name), line):
            if start is not None:
                raise ValueError("最外层的 %s: 写了不止一次" % name)
            start = index
    if start is None:
        return None
    body = []
    for line in lines[start + 1:]:
        if line and not line.startswith(" "):
            break
        if line.strip():
            body.append(line)
    return body


def unquote(text):
    text = text.strip()
    if len(text) >= 2 and text[0] == text[-1] and text[0] in "'\"":
        return text[1:-1]
    return text


def parse_triggers(body):
    """`on:` 下面的内容 -> {触发名: None 或 {键: [值...]}}。只认识两层和列表。"""
    triggers = {}
    current = None
    sub = None
    for line in body:
        indent = len(line) - len(line.lstrip(" "))
        text = line.strip()
        if indent == 2:
            match = KEY.match(line)
            if not match or match.group(3):
                raise ValueError("on: 里看不懂的一行: %s" % text)
            current = match.group(2)
            triggers[current] = None
            sub = None
        elif indent == 4 and current:
            match = KEY.match(line)
            if not match or match.group(3):
                raise ValueError("on: 里看不懂的一行: %s" % text)
            sub = match.group(2)
            if triggers[current] is None:
                triggers[current] = {}
            triggers[current][sub] = []
        elif indent == 6 and current and sub and text.startswith("- "):
            triggers[current][sub].append(unquote(text[2:]))
        else:
            raise ValueError("on: 里看不懂的一行: %s" % text)
    return triggers


def problems_in(name, text):
    """一个 workflow 文件里不合规则的地方。"""
    rules = RULES[name]
    found = []
    if "\t" in text:
        return ["%s: 文件里有制表符" % name]
    lines = [strip_comment(line) for line in text.split("\n")]

    try:
        on = block(lines, "on")
        jobs = block(lines, "jobs")
        permissions = block(lines, "permissions")
        concurrency = block(lines, "concurrency")
    except ValueError as error:
        return ["%s: %s" % (name, error)]

    # ---- 触发条件 ----
    if on is None:
        found.append("没有 on:（或者写成了一行，这里只认分行的写法）")
    else:
        try:
            triggers = parse_triggers(on)
            if triggers != rules["triggers"]:
                found.append("触发条件应该是 %s，现在是 %s" % (rules["triggers"], triggers))
        except ValueError as error:
            found.append(str(error))
    for banned in ("schedule", "pull_request_target", "workflow_run", "branches"):
        if any(re.match(r"^\s*%s:" % banned, line) for line in lines):
            found.append("不能有 %s:" % banned)

    # ---- 一个 job ----
    if jobs is None:
        found.append("没有 jobs:")
    else:
        names = [line.strip() for line in jobs if len(line) - len(line.lstrip(" ")) == 2]
        if len(names) != 1:
            found.append("应该正好有 1 个 job，现在是 %d 个" % len(names))
    runs_on = [line.strip() for line in lines if re.match(r"^\s*runs-on:", line)]
    if runs_on != ["runs-on: ubuntu-latest"]:
        found.append("应该只有一行 runs-on: ubuntu-latest，现在是 %s" % runs_on)
    for banned in ("strategy", "matrix", "container", "services"):
        if any(re.match(r"^\s*%s:" % banned, line) for line in lines):
            found.append("不能有 %s:" % banned)
    timeouts = [line.strip() for line in lines if re.match(r"^\s*timeout-minutes:", line)]
    if timeouts != ["timeout-minutes: %d" % rules["timeout"]]:
        found.append("应该只有一行 timeout-minutes: %d，现在是 %s" % (rules["timeout"], timeouts))

    # ---- concurrency ----
    if concurrency is None:
        found.append("没有 concurrency:")
    else:
        inner = [line.strip() for line in concurrency]
        if "cancel-in-progress: true" not in inner or not any(line.startswith("group:") for line in inner):
            found.append("concurrency 要有 group 和 cancel-in-progress: true")

    # ---- permissions ----
    count = sum(1 for line in lines if re.match(r"^\s*permissions:", line))
    if permissions is None or count != 1:
        found.append("permissions 要在最外层写，并且只写一次")
    else:
        actual = {}
        for line in permissions:
            match = KEY.match(line)
            if match and match.group(3):
                actual[match.group(2)] = match.group(3)
            else:
                actual[line.strip()] = None
        if actual != rules["permissions"]:
            found.append("permissions 应该是 %s，现在是 %s" % (rules["permissions"], actual))

    # ---- action 用完整的提交哈希固定 ----
    for line in lines:
        match = USES.match(line)
        if match and not PINNED.match(match.group(1)):
            found.append("action 没有用完整的提交哈希固定: %s" % match.group(1))

    # ---- Secrets ----
    used = set()
    env_indent = None
    for line in lines:
        if not line.strip():
            continue
        indent = len(line) - len(line.lstrip(" "))
        if env_indent is not None and indent <= env_indent:
            env_indent = None
        if re.match(r"^\s*env:\s*$", line):
            env_indent = indent
            continue
        for secret in SECRET.findall(line):
            used.add(secret)
            if env_indent is None:
                found.append("Secret 只能写在 env: 里，不能直接写进命令或别的地方: %s" % line.strip()[:80])
    if "secrets: inherit" in text or re.search(r"toJSON\(\s*secrets\s*\)", text, re.IGNORECASE) or re.search(r"secrets\[", text):
        found.append("不能整批引用 Secrets")
    extra = used - rules["secrets"]
    if extra:
        found.append("用了不该用的 Secret: %s" % ", ".join(sorted(extra)))
    missing = rules["secrets"] - used
    if missing:
        found.append("少了该用的 Secret: %s" % ", ".join(sorted(missing)))

    return ["%s: %s" % (name, problem) for problem in found]


def check_dir(path):
    if not os.path.isdir(path):
        return ["没有 .github/workflows/"]
    names = sorted(os.listdir(path))
    found = []
    if names != sorted(RULES):
        found.append("workflow 文件应该正好是 %s，现在是 %s" % (sorted(RULES), names))
    for name in names:
        if name in RULES:
            with open(os.path.join(path, name), encoding="utf-8") as handle:
                found += problems_in(name, handle.read())
    return found


# ---------------------------------------------------------------- 自测

GOOD_CI = """name: ci

on:
  pull_request:
  workflow_dispatch:

permissions:
  contents: read

concurrency:
  group: ci-${{ github.ref }}
  cancel-in-progress: true

jobs:
  check:
    runs-on: ubuntu-latest
    timeout-minutes: 15
    steps:
      - name: Check out
        uses: actions/checkout@0123456789abcdef0123456789abcdef01234567 # v1
      - name: Test
        run: scripts/test.sh quick all
"""

GOOD_RELEASE = """name: release

on:
  push:
    tags:
      - 'v*'
  workflow_dispatch:

permissions:
  contents: write

concurrency:
  group: release-${{ github.ref }}
  cancel-in-progress: true

jobs:
  release:
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@0123456789abcdef0123456789abcdef01234567 # v1
      - name: Sign
        env:
          ANDROID_KEYSTORE_BASE64: ${{ secrets.ANDROID_KEYSTORE_BASE64 }}
          ANDROID_KEYSTORE_PASSWORD: ${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
          ANDROID_KEY_ALIAS: ${{ secrets.ANDROID_KEY_ALIAS }}
          ANDROID_KEY_PASSWORD: ${{ secrets.ANDROID_KEY_PASSWORD }}
        run: scripts/release-apk package build/release
      - name: Release
        if: github.ref_type == 'tag'
        env:
          GH_TOKEN: ${{ github.token }}
        run: gh release create "$TAG"
"""


def selftest():
    failures = []

    def expect(what, name, text, bad):
        got = problems_in(name, text)
        if bool(got) != bad:
            failures.append("%s: 应该%s，结果是 %s" % (what, "报错" if bad else "通过", got or "通过"))

    def change(text, old, new):
        assert text.count(old) == 1, old
        return text.replace(old, new)

    expect("好的 ci.yml", "ci.yml", GOOD_CI, False)
    expect("好的 release.yml", "release.yml", GOOD_RELEASE, False)

    ci = [
        ("推送到分支也触发", change(GOOD_CI, "  pull_request:\n", "  pull_request:\n  push:\n")),
        ("推送到 main 触发", change(GOOD_CI, "  pull_request:\n", "  push:\n    branches:\n      - main\n")),
        ("定时触发", change(GOOD_CI, "  workflow_dispatch:\n", "  workflow_dispatch:\n  schedule:\n    - cron: '0 0 * * *'\n")),
        ("pull_request_target", change(GOOD_CI, "  pull_request:\n", "  pull_request_target:\n")),
        ("on 写成一行", change(GOOD_CI, "on:\n  pull_request:\n  workflow_dispatch:\n", "on: [push, pull_request]\n")),
        ("少了手动触发", change(GOOD_CI, "  workflow_dispatch:\n", "")),
        ("两个 job", GOOD_CI + "  second:\n    steps:\n      - run: true\n"),
        ("跑在 macOS 上", change(GOOD_CI, "ubuntu-latest", "macos-latest")),
        ("用了矩阵", change(GOOD_CI, "    timeout-minutes: 15\n", "    timeout-minutes: 15\n    strategy:\n      matrix:\n        os: [a, b]\n")),
        ("没有超时", change(GOOD_CI, "    timeout-minutes: 15\n", "")),
        ("超时太长", change(GOOD_CI, "timeout-minutes: 15", "timeout-minutes: 60")),
        ("没有 concurrency", change(GOOD_CI, "concurrency:\n  group: ci-${{ github.ref }}\n  cancel-in-progress: true\n", "")),
        ("不取消旧的运行", change(GOOD_CI, "cancel-in-progress: true", "cancel-in-progress: false")),
        ("没有 permissions", change(GOOD_CI, "permissions:\n  contents: read\n", "")),
        ("ci 有写权限", change(GOOD_CI, "contents: read", "contents: write")),
        ("多一项权限", change(GOOD_CI, "  contents: read\n", "  contents: read\n  packages: write\n")),
        ("permissions: write-all", change(GOOD_CI, "permissions:\n  contents: read\n", "permissions: write-all\n")),
        ("job 里又写了 permissions", change(GOOD_CI, "    timeout-minutes: 15\n", "    timeout-minutes: 15\n    permissions:\n      contents: write\n")),
        ("action 用 tag", change(GOOD_CI, "@0123456789abcdef0123456789abcdef01234567", "@v7")),
        ("action 用短哈希", change(GOOD_CI, "@0123456789abcdef0123456789abcdef01234567", "@0123456")),
        ("action 用分支", change(GOOD_CI, "@0123456789abcdef0123456789abcdef01234567", "@main")),
        ("ci 用了 Secret", change(GOOD_CI, "        run: scripts/test.sh quick all\n", "        env:\n          X: ${{ secrets.ANDROID_KEY_PASSWORD }}\n        run: scripts/test.sh quick all\n")),
        ("有制表符", change(GOOD_CI, "    runs-on", "\truns-on")),
        ("on 写了两次", GOOD_CI + "on:\n  push:\n"),
    ]
    for what, text in ci:
        expect("ci.yml " + what, "ci.yml", text, True)

    release = [
        ("推送到分支触发", change(GOOD_RELEASE, "    tags:\n      - 'v*'\n", "    branches:\n      - main\n")),
        ("任何 tag 都触发", change(GOOD_RELEASE, "'v*'", "'*'")),
        ("多一种 tag", change(GOOD_RELEASE, "      - 'v*'\n", "      - 'v*'\n      - 'm*'\n")),
        ("推送不限 tag", change(GOOD_RELEASE, "  push:\n    tags:\n      - 'v*'\n", "  push:\n")),
        ("权限只读（发不了 Release）", change(GOOD_RELEASE, "contents: write", "contents: read")),
        ("超时不是 30", change(GOOD_RELEASE, "timeout-minutes: 30", "timeout-minutes: 90")),
        ("Secret 直接写进命令", change(GOOD_RELEASE, "        run: scripts/release-apk package build/release\n", "        run: scripts/release-apk package ${{ secrets.ANDROID_KEY_PASSWORD }}\n")),
        ("用了别的 Secret", change(GOOD_RELEASE, "          GH_TOKEN: ${{ github.token }}\n", "          GH_TOKEN: ${{ secrets.MY_TOKEN }}\n")),
        ("少一个 Secret", change(GOOD_RELEASE, "          ANDROID_KEY_ALIAS: ${{ secrets.ANDROID_KEY_ALIAS }}\n", "")),
        ("整批引用 Secrets", change(GOOD_RELEASE, "          GH_TOKEN: ${{ github.token }}\n", "          ALL: ${{ toJSON(secrets) }}\n")),
        ("Secret 写在 with 里", change(GOOD_RELEASE, "      - uses: actions/checkout@0123456789abcdef0123456789abcdef01234567 # v1\n", "      - uses: actions/checkout@0123456789abcdef0123456789abcdef01234567 # v1\n        with:\n          token: ${{ secrets.ANDROID_KEY_PASSWORD }}\n")),
    ]
    for what, text in release:
        expect("release.yml " + what, "release.yml", text, True)

    # 注释里的字不算数。
    expect("注释里提到 schedule", "ci.yml", GOOD_CI + "# schedule: 没有\n", False)

    if failures:
        print("workflow 检查的自测: %d 项失败" % len(failures))
        for failure in failures:
            print("  " + failure)
        return 1
    print("workflow 检查的自测: 通过（%d 种写法）" % (len(ci) + len(release) + 3))
    return 0


def main(argv):
    if len(argv) == 2 and argv[1] == "selftest":
        return selftest()
    if len(argv) == 2 and argv[1] == "check":
        found = check_dir(WORKFLOWS)
        if found:
            print("T-WORKFLOWS: FAIL")
            for problem in found:
                print("  " + problem)
            return 1
        print("T-WORKFLOWS: PASS（ci.yml 和 release.yml 符合 docs/RELEASE.md 的规则）")
        return 0
    print(__doc__.strip(), file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
