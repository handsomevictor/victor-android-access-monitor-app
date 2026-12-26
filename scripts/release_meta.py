#!/usr/bin/env python3
"""版本号和更新日志的检查（docs/RELEASE.md 的"版本号"和"发布前检查单"）。

用法:
  scripts/release_meta.py version            打印构建脚本里的版本号（如 0.3.1）
  scripts/release_meta.py check              版本号写法对，CHANGELOG.md 里有这个版本的一段并且不是空的
  scripts/release_meta.py check-tag v0.3.1   发布时用: tag 必须是 v 加上构建脚本里的版本号
  scripts/release_meta.py notes [版本号]      打印 CHANGELOG.md 里这个版本的一段（发布说明用）。不写版本号就是当前的
  scripts/release_meta.py selftest           自测

只读两个文件: app/build.gradle.kts 和 CHANGELOG.md。不联网，不碰 git。
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUILD_FILE = os.path.join(ROOT, "app", "build.gradle.kts")
CHANGELOG = os.path.join(ROOT, "CHANGELOG.md")

# 和 :core 的 AppVersion 一样: 主版本最多 5 位，次版本和修订号最多 2 位，不带前导的 v 和任何后缀。
VERSION = re.compile(r"(\d{1,5})\.(\d{1,2})\.(\d{1,2})")
VERSION_LINE = re.compile(r'^val appVersionName = "([^"]*)"\s*$', re.MULTILINE)
# 更新日志里每个版本的标题: "## 0.3.1" 或 "## 0.3.1 - 2026-12-25"。
HEADING = re.compile(r"^## (\d{1,5}\.\d{1,2}\.\d{1,2})(?: - (\d{4}-\d{2}-\d{2}))?\s*$")


class Problem(Exception):
    pass


def version_in(build_text):
    """构建脚本里的版本号。找不到、写了不止一处、写法不对都算错。"""
    found = VERSION_LINE.findall(build_text)
    if len(found) != 1:
        raise Problem("app/build.gradle.kts 里应该正好有一行 val appVersionName = \"…\"，现在有 %d 行" % len(found))
    if not VERSION.fullmatch(found[0]):
        raise Problem("版本号要写成 主.次.修订（次版本和修订号最多两位，不带 v 和后缀）: %s" % found[0])
    return found[0]


def version_code(version):
    major, minor, patch = (int(part) for part in VERSION.fullmatch(version).groups())
    return major * 10000 + minor * 100 + patch


def sections(changelog_text):
    """更新日志按版本切开: [(版本号, 日期或 None, 正文)]，按文件里的顺序。"""
    result = []
    current = None
    for line in changelog_text.splitlines():
        heading = HEADING.match(line)
        if heading:
            current = [heading.group(1), heading.group(2), []]
            result.append(current)
        elif line.startswith("## "):
            raise Problem("更新日志里这个标题的写法不对（要写成 \"## 0.3.1\" 或 \"## 0.3.1 - 2026-12-25\"）: %s" % line)
        elif current is not None:
            current[2].append(line)
    return [(name, date, "\n".join(body).strip()) for name, date, body in result]


def notes_for(changelog_text, version):
    """这个版本的那一段正文。没有这一段、有两段、是空的都算错。"""
    found = [body for name, _, body in sections(changelog_text) if name == version]
    if not found:
        raise Problem("CHANGELOG.md 里没有 %s 这一段（标题写成 \"## %s\"）" % (version, version))
    if len(found) > 1:
        raise Problem("CHANGELOG.md 里 %s 有 %d 段" % (version, len(found)))
    if not found[0]:
        raise Problem("CHANGELOG.md 里 %s 这一段是空的" % version)
    return found[0]


def check_order(changelog_text):
    """版本要从新到旧排，不能重复。"""
    codes = []
    for name, _, _ in sections(changelog_text):
        if not VERSION.fullmatch(name):
            raise Problem("更新日志里的版本号写法不对: %s" % name)
        codes.append(version_code(name))
    for newer, older in zip(codes, codes[1:]):
        if newer <= older:
            raise Problem("更新日志里的版本要从新到旧排，并且不能重复")


def check_tag(tag, version):
    if tag != "v" + version:
        raise Problem("tag 是 %s，构建脚本里的版本号是 %s: tag 必须是 v%s" % (tag, version, version))


def read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def selftest():
    failures = []

    def expect_problem(name, action):
        try:
            action()
        except Problem:
            return
        failures.append("%s: 应该报错" % name)

    def expect_equal(name, got, want):
        if got != want:
            failures.append("%s: 得到 %r，应该是 %r" % (name, got, want))

    build = 'plugins {}\nval appVersionName = "1.2.3"\nandroid {}\n'
    expect_equal("读版本号", version_in(build), "1.2.3")
    expect_equal("versionCode", version_code("1.2.3"), 10203)
    expect_equal("versionCode 最大的两位", version_code("0.99.99"), 9999)
    expect_problem("没有版本号", lambda: version_in("android {}\n"))
    expect_problem("版本号有两行", lambda: version_in(build + build))
    for bad in ["1.2", "1.2.3.4", "v1.2.3", "1.2.3-beta", "1.100.0", "1.0.100", "1.2.x", "", " 1.2.3"]:
        expect_problem("版本号写成 %r" % bad, lambda bad=bad: version_in('val appVersionName = "%s"\n' % bad))

    log = "# Changelog\n\n说明。\n\n## 1.2.3 - 2026-12-25\n\n- 新的\n- 另一条\n\n## 1.2.2\n\n- 旧的\n"
    expect_equal("取一段", notes_for(log, "1.2.3"), "- 新的\n- 另一条")
    expect_equal("取最后一段", notes_for(log, "1.2.2"), "- 旧的")
    expect_equal("切开", [(name, date) for name, date, _ in sections(log)], [("1.2.3", "2026-12-25"), ("1.2.2", None)])
    expect_problem("没有这一段", lambda: notes_for(log, "1.2.4"))
    expect_problem("这一段是空的", lambda: notes_for("## 1.2.3\n\n## 1.2.2\n\n- 旧的\n", "1.2.3"))
    expect_problem("只有空行", lambda: notes_for("## 1.2.3\n\n   \n", "1.2.3"))
    expect_problem("同一个版本两段", lambda: notes_for("## 1.2.3\n\n- a\n\n## 1.2.3\n\n- b\n", "1.2.3"))
    expect_problem("标题写法不对", lambda: sections("## [1.2.3]\n\n- a\n\n## Unreleased\n"))
    expect_problem("日期写法不对", lambda: sections("## 1.2.3 - 25/12/2026\n\n- a\n"))
    # 前一个版本的内容不能混进后一个版本的发布说明里。
    if "旧的" in notes_for(log, "1.2.3"):
        failures.append("取一段时带上了下一个版本的内容")
    check_order(log)
    expect_problem("旧的排在前面", lambda: check_order("## 1.2.2\n\n- a\n\n## 1.2.3\n\n- b\n"))
    expect_problem("重复的版本", lambda: check_order("## 1.2.3\n\n- a\n\n## 1.2.3\n\n- b\n"))
    expect_problem("更新日志里的版本号写法不对", lambda: check_order("## 1.2\n\n- a\n"))

    check_tag("v1.2.3", "1.2.3")
    for bad in ["1.2.3", "v1.2.4", "V1.2.3", "v1.2.3 ", "refs/tags/v1.2.3", "m4", ""]:
        expect_problem("tag 写成 %r" % bad, lambda bad=bad: check_tag(bad, "1.2.3"))

    for failure in failures:
        print("自测失败: " + failure)
    print("版本号和更新日志检查的自测: %s" % ("通过" if not failures else "失败"))
    return 1 if failures else 0


def main():
    args = sys.argv[1:]
    command = args[0] if args else ""
    try:
        if command == "selftest" and len(args) == 1:
            return selftest()
        if command == "version" and len(args) == 1:
            print(version_in(read(BUILD_FILE)))
            return 0
        if command == "check" and len(args) == 1:
            version = version_in(read(BUILD_FILE))
            changelog = read(CHANGELOG)
            check_order(changelog)
            notes_for(changelog, version)
            print("版本号 %s（versionCode %d），CHANGELOG.md 里有这一段。" % (version, version_code(version)))
            return 0
        if command == "check-tag" and len(args) == 2:
            version = version_in(read(BUILD_FILE))
            check_tag(args[1], version)
            print("tag %s 和版本号 %s 一致。" % (args[1], version))
            return 0
        if command == "notes" and len(args) in (1, 2):
            version = args[1] if len(args) == 2 else version_in(read(BUILD_FILE))
            print(notes_for(read(CHANGELOG), version))
            return 0
    except Problem as problem:
        print("不通过: %s" % problem, file=sys.stderr)
        return 1
    except OSError as error:
        print("不通过: 读不到文件: %s" % error.filename, file=sys.stderr)
        return 1
    print(__doc__.strip(), file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
