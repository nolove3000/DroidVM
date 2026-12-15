#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright DroidVM contributors
# Additional permissions apply; see ADDITIONAL-PERMISSIONS in the repository root.
"""Launch a disposable Alpine ARM64 console through Android's AVF on XRing O3.

Open the O3 console on DroidVM's welcome page, then run this file on the
paired computer. Use --terminal instead for a host console or --check for
a boot test. An exact Alpine minirootfs archive may be supplied offline.
"""
import argparse
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import re
import selectors
import shutil
import socket
import stat
import subprocess
import sys
import tarfile
import tempfile
import time
import urllib.request

URL = "https://dl-cdn.alpinelinux.org/alpine/v3.22/releases/aarch64/alpine-minirootfs-3.22.8-aarch64.tar.gz"
SHA256 = "36091efacd083c1cf5a8c837272530bff4fc72db1fbfdef559f52de0d890bca4"
VM = "/apex/com.android.virt/bin/vm"
KERNEL = "/apex/com.android.virt/etc/fs/microdroid_kernel"
READY = b"DroidVM-O3 ready"
INIT = b"""#!/bin/busybox sh
export PATH=/bin:/sbin:/usr/bin:/usr/sbin
/bin/busybox --install -s /bin
mount -t proc proc /proc
mount -t sysfs sysfs /sys
echo "Alpine $(cat /etc/alpine-release) | $(uname -m) | Linux $(uname -r)"
@PMU_CHECK@echo "DroidVM-O3 ready"
stty echo
/bin/busybox sh /proc/self/fd/0
sync
poweroff -f
"""


def initrd(archive, probe=None):
    if hashlib.sha256(archive).hexdigest() != SHA256:
        raise ValueError("Alpine SHA-256 mismatch")
    image = bytearray()

    def add(name, mode, data=b"", major=0, minor=0):
        # The stock O3 guest kernel accepts uncompressed newc without devtmpfs.
        key = name.encode() + b"\0"
        fields = (len(image) + 1, mode, 0, 0, 1, 0, len(data), 0, 0, major, minor, len(key), 0)
        image.extend(b"070701" + b"".join(b"%08x" % v for v in fields) + key)
        image.extend(bytes(-len(image) % 4))
        image.extend(data)
        image.extend(bytes(-len(image) % 4))

    for path in ("dev", "etc", "proc", "sys", "bin", "lib", "tmp", "sbin", "root"):
        add(path, stat.S_IFDIR | 0o755)
    add("dev/console", stat.S_IFCHR | 0o600, major=5, minor=1)
    add("dev/null", stat.S_IFCHR | 0o666, major=1, minor=3)
    with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as source:
        for name in ("bin/busybox", "lib/ld-musl-aarch64.so.1", "etc/alpine-release"):
            add(name, stat.S_IFREG | 0o755, source.extractfile("./" + name).read())
    check = b""
    if probe is not None:
        if len(probe) < 64 or probe[:6] != b"\x7fELF\x02\x01" or probe[18:20] != b"\xb7\0":
            raise ValueError("Expected an ARM64 Linux ELF probe")
        add("bin/pmu-probe", stat.S_IFREG | 0o755, probe)
        check = b"""echo "PMU devices: $(ls /sys/bus/event_source/devices)"
/bin/pmu-probe --cycles
echo "O3-PMU-rc=$?"
"""
    add("init", stat.S_IFREG | 0o755, INIT.replace(b"@PMU_CHECK@", check))
    add("TRAILER!!!", 0)
    return image


@contextlib.contextmanager
def tablet_console(adb):
    port = subprocess.check_output(
        adb + ["forward", "tcp:0", "localabstract:cn.classfun.droidvm.o3.console"], text=True
    ).strip()
    with contextlib.ExitStack() as stack:
        try:
            sock = stack.enter_context(socket.create_connection(("127.0.0.1", int(port)), timeout=5))
            greeting = b"DroidVM-O3/1\n"
            if sock.recv(len(greeting), socket.MSG_WAITALL) != greeting:
                raise RuntimeError("Open the O3 console in DroidVM first")
        finally:
            subprocess.run(adb + ["forward", "--remove", "tcp:" + port], check=True)
        yield sock


def console(proc, tablet, check, pmu=False):
    deadline = time.monotonic() + 30
    ready = False
    log = bytearray()
    with selectors.DefaultSelector() as events:
        events.register(proc.stdout, selectors.EVENT_READ)
        while True:
            timeout = None if ready and not check else max(0, deadline - time.monotonic())
            selected = events.select(timeout)
            if not selected:
                raise RuntimeError("AVF guest timed out")
            for key, _ in selected:
                if key.fileobj is proc.stdout:
                    data = os.read(proc.stdout.fileno(), 4096)
                    if not data:
                        if not ready or b"VM ended: Shutdown" not in log:
                            raise RuntimeError("Guest did not shut down cleanly")
                        if pmu and b"O3-PMU-rc=0" not in log.splitlines():
                            raise RuntimeError("Guest cycle counter test failed or unavailable")
                        if check and b"O3-CHECK-aarch64" not in log:
                            raise RuntimeError("Guest did not execute the ARM64 check")
                        return
                    log.extend(data)
                    del log[:-8192]
                    if not ready and READY in log:
                        ready = True
                        if tablet:
                            start = log.rfind(b"Alpine ", 0, log.index(READY))
                            data = bytes(log[start if start >= 0 else log.index(READY):])
                        if check:
                            proc.stdin.write(b'echo O3-CHECK-$(uname -m); exit\n')
                            proc.stdin.close()
                        else:
                            events.register(tablet or sys.stdin, selectors.EVENT_READ)
                    if b"\nVM ended: Shutdown" in log and not proc.stdin.closed:
                        proc.stdin.close()
                    if tablet and ready:
                        tablet.sendall(data)
                    else:
                        sys.stdout.buffer.write(data)
                        sys.stdout.buffer.flush()
                else:
                    data = os.read(key.fd, 4096)
                    if not data or proc.stdin.closed:
                        return
                    proc.stdin.write(data)
                    proc.stdin.flush()


def run(args):
    adb = [args.adb]
    if args.serial:
        adb += ["-s", args.serial]

    def shell(*cmd):
        return subprocess.check_output(adb + ["shell", *cmd], text=True, timeout=15).strip()

    if (shell("getprop", "ro.soc.manufacturer").lower(),
            shell("getprop", "ro.soc.model").upper()) != ("xring", "O3"):
        raise RuntimeError("Select an XRing O3 device with --serial")
    if shell("getprop", "ro.boot.hypervisor.vm.supported") not in ("1", "true"):
        raise RuntimeError("AVF non-protected VMs unavailable")
    shell("test", "-r", KERNEL)
    if args.archive:
        archive = args.archive.read_bytes()
    else:
        with urllib.request.urlopen(URL, timeout=60) as response:
            archive = response.read(5 * 1024 * 1024)
    image = initrd(archive, args.pmu_probe.read_bytes() if args.pmu_probe else None)
    connection = contextlib.nullcontext() if args.check or args.terminal else tablet_console(adb)
    with connection as tablet, tempfile.TemporaryDirectory(prefix="droidvm-o3-") as tmp:
        directory = shell("mktemp", "-d", "/data/local/tmp/droidvm-o3.XXXXXXXX")
        if not re.fullmatch(r"/data/local/tmp/droidvm-o3\.[a-zA-Z0-9]{8}", directory):
            raise RuntimeError("Unexpected ADB workspace")
        try:
            config = dict(kernel=KERNEL, initrd=directory + "/initrd.img",
                          params="console=hvc0 rdinit=/init loglevel=3", disks=[],
                          memory_mib=384, platform_version="~1.0", console_input_device="hvc0")
            boot = Path(tmp, "initrd.img")
            spec = Path(tmp, "config.json")
            boot.write_bytes(image)
            spec.write_text(json.dumps(config))
            subprocess.run(adb + ["push", str(boot), str(spec), directory + "/"], check=True, timeout=45)
            # ADB stdin is a socket; vm needs a reopenable pipe for --console-in.
            command = f"cat | {VM} run --name DroidVM-O3 --console-in /proc/self/fd/0 {directory}/config.json"
            with subprocess.Popen(adb + ["shell", "-T", command], stdin=subprocess.PIPE,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, bufsize=0) as proc:
                try:
                    console(proc, tablet, args.check, args.pmu_probe is not None)
                finally:
                    if not proc.stdin.closed:
                        with contextlib.suppress(BrokenPipeError):
                            proc.stdin.write(b"\nexit\n")
                            proc.stdin.close()
                    try:
                        proc.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        proc.terminate()
        finally:
            shell("rm", "-f", directory + "/config.json", directory + "/initrd.img")
            shell("rmdir", directory)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default=shutil.which("adb") or str(Path.home() / ".local/opt/platform-tools/adb"))
    parser.add_argument("--serial")
    parser.add_argument("--archive", type=Path, help="local Alpine 3.22.8 ARM64 minirootfs tar.gz")
    parser.add_argument("--pmu-probe", type=Path,
                        help="trusted static ARM64 perf-guest-filter-probe (requires --check)")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--check", action="store_true")
    modes.add_argument("--terminal", action="store_true")
    try:
        options = parser.parse_args()
        if options.pmu_probe and not options.check:
            parser.error("--pmu-probe requires --check")
        run(options)
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"DroidVM O3: {error}")
    except KeyboardInterrupt:
        sys.exit(130)
