#!/usr/bin/env python3
"""数据源冒烟测试、强制跑一次定时快照、耗电静态检查（BT-01 到 BT-05）。

由 scripts/smoke 调用，不直接运行（它负责核对设备、构建、安装和卸载）。

  smoke.py run   --adb <scripts/adb> --serial <序列号> --package <包名> --out <目录>
      在设备上走一遍流程，把取回的东西存进 <目录>。只操作本 App 自己。
  smoke.py judge --package <包名> --out <目录>
      按 <目录> 里的文件逐项判定，打印结果。有一项不过就以 1 退出。
  smoke.py selftest
      用编出来的输入检查判定逻辑本身: 好的输入全过，每种坏的输入都能判出来。
  smoke.py signers --adb … --serial … --package … --out <文件>
      让本 App 刷新一次，把它存下的"自己的签名者"和提示取回来，写成 JSON。scripts/signer-rotation-check 用。
  smoke.py rotation --old <摘要> --new <摘要> --before <文件> --after <文件>
      判定换签名密钥前后本 App 读到的签名者对不对。

判定标准见 docs/TESTING.md 的"数据源冒烟测试"和"耗电"两节。
"""
import argparse
import contextlib
import io
import json
import os
import re
import subprocess
import sys
import tempfile
import time

ACTIVITY = "io.github.handsomevictor.accessmonitor.MainActivity"
JOB_ID = "1001"
SPECIAL = [
    "ACCESSIBILITY", "NOTIFICATION_LISTENER", "DEVICE_ADMIN", "INPUT_METHOD", "OVERLAY", "ALL_FILES", "USAGE_ACCESS",
    "INSTALL_UNKNOWN_APPS", "WRITE_SETTINGS", "DEFAULT_SMS", "DEFAULT_DIALER", "DEFAULT_BROWSER", "DEFAULT_HOME",
]
SOURCES = ["packages"] + ["special:" + name for name in SPECIAL] + ["appops", "net", "usage"]
# 哪个数据源要哪项授权。没列出来的不需要授权。
NEEDS = {"appops": "appOpsStats", "net": "usageAccess", "usage": "usageAccess"}
# 读到了以后，这些数量必须大于 0。
NON_EMPTY = {"packages": ["apps", "permissions", "withSigners"], "appops": ["entries"], "net": ["rows"], "usage": ["rows"],
             "special:DEFAULT_HOME": ["holders"]}
JOB_LIMIT_SECONDS = 10.0
# 切到后台以后等多久再查耗电静态项。docs/TESTING.md 的"耗电"一节写的是 5 分钟。
BACKGROUND_WAIT_SECONDS = 300


# ---------------------------------------------------------------- 真机上先看屏幕

def screen_problem(power_text):
    """看 dumpsys power 的输出: 屏幕亮着并且不在锁屏上返回 None，不然返回一句说明。只读，不去点亮或解锁。

    为什么要看: 手机锁着、熄着屏时，本 App 是在锁屏后面打开的，
    "主屏幕"键切不走它，反而把屏幕点亮几秒；之后量到的"进程在不在缓存状态"和刷新用时都不算数。
    """
    if "mWakefulness=Awake" not in power_text:
        return "手机的屏幕是熄的"
    # 锁屏界面会让系统把"多久没操作就熄屏"临时改成几秒（有的手机上是 8000 毫秒）；没有哪个窗口要求时是 -1。
    found = re.search(r"mUserActivityTimeoutOverrideFromWindowManager=(-?\d+)", power_text)
    if found and int(found.group(1)) > 0:
        return "手机的屏幕亮着，但看起来停在锁屏上"
    return None


def screen(power_text=None):
    """scripts/smoke device 和 scripts/smoke screen 用: 从标准输入读 dumpsys power 的输出。屏幕不满足条件时打印原因并返回 1。"""
    problem = screen_problem(sys.stdin.read() if power_text is None else power_text)
    if problem is None:
        return 0
    print("停下: %s，没有对手机做任何事（没有安装，没有去点亮或解锁）。请解锁手机、停在桌面上，再运行一次。" % problem)
    return 1


# ---------------------------------------------------------------- 在设备上走流程

class Device:
    def __init__(self, adb, serial, package):
        self.base = [adb, "-s", serial]
        self.package = package

    def shell(self, *args):
        done = subprocess.run(self.base + ["shell", *args], capture_output=True, text=True)
        return (done.stdout + done.stderr).replace("\r", "")

    def read_file(self, path):
        done = subprocess.run(self.base + ["exec-out", "run-as", self.package, "cat", path], capture_output=True)
        return done.stdout.decode("utf-8", "replace")

    def last_selfcheck_time(self):
        """手机上现在那份诊断结果的时间。没有（刚装好）或者读不出来时是 0。"""
        try:
            report = json.loads(self.read_file("files/selfcheck.json"))
        except ValueError:
            return 0
        return report.get("time", 0) if isinstance(report, dict) else 0

    def selfcheck(self, newer_than):
        """重新打开诊断页，等到一份比 newer_than 新的结果。等不到返回 None。"""
        self.shell("am", "start", "--activity-clear-task", "-n", self.package + "/" + ACTIVITY, "--ez", "selfcheck", "true")
        for _ in range(60):
            time.sleep(0.5)
            try:
                report = json.loads(self.read_file("files/selfcheck.json"))
            except ValueError:
                continue
            if isinstance(report, dict) and report.get("time", 0) > newer_than:
                return report
        return None

    def run_job(self):
        """强制跑一次定时快照任务。返回 (从下命令到任务结束的秒数, 看到的状态变化)。没跑起来或没结束时秒数是 None。"""
        start = time.time()
        said = self.shell("cmd", "jobscheduler", "run", "-f", self.package, JOB_ID).strip()
        seen = [said]
        started = False
        for _ in range(150):
            state = " ".join(self.shell("cmd", "jobscheduler", "get-job-state", self.package, JOB_ID).split())
            if state != seen[-1]:
                seen.append(state)
            if "active" in state:
                started = True
            elif started:
                return time.time() - start, seen
            time.sleep(0.2)
        return None, seen


def run(args, device=None):
    """device: 自测时传一个假的设备进来，平时不传。"""
    if device is None:
        device = Device(args.adb, args.serial, args.package)
    os.makedirs(args.out, exist_ok=True)

    def save(name, text):
        with open(os.path.join(args.out, name), "w", encoding="utf-8") as handle:
            handle.write(text)

    # 真机上调试版是留着的，上一次运行的诊断结果还在。先记下它的时间，下面只收比它新的:
    # 不这样做的话，第一次诊断会拿到上一次留下的那份，后面的任务也会在 App 还没刷新完时就被强制跑起来。
    stale = device.last_selfcheck_time()
    save("before.json", json.dumps({"staleSelfcheckTime": stale}))
    # 打开 App 时它自己会刷新一次（"进入前台"的刷新）。诊断排在它后面，所以这里拿到的是它写完以后的数。
    print("第一次诊断（%s）..." % ("刚装好" if stale == 0 else "手机上已经有上一次的结果，等一份新的"))
    first = device.selfcheck(stale)
    if first is None:
        print("失败: 等不到诊断结果 selfcheck.json。")
        return 1
    save("selfcheck-1.json", json.dumps(first, ensure_ascii=False, indent=1))

    print("强制跑一次定时快照任务...")
    seconds, seen = device.run_job()
    save("job.json", json.dumps({"seconds": seconds, "states": seen}, ensure_ascii=False))

    print("第二次诊断（看任务写进了什么）...")
    second = device.selfcheck(first["time"])
    if second is None:
        print("失败: 任务跑完后等不到新的诊断结果。")
        return 1
    save("selfcheck-2.json", json.dumps(second, ensure_ascii=False, indent=1))

    # 本 App 的 UID: 系统打印 wakelock 时只写 UID，不写包名。
    save("uid.txt", device.shell("cmd", "package", "list", "packages", "-U", args.package))

    if args.require_awake:
        # 真机上: 发"主屏幕"键之前再看一眼。屏幕熄了的话这个键会把它点亮，那是改手机的状态。
        problem = screen_problem(device.shell("dumpsys", "power"))
        if problem is not None:
            print("停下: %s，没有发\"主屏幕\"键。前面的结果不算数。请解锁手机、停在桌面上，再运行一次。" % problem)
            return 1
    print("把本 App 切到后台，等 %d 秒再查耗电静态项..." % args.background_wait)
    if not args.home_only:
        # 只在模拟器上: 先打开一下系统设置。真机上不打开别的 App，只回桌面。
        device.shell("am", "start", "-a", "android.settings.SETTINGS")
        time.sleep(2)
    device.shell("input", "keyevent", "KEYCODE_HOME")
    time.sleep(args.background_wait)
    save("services.txt", device.shell("dumpsys", "activity", "services", args.package))
    save("alarm.txt", device.shell("dumpsys", "alarm"))
    save("jobs.txt", device.shell("dumpsys", "jobscheduler", args.package))
    save("power.txt", device.shell("dumpsys", "power"))
    save("processes.txt", device.shell("dumpsys", "activity", "processes", args.package))
    return 0


# ---------------------------------------------------------------- 签名密钥轮换（scripts/signer-rotation-check）

def signers(args):
    """让本 App 刷新一次（强制跑定时快照），然后从它的数据库里读出它存下的、关于它自己的东西。"""
    import sqlite3
    device = Device(args.adb, args.serial, args.package)
    # 打开一次 App（定时任务是它启动时登记的），并等到一份新的诊断结果。
    # 等诊断是为了等 App 自己"进入前台"的那次刷新跑完（诊断排在它后面）: 不等的话，强制跑的任务会撞上它，
    # 要么被当成"已经在刷新"直接结束，要么数据库正写到一半就被取走。
    try:
        earlier = json.loads(device.read_file("files/selfcheck.json")).get("time", 0)
    except (ValueError, AttributeError):
        earlier = 0
    if device.selfcheck(earlier) is None:
        print("失败: 等不到诊断结果 selfcheck.json。")
        return 1
    seconds, seen = device.run_job()
    if seconds is None:
        print("失败: 定时快照任务没有跑完，状态: %s" % seen)
        return 1
    folder = os.path.dirname(args.out)
    for suffix in ("", "-wal", "-shm"):
        done = subprocess.run(device.base + ["exec-out", "run-as", args.package, "cat", "databases/monitor.db" + suffix], capture_output=True)
        with open(os.path.join(folder, "pulled.db" + suffix), "wb") as handle:
            handle.write(done.stdout)
    db = sqlite3.connect(os.path.join(folder, "pulled.db"))
    try:
        row = db.execute("SELECT signingSha256 FROM app WHERE packageName = ? AND removedAt IS NULL", (args.package,)).fetchone()
        result = {
            "signers": sorted(part for part in (row[0] if row else "").split(",") if part),
            "rules": sorted(r[0] for r in db.execute("SELECT ruleId FROM finding WHERE packageName = ?", (args.package,))),
            "changes": [r[0] for r in db.execute("SELECT type FROM change_event WHERE packageName = ? ORDER BY id", (args.package,))],
            "snapshots": db.execute("SELECT COUNT(*) FROM snapshot").fetchone()[0],
        }
    finally:
        db.close()
    with open(args.out, "w", encoding="utf-8") as handle:
        json.dump(result, handle, ensure_ascii=False)
    return 0


def rotation_verdict(old, new, before, after):
    """返回 [(编号, 说明, 问题列表)]。old / new: 旧、新签名证书的 SHA-256（小写十六进制）。"""
    first = []
    if before.get("signers") != [old]:
        first.append("换密钥之前读到的是 %s，应该只有旧签名者 %s" % (before.get("signers"), old))
    second = []
    if after.get("snapshots", 0) <= before.get("snapshots", 0):
        second.append("升级之后没有新的刷新，下面比的是旧数据")
    if sorted(after.get("signers", [])) != sorted([old, new]):
        second.append("换密钥之后读到的是 %s，应该是新旧两个签名者 %s" % (after.get("signers"), sorted([old, new])))
    third = ["报了 R04（换了签名）"] if "R04" in after.get("rules", []) else []
    return [
        ("RS-01", "换密钥之前: 只读到旧签名者", first),
        ("RS-02", "换密钥之后: 新签名者和轮换历史里的旧签名者都读到", second),
        ("RS-03", "正常的密钥轮换不报 R04（换了签名）", third),
    ]


def rotation(args):
    def load(path):
        with open(path, encoding="utf-8") as handle:
            return json.load(handle)
    before, after = load(args.before), load(args.after)
    failed = 0
    for code, title, problems in rotation_verdict(args.old.lower(), args.new.lower(), before, after):
        print("%s %s: %s" % (code, title, "FAIL" if problems else "PASS"))
        for problem in problems:
            print("    - " + problem)
        failed += 1 if problems else 0
    print("换密钥之后记下的变化: %s；本 App 身上的提示: %s" % (after.get("changes"), after.get("rules")))
    print("签名密钥轮换检查: %s" % ("全部通过" if failed == 0 else "%d 项没过" % failed))
    return 1 if failed else 0


# ---------------------------------------------------------------- 判定

def check_sources(report):
    """每个数据源: 有授权的必须读得到，并且该有数据的有数据。返回 (问题列表, 因为没授权跳过的)。"""
    problems, skipped = [], []
    items = {item.get("source"): item for item in report.get("items", [])}
    grants = report.get("grants", {})
    for source in SOURCES:
        item = items.get(source)
        if item is None:
            problems.append(source + ": 结果里没有这一项")
            continue
        need = NEEDS.get(source)
        if need and not grants.get(need):
            skipped.append(source)
            if item.get("ok"):
                problems.append(source + ": 没有授权却报告读得到")
            continue
        if not item.get("ok"):
            problems.append("%s: 读不到（%s %s）" % (source, item.get("reason"), item.get("detail")))
            continue
        for key in NON_EMPTY.get(source, []):
            if not item.get("numbers", {}).get(key, 0) > 0:
                problems.append("%s: %s 是 0" % (source, key))
    return problems, skipped


def check_job_run(first, second, job):
    problems = []
    seconds = job.get("seconds")
    if seconds is None:
        problems.append("任务没有跑起来或者没有结束，状态: %s" % job.get("states"))
    elif seconds > JOB_LIMIT_SECONDS:
        problems.append("任务用了 %.1f 秒，超过 %d 秒" % (seconds, JOB_LIMIT_SECONDS))
    before, after = first.get("store", {}), second.get("store", {})
    if after.get("snapshots", 0) != before.get("snapshots", 0) + 1:
        problems.append("快照数从 %s 变成 %s，应该正好多 1" % (before.get("snapshots"), after.get("snapshots")))
    if after.get("lastSnapshotTrigger") != "scheduled":
        problems.append("最近一次快照的来源是 %s，应该是 scheduled" % after.get("lastSnapshotTrigger"))
    if not after.get("apps", 0) > 0:
        problems.append("任务跑完后数据库里没有 App")
    return problems


def job_blocks(text, package):
    """dumpsys jobscheduler 里属于本 App 的任务，每个任务一段文字。"""
    blocks, current = [], None
    for line in text.splitlines():
        if re.match(r"^\s*JOB #", line):
            current = [line] if (package + "/") in line else None
            if current is not None:
                blocks.append(current)
        elif current is not None:
            if line.strip() == "" and len(current) > 40:
                current = None
            else:
                current.append(line)
    return ["\n".join(block) for block in blocks]


def check_bt01(text, package):
    # 只数本 App 自己的服务。这份输出里还会有别人的: 系统在开头的 "Last ANR service" 下面
    # 打印最近一次无响应的服务，不管查的是哪个包（很忙的模拟器上会遇到，是系统界面的服务）。
    lines = [line for line in text.splitlines() if "ServiceRecord{" in line and (" " + package + "/") in line]
    return ["有运行中的服务: " + lines[0].strip()] if lines else []


def check_bt02(text, package):
    # 只看"待触发的闹钟"往后的部分。前面的应用状态列表会列出所有包名，那不是闹钟。
    match = re.search(r"^\s*\d+ pending alarms:", text, flags=re.M)
    if match is None:
        return ["输出里找不到待触发闹钟的段落，格式可能变了"]
    hits = [line for line in text[match.start():].splitlines() if package in line]
    return ["有本 App 的闹钟: " + hits[0].strip()] if hits else []


def check_bt03(text, package, report):
    problems = []
    blocks = job_blocks(text, package)
    if len(blocks) != 1:
        return ["本 App 登记了 %d 个任务，应该正好 1 个" % len(blocks)]
    block = blocks[0]
    if ("/" + JOB_ID + ":") not in block.splitlines()[0]:
        problems.append("任务编号不是 " + JOB_ID)
    if "PERIODIC: interval=+6h0m0s0ms" not in block:
        problems.append("周期不是 6 小时")
    required = re.search(r"Required constraints:(.*)", block)
    words = required.group(1).split() if required else []
    for word in ("IDLE", "BATTERY_NOT_LOW"):
        if word not in words:
            problems.append("条件里没有 " + word)
    for word in ("CHARGING", "CONNECTIVITY"):
        if word in words:
            problems.append("条件里多了 " + word)
    # App 自己看到的登记情况要和系统说的一致。
    seen = report.get("job") or {}
    wanted = {"periodMs": 6 * 3600 * 1000, "requiresIdle": True, "requiresBatteryNotLow": True, "requiresCharging": False, "persisted": True}
    if seen != wanted:
        problems.append("诊断结果里的任务登记情况不对: %s" % seen)
    return problems


def own_uid(text, package):
    """从 `cmd package list packages -U <包名>` 的输出里取本 App 的 UID。取不到返回 None。"""
    match = re.search(r"^package:" + re.escape(package) + r"\s+uid:(\d+)\s*$", text, flags=re.M)
    return match.group(1) if match else None


def check_bt04(text, package, uid):
    if uid is None:
        return ["不知道本 App 的 UID，没法判断 wakelock 是不是它的"]
    match = re.search(r"^Wake Locks: size=(\d+)\n((?:.+\n)*)", text, flags=re.M)
    if match is None:
        return ["输出里找不到 Wake Locks 段落，格式可能变了"]
    # 系统打印当前持有的 wakelock 时写的是 UID（uid=… 或 WorkSource{…}），不一定有包名。都认。
    # 只看这两个位置: 同一行里别的数字（比如 pid）碰巧一样不算。
    mine = re.compile(r"uid=" + uid + r"(?!\d)|WorkSource\{[^}]*(?<!\d)" + uid + r"(?!\d)")
    held = [line for line in match.group(2).splitlines() if package in line or mine.search(line)]
    return ["持有 wakelock: " + held[0].strip()] if held else []


# 系统把本 App 记成"上一个用过的应用"时的进程状态（Android 17 上是 15，dumpsys 里写作 prev / LAST）。
PREVIOUS_APP_STATE = "15"


def previous_and_frozen(text):
    """进程是"上一个用过的应用"并且已经被系统冻结。冻结的进程不占 CPU，干不了活。"""
    state = re.search(r"curProcState=(\d+)", text)
    return bool(state) and state.group(1) == PREVIOUS_APP_STATE and "isFrozen=true" in text


def check_bt05(text, package):
    """BT-05: 回到后台 5 分钟后，进程处于缓存状态，或者是已冻结的"上一个用过的应用"。

    第二种的由来: 真机上回桌面以后没有再开别的 App，系统一直把本 App 记成"上一个用过的应用"，
    不标成缓存，但已经把进程冻结了。这一项要防的是 App 在后台偷偷干活；比这更活跃的状态仍然算不过。
    """
    if ("ProcessRecord{" not in text) or (package not in text):
        return []  # 进程已经不在了，比"缓存状态"更省电
    if "cached=true" in text or previous_and_frozen(text):
        return []
    state = re.search(r"curProcState=(\d+)", text)
    return ["进程不在缓存状态，也不是已冻结的\"上一个用过的应用\"（curProcState=%s，%s）" % (
        state.group(1) if state else "?", "已冻结" if "isFrozen=true" in text else "没有冻结")]


def bt05_note(text, package):
    if ("ProcessRecord{" in text) and (package in text) and "cached=true" not in text and previous_and_frozen(text):
        return "系统把它记成\"上一个用过的应用\"（进程状态 15），没有标成缓存，但已经冻结"
    return ""


PF05_LIMIT_MS = 3000
PF06_LIMIT_MS = 1000


# App 进入前台时，距上次刷新不到这么久就不刷新（MonitorRepository.OPEN_REFRESH_AGE_MS）。
OPEN_REFRESH_AGE_MS = 15 * 60 * 1000


def check_refresh_time(report, limit, which):
    store = report.get("store", {})
    millis = store.get("lastRefreshMs")
    if millis is None:
        last = store.get("lastSnapshotTime")
        age = None if last is None else report.get("time", 0) - last
        if age is not None and 0 <= age < OPEN_REFRESH_AGE_MS:
            return ["没有量到%s: 距上次刷新只有 %d 分钟，不到 15 分钟时 App 打开不刷新。过 15 分钟再跑一次" % (which, age // 60000)]
        return ["没有量到%s用了多久（诊断结果里 lastRefreshMs 是空的）" % which]
    if millis > limit:
        return ["%s用了 %d 毫秒，超过 %d 毫秒" % (which, millis, limit)]
    return []


def refresh_note(report):
    millis = report.get("store", {}).get("lastRefreshMs")
    return "没有量到" if millis is None else "%d 毫秒" % millis


def open_refresh_note(report):
    """打开 App 时那次刷新的用时，并写明是不是从空库开始的（空库那一次最慢）。"""
    store = report.get("store", {})
    from_empty = store.get("snapshots") == 1 and store.get("lastSnapshotTrigger") == "open"
    return refresh_note(report) + ("，从空库开始" if from_empty else "，库里已有数据（现在 %s 条快照）" % store.get("snapshots"))


def judge_all(files, package, perf=False):
    """files: 文件名 -> 内容。返回 [(编号, 说明, 问题列表, 备注)]。perf: 判不判 PF-05、PF-06（只有真机上的数字算数）。"""
    first, second, job = json.loads(files["selfcheck-1.json"]), json.loads(files["selfcheck-2.json"]), json.loads(files["job.json"])
    source_problems, skipped = check_sources(first)
    note = ("没有授权、按预期读不到的: " + "、".join(skipped)) if skipped else "17 个数据源全部读得到"
    seconds = job.get("seconds")
    return [
        ("SM-01", "有授权的数据源都返回数据", source_problems, note),
        ("SM-02", "强制跑一次定时快照: 不超过 10 秒，写入一条快照", check_job_run(first, second, job),
         "用了 %.1f 秒" % seconds if seconds is not None else ""),
        ("BT-01", "没有运行中的服务", check_bt01(files["services.txt"], package), ""),
        ("BT-02", "没有闹钟", check_bt02(files["alarm.txt"], package), ""),
        ("BT-03", "只有一个任务: 6 小时，设备空闲加电量不低", check_bt03(files["jobs.txt"], package, second), ""),
        ("BT-04", "没有持有 wakelock", check_bt04(files["power.txt"], package, own_uid(files["uid.txt"], package)), ""),
        ("BT-05", "进程处于缓存状态，或者是已冻结的\"上一个用过的应用\"", check_bt05(files["processes.txt"], package), bt05_note(files["processes.txt"], package)),
    ] + ([
        # 第一次诊断排在"进入前台"的那次刷新后面，第二次诊断排在定时任务那次后面（这时没有变化）。
        ("PF-05", "一次完整刷新不超过 3 秒", check_refresh_time(first, PF05_LIMIT_MS, "打开 App 时的那次刷新"), open_refresh_note(first)),
        ("PF-06", "没有变化时的刷新不超过 1 秒", check_refresh_time(second, PF06_LIMIT_MS, "定时任务的那次刷新"), refresh_note(second)),
    ] if perf else [])


NAMES = ["selfcheck-1.json", "selfcheck-2.json", "job.json", "uid.txt", "services.txt", "alarm.txt", "jobs.txt", "power.txt", "processes.txt"]


def judge(args):
    files = {}
    for name in NAMES:
        path = os.path.join(args.out, name)
        if not os.path.isfile(path):
            print("FAIL: 缺少 %s，流程没有走完。" % name)
            return 1
        with open(path, encoding="utf-8") as handle:
            files[name] = handle.read()
    failed = 0
    for code, title, problems, note in judge_all(files, args.package, perf=args.perf):
        print("%s %s: %s%s" % (code, title, "FAIL" if problems else "PASS", ("（" + note + "）") if note and not problems else ""))
        for problem in problems:
            print("    - " + problem)
        failed += 1 if problems else 0
    first = json.loads(files["selfcheck-1.json"])
    print("各数据源的耗时（毫秒）: " + "，".join("%s %s" % (item["source"], item["millis"]) for item in first["items"] if item["millis"]))
    if not args.perf:
        second = json.loads(files["selfcheck-2.json"])
        print("刷新用时（模拟器上只打印，不判）: 打开 App 时那次 %s，定时任务那次 %s" % (refresh_note(first), refresh_note(second)))
    print("冒烟测试: %s" % ("全部通过" if failed == 0 else "%d 项没过" % failed))
    return 1 if failed else 0


PF07_LIMIT_KB = 150 * 1024


def meminfo_verdict(text):
    """读 `dumpsys meminfo <包名>` 的输出。返回 (PSS 的 KB 数或 None, 问题列表)。"""
    match = re.search(r"^\s*TOTAL PSS:\s*(\d+)", text, re.M) or re.search(r"^\s*TOTAL\s+(\d+)", text, re.M)
    if not match:
        return None, ["没有读到内存（App 没有在运行？先打开它，停在应用列表页）"]
    kb = int(match.group(1))
    if kb > PF07_LIMIT_KB:
        return kb, ["占用 %.1f MB，超过 150 MB" % (kb / 1024.0)]
    return kb, []


def meminfo():
    kb, problems = meminfo_verdict(sys.stdin.read())
    print("PF-07 停在应用列表时的内存不超过 150 MB: %s%s" % ("FAIL" if problems else "PASS", "" if problems else "（%.1f MB）" % (kb / 1024.0)))
    for problem in problems:
        print("    - " + problem)
    return 1 if problems else 0


# ---------------------------------------------------------------- 自测

def sample(package):
    """一组编出来的、应该全部通过的输入。"""
    def item(source, numbers):
        return {"source": source, "ok": True, "reason": None, "detail": None, "millis": 3, "numbers": numbers}
    items = [item("packages", {"apps": 5, "permissions": 9, "withSigners": 5})]
    items += [item("special:" + name, {"holders": 1 if name == "DEFAULT_HOME" else 0}) for name in SPECIAL]
    items += [item("appops", {"entries": 4}), item("net", {"rows": 2}), item("usage", {"rows": 7})]
    job = {"periodMs": 21600000, "requiresIdle": True, "requiresBatteryNotLow": True, "requiresCharging": False, "persisted": True}
    grants = {"appOpsStats": True, "usageAccess": True, "notifications": False}
    first = {"time": 1, "grants": grants, "items": items, "job": job, "store": {"apps": 5, "snapshots": 1, "lastSnapshotTrigger": "open", "lastRefreshMs": 1200}}
    second = {"time": 2, "grants": grants, "items": items, "job": job, "store": {"apps": 5, "snapshots": 2, "lastSnapshotTrigger": "scheduled", "lastRefreshMs": 400}}
    jobs = ("  JOB #u0a1/7: abc com.example.other/.Job\n    Required constraints: CHARGING [0x1]\n\n"
            "  JOB #u0a9/1001: abc %s/x.SnapshotJobService\n      PERIODIC: interval=+6h0m0s0ms flex=+6h0m0s0ms\n      PERSISTED\n"
            "    Required constraints: BATTERY_NOT_LOW TIMING_DELAY DEADLINE IDLE FLEXIBILITY [0x1]\n"
            "    Satisfied constraints: BATTERY_NOT_LOW\n") % package
    return {
        "selfcheck-1.json": json.dumps(first), "selfcheck-2.json": json.dumps(second),
        "job.json": json.dumps({"seconds": 0.6, "states": ["Running job [FORCED]", "active", "waiting"]}),
        "uid.txt": "package:%s.other uid:10777\npackage:%s uid:10192\n" % (package, package),
        # 开头那一段是系统记的"最近一次无响应的服务"，是别人的，不该算成本 App 的。
        "services.txt": "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  Last ANR service:\nServiceRecord{9 u0 com.example.other/.Keyguard c:android}\n"
                        "    packageName=com.example.other\n\n  (nothing)\n",
        "alarm.txt": "  Exempted bucket packages:\n        %s\n  2 pending alarms: \n    ELAPSED #1: Alarm{1 type 3 android}\n  Alarm Stats:\n" % package,
        "jobs.txt": jobs,
        # 别人持有的 wakelock（UID 里含有本 App UID 的数字也不算），以及段落外的内容（前面一段不在行首的同名文字、后面的历史记录），
        # 都不该判成本 App 的。
        "power.txt": "Notes:\n  about Wake Locks: size=1\n  PARTIAL_WAKE_LOCK 'decoy' (uid=10192 pid=1)\n\nWake Locks: size=2\n  PARTIAL_WAKE_LOCK 'x' (uid=1000 pid=10192)\n  PARTIAL_WAKE_LOCK 'y' (uid=110192 pid=7)\n\nLog:\n"
                     "  10192 (%s) - ACQ *job*\n" % package,
        "processes.txt": "  *APP* UID 10192 ProcessRecord{1 2:%s/u0a9}\n    curProcState=16\n    cached=true empty=false\n" % package,
    }


def selftest():
    package = "com.example.app"
    good = sample(package)
    failures = []

    def result(files):
        return {code: bool(problems) for code, _, problems, _ in judge_all(files, package, perf=True)}

    if any(result(good).values()):
        failures.append("好的输入没有全过: %s" % result(good))

    def edit_json(name, change):
        files = dict(good)
        data = json.loads(files[name])
        change(data)
        files[name] = json.dumps(data)
        return files

    def text(name, old, new):
        assert old in good[name], (name, old)
        files = dict(good)
        files[name] = good[name].replace(old, new)
        return files

    def item_of(data, source):
        return [item for item in data["items"] if item["source"] == source][0]

    cases = [
        ("数据源读不到", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "appops").update(ok=False, reason="FAILED"))),
        ("数据源是空的", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "packages")["numbers"].update(apps=0))),
        ("少了一个数据源", "SM-01", edit_json("selfcheck-1.json", lambda d: d["items"].pop())),
        ("没授权却读得到", "SM-01", edit_json("selfcheck-1.json", lambda d: d["grants"].update(usageAccess=False))),
        ("任务太慢", "SM-02", edit_json("job.json", lambda d: d.update(seconds=10.5))),
        ("任务没结束", "SM-02", edit_json("job.json", lambda d: d.update(seconds=None))),
        ("没写快照", "SM-02", edit_json("selfcheck-2.json", lambda d: d["store"].update(snapshots=1))),
        ("多写了一条快照", "SM-02", edit_json("selfcheck-2.json", lambda d: d["store"].update(snapshots=3))),
        ("第一次刷新太慢", "PF-05", edit_json("selfcheck-1.json", lambda d: d["store"].update(lastRefreshMs=3001))),
        ("第一次刷新没量到", "PF-05", edit_json("selfcheck-1.json", lambda d: d["store"].update(lastRefreshMs=None))),
        ("没有变化时的刷新太慢", "PF-06", edit_json("selfcheck-2.json", lambda d: d["store"].update(lastRefreshMs=1001))),
        ("没有变化时的刷新没量到", "PF-06", edit_json("selfcheck-2.json", lambda d: d["store"].pop("lastRefreshMs"))),
        ("快照来源不对", "SM-02", edit_json("selfcheck-2.json", lambda d: d["store"].update(lastSnapshotTrigger="open"))),
        ("有服务在跑", "BT-01", text("services.txt", "  (nothing)", "  * ServiceRecord{1 u0 %s/.S}" % package)),
        ("有闹钟", "BT-02", text("alarm.txt", "Alarm{1 type 3 android}", "Alarm{1 type 3 %s}" % package)),
        ("闹钟段落找不到", "BT-02", text("alarm.txt", "pending alarms:", "something else:")),
        ("Wake Locks 段落找不到", "BT-04", text("power.txt", "Wake Locks: size=2", "Something else: size=2")),
        ("流量是 0 行", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "net")["numbers"].update(rows=0))),
        ("使用情况是 0 行", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "usage")["numbers"].update(rows=0))),
        ("访问记录是 0 条", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "appops")["numbers"].update(entries=0))),
        ("默认桌面是 0 个", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "special:DEFAULT_HOME")["numbers"].update(holders=0))),
        ("权限是 0 项", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "packages")["numbers"].update(permissions=0))),
        ("没有一个 App 读到签名", "SM-01", edit_json("selfcheck-1.json", lambda d: item_of(d, "packages")["numbers"].update(withSigners=0))),
        ("两个任务", "BT-03", text("jobs.txt", "com.example.other/.Job", package + "/.Other")),
        ("没有任务", "BT-03", text("jobs.txt", package + "/x.SnapshotJobService", "com.example.other/.X")),
        ("周期不对", "BT-03", text("jobs.txt", "interval=+6h0m0s0ms", "interval=+1h0m0s0ms")),
        ("不要求空闲", "BT-03", text("jobs.txt", "DEADLINE IDLE FLEXIBILITY", "DEADLINE FLEXIBILITY")),
        ("不要求电量不低", "BT-03", text("jobs.txt", "Required constraints: BATTERY_NOT_LOW", "Required constraints:")),
        ("要求联网", "BT-03", text("jobs.txt", "DEADLINE IDLE", "DEADLINE IDLE CONNECTIVITY")),
        ("App 看到的登记情况不对", "BT-03", edit_json("selfcheck-2.json", lambda d: d["job"].update(persisted=False))),
        ("持有 wakelock（只写了 UID）", "BT-04", text("power.txt", "'y' (uid=110192 pid=7)", "'refresh' ACQ=-3s (uid=10192 pid=7)")),
        ("持有 wakelock（写在 WorkSource 里）", "BT-04", text("power.txt", "'y' (uid=110192 pid=7)", "'*job*/x' (uid=1000 ws=WorkSource{10192})")),
        ("持有 wakelock（写了包名）", "BT-04", text("power.txt", "'y' (uid=110192 pid=7)", "'y' %s (uid=1000)" % package)),
        ("不知道本 App 的 UID", "BT-04", text("uid.txt", "package:%s uid:10192" % package, "")),
        ("进程没进缓存", "BT-05", text("processes.txt", "cached=true", "cached=false")),
        ("上一个用过的应用，但没有冻结", "BT-05", text("processes.txt", "curProcState=16\n    cached=true empty=false\n", "curProcState=15\n    cached=false empty=false\n    isPendingFreeze=false isFrozen=false\n")),
        ("已冻结，但状态比\"上一个用过的应用\"更活跃", "BT-05", text("processes.txt", "curProcState=16\n    cached=true empty=false\n", "curProcState=12\n    cached=false empty=false\n    isPendingFreeze=false isFrozen=true\n")),
        ("在跑服务的状态，已冻结", "BT-05", text("processes.txt", "curProcState=16\n    cached=true empty=false\n", "curProcState=10\n    cached=false empty=false\n    isPendingFreeze=false isFrozen=true\n")),
    ]
    for name, code, files in cases:
        got = result(files)
        if not got[code]:
            failures.append("%s: %s 应该判成不过" % (name, code))
        others = [other for other, bad in got.items() if bad and other != code]
        if others:
            failures.append("%s: 不该连带 %s 也不过" % (name, others))
    # 没授权并且确实读不到: 不算失败。
    files = edit_json("selfcheck-1.json", lambda d: (d["grants"].update(appOpsStats=False), item_of(d, "appops").update(ok=False, reason="NOT_GRANTED")))
    if result(files)["SM-01"]:
        failures.append("没授权并且读不到，不该算失败")
    # 进程已经不在了: BT-05 通过。
    files = dict(good)
    files["processes.txt"] = "ACTIVITY MANAGER RUNNING PROCESSES\n  (nothing)\n"
    if result(files)["BT-05"]:
        failures.append("进程不在了，BT-05 应该通过")
    # 上一个用过的应用，并且已冻结: BT-05 通过。
    files = dict(good)
    files["processes.txt"] = good["processes.txt"].replace(
        "curProcState=16\n    cached=true empty=false\n",
        "curProcState=15\n    cached=false empty=false\n    isPendingFreeze=false isFrozen=true\n")
    if files["processes.txt"] == good["processes.txt"]:
        failures.append("自测的样例没有换成\"上一个用过的应用\"")
    if result(files)["BT-05"]:
        failures.append("已冻结的上一个用过的应用，BT-05 应该通过")

    # 签名密钥轮换的判定。
    old, new = "aa" * 32, "bb" * 32
    fine_before = {"signers": [old], "rules": [], "changes": [], "snapshots": 1}
    fine_after = {"signers": [old, new], "rules": ["R17"], "changes": ["x"], "snapshots": 2}

    def rotation_result(before, after):
        return [bool(problems) for _, _, problems in rotation_verdict(old, new, before, after)]

    rotation_cases = [
        ("好的输入", fine_before, fine_after, [False, False, False]),
        ("之前就多了一个签名者", dict(fine_before, signers=[old, new]), fine_after, [True, False, False]),
        ("之前没读到签名", dict(fine_before, signers=[]), fine_after, [True, False, False]),
        ("之后只有新签名者", fine_before, dict(fine_after, signers=[new]), [False, True, False]),
        ("之后只有旧签名者", fine_before, dict(fine_after, signers=[old]), [False, True, False]),
        ("之后没有重新刷新", fine_before, dict(fine_after, snapshots=1), [False, True, False]),
        ("报了 R04", fine_before, dict(fine_after, rules=["R04", "R17"]), [False, False, True]),
    ]
    for name, before, after, expected in rotation_cases:
        if rotation_result(before, after) != expected:
            failures.append("轮换判定 - %s: 得到 %s，应该是 %s" % (name, rotation_result(before, after), expected))

    # 真机上开始前看屏幕。
    screen_cases = [
        ("亮着、没锁", "  mWakefulness=Awake\n  mUserActivityTimeoutOverrideFromWindowManager=-1\n", False),
        ("亮着、没有那一行", "  mWakefulness=Awake\n", False),
        ("熄着", "  mWakefulness=Dozing\n  mUserActivityTimeoutOverrideFromWindowManager=8000\n", True),
        ("睡着", "  mWakefulness=Asleep\n", True),
        ("亮着、在锁屏上", "  mWakefulness=Awake\n  mUserActivityTimeoutOverrideFromWindowManager=8000\n", True),
        ("读不到", "", True),
    ]
    for name, text_in, want_bad in screen_cases:
        if (screen_problem(text_in) is not None) != want_bad:
            failures.append("屏幕 %s: 判成了 %s" % (name, screen_problem(text_in)))
        # scripts/smoke 用的是这个子命令的退出码: 屏幕不行时必须不是 0。
        with contextlib.redirect_stdout(io.StringIO()):
            code = screen(text_in)
        if (code != 0) != want_bad:
            failures.append("屏幕 %s: screen 子命令的退出码是 %s" % (name, code))

    # 接线: 真机的流程里，发"主屏幕"键之前要看屏幕；熄着或锁着就不发。
    class FakeDevice:
        def __init__(self, power_text):
            self.power_text = power_text
            self.calls = []
            self.report_time = 0

        def shell(self, *args):
            self.calls.append(args)
            if args[:2] == ("dumpsys", "power"):
                return self.power_text
            return ""

        def last_selfcheck_time(self):
            return 0

        def selfcheck(self, newer_than):
            self.report_time += 1
            return {"time": newer_than + self.report_time}

        def run_job(self):
            return 0.1, ["ran"]

    home = ("input", "keyevent", "KEYCODE_HOME")
    awake = "  mWakefulness=Awake\n  mUserActivityTimeoutOverrideFromWindowManager=-1\n"
    asleep = "  mWakefulness=Dozing\n"
    wiring_cases = [
        ("真机、屏幕熄着: 不发键，流程算失败", True, asleep, False, 1),
        ("真机、屏幕亮着没锁: 发键", True, awake, True, 0),
        ("模拟器（不要求看屏幕）、屏幕熄着: 照样发键", False, asleep, True, 0),
    ]
    for name, require_awake, power_text, want_home, want_code in wiring_cases:
        fake = FakeDevice(power_text)
        with tempfile.TemporaryDirectory() as out, contextlib.redirect_stdout(io.StringIO()):
            fake_args = argparse.Namespace(out=out, package=package, home_only=True, require_awake=require_awake, background_wait=0)
            code = run(fake_args, fake)
        if (home in fake.calls) != want_home or code != want_code:
            failures.append("接线 %s: 发了键=%s，退出码 %s" % (name, home in fake.calls, code))
    # PF-07: 读 dumpsys meminfo 的输出。
    memory_cases = [
        ("新格式", " App Summary\n           TOTAL PSS:    98765            TOTAL RSS:   200000\n", 98765, False),
        ("旧格式", "                   Pss  Private\n         TOTAL   120000    90000\n", 120000, False),
        ("超了", "           TOTAL PSS:   153601            TOTAL RSS:   200000\n", 153601, True),
        ("没在运行", "No process found for: com.example.app\n", None, True),
    ]
    for name, text_in, want_kb, want_bad in memory_cases:
        kb, problems = meminfo_verdict(text_in)
        if kb != want_kb or bool(problems) != want_bad:
            failures.append("内存 %s: 读到 %s、问题 %s" % (name, kb, problems))
    for failure in failures:
        print("自测失败: " + failure)
    bad_inputs = len(cases) + len(rotation_cases) - 1 + sum(1 for case in screen_cases if case[2]) + 1
    print("冒烟判定自测: %s（%d 种坏输入）" % ("通过" if not failures else "失败", bad_inputs))
    return 1 if failures else 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["run", "judge", "selftest", "signers", "rotation", "meminfo", "screen"])
    parser.add_argument("--home-only", action="store_true", help="切后台时只回桌面，不先打开系统设置（真机上用）")
    parser.add_argument("--require-awake", action="store_true", help="发主屏幕键之前先看屏幕是不是亮着、没锁（真机上用）")
    parser.add_argument("--background-wait", type=int, default=BACKGROUND_WAIT_SECONDS, help="切到后台以后等多少秒再查（默认 300，只有自测会改）")
    parser.add_argument("--perf", action="store_true", help="判 PF-05、PF-06（只有真机上的数字算数）")
    parser.add_argument("--old")
    parser.add_argument("--new")
    parser.add_argument("--before")
    parser.add_argument("--after")
    parser.add_argument("--adb")
    parser.add_argument("--serial")
    parser.add_argument("--package")
    parser.add_argument("--out")
    args = parser.parse_args()
    if args.command == "selftest":
        return selftest()
    if args.command == "meminfo":
        return meminfo()
    if args.command == "screen":
        return screen()
    if args.command == "run":
        return run(args)
    if args.command == "signers":
        return signers(args)
    if args.command == "rotation":
        return rotation(args)
    return judge(args)


if __name__ == "__main__":
    sys.exit(main())
