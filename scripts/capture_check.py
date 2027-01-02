#!/usr/bin/env python3
"""抓包的端到端检查（CC-01 到 CC-17）: 在模拟器上真的抓一次，核对库里记下来的东西，和转发事后闲不闲得下来。

由 scripts/capture-check 调用，不直接运行（它负责核对模拟器、构建、安装和卸载）。

  capture_check.py run   --adb <scripts/adb> --serial <序列号> --app <包名> --probe <探针包名> --out <目录>
      在模拟器上走六个场景，把取回的东西存进 <目录>。
  capture_check.py judge --app <包名> --probe <探针包名> --out <目录>
      按 <目录> 里的文件逐项判定，打印结果，把数字写进 <目录>/summary.json。有一项不过就以 1 退出。
  capture_check.py selftest
      用编出来的输入检查判定逻辑本身: 好的输入全过，每种坏的输入都能判出来。
  capture_check.py cpu   --adb <scripts/adb> --serial <序列号> --app <包名> [--seconds <秒>]
      量一段时间里本 App 每个线程用了多少处理器时间，打印成表。查"哪个线程在空转"时用；App 要已经装着、在跑。

六个场景:
  s1  抓全部应用，手动停止。中途再发一次"开始"（应该不理）。
  s2  只抓选中的应用（探针 App），用很短的时长，等它到时间自己停。中途取一次数据库（记录应该已经写进去了）。
  s3  先让探针 App 连上它自己的 VPN，再让本 App 开始抓包（应该拒绝）。
  s4  本 App 正在抓的时候，探针 App 连上它自己的 VPN（系统会把本 App 的 VPN 收回）: 这次抓包应该正常收尾。
  s5  本 App 正在抓的时候，把它的进程结束掉；再打开本 App: 那次没结束的会话应该被补上结束时间。
  s6  抓全部应用、不限时。先量一段没有流量时本 App 用的处理器时间；再让探针 App 把连接弄坏在代理"不等事件"的时候
      （发完就半关、远端不关、然后复位；往外连不通、然后复位），各量一段之后的处理器时间，看代理那边的套接字收掉没有；
      最后做一次"发完请求就半关、过十几秒才开始读"的下载: 远端发完、关了，应用还没读，这时量一段处理器时间，读完以后核对字节数。
      这几条连接的另一头也是探针 App 自己（见 probe/ 里的 SocketProbe）。

流量来自两个不同的 UID: 探针 App（解析一次域名，发一个 HTTPS 的 HEAD）和模拟器的 shell（用 nc 发一个明文的 HTTP 请求）。
真正往外连的只有 github.com 一个主机。s6 的连接不出模拟器。

判定标准见 docs/TESTING.md 的"抓包的端到端检查"。
"""
import argparse
import copy
import json
import os
import re
import secrets
import sqlite3
import subprocess
import sys
import time

ACTIVITY = "io.github.handsomevictor.accessmonitor.MainActivity"
SERVICE = "io.github.handsomevictor.accessmonitor.capture.CaptureVpnService"
ACTION_START = "io.github.handsomevictor.accessmonitor.capture.START"
ACTION_STOP = "io.github.handsomevictor.accessmonitor.capture.STOP"
# 本 App 给 VPN 网卡配的地址（探针 App 的 VPN 用的是同一个）。用它判断现在有没有这样一个 VPN 连着。
TUN_ADDRESS = "10.215.173.1"
HOST = "github.com"
SHELL_UID = 2000
# 库里"归属不明"的写法。
UNKNOWN_UID = -1
# 域名查询用的端口: 明文的 53，加密的 853。
DNS_PORTS = (53, 853)
# 前台服务类型 systemExempted 在 dumpsys 里的写法。
FGS_TYPE = "types=0x00000400"
ALL_SCOPE = "*"
# s2 的时长。要够长: 这段时间里要等 VPN 连上、跑两个客户端、再等记录写进库。
AUTO_STOP_MS = 30_000
# 到时间以后，收尾（停转发、写完最后一批、写上结束时间）最多再用这么久。
AUTO_STOP_SLACK_MS = 8_000
VPN_UP_LIMIT_SECONDS = 15
STOP_LIMIT_SECONDS = 10
# 记录攒 5 秒写一次。客户端跑完以后等这么久再取数据库，中途那一批一定已经写了。
FLUSH_WAIT_SECONDS = 9
# 模拟器里代表电脑本机的地址，和把本 App 发往它某个端口的连接改送到模拟器回环地址的规则（见 Device.forward_to_probe）。
HOST_ALIAS = "10.0.2.2"
FORWARD_RULE = "-p tcp -m owner --uid-owner %d -d " + HOST_ALIAS + " --dport %d -j DNAT --to-destination 127.0.0.1:%d"
# s6: 探针 App 的"远端"在模拟器的回环地址上听的端口，和一个没有加转发规则、所以连不通的端口。
REMOTE_PORT = 38765
DEAD_PORT = 38766
# s6: 开始以后等这么久再量，让建 VPN 引出的那一阵连接先过去。
SETTLE_SECONDS = 6
# s6: 每一段量这么久。
CPU_WINDOW_SECONDS = 20
# s6: 探针开了连接以后拿这么久再把它复位。拿到一半的时候看一眼代理那边有没有这条连接。
BREAK_AFTER_SECONDS = 6
# s6: 一段里，抓包的几个线程（名字以 capture- 开头）加起来最多用这么多处理器时间；整个进程最多用这么多。
# 闲着的时候量到的是 0 到几十毫秒；有一个线程空转时它自己就是这一段的全部时间（2 万毫秒上下）。
CAPTURE_CPU_LIMIT_MS = 500
PROCESS_CPU_LIMIT_MS = 2_000
CAPTURE_THREAD_PREFIX = "capture-"
# s6: "半关以后晚读"的下载: 这么多字节，发完请求以后等 LAZY_HOLD_SECONDS 才开始读。
# 要的是这样一个状态: 应用那一头的缓冲装不下全部（代理手里有没写完的，所以暂停读往外的那一头），
# 而剩下的又不多，远端发得完、关得掉（剩下的停在往外那一头的接收缓冲里）。这时往外的那一头两个方向都结束了，代理却没在等它的事件。
# 在本项目的模拟器上，1.5 到 2 MB 都是这个状态；1 MB 以下应用那一头全装下了，2.5 MB 以上远端发不完。
LAZY_BYTES = 1792 * 1024
LAZY_HOLD_SECONDS = 14
# 探针启动以后等这么久，数据就停住了；然后量这么久。量完时探针还没开始读。
LAZY_SETTLE_SECONDS = 3
LAZY_WINDOW_SECONDS = 5
FLOW_COLUMNS = [
    "id", "sessionId", "uid", "packageName", "proto", "dstIp", "dstPort", "host", "hostSource",
    "bytesUp", "bytesDown", "firstSeen", "lastSeen", "count",
]


# ---------------------------------------------------------------- 在模拟器上走流程

class Device:
    def __init__(self, adb, serial, app, probe):
        self.base = [adb, "-s", serial]
        self.app = app
        self.probe = probe

    def shell(self, command):
        done = subprocess.run(self.base + ["shell", command], capture_output=True, text=True)
        return (done.stdout + done.stderr).replace("\r", "")

    def vpn_up(self):
        return ("inet %s/" % TUN_ADDRESS) in self.shell("ip -o addr show")

    def wait_vpn(self, want_up, limit):
        """等 VPN 网卡出现（或者消失）。返回等了几秒；等不到返回 None。"""
        start = time.monotonic()
        while time.monotonic() - start < limit:
            if self.vpn_up() == want_up:
                return round(time.monotonic() - start, 1)
            time.sleep(0.5)
        return None

    def vpn_owners(self):
        """现在连着的 VPN 是哪些包的（系统自己的说法）。"""
        return sorted(set(re.findall(r"VPN:([\w.]+)", self.shell("dumpsys connectivity"))))

    def services(self):
        return self.shell("dumpsys activity services " + self.app)

    def start_capture(self, scope, test_ms=None, minutes=10):
        """像用户那样: 本 App 的页面在前台的时候启动抓包的服务。minutes 是 0 时不限时。

        服务不导出，所以用模拟器的 root 启动它（真机上没有这条路）。测试用的短时长参数也只能从这里进来。
        """
        self.shell("am start -n %s/%s" % (self.app, ACTIVITY))
        time.sleep(2)
        extra = " --el testDurationMs %d" % test_ms if test_ms else ""
        return self.shell("su 0 am startservice -n %s/%s -a %s --es scope '%s' --ei minutes %d%s"
                          % (self.app, SERVICE, ACTION_START, scope, minutes, extra))

    def stop_capture(self):
        return self.shell("su 0 am startservice -n %s/%s -a %s" % (self.app, SERVICE, ACTION_STOP))

    def read_probe_file(self, name):
        done = subprocess.run(self.base + ["exec-out", "run-as", self.probe, "cat", name], capture_output=True)
        text = done.stdout.decode("utf-8", "replace").strip()
        if text.startswith("{") and text.endswith("}"):
            try:
                return json.loads(text)
            except ValueError:
                return None
        return None

    def wait_probe_file(self, label, limit):
        start = time.monotonic()
        while time.monotonic() - start < limit:
            result = self.read_probe_file("files/probe-%s.json" % label)
            if result is not None:
                return result
            time.sleep(1)
        return None

    def probe_client(self, label):
        """探针 App 当一次客户端: 解析域名，发一个 HTTPS 的 HEAD。返回它写的结果。"""
        self.shell("am force-stop " + self.probe)
        self.shell("am start -n %s/.ProbeActivity --ez client true --es label %s" % (self.probe, label))
        return self.wait_probe_file(label, 40)

    def shell_http(self, marker):
        """模拟器的 shell（UID 2000）发一个明文的 HTTP 请求。请求里带一个记号，之后查它有没有被存下来。"""
        request = "HEAD / HTTP/1.0\\r\\nHost: %s\\r\\nX-Capture-Check: %s\\r\\n\\r\\n" % (HOST, marker)
        return self.shell("printf '%s' | timeout 12 nc -w 8 %s 80 | head -n 1; echo exit=$?" % (request, HOST))

    def probe_vpn(self, label, hold):
        """让探针 App 连上它自己的 VPN（只有它自己的流量进去），留 hold 秒。"""
        self.shell("appops set %s ACTIVATE_VPN allow" % self.probe)
        self.shell("am force-stop " + self.probe)
        self.shell("am start -n %s/.ProbeActivity --es vpn only-self --es dns system --es label %s --ei hold %d"
                   % (self.probe, label, hold))

    def probe_socket(self, label, mode, port, limit=40, **extras):
        """探针 App 做一次套接字动作（见 probe/ 里的 SocketProbe）。返回它写的结果；等不到返回 None。

        extras: end（字符串）、ask（字符串）、hold（秒）、count（个数）、bytes（字节数）。
        """
        self.shell("am force-stop " + self.probe)
        words = ["--es socket %s" % mode, "--ei port %d" % port, "--es label %s" % label]
        for name, flag in (("end", "--es"), ("ask", "--es"), ("hold", "--ei"), ("count", "--ei"), ("bytes", "--el")):
            if name in extras:
                words.append("%s %s %s" % (flag, name, extras[name]))
        self.shell("am start -n %s/.ProbeActivity %s" % (self.probe, " ".join(words)))
        return self.wait_probe_file(label, limit)

    def forward_to_probe(self, port):
        """让代理往 10.0.2.2:<port> 的连接到得了探针 App 在回环地址上开的"远端"（见 probe/ 里的 SocketProbe）。返回做成了没有。

        为什么绕这一下: 探针这一头连的必须是一个不在本机的地址，连接才会进 VPN；而远端要放在模拟器里面，
        它什么时候不关、什么时候复位才说了算，也没有一个字节离开模拟器。10.0.2.2 是模拟器里代表电脑本机的地址，
        本 App 自己连不到它: 它在模拟器那张网自己的网段里，目标系统不让没有"本地网络"权限的应用往这个网段发包
        （代理往外的连接一直停在"正在连"）。所以用模拟器的 root 加一条规则，把本 App 自己（按 UID）发往 10.0.2.2
        这个端口的连接改送到模拟器的回环地址。规则只管本 App 的 UID: 探针发往这个地址的连接照常进 VPN，由代理转发。
        没有加规则的端口照旧发不出去，正好拿来做"往外连不通"的场景。
        """
        uid = self.app_uid()
        if uid is None:
            return False
        return "rc=0" in self.shell("su 0 iptables -t nat -A OUTPUT %s; echo rc=$?" % (FORWARD_RULE % (uid, port, port)))

    def unforward(self, port):
        uid = self.app_uid()
        if uid is not None:
            self.shell("su 0 iptables -t nat -D OUTPUT %s" % (FORWARD_RULE % (uid, port, port)))

    def app_uid(self):
        """本 App 的 UID。没有装返回 None。"""
        found = re.search(r"uid:(\d+)", self.shell("cmd package list packages -U " + self.app))
        return int(found.group(1)) if found else None

    def pid(self):
        """本 App 的进程号。进程不在返回 None。"""
        text = self.shell("pidof " + self.app).strip()
        return text if text.isdigit() else None

    def cpu(self):
        """本 App 的进程里每个线程到现在用掉的处理器时间（见 parse_thread_stats）。进程不在返回 None。

        读的是 /proc/<进程号>/task/<线程号>/stat，要用模拟器的 root。
        """
        pid = self.pid()
        if pid is None:
            return None
        return parse_thread_stats(self.shell("su 0 sh -c 'cat /proc/%s/task/*/stat'" % pid))

    def cpu_window(self, seconds):
        """接下来 seconds 秒里本 App 每个线程用了多少处理器时间（见 cpu_delta）。"""
        before = self.cpu()
        time.sleep(seconds)
        return cpu_delta(before, self.cpu())

    def connections(self):
        """本 App 现在有几个连着 10.0.2.2 的 TCP 套接字。

        s6 里探针 App 的每条连接，代理那边占两个这样的套接字: 应用那一头（对端是"远端的地址 + 应用的源端口"）和往外的那一头。
        """
        uid = self.app_uid()
        if uid is None:
            return None
        return count_tcp_sockets(self.shell("su 0 ss -tane"), uid, HOST_ALIAS)

    def pull_db(self, folder):
        os.makedirs(folder, exist_ok=True)
        for suffix in ("", "-wal", "-shm"):
            done = subprocess.run(self.base + ["exec-out", "run-as", self.app, "cat", "databases/monitor.db" + suffix],
                                  capture_output=True)
            with open(os.path.join(folder, "monitor.db" + suffix), "wb") as handle:
                handle.write(done.stdout)


# /proc/<进程号>/task/<线程号>/stat 的一行: 线程号、括号里的线程名、状态，然后是一串数字。线程名里可以有空格和括号。
STAT_LINE = re.compile(r"^(\d+) \((.*)\) \S (.*)$")
# 状态后面第 11、12 个数是用户态和内核态用掉的时间，单位是 1/100 秒（这个单位在 Linux 上是固定的）。
STAT_USER_INDEX = 10
STAT_KERNEL_INDEX = 11
TICK_MS = 10


def parse_thread_stats(text):
    """把一串 stat 行读成 {线程号: (线程名, 用户态毫秒, 内核态毫秒)}。读不懂的行跳过（线程刚好退出时会有报错的行）。"""
    threads = {}
    for line in text.splitlines():
        match = STAT_LINE.match(line.strip())
        if match is None:
            continue
        numbers = match.group(3).split()
        if len(numbers) <= STAT_KERNEL_INDEX:
            continue
        try:
            user, kernel = int(numbers[STAT_USER_INDEX]), int(numbers[STAT_KERNEL_INDEX])
        except ValueError:
            continue
        threads[int(match.group(1))] = (match.group(2), user * TICK_MS, kernel * TICK_MS)
    return threads


def count_tcp_sockets(text, uid, peer):
    """`ss -tane` 的输出里，属于 uid、有一头是 peer 这个地址的 TCP 套接字有几个。"""
    owner = re.compile(r"\buid:%d\b" % uid)
    address = re.compile(r"(^|[\s\[:])%s\]?:\d+\b" % re.escape(peer))
    return sum(1 for line in text.splitlines() if owner.search(line) and address.search(line))


def cpu_delta(before, after):
    """两次 Device.cpu() 之间每个线程多用了多少处理器时间。

    返回 {"userMs", "kernelMs", "totalMs", "threads": [{"thread", "userMs", "kernelMs"}]}；同名的线程加在一起，
    没有多用的不列，用得多的排前面。有一次没读到（进程不在）返回 None。
    """
    if not before or not after:
        return None
    by_name = {}
    for tid, (name, user, kernel) in after.items():
        old = before.get(tid)
        # 这段时间里新起的线程，用掉的全算在这段时间里。
        spent_user = user - (old[1] if old else 0)
        spent_kernel = kernel - (old[2] if old else 0)
        if spent_user > 0 or spent_kernel > 0:
            total = by_name.setdefault(name, [0, 0])
            total[0] += spent_user
            total[1] += spent_kernel
    threads = [{"thread": name, "userMs": spent[0], "kernelMs": spent[1]} for name, spent in by_name.items()]
    threads.sort(key=lambda row: -(row["userMs"] + row["kernelMs"]))
    user = sum(row["userMs"] for row in threads)
    kernel = sum(row["kernelMs"] for row in threads)
    return {"userMs": user, "kernelMs": kernel, "totalMs": user + kernel, "threads": threads}


def cpu_table(delta):
    """把 cpu_delta 的结果排成几行字。"""
    if delta is None:
        return "（没有读到: 进程不在）"
    lines = ["%-18s %10s %10s" % ("线程", "用户态 ms", "内核态 ms")]
    for row in delta["threads"]:
        lines.append("%-20s %10d %10d" % (row["thread"], row["userMs"], row["kernelMs"]))
    lines.append("%-20s %10d %10d" % ("合计", delta["userMs"], delta["kernelMs"]))
    return "\n".join(lines)


def wait_for(condition, limit):
    """等一个条件成立。返回等了几秒；等不到返回 None。"""
    start = time.monotonic()
    while time.monotonic() - start < limit:
        if condition():
            return round(time.monotonic() - start, 1)
        time.sleep(0.5)
    return None


def save(folder, name, content):
    os.makedirs(folder, exist_ok=True)
    with open(os.path.join(folder, name), "w", encoding="utf-8") as handle:
        handle.write(content if isinstance(content, str) else json.dumps(content, ensure_ascii=False, indent=2))


def clients(device, folder, label, marker):
    """跑两个客户端，把它们各自看到的结果存下来。"""
    probe = device.probe_client(label)
    save(folder, "probe.json", probe if probe is not None else {})
    save(folder, "shell.txt", device.shell_http(marker))


def broken_connection(device, folder, label, mode, port):
    """s6: 让探针 App 开一条连接、拿一会儿、再把它复位，然后量一段本 App 用的处理器时间。

    返回 {"held": 探针还拿着时代理那边的套接字数, "probe": 探针的结果, "cpu": 之后这一段的处理器时间, "left": 这一段之后还剩的套接字数}。
    """
    device.probe_socket(label, mode, port, limit=0, end="reset", hold=BREAK_AFTER_SECONDS)
    time.sleep(BREAK_AFTER_SECONDS / 2)
    held = device.connections()
    probe = device.wait_probe_file(label, 30)
    save(folder, "probe-%s.json" % label, probe if probe is not None else {})
    cpu = device.cpu_window(CPU_WINDOW_SECONDS)
    return {"held": held, "probe": probe, "cpu": cpu, "left": device.connections()}


def run_quiet(device, folder):
    """s6: 转发事后闲不闲得下来。"""
    measured = {"forwarded": device.forward_to_probe(REMOTE_PORT)}
    try:
        save(folder, "start.txt", device.start_capture(ALL_SCOPE, minutes=0))
        timings = {"upSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
        time.sleep(SETTLE_SECONDS)
        measured["idle"] = {"cpu": device.cpu_window(CPU_WINDOW_SECONDS)}
        # 发完就半关，远端不关，然后复位: 坏在"应用那一头读到头了，什么都不等"的时候。
        measured["half"] = broken_connection(device, folder, "s6-half", "half-close", REMOTE_PORT)
        # 往外连不通，然后复位: 坏在"往外还没连通，应用那一头还不读"的时候。
        measured["dead"] = broken_connection(device, folder, "s6-dead", "connect", DEAD_PORT)
        # 发完请求就半关，过十几秒才开始读: 远端发完、关了，数据还有一部分堵在代理这里（见 LAZY_BYTES）。
        # 这时代理不能空转，也不能把连接关掉: 应用一读，剩下的要接着送完。
        device.probe_socket("s6-lazy", "download", REMOTE_PORT, limit=0, bytes=LAZY_BYTES, hold=LAZY_HOLD_SECONDS)
        time.sleep(LAZY_SETTLE_SECONDS)
        held = device.connections()
        cpu = device.cpu_window(LAZY_WINDOW_SECONDS)
        lazy = device.wait_probe_file("s6-lazy", 40)
        save(folder, "probe-lazy.json", lazy if lazy is not None else {})
        time.sleep(2)
        measured["lazy"] = {"held": held, "cpu": cpu, "probe": lazy, "left": device.connections()}
        save(folder, "stop.txt", device.stop_capture())
        timings["stopSeconds"] = device.wait_vpn(False, STOP_LIMIT_SECONDS + 5)
        time.sleep(2)
        device.pull_db(os.path.join(folder, "db"))
        save(folder, "measured.json", measured)
        save(folder, "timings.json", timings)
    finally:
        device.unforward(REMOTE_PORT)


def run(args):
    device = Device(args.adb, args.serial, args.app, args.probe)
    marker = "capture-check-" + secrets.token_hex(8)
    save(args.out, "marker.txt", marker)
    # 预先同意本 App 建 VPN（代替点系统的对话框）。只在模拟器上这样做；卸载以后这个同意也跟着没了。
    device.shell("appops set %s ACTIVATE_VPN allow" % args.app)
    if device.wait_vpn(False, 20) is None:
        print("停下: 模拟器上还有一个用着 %s 的 VPN 没有断开。" % TUN_ADDRESS)
        return 1

    # ---- s1: 全部应用，手动停止
    folder = os.path.join(args.out, "s1")
    print("s1: 抓全部应用，手动停止...")
    save(folder, "start.txt", device.start_capture(ALL_SCOPE))
    timings = {"upSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
    # 网卡出现以后，系统还要一点时间把路由规则装好。
    time.sleep(2)
    save(folder, "running-services.txt", device.services())
    save(folder, "running-vpn.json", device.vpn_owners())
    # 正在抓的时候再来一次"开始": 应该不理。
    save(folder, "second-start.txt", device.start_capture(ALL_SCOPE))
    time.sleep(1)
    save(folder, "second-services.txt", device.services())
    clients(device, folder, "s1", marker)
    time.sleep(1)
    save(folder, "stop.txt", device.stop_capture())
    timings["stopSeconds"] = device.wait_vpn(False, STOP_LIMIT_SECONDS + 5)
    time.sleep(2)
    save(folder, "after-ip.txt", device.shell("ip -o addr show"))
    save(folder, "after-services.txt", device.services())
    save(folder, "after-vpn.json", device.vpn_owners())
    save(folder, "timings.json", timings)
    device.pull_db(os.path.join(folder, "db"))

    # ---- s2: 只抓探针 App，到时间自己停
    folder = os.path.join(args.out, "s2")
    print("s2: 只抓选中的应用，%d 秒后自动停止..." % (AUTO_STOP_MS // 1000))
    began = time.monotonic()
    save(folder, "start.txt", device.start_capture(args.probe, AUTO_STOP_MS))
    timings = {"upSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
    time.sleep(2)
    save(folder, "running-services.txt", device.services())
    save(folder, "running-vpn.json", device.vpn_owners())
    clients(device, folder, "s2", marker)
    # 等记录攒够一小段写进库，趁抓包还在进行取一次数据库。
    time.sleep(FLUSH_WAIT_SECONDS)
    timings["midPullStillUp"] = device.vpn_up()
    device.pull_db(os.path.join(folder, "db-mid"))
    # 不发"停止"，等它自己停。
    left = AUTO_STOP_MS / 1000 + AUTO_STOP_SLACK_MS / 1000 + 10 - (time.monotonic() - began)
    timings["goneSeconds"] = device.wait_vpn(False, max(left, 5))
    timings["sinceStartSeconds"] = round(time.monotonic() - began, 1)
    time.sleep(2)
    save(folder, "after-ip.txt", device.shell("ip -o addr show"))
    save(folder, "after-services.txt", device.services())
    save(folder, "after-vpn.json", device.vpn_owners())
    save(folder, "timings.json", timings)
    device.pull_db(os.path.join(folder, "db"))

    # ---- s3: 别的 VPN 连着时拒绝开始
    folder = os.path.join(args.out, "s3")
    print("s3: 另一个 VPN 连着的时候开始抓包（应该拒绝）...")
    device.probe_vpn("s3", hold=15)
    timings = {"probeVpnUpSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
    save(folder, "before-vpn.json", device.vpn_owners())
    save(folder, "start.txt", device.start_capture(ALL_SCOPE))
    time.sleep(4)
    save(folder, "after-vpn.json", device.vpn_owners())
    save(folder, "after-services.txt", device.services())
    device.pull_db(os.path.join(folder, "db"))
    # 等探针自己做完、断开它的 VPN，不留东西在后面。
    result = device.wait_probe_file("s3", 120)
    save(folder, "probe-vpn.json", result if result is not None else {})
    timings["probeVpnGoneSeconds"] = device.wait_vpn(False, 20)
    save(folder, "timings.json", timings)

    # ---- s4: 正在抓的时候 VPN 被系统收回
    folder = os.path.join(args.out, "s4")
    print("s4: 正在抓的时候另一个 VPN 连上（本 App 的 VPN 被收回）...")
    save(folder, "start.txt", device.start_capture(ALL_SCOPE))
    timings = {"upSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
    time.sleep(2)
    save(folder, "running-vpn.json", device.vpn_owners())
    # 探针 App 是预先同意过的: 它一请求建 VPN，系统就把现在这个收回。
    device.probe_vpn("s4", hold=3)
    timings["takenOverSeconds"] = wait_for(lambda: device.vpn_owners() == [args.probe], 20)
    time.sleep(3)
    save(folder, "after-vpn.json", device.vpn_owners())
    save(folder, "after-services.txt", device.services())
    device.pull_db(os.path.join(folder, "db"))
    result = device.wait_probe_file("s4", 120)
    save(folder, "probe-vpn.json", result if result is not None else {})
    timings["probeVpnGoneSeconds"] = device.wait_vpn(False, 20)
    save(folder, "timings.json", timings)

    # ---- s5: 正在抓的时候进程被结束，下次打开时给那次会话收尾
    folder = os.path.join(args.out, "s5")
    print("s5: 正在抓的时候结束本 App 的进程，再打开...")
    save(folder, "start.txt", device.start_capture(ALL_SCOPE))
    timings = {"upSeconds": device.wait_vpn(True, VPN_UP_LIMIT_SECONDS)}
    time.sleep(2)
    probe = device.probe_client("s5")
    save(folder, "probe.json", probe if probe is not None else {})
    time.sleep(FLUSH_WAIT_SECONDS)
    timings["killedWhileUp"] = device.vpn_up()
    device.shell("am force-stop " + args.app)
    timings["goneSeconds"] = device.wait_vpn(False, STOP_LIMIT_SECONDS + 5)
    device.pull_db(os.path.join(folder, "db-killed"))
    # 再打开本 App: 启动时它给没结束的会话补上结束时间。
    device.shell("am start -n %s/%s" % (args.app, ACTIVITY))
    time.sleep(5)
    save(folder, "after-services.txt", device.services())
    save(folder, "after-vpn.json", device.vpn_owners())
    device.pull_db(os.path.join(folder, "db"))
    save(folder, "timings.json", timings)

    # ---- s6: 连接坏在代理"不等事件"的时候，转发事后要闲得下来
    print("s6: 没有流量、连接被弄坏以后，各量 %d 秒本 App 用的处理器时间；再做一次半关以后晚读的下载..." % CPU_WINDOW_SECONDS)
    run_quiet(device, os.path.join(args.out, "s6"))
    device.shell("am force-stop " + args.probe)
    device.shell("am force-stop " + args.app)
    return 0


# ---------------------------------------------------------------- 把取回的文件读成"事实"

def read_text(folder, name):
    path = os.path.join(folder, name)
    if not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def read_json(folder, name):
    text = read_text(folder, name)
    if text is None:
        return None
    try:
        return json.loads(text)
    except ValueError:
        return None


def read_db(folder, marker):
    """读取回来的数据库。读不了返回 None。"""
    path = os.path.join(folder, "monitor.db")
    if not os.path.isfile(path) or os.path.getsize(path) == 0:
        return None
    raw = b""
    for suffix in ("", "-wal"):
        part = path + suffix
        if os.path.isfile(part):
            with open(part, "rb") as handle:
                raw += handle.read()
    try:
        db = sqlite3.connect(path)
        try:
            db.row_factory = sqlite3.Row
            sessions = [dict(row) for row in db.execute("SELECT id, startedAt, endedAt, scope FROM capture_session ORDER BY id")]
            flows = [dict(row) for row in db.execute("SELECT * FROM capture_flow ORDER BY id")]
            columns = [row[1] for row in db.execute("PRAGMA table_info(capture_flow)")]
            tables = sorted(row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type = 'table' AND name LIKE 'capture%'"))
        finally:
            db.close()
    except sqlite3.Error:
        return None
    return {
        "sessions": sessions,
        "flows": flows,
        "columns": columns,
        "tables": tables,
        "markerInDb": marker.encode("ascii") in raw,
        # 用来确认"在库文件里找一段字"这个办法是管用的: 域名是明文存的，应该找得到。
        "hostInDb": HOST.encode("ascii") in raw,
    }


def load(out):
    """把 <目录> 里的文件读成一个字典。缺了的是 None。"""
    marker = (read_text(out, "marker.txt") or "").strip()
    facts = {"marker": marker}
    for name in ("s1", "s2"):
        folder = os.path.join(out, name)
        facts[name] = {
            "start": read_text(folder, "start.txt"),
            "runningServices": read_text(folder, "running-services.txt"),
            "runningVpn": read_json(folder, "running-vpn.json"),
            "probe": read_json(folder, "probe.json"),
            "shell": read_text(folder, "shell.txt"),
            "afterIp": read_text(folder, "after-ip.txt"),
            "afterServices": read_text(folder, "after-services.txt"),
            "afterVpn": read_json(folder, "after-vpn.json"),
            "timings": read_json(folder, "timings.json"),
            "db": read_db(os.path.join(folder, "db"), marker),
        }
    facts["s1"]["secondServices"] = read_text(os.path.join(out, "s1"), "second-services.txt")
    facts["s2"]["dbMid"] = read_db(os.path.join(out, "s2", "db-mid"), marker)
    folder = os.path.join(out, "s3")
    facts["s3"] = {
        "beforeVpn": read_json(folder, "before-vpn.json"),
        "afterVpn": read_json(folder, "after-vpn.json"),
        "afterServices": read_text(folder, "after-services.txt"),
        "probeVpn": read_json(folder, "probe-vpn.json"),
        "timings": read_json(folder, "timings.json"),
        "db": read_db(os.path.join(folder, "db"), marker),
    }
    folder = os.path.join(out, "s4")
    facts["s4"] = {
        "runningVpn": read_json(folder, "running-vpn.json"),
        "afterVpn": read_json(folder, "after-vpn.json"),
        "afterServices": read_text(folder, "after-services.txt"),
        "probeVpn": read_json(folder, "probe-vpn.json"),
        "timings": read_json(folder, "timings.json"),
        "db": read_db(os.path.join(folder, "db"), marker),
    }
    folder = os.path.join(out, "s5")
    quiet = os.path.join(out, "s6")
    facts["s6"] = {
        "measured": read_json(quiet, "measured.json"),
        "timings": read_json(quiet, "timings.json"),
        "db": read_db(os.path.join(quiet, "db"), marker),
    }
    facts["s5"] = {
        "probe": read_json(folder, "probe.json"),
        "afterServices": read_text(folder, "after-services.txt"),
        "afterVpn": read_json(folder, "after-vpn.json"),
        "timings": read_json(folder, "timings.json"),
        "dbKilled": read_db(os.path.join(folder, "db-killed"), marker),
        "db": read_db(os.path.join(folder, "db"), marker),
    }
    return facts


# ---------------------------------------------------------------- 判定

def missing(scenario, *names):
    return ["%s 没有取到" % name for name in names if scenario.get(name) is None]


def session_of(db, index):
    sessions = (db or {}).get("sessions") or []
    return sessions[index] if len(sessions) > index else None


def flows_of(db, session):
    if db is None or session is None:
        return []
    return [flow for flow in db["flows"] if flow["sessionId"] == session["id"]]


def check_foreground(scenario, app):
    """CC-01: 抓包开始以后，VPN 连上了，是本 App 的；服务在前台，类型是 systemExempted。"""
    problems = missing(scenario, "runningServices", "runningVpn", "timings")
    if problems:
        return problems
    if scenario["timings"].get("upSeconds") is None:
        problems.append("%d 秒内 VPN 没有连上（启动命令的输出: %s）" % (VPN_UP_LIMIT_SECONDS, (scenario.get("start") or "").strip()))
    if scenario["runningVpn"] != [app]:
        problems.append("连着的 VPN 应该只有本 App 的，实际是 %s" % scenario["runningVpn"])
    services = scenario["runningServices"]
    if "isForeground=true" not in services:
        problems.append("抓包的服务不在前台")
    if FGS_TYPE not in services:
        problems.append("前台服务的类型不是 systemExempted（要有 %s）" % FGS_TYPE)
    return problems


def check_network(scenario):
    """CC-02: 抓包的时候网络照常通。"""
    problems = missing(scenario, "probe", "shell")
    if problems:
        return problems
    probe = scenario["probe"]
    if not probe.get("dns", {}).get("ok"):
        problems.append("探针 App 解析不了域名: %s" % probe.get("dns"))
    status = probe.get("https", {}).get("statusCode", -1)
    if not 200 <= status < 400:
        problems.append("探针 App 的 HTTPS 请求没有成功: %s" % probe.get("https"))
    shell = scenario["shell"]
    if "HTTP/1." not in shell or "exit=0" not in shell:
        problems.append("shell 的 HTTP 请求没有收到应答: %s" % shell.strip())
    return problems


def check_session(db, index, scope):
    """CC-03: 库里这次会话有开始和结束时间，范围对。"""
    if db is None:
        return ["数据库没有取到"]
    if len(db["sessions"]) != index + 1:
        return ["会话应该有 %d 个，实际 %d 个" % (index + 1, len(db["sessions"]))]
    session = db["sessions"][index]
    problems = []
    if session["scope"] != scope:
        problems.append("范围应该是 %s，实际是 %s" % (scope, session["scope"]))
    if not session["startedAt"]:
        problems.append("没有开始时间")
    if session["endedAt"] is None:
        problems.append("没有结束时间")
    elif session["endedAt"] < session["startedAt"]:
        problems.append("结束时间比开始时间早")
    return problems


def probe_flow(db, session, scenario, probe):
    uid = (scenario.get("probe") or {}).get("uid")
    for flow in flows_of(db, session):
        if flow["packageName"] == probe and flow["proto"] == "TCP" and flow["dstPort"] == 443:
            return flow, uid
    return None, uid


def check_probe_flow(db, index, scenario, probe):
    """CC-04: 探针 App 的那条连接记下来了: 包名、域名（从 TLS 握手里看到的）、上下行都有字节。"""
    if db is None:
        return ["数据库没有取到"]
    flow, uid = probe_flow(db, session_of(db, index), scenario, probe)
    if flow is None:
        return ["没有探针 App 到 443 端口的记录"]
    problems = []
    if uid is not None and flow["uid"] != uid:
        problems.append("UID 应该是 %s，实际是 %s" % (uid, flow["uid"]))
    if flow["host"] != HOST or flow["hostSource"] != "SNI":
        problems.append("域名应该是 %s（来源 SNI），实际是 %s（来源 %s）" % (HOST, flow["host"] or "空", flow["hostSource"]))
    if flow["bytesUp"] <= 0 or flow["bytesDown"] <= 0:
        problems.append("上下行字节应该都大于 0，实际 %s / %s" % (flow["bytesUp"], flow["bytesDown"]))
    if flow["count"] < 1:
        problems.append("次数应该至少是 1，实际 %s" % flow["count"])
    if flow["lastSeen"] < flow["firstSeen"]:
        problems.append("最后一次的时间比第一次早")
    return problems


def check_shell_flow_all(db, index):
    """CC-05（抓全部应用）: shell 的那条连接记下来了，归在 shell 的 UID 名下。"""
    if db is None:
        return ["数据库没有取到"]
    for flow in flows_of(db, session_of(db, index)):
        if flow["uid"] == SHELL_UID and flow["proto"] == "TCP" and flow["dstPort"] == 80:
            problems = []
            if flow["host"] != HOST or flow["hostSource"] != "HTTP_HOST":
                problems.append("域名应该是 %s（来源 HTTP_HOST），实际是 %s（来源 %s）" % (HOST, flow["host"] or "空", flow["hostSource"]))
            if flow["bytesUp"] <= 0 or flow["bytesDown"] <= 0:
                problems.append("上下行字节应该都大于 0，实际 %s / %s" % (flow["bytesUp"], flow["bytesDown"]))
            return problems
    return ["没有 shell（UID %d）到 80 端口的记录" % SHELL_UID]


def check_shell_flow_selected(db, index, scenario):
    """CC-05（只抓选中的应用）: 没选中的应用的连接一条都不记。

    例外是域名查询: 选中的应用的查询是系统的解析服务替它发的，这些连接也进 VPN，但系统不告诉本 App 它们是谁的
    （解析服务的 UID 不在这个 VPN 的范围里），所以记成归属不明。只认 53 和 853 两个端口上的归属不明。
    """
    if db is None:
        return ["数据库没有取到"]
    uid = (scenario.get("probe") or {}).get("uid")
    if uid is None:
        return ["不知道探针 App 的 UID"]
    flows = flows_of(db, session_of(db, index))
    others = sorted({flow["uid"] for flow in flows if flow["uid"] not in (uid, UNKNOWN_UID)})
    problems = ["记到了没选中的 UID: %s" % others] if others else []
    strays = sorted({flow["dstPort"] for flow in flows if flow["uid"] == UNKNOWN_UID and flow["dstPort"] not in DNS_PORTS})
    if strays:
        problems.append("归属不明的记录里有不是域名查询的端口: %s" % strays)
    return problems


def check_no_payload(db):
    """CC-06: 库里没有负载。"""
    if db is None:
        return ["数据库没有取到"]
    problems = []
    if db["markerInDb"]:
        problems.append("shell 的请求里的记号出现在数据库文件里")
    if not db["hostInDb"]:
        problems.append("在数据库文件里找不到域名（这个查法本身不管用了）")
    if db["columns"] != FLOW_COLUMNS:
        problems.append("capture_flow 的列变了: %s" % db["columns"])
    if db["tables"] != ["capture_flow", "capture_session"]:
        problems.append("抓包的表变了: %s" % db["tables"])
    return problems


def check_stopped(scenario, timing, limit):
    """CC-07: 停止以后，VPN 网卡没了，没有服务在跑。"""
    problems = missing(scenario, "afterIp", "afterServices", "afterVpn", "timings")
    if problems:
        return problems
    seconds = scenario["timings"].get(timing)
    if seconds is None:
        problems.append("VPN 网卡一直没有消失")
    elif limit is not None and seconds > limit:
        problems.append("停止用了 %s 秒，超过 %d 秒" % (seconds, limit))
    if ("inet %s/" % TUN_ADDRESS) in scenario["afterIp"]:
        problems.append("VPN 网卡还在")
    if scenario["afterVpn"]:
        problems.append("还有 VPN 连着: %s" % scenario["afterVpn"])
    services = scenario["afterServices"]
    if "isForeground=true" in services or "startRequested=true" in services:
        problems.append("抓包的服务还在跑")
    return problems


def check_auto_stop(db, index):
    """CC-08: 到时间自己停。从会话的开始到结束，不早于设的时长，也不晚太多。"""
    session = session_of(db, index)
    if session is None or session["endedAt"] is None:
        return ["没有结束了的会话"]
    lasted = session["endedAt"] - session["startedAt"]
    if lasted < AUTO_STOP_MS:
        return ["会话只持续了 %d 毫秒，不到设的 %d 毫秒" % (lasted, AUTO_STOP_MS)]
    if lasted > AUTO_STOP_MS + AUTO_STOP_SLACK_MS:
        return ["会话持续了 %d 毫秒，比设的 %d 毫秒晚了不止 %d 毫秒" % (lasted, AUTO_STOP_MS, AUTO_STOP_SLACK_MS)]
    return []


def check_refused(scenario, sessions_before, probe):
    """CC-09: 别的 VPN 连着的时候拒绝开始: 不开会话，服务不留着，那个 VPN 不受影响。"""
    problems = missing(scenario, "beforeVpn", "afterVpn", "afterServices", "probeVpn")
    if scenario.get("db") is None:
        problems.append("数据库没有取到")
    if problems:
        return problems
    if scenario["beforeVpn"] != [probe]:
        problems.append("开始之前连着的应该是探针 App 的 VPN，实际是 %s（这个场景没有测到东西）" % scenario["beforeVpn"])
    if scenario["afterVpn"] != [probe]:
        problems.append("开始之后连着的应该还是探针 App 的 VPN，实际是 %s" % scenario["afterVpn"])
    if len(scenario["db"]["sessions"]) != sessions_before:
        problems.append("会话应该还是 %d 个，实际 %d 个" % (sessions_before, len(scenario["db"]["sessions"])))
    services = scenario["afterServices"]
    if "isForeground=true" in services or "startRequested=true" in services:
        problems.append("抓包的服务在跑")
    result = scenario["probeVpn"]
    if result.get("status") != "ran" or result.get("stopReason") != "finished":
        problems.append("探针 App 的 VPN 没有正常做完: status=%s，stopReason=%s" % (result.get("status"), result.get("stopReason")))
    return problems


def check_second_start(scenario, app):
    """CC-10: 正在抓的时候又来一次"开始": 不理，还是原来那一次。"""
    problems = missing(scenario, "secondServices")
    if scenario.get("db") is None:
        problems.append("数据库没有取到")
    if problems:
        return problems
    if "isForeground=true" not in scenario["secondServices"]:
        problems.append("第二次开始以后，抓包的服务不在前台了")
    if len(scenario["db"]["sessions"]) != 1:
        problems.append("会话应该只有 1 个，实际 %d 个" % len(scenario["db"]["sessions"]))
    return problems


def check_mid_write(scenario, index, probe):
    """CC-11: 抓包进行中，记录已经写进库了（攒一小段就写，不是等到结束）。"""
    db = scenario.get("dbMid")
    if db is None:
        return ["中途的数据库没有取到"]
    problems = []
    if not (scenario.get("timings") or {}).get("midPullStillUp"):
        problems.append("取数据库的时候抓包已经停了（这一项没有测到东西）")
    session = session_of(db, index)
    if session is None:
        return problems + ["中途的库里没有这次会话"]
    if session["endedAt"] is not None:
        problems.append("中途的库里这次会话已经有结束时间了")
    flow, _ = probe_flow(db, session, scenario, probe)
    if flow is None:
        problems.append("中途的库里还没有探针 App 的记录")
    return problems


def check_revoked(scenario, index, app, probe):
    """CC-12: 正在抓的时候 VPN 被系统收回（另一个 VPN 连上了）: 这次抓包正常收尾，服务不留着。"""
    problems = missing(scenario, "runningVpn", "afterVpn", "afterServices", "timings")
    if scenario.get("db") is None:
        problems.append("数据库没有取到")
    if problems:
        return problems
    if scenario["runningVpn"] != [app]:
        problems.append("被收回之前连着的应该是本 App 的 VPN，实际是 %s（这个场景没有测到东西）" % scenario["runningVpn"])
    if scenario["timings"].get("takenOverSeconds") is None or scenario["afterVpn"] != [probe]:
        problems.append("探针 App 的 VPN 没有接上，实际连着的是 %s（这个场景没有测到东西）" % scenario["afterVpn"])
    services = scenario["afterServices"]
    if "isForeground=true" in services or "startRequested=true" in services:
        problems.append("抓包的服务还在跑")
    return problems + check_session(scenario["db"], index, ALL_SCOPE)


def check_killed(scenario, index, probe):
    """CC-13: 正在抓的时候进程被结束: 已经写进库的记录还在；下次打开时那次会话被补上结束时间。"""
    problems = missing(scenario, "timings", "afterVpn")
    killed, after = scenario.get("dbKilled"), scenario.get("db")
    if killed is None or after is None:
        problems.append("数据库没有取到")
    if problems:
        return problems
    if not scenario["timings"].get("killedWhileUp"):
        problems.append("结束进程的时候抓包已经停了（这个场景没有测到东西）")
    if scenario["timings"].get("goneSeconds") is None or scenario["afterVpn"]:
        problems.append("进程结束以后 VPN 还连着")
    session = session_of(killed, index)
    if session is None:
        return problems + ["进程结束以后库里没有这次会话"]
    if session["endedAt"] is not None:
        problems.append("进程被结束的那一刻会话就有结束时间了（这个场景没有测到东西）")
    flow, _ = probe_flow(killed, session, scenario, probe)
    if flow is None:
        problems.append("进程结束以后库里没有探针 App 的记录（中途写进去的那一批丢了）")
    problems += check_session(after, index, ALL_SCOPE)
    closed = session_of(after, index)
    if closed is not None and len(flows_of(after, closed)) != len(flows_of(killed, session)):
        problems.append("再打开以后这次会话的记录条数变了")
    return problems


def capture_ms(cpu):
    """一段处理器时间里，抓包的几个线程加起来用了多少毫秒。"""
    return sum(row["userMs"] + row["kernelMs"] for row in cpu["threads"] if row["thread"].startswith(CAPTURE_THREAD_PREFIX))


def busy(cpu, seconds=CPU_WINDOW_SECONDS):
    """量了 seconds 秒的一段处理器时间超没超。返回问题列表。"""
    if cpu is None:
        return ["处理器时间没有量到"]
    problems = []
    if capture_ms(cpu) > CAPTURE_CPU_LIMIT_MS:
        top = ["%s %d" % (row["thread"], row["userMs"] + row["kernelMs"]) for row in cpu["threads"][:3]]
        problems.append("%d 秒里抓包的线程用了 %d 毫秒处理器时间，超过 %d（用得最多的: %s）"
                        % (seconds, capture_ms(cpu), CAPTURE_CPU_LIMIT_MS, "，".join(top)))
    if cpu["totalMs"] > PROCESS_CPU_LIMIT_MS:
        problems.append("%d 秒里整个进程用了 %d 毫秒处理器时间，超过 %d" % (seconds, cpu["totalMs"], PROCESS_CPU_LIMIT_MS))
    return problems


def measured_of(scenario, name):
    return ((scenario.get("measured") or {}).get(name)) or {}


def check_idle(scenario):
    """CC-14: 抓包开着、没有流量的时候，本 App 不用处理器。"""
    if scenario.get("measured") is None:
        return ["量的结果没有取到"]
    if (scenario.get("timings") or {}).get("upSeconds") is None:
        return ["VPN 没有连上（这一项没有测到东西）"]
    return busy(measured_of(scenario, "idle").get("cpu"))


def check_broken_quiet(scenario):
    """CC-15: 一条连接的某一头在代理不等它的事件的时候出了错或者结束了，本 App 不空转。

    三种: 半关以后被复位；往外连不通时被复位；应用半关以后远端发完、关了，而应用还没读。
    """
    if scenario.get("measured") is None:
        return ["量的结果没有取到"]
    problems = []
    if not scenario["measured"].get("forwarded"):
        problems.append("转发规则没有加上（这一项没有测到东西）")
    for name, title in (("half", "半关以后复位"), ("dead", "往外连不通时复位")):
        part = measured_of(scenario, name)
        probe = part.get("probe") or {}
        if not probe.get("ok"):
            problems.append("%s: 探针 App 没有做成: %s" % (title, probe.get("error") or "没有结果"))
        if (part.get("held") or 0) < 2:
            problems.append("%s: 探针拿着连接的时候，代理那边应该有这条连接的两个套接字，实际 %s 个（这个场景没有测到东西）" % (title, part.get("held")))
        if name == "half" and (probe.get("remoteAccepted") or 0) < 1:
            problems.append("%s: 连接没有到远端（这个场景没有测到东西）" % title)
        problems += ["%s: %s" % (title, problem) for problem in busy(part.get("cpu"))]
    lazy = measured_of(scenario, "lazy")
    if lazy.get("held") != 1:
        problems.append("半关以后晚读: 探针还没开始读的时候，代理那边应该只剩应用那一头的一个套接字（往外的那一头两个方向都结束了），"
                        "实际 %s 个（这个场景没有测到东西）" % lazy.get("held"))
    problems += ["半关以后晚读，应用还没读的时候: %s" % problem for problem in busy(lazy.get("cpu"), LAZY_WINDOW_SECONDS)]
    return problems


def check_broken_closed(scenario):
    """CC-16: 坏掉的连接收掉了，不留着占名额。"""
    if scenario.get("measured") is None:
        return ["量的结果没有取到"]
    problems = []
    for name, title in (("half", "半关以后复位"), ("dead", "往外连不通时复位")):
        left = measured_of(scenario, name).get("left")
        if left != 0:
            problems.append("%s: 过了 %d 秒，代理那边这条连接的套接字应该都关了，实际还剩 %s 个" % (title, CPU_WINDOW_SECONDS, left))
    return problems


def quiet_flow(db, index, probe, port):
    for flow in flows_of(db, session_of(db, index)):
        if flow["packageName"] == probe and flow["proto"] == "TCP" and flow["dstPort"] == port:
            return flow
    return None


def check_lazy_download(scenario, index, probe):
    """CC-17: 半关以后晚读的下载一个字节不少；这几条连接（包括坏掉的）都照常记下来了，字节数对。"""
    if scenario.get("measured") is None:
        return ["量的结果没有取到"]
    if scenario.get("db") is None:
        return ["数据库没有取到"]
    lazy = measured_of(scenario, "lazy")
    result = lazy.get("probe") or {}
    problems = []
    if not result.get("ok") or result.get("bytesRead") != LAZY_BYTES:
        problems.append("探针 App 应该读到 %d 字节，实际 %s（%s）" % (LAZY_BYTES, result.get("bytesRead"), result.get("error") or "没有报错"))
    if lazy.get("left") != 0:
        problems.append("下载完以后，代理那边这条连接的套接字应该都关了，实际还剩 %s 个" % lazy.get("left"))
    # 到远端的两条（半关以后复位的那条、下载的这条）并成一行。上行是两个请求行的长度。
    sent = len("hold\n") + len("send %d\n" % LAZY_BYTES)
    flow = quiet_flow(scenario["db"], index, probe, REMOTE_PORT)
    if flow is None:
        problems.append("没有探针 App 到 %d 端口的记录" % REMOTE_PORT)
    elif (flow["bytesUp"], flow["bytesDown"], flow["count"]) != (sent, LAZY_BYTES, 2):
        problems.append("到 %d 端口的记录应该是上行 %d、下行 %d、2 次，实际 %s / %s / %s"
                        % (REMOTE_PORT, sent, LAZY_BYTES, flow["bytesUp"], flow["bytesDown"], flow["count"]))
    dead = quiet_flow(scenario["db"], index, probe, DEAD_PORT)
    if dead is None:
        problems.append("没有探针 App 到 %d 端口（连不通的那个）的记录" % DEAD_PORT)
    elif (dead["bytesUp"], dead["bytesDown"], dead["count"]) != (0, 0, 1):
        problems.append("到 %d 端口的记录应该是上行 0、下行 0、1 次，实际 %s / %s / %s"
                        % (DEAD_PORT, dead["bytesUp"], dead["bytesDown"], dead["count"]))
    return problems


def cpu_note(scenario):
    def spent(name):
        cpu = measured_of(scenario, name).get("cpu")
        return "没量到" if cpu is None else "%d / %d" % (capture_ms(cpu), cpu["totalMs"])
    return "抓包的线程 / 整个进程用的毫秒数: 每 %d 秒里，空闲 %s，半关以后复位 %s，往外连不通时复位 %s；%d 秒里，半关以后晚读、还没读的时候 %s" % (
        CPU_WINDOW_SECONDS, spent("idle"), spent("half"), spent("dead"), LAZY_WINDOW_SECONDS, spent("lazy"))


def judge_all(facts, app, probe):
    """返回 [(编号, 说明, 问题列表, 备注)]。"""
    s1, s2, s3, s4, s5 = facts["s1"], facts["s2"], facts["s3"], facts["s4"], facts["s5"]
    s6 = facts.get("s6") or {}
    t1, t2 = s1.get("timings") or {}, s2.get("timings") or {}

    def both(check_s1, check_s2):
        return ["s1: " + p for p in check_s1] + ["s2: " + p for p in check_s2]

    flow1, _ = probe_flow(s1.get("db"), session_of(s1.get("db"), 0), s1, probe)
    flow2, _ = probe_flow(s2.get("db"), session_of(s2.get("db"), 1), s2, probe)
    session2 = session_of(s2.get("db"), 1)
    lasted = (session2["endedAt"] - session2["startedAt"]) if session2 and session2["endedAt"] is not None else None
    return [
        ("CC-01", "抓包开始以后 VPN 连上，服务在前台，类型是 systemExempted",
         both(check_foreground(s1, app), check_foreground(s2, app)),
         "VPN 连上用了 %s / %s 秒" % (t1.get("upSeconds"), t2.get("upSeconds"))),
        ("CC-02", "抓包的时候网络照常通（探针 App 的 HTTPS，shell 的 HTTP）",
         both(check_network(s1), check_network(s2)), ""),
        ("CC-03", "库里每次会话有开始和结束时间，范围对",
         both(check_session(s1.get("db"), 0, ALL_SCOPE), check_session(s2.get("db"), 1, probe)), ""),
        ("CC-04", "探针 App 的连接记下来了: 包名、github.com（来源是 TLS 握手）、上下行字节",
         both(check_probe_flow(s1.get("db"), 0, s1, probe), check_probe_flow(s2.get("db"), 1, s2, probe)),
         "上行 / 下行字节: s1 %s / %s，s2 %s / %s" % (
             flow1 and flow1["bytesUp"], flow1 and flow1["bytesDown"], flow2 and flow2["bytesUp"], flow2 and flow2["bytesDown"])),
        ("CC-05", "抓全部应用时 shell 的连接记下来了；只抓选中的应用时别的 UID 一条都不记",
         both(check_shell_flow_all(s1.get("db"), 0), check_shell_flow_selected(s2.get("db"), 1, s2)),
         "这次会话的记录: s1 %d 行，s2 %d 行" % (
             len(flows_of(s1.get("db"), session_of(s1.get("db"), 0))), len(flows_of(s2.get("db"), session2)))),
        ("CC-06", "库里没有负载", both(check_no_payload(s1.get("db")), check_no_payload(s2.get("db"))), ""),
        ("CC-07", "停止以后 VPN 网卡没了，没有服务在跑",
         both(check_stopped(s1, "stopSeconds", STOP_LIMIT_SECONDS), check_stopped(s2, "goneSeconds", None)),
         "停止的命令返回以后又等了 %s 秒网卡消失" % t1.get("stopSeconds")),
        ("CC-08", "到时间自动停止（设的是 %d 秒）" % (AUTO_STOP_MS // 1000), check_auto_stop(s2.get("db"), 1),
         "会话持续了 %s 毫秒" % lasted),
        ("CC-09", "另一个 VPN 连着的时候拒绝开始", check_refused(s3, 2, probe), ""),
        ("CC-10", "正在抓的时候又来一次开始: 不理", check_second_start(s1, app), ""),
        ("CC-11", "抓包进行中记录已经写进库", check_mid_write(s2, 1, probe), ""),
        ("CC-12", "正在抓的时候 VPN 被系统收回: 正常收尾", check_revoked(s4, 2, app, probe),
         "探针 App 的 VPN 用了 %s 秒接上" % (s4.get("timings") or {}).get("takenOverSeconds")),
        ("CC-13", "正在抓的时候进程被结束: 记录还在，下次打开时会话被补上结束时间", check_killed(s5, 3, probe), ""),
        ("CC-14", "抓包开着、没有流量的时候不用处理器", check_idle(s6), cpu_note(s6)),
        ("CC-15", "连接的一头在代理不等它的事件的时候出错或者结束（半关以后复位、往外连不通时复位、半关以后远端先关），不空转", check_broken_quiet(s6), ""),
        ("CC-16", "坏掉的连接收掉了，不留着占名额", check_broken_closed(s6), ""),
        ("CC-17", "半关以后晚读的下载一个字节不少，这几条连接的记录照常、字节数对", check_lazy_download(s6, 4, probe), ""),
    ]


def judge(args):
    facts = load(args.out)
    if not facts["marker"]:
        print("FAIL: 缺少 marker.txt，流程没有走。")
        return 1
    results = judge_all(facts, args.app, args.probe)
    failed = 0
    for code, title, problems, note in results:
        print("%s %s: %s%s" % (code, title, "FAIL" if problems else "PASS", ("（" + note + "）") if note and not problems else ""))
        for problem in problems:
            print("    - " + problem)
        failed += 1 if problems else 0
    summary = {
        "passed": failed == 0,
        "items": [{"id": code, "title": title, "passed": not problems, "problems": problems, "note": note}
                  for code, title, problems, note in results],
        "timings": {name: facts[name].get("timings") for name in ("s1", "s2", "s3", "s4", "s5", "s6")},
        "measured": facts["s6"].get("measured"),
        # 只留数字和域名，不留地址: 这份摘要可以拿去和别的几遍比。
        "flows": {
            name: [
                {key: flow[key] for key in ("sessionId", "uid", "packageName", "proto", "dstPort", "host", "hostSource", "bytesUp", "bytesDown", "count")}
                for flow in ((facts[name].get("db") or {}).get("flows") or [])
            ]
            for name in ("s1", "s2")
        },
    }
    save(args.out, "summary.json", summary)
    print("抓包的端到端检查: %s" % ("全部通过" if failed == 0 else "%d 项没过" % failed))
    return 1 if failed else 0


# ---------------------------------------------------------------- 自测

APP = "com.example.app.debug"
PROBE = "com.example.probe"


def sample():
    """一份全部能过的"事实"。"""
    def flow(session, uid, package, proto, port, host, source, up, down):
        return {"id": 0, "sessionId": session, "uid": uid, "packageName": package, "proto": proto, "dstIp": "192.0.2.10",
                "dstPort": port, "host": host, "hostSource": source, "bytesUp": up, "bytesDown": down,
                "firstSeen": 1000, "lastSeen": 1200, "count": 1}

    def database(sessions, flows):
        return {"sessions": sessions, "flows": flows, "columns": list(FLOW_COLUMNS), "tables": ["capture_flow", "capture_session"],
                "markerInDb": False, "hostInDb": True}

    running = "  * ServiceRecord{1 u0 %s/%s}\n    isForeground=true foregroundId=2 %s\n" % (APP, SERVICE, FGS_TYPE)
    probe = {"uid": 10157, "dns": {"ok": True}, "https": {"statusCode": 200, "ok": True}}
    first = {"id": 1, "startedAt": 100_000, "endedAt": 120_000, "scope": ALL_SCOPE}
    second = {"id": 2, "startedAt": 200_000, "endedAt": 200_000 + AUTO_STOP_MS + 900, "scope": PROBE}
    flows1 = [
        flow(1, 1051, "", "TCP", 853, "", "NONE", 1000, 11000),
        flow(1, 10157, PROBE, "TCP", 443, HOST, "SNI", 809, 10007),
        flow(1, SHELL_UID, "com.android.shell", "TCP", 80, HOST, "HTTP_HOST", 58, 103),
    ]
    flows2 = flows1 + [
        # 选中的应用的域名查询是系统替它发的，归属不明。
        flow(2, UNKNOWN_UID, "", "TCP", 853, "", "NONE", 1000, 11000),
        flow(2, 10157, PROBE, "TCP", 443, HOST, "SNI", 809, 10007),
    ]

    def scenario(db):
        return {
            "start": "Starting service", "runningServices": running, "runningVpn": [APP], "probe": copy.deepcopy(probe),
            "shell": "HTTP/1.1 301 Moved Permanently\nexit=0\n", "afterIp": "1: lo    inet 127.0.0.1/8 scope host lo\n",
            "afterServices": "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)\n", "afterVpn": [],
            "timings": {"upSeconds": 0.6, "stopSeconds": 0.7, "goneSeconds": 25.0, "midPullStillUp": True}, "db": db,
        }

    s1 = scenario(database([dict(first)], [dict(f) for f in flows1]))
    s1["secondServices"] = running
    s2 = scenario(database([dict(first), dict(second)], [dict(f) for f in flows2]))
    s2["dbMid"] = database([dict(first), dict(second, endedAt=None)], [dict(f) for f in flows2])
    s3 = {
        "beforeVpn": [PROBE], "afterVpn": [PROBE],
        "afterServices": "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)\n",
        "probeVpn": {"status": "ran", "stopReason": "finished"}, "timings": {},
        "db": database([dict(first), dict(second)], [dict(f) for f in flows2]),
    }
    third = {"id": 3, "startedAt": 300_000, "endedAt": 304_000, "scope": ALL_SCOPE}
    fourth = {"id": 4, "startedAt": 400_000, "endedAt": 415_000, "scope": ALL_SCOPE}
    s4 = {
        "runningVpn": [APP], "afterVpn": [PROBE],
        "afterServices": "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)\n",
        "probeVpn": {"status": "ran", "stopReason": "finished"}, "timings": {"upSeconds": 0.5, "takenOverSeconds": 1.0},
        "db": database([dict(first), dict(second), dict(third)], [dict(f) for f in flows2]),
    }
    flows5 = flows2 + [flow(4, 10157, PROBE, "TCP", 443, HOST, "SNI", 809, 10007)]
    s5 = {
        "probe": copy.deepcopy(probe),
        "afterServices": "ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)\n", "afterVpn": [],
        "timings": {"upSeconds": 0.5, "killedWhileUp": True, "goneSeconds": 0.5},
        "dbKilled": database([dict(first), dict(second), dict(third), dict(fourth, endedAt=None)], [dict(f) for f in flows5]),
        "db": database([dict(first), dict(second), dict(third), dict(fourth)], [dict(f) for f in flows5]),
    }
    def quiet(capture_thread_ms):
        threads = [{"thread": "capture-proxy", "userMs": capture_thread_ms, "kernelMs": 0}, {"thread": "HeapTaskDaemon", "userMs": 10, "kernelMs": 0}]
        return {"userMs": capture_thread_ms + 10, "kernelMs": 0, "totalMs": capture_thread_ms + 10, "threads": threads}

    fifth = {"id": 5, "startedAt": 500_000, "endedAt": 590_000, "scope": ALL_SCOPE}
    flows6 = flows5 + [
        flow(5, 10157, PROBE, "TCP", REMOTE_PORT, "", "NONE", len("hold\n") + len("send %d\n" % LAZY_BYTES), LAZY_BYTES),
        flow(5, 10157, PROBE, "TCP", DEAD_PORT, "", "NONE", 0, 0),
    ]
    flows6[-2]["count"] = 2
    s6 = {
        "timings": {"upSeconds": 0.5, "stopSeconds": 0.6},
        "measured": {
            "forwarded": True,
            "idle": {"cpu": quiet(0)},
            "half": {"held": 2, "probe": {"ok": True, "connected": 1, "remoteAccepted": 1}, "cpu": quiet(20), "left": 0},
            "dead": {"held": 2, "probe": {"ok": True, "connected": 1}, "cpu": quiet(10), "left": 0},
            "lazy": {"held": 1, "cpu": quiet(0), "probe": {"ok": True, "bytesRead": LAZY_BYTES, "remoteAccepted": 1}, "left": 0},
        },
        "db": database([dict(first), dict(second), dict(third), dict(fourth), dict(fifth)], [dict(f) for f in flows6]),
    }
    return {"marker": "capture-check-0000", "s1": s1, "s2": s2, "s3": s3, "s4": s4, "s5": s5, "s6": s6}


def selftest():
    def failed(facts):
        return sorted(code for code, _, problems, _ in judge_all(facts, APP, PROBE) if problems)

    problems = []
    good = failed(sample())
    if good:
        problems.append("好的输入应该全过，实际没过的: %s" % good)

    def expect(name, codes, change):
        facts = sample()
        change(facts)
        got = failed(facts)
        if got != sorted(codes):
            problems.append("%s: 应该判出 %s，实际判出 %s" % (name, sorted(codes), got))

    def flow_where(facts, scenario, session, package):
        return next(f for f in facts[scenario]["db"]["flows"] if f["sessionId"] == session and f["packageName"] == package)

    def drop(facts, scenario, session, package):
        db = facts[scenario]["db"]
        db["flows"] = [f for f in db["flows"] if not (f["sessionId"] == session and f["packageName"] == package)]

    expect("VPN 没连上", ["CC-01"], lambda f: f["s1"]["timings"].update(upSeconds=None))
    expect("服务不在前台", ["CC-01"], lambda f: f["s2"].update(runningServices="  * ServiceRecord{1}\n"))
    expect("前台服务类型不对", ["CC-01"], lambda f: f["s1"].update(runningServices=f["s1"]["runningServices"].replace(FGS_TYPE, "types=0x40000000")))
    expect("连着的不是本 App 的 VPN", ["CC-01"], lambda f: f["s1"].update(runningVpn=[PROBE]))
    expect("探针的 HTTPS 没通", ["CC-02"], lambda f: f["s1"]["probe"]["https"].update(statusCode=-1))
    expect("探针解析不了域名", ["CC-02"], lambda f: f["s2"]["probe"]["dns"].update(ok=False))
    expect("shell 的请求没通", ["CC-02"], lambda f: f["s1"].update(shell="exit=1\n"))
    expect("会话没有结束时间", ["CC-03", "CC-08"], lambda f: f["s2"]["db"]["sessions"][1].update(endedAt=None))
    expect("会话的范围不对", ["CC-03"], lambda f: f["s2"]["db"]["sessions"][1].update(scope=ALL_SCOPE))
    expect("没有探针的记录", ["CC-04"], lambda f: drop(f, "s1", 1, PROBE))
    expect("探针的域名来源不对", ["CC-04"], lambda f: flow_where(f, "s1", 1, PROBE).update(hostSource="DNS"))
    expect("探针的域名没认出来", ["CC-04"], lambda f: flow_where(f, "s2", 2, PROBE).update(host="", hostSource="NONE"))
    expect("探针的记录没有下行字节", ["CC-04"], lambda f: flow_where(f, "s1", 1, PROBE).update(bytesDown=0))
    expect("探针的记录归错了 UID", ["CC-04"], lambda f: flow_where(f, "s1", 1, PROBE).update(uid=10999))
    expect("没有 shell 的记录", ["CC-05"], lambda f: drop(f, "s1", 1, "com.android.shell"))
    expect("shell 的域名来源不对", ["CC-05"], lambda f: flow_where(f, "s1", 1, "com.android.shell").update(hostSource="SNI"))
    expect("只抓选中的应用时记到了别的 UID", ["CC-05"],
           lambda f: f["s2"]["db"]["flows"].append(dict(flow_where(f, "s1", 1, "com.android.shell"), sessionId=2)))
    expect("只抓选中的应用时有归属不明的普通连接", ["CC-05"],
           lambda f: f["s2"]["db"]["flows"].append(dict(flow_where(f, "s1", 1, "com.android.shell"), sessionId=2, uid=UNKNOWN_UID)))
    expect("记号进了数据库", ["CC-06"], lambda f: f["s1"]["db"].update(markerInDb=True))
    expect("多了一列", ["CC-06"], lambda f: f["s2"]["db"]["columns"].append("payload"))
    expect("多了一张表", ["CC-06"], lambda f: f["s1"]["db"]["tables"].append("capture_payload"))
    expect("找不到域名（查法不管用）", ["CC-06"], lambda f: f["s1"]["db"].update(hostInDb=False))
    expect("停止以后网卡还在", ["CC-07"], lambda f: f["s1"].update(afterIp="19: tun0    inet %s/30 scope global tun0\n" % TUN_ADDRESS))
    expect("停止以后服务还在跑", ["CC-07"], lambda f: f["s2"].update(afterServices=f["s2"]["runningServices"]))
    expect("停止以后还有 VPN", ["CC-07"], lambda f: f["s1"].update(afterVpn=[APP]))
    expect("停止得太慢", ["CC-07"], lambda f: f["s1"]["timings"].update(stopSeconds=STOP_LIMIT_SECONDS + 1))
    expect("到时间没有停", ["CC-07"], lambda f: f["s2"]["timings"].update(goneSeconds=None))
    expect("停得太早", ["CC-08"], lambda f: f["s2"]["db"]["sessions"][1].update(endedAt=200_000 + AUTO_STOP_MS - 1))
    expect("停得太晚", ["CC-08"], lambda f: f["s2"]["db"]["sessions"][1].update(endedAt=200_000 + AUTO_STOP_MS + AUTO_STOP_SLACK_MS + 1))
    expect("别的 VPN 连着时开了会话", ["CC-09"], lambda f: f["s3"]["db"]["sessions"].append({"id": 3, "startedAt": 1, "endedAt": 2, "scope": ALL_SCOPE}))
    expect("把别的 VPN 挤掉了", ["CC-09"], lambda f: f["s3"].update(afterVpn=[APP]))
    expect("探针的 VPN 被收回了", ["CC-09"], lambda f: f["s3"]["probeVpn"].update(stopReason="revoked"))
    expect("探针的 VPN 根本没连上", ["CC-09"], lambda f: f["s3"].update(beforeVpn=[]))
    expect("第二次开始开出了新会话", ["CC-03", "CC-10"], lambda f: f["s1"]["db"]["sessions"].append({"id": 9, "startedAt": 1, "endedAt": 2, "scope": ALL_SCOPE}))
    expect("中途库里没有记录", ["CC-11"], lambda f: f["s2"]["dbMid"].update(flows=[]))
    expect("中途取库时已经停了", ["CC-11"], lambda f: f["s2"]["timings"].update(midPullStillUp=False))
    expect("数据库没取到", ["CC-03", "CC-04", "CC-05", "CC-06", "CC-10"], lambda f: f["s1"].update(db=None))
    expect("VPN 被收回以后会话没有结束时间", ["CC-12"], lambda f: f["s4"]["db"]["sessions"][2].update(endedAt=None))
    expect("VPN 被收回以后服务还在跑", ["CC-12"], lambda f: f["s4"].update(afterServices=f["s1"]["runningServices"]))
    expect("探针的 VPN 没有接上", ["CC-12"], lambda f: f["s4"].update(afterVpn=[APP]))
    expect("进程结束以后没有补上结束时间", ["CC-13"], lambda f: f["s5"]["db"]["sessions"][3].update(endedAt=None))
    expect("进程结束以后中途的记录丢了", ["CC-13"], lambda f: f["s5"]["dbKilled"].update(flows=[]))
    expect("结束进程时抓包已经停了", ["CC-13"], lambda f: f["s5"]["timings"].update(killedWhileUp=False))
    expect("结束进程前会话已经有结束时间", ["CC-13"], lambda f: f["s5"]["dbKilled"]["sessions"][3].update(endedAt=1))

    def spinning():
        """一个线程空转了一整段: 它自己就把这一段的时间用完了，另外带出一些回收内存的开销。"""
        own = CPU_WINDOW_SECONDS * 1000 - 700
        threads = [{"thread": "capture-proxy", "userMs": own * 2 // 3, "kernelMs": own // 3}, {"thread": "HeapTaskDaemon", "userMs": 1000, "kernelMs": 500}]
        return {"userMs": own * 2 // 3 + 1000, "kernelMs": own // 3 + 500, "totalMs": own + 1500, "threads": threads}

    def other_thread_busy():
        threads = [{"thread": "DefaultDispatch", "userMs": PROCESS_CPU_LIMIT_MS + 10, "kernelMs": 0}]
        return {"userMs": PROCESS_CPU_LIMIT_MS + 10, "kernelMs": 0, "totalMs": PROCESS_CPU_LIMIT_MS + 10, "threads": threads}

    def slightly_busy():
        threads = [{"thread": "capture-tun", "userMs": CAPTURE_CPU_LIMIT_MS, "kernelMs": 10}]
        return {"userMs": CAPTURE_CPU_LIMIT_MS, "kernelMs": 10, "totalMs": CAPTURE_CPU_LIMIT_MS + 10, "threads": threads}

    def measured(facts, name):
        return facts["s6"]["measured"][name]

    def quiet_flow_where(facts, port):
        return next(f for f in facts["s6"]["db"]["flows"] if f["sessionId"] == 5 and f["dstPort"] == port)

    expect("空闲时代理的线程在空转", ["CC-14"], lambda f: measured(f, "idle").update(cpu=spinning()))
    expect("空闲时抓包的线程用得刚超", ["CC-14"], lambda f: measured(f, "idle").update(cpu=slightly_busy()))
    expect("空闲时别的线程用得多", ["CC-14"], lambda f: measured(f, "idle").update(cpu=other_thread_busy()))
    expect("空闲的那一段没量到", ["CC-14"], lambda f: measured(f, "idle").update(cpu=None))
    expect("s6 的 VPN 没连上", ["CC-14"], lambda f: f["s6"]["timings"].update(upSeconds=None))
    expect("半关以后复位，代理的线程空转", ["CC-15"], lambda f: measured(f, "half").update(cpu=spinning()))
    expect("往外连不通时复位，代理的线程空转", ["CC-15"], lambda f: measured(f, "dead").update(cpu=spinning()))
    expect("连接弄坏以后的那一段没量到", ["CC-15"], lambda f: measured(f, "dead").update(cpu=None))
    expect("远端先关、应用还没读的时候代理的线程空转", ["CC-15"], lambda f: measured(f, "lazy").update(cpu=spinning()))
    expect("晚读的下载，远端没发完（堵住了）", ["CC-15"], lambda f: measured(f, "lazy").update(held=2))
    expect("晚读的下载，应用那一头全装下了", ["CC-15"], lambda f: measured(f, "lazy").update(held=0))
    expect("晚读的下载那一段没量到", ["CC-15"], lambda f: measured(f, "lazy").update(cpu=None))
    expect("半关的连接没有经过代理", ["CC-15"], lambda f: measured(f, "half").update(held=0))
    expect("半关的连接没有到远端", ["CC-15"], lambda f: measured(f, "half")["probe"].update(remoteAccepted=0))
    expect("往外其实马上就断了（没有停在正在连）", ["CC-15"], lambda f: measured(f, "dead").update(held=0))
    expect("探针 App 没有做成", ["CC-15"], lambda f: measured(f, "half").update(probe=None))
    expect("转发规则没加上", ["CC-15"], lambda f: f["s6"]["measured"].update(forwarded=False))
    expect("半关以后复位的连接没有收掉", ["CC-16"], lambda f: measured(f, "half").update(left=2))
    expect("往外连不通的连接没有收掉", ["CC-16"], lambda f: measured(f, "dead").update(left=2))
    expect("套接字数没量到", ["CC-16"], lambda f: measured(f, "dead").update(left=None))
    expect("晚读的下载少了字节", ["CC-17"], lambda f: measured(f, "lazy")["probe"].update(bytesRead=LAZY_BYTES - 1))
    expect("晚读的下载中途断了", ["CC-17"], lambda f: measured(f, "lazy").update(probe={"ok": False, "error": "java.net.SocketException: Connection reset"}))
    expect("下载完以后连接没有关", ["CC-17"], lambda f: measured(f, "lazy").update(left=2))
    expect("记下来的下行字节数不对", ["CC-17"], lambda f: quiet_flow_where(f, REMOTE_PORT).update(bytesDown=LAZY_BYTES + 1460))
    expect("坏掉的连接少记了一次", ["CC-17"], lambda f: quiet_flow_where(f, REMOTE_PORT).update(count=1))
    expect("连不通的那条没有记", ["CC-17"], lambda f: f["s6"]["db"]["flows"].remove(quiet_flow_where(f, DEAD_PORT)))
    expect("s6 的数据库没取到", ["CC-17"], lambda f: f["s6"].update(db=None))
    expect("s6 量的结果没取到", ["CC-14", "CC-15", "CC-16", "CC-17"], lambda f: f["s6"].update(measured=None))

    # 读线程的处理器时间: 线程名里有空格和括号也读得对；读不懂的行跳过；两次之间的差按线程号对，同名的加在一起。
    before = parse_thread_stats("7 (main) S 1 1 0 0 -1 0 5 0 0 0 100 50 0 0\n9 (a (b) c) S 1 1 0 0 -1 0 5 0 0 0 3 4 0 0\n")
    after = parse_thread_stats(
        "7 (main) S 1 1 0 0 -1 0 5 0 0 0 100 50 0 0\n9 (a (b) c) R 1 1 0 0 -1 0 5 0 0 0 13 24 0 0\n"
        "cat: /proc/1/task/8/stat: No such file or directory\n11 (a (b) c) S 1 1 0 0 -1 0 5 0 0 0 2 0 0 0\n12 (short) S 1\n")
    delta = cpu_delta(before, after)
    if delta != {"userMs": 120, "kernelMs": 200, "totalMs": 320, "threads": [{"thread": "a (b) c", "userMs": 120, "kernelMs": 200}]}:
        problems.append("线程处理器时间的差算得不对: %s" % delta)
    if cpu_delta(None, after) is not None or cpu_delta(before, {}) is not None:
        problems.append("有一次没读到时，差应该是 None")
    listing = (
        "ESTAB 0 0 10.215.173.1:38000 10.0.2.2:51000 uid:10162 ino:1\n"
        "SYN-SENT 0 1 [::ffff:10.0.2.16]:39632 [::ffff:10.0.2.2]:38766 uid:10162 ino:2\n"
        "ESTAB 0 0 [::ffff:10.0.2.16]:53388 [::ffff:10.0.2.3]:853 uid:10162 ino:3\n"
        "ESTAB 0 0 10.215.173.1:38001 10.0.2.2:51001 uid:10163 ino:4\n"
        "ESTAB 0 0 10.215.173.1:38002 10.0.2.25:51002 uid:10162 ino:5\n")
    if count_tcp_sockets(listing, 10162, HOST_ALIAS) != 2:
        problems.append("连着 %s 的套接字数得不对: %s" % (HOST_ALIAS, count_tcp_sockets(listing, 10162, HOST_ALIAS)))

    for problem in problems:
        print("FAIL: " + problem)
    print("抓包端到端判定的自测: %s" % ("通过" if not problems else "%d 处不对" % len(problems)))
    return 1 if problems else 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["run", "judge", "selftest", "cpu"])
    parser.add_argument("--adb")
    parser.add_argument("--serial")
    parser.add_argument("--app")
    parser.add_argument("--probe")
    parser.add_argument("--out")
    parser.add_argument("--seconds", type=int, default=30)
    args = parser.parse_args()
    if args.command == "selftest":
        return selftest()
    if args.command == "cpu":
        print("%d 秒里 %s 每个线程用的处理器时间:" % (args.seconds, args.app))
        print(cpu_table(Device(args.adb, args.serial, args.app, args.probe).cpu_window(args.seconds)))
        return 0
    if args.command == "run":
        return run(args)
    return judge(args)


if __name__ == "__main__":
    sys.exit(main())
