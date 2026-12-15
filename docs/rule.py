#!/usr/bin/env python3
"""从 Shadowrocket 配置抽出域名和 IP 段，整理后写成同目录的 rule.txt。

同一个域名或网段只留最后一次的动作。没有 DNS 记录的域名删掉。
被上级域名或更大网段以同样动作覆盖的也删掉。动作不同的是例外，保留。
按代理域名、拒绝域名、代理 IP、拒绝 IP 四段写出，段内按 0-9、a-z 排序。

用法: python rule.py <conf文件或网址>
"""

import ipaddress
import os
import socket
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path


def policy_suffix(policy):
    name = policy.strip().upper()
    if name == "DIRECT":
        return ",DIRECT"
    if name.startswith("REJECT"):
        return ",REJECT"
    return ""


def has_record(host):
    try:
        name = host.encode("idna")
    except UnicodeError:
        return False
    wire = bytearray()
    for label in name.split(b"."):
        if not label or len(label) > 63:
            return False
        wire.append(len(label))
        wire.extend(label)
    wire.append(0)
    question = bytes(wire) + b"\x00\x01\x00\x01"
    # 用 8.8.8.8 查有没有记录。UDP 丢包时再查一次，两次都超时就分不清，调用方会保留这个域名。
    for _ in range(2):
        tid = os.urandom(2)
        packet = tid + b"\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00" + question
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                sock.settimeout(1.5)
                sock.sendto(packet, ("8.8.8.8", 53))
                data, _ = sock.recvfrom(512)
        except OSError:
            continue
        if len(data) < 12 or data[:2] != tid:
            continue
        rcode = data[3] & 0x0F
        if rcode == 3:
            return False
        if rcode == 0:
            return True
    return None


def main():
    if len(sys.argv) != 2:
        sys.exit("用法: python rule.py <conf文件或网址>")
    src = sys.argv[1]
    if src.startswith(("http://", "https://")):
        req = urllib.request.Request(src, headers={"User-Agent": "prism-rule"})
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                text = resp.read().decode("utf-8-sig")
        except (OSError, UnicodeError) as err:
            sys.exit(str(err))
    else:
        try:
            text = Path(src).read_text(encoding="utf-8-sig")
        except OSError as err:
            sys.exit(str(err))

    domains = {}
    nets = {}
    for raw in text.splitlines():
        line = raw.split("#", 1)[0].split("//", 1)[0].strip()
        parts = [part.strip() for part in line.split(",")]
        if len(parts) < 3:
            continue
        kind = parts[0].upper()
        suffix = policy_suffix(parts[2])
        if kind == "DOMAIN-SUFFIX":
            host = parts[1].lower().strip(".")
            if not host or "/" in host or " " in host:
                continue
            domains[host] = suffix
        elif kind == "IP-CIDR":
            try:
                net = ipaddress.ip_network(parts[1], strict=False)
            except ValueError:
                continue
            nets[net] = suffix

    levels = {}
    for host in domains:
        levels.setdefault(host.count("."), []).append(host)
    alive = {}
    dead = set()
    checked = 0
    nx = 0
    failed = 0
    pool = ThreadPoolExecutor(max_workers=128)
    try:
        for depth in sorted(levels):
            pending = []
            for host in levels[depth]:
                # 上级没有记录时子域名也不会有。动作相同的上级已经覆盖时不用再查。
                name = host
                parent = None
                under_dead = False
                while "." in name and parent is None and not under_dead:
                    name = name.split(".", 1)[1]
                    if name in dead:
                        under_dead = True
                    elif name in alive:
                        parent = alive[name]
                if under_dead or parent == domains[host]:
                    continue
                pending.append(host)
            if not pending:
                continue
            futures = {pool.submit(has_record, host): host for host in pending}
            for fut in as_completed(futures):
                host = futures[fut]
                result = fut.result()
                checked += 1
                if result is False:
                    dead.add(host)
                    nx += 1
                else:
                    alive[host] = domains[host]
                    if result is None:
                        failed += 1
                if checked % 2000 == 0:
                    print(f"dns {checked}", flush=True)
    finally:
        pool.shutdown()

    kept_ips = {}
    for net, suffix in nets.items():
        parent = None
        for bits in range(net.prefixlen - 1, -1, -1):
            up = net.supernet(new_prefix=bits)
            if up in nets:
                parent = nets[up]
                break
        if parent == suffix:
            continue
        kept_ips[net] = suffix

    def bucket(items):
        proxy, reject, direct = [], [], []
        for key, suffix in items:
            line = str(key) + suffix
            if suffix == ",REJECT":
                reject.append(line)
            elif suffix == ",DIRECT":
                direct.append(line)
            else:
                proxy.append(line)
        return proxy, reject, direct

    proxy_domains, reject_domains, direct_domains = bucket(alive.items())
    proxy_ips, reject_ips, direct_ips = bucket(kept_ips.items())
    blocks = [
        ("# 代理域名", proxy_domains),
        ("# 拒绝域名", reject_domains),
        ("# 代理 IP", proxy_ips),
        ("# 拒绝 IP", reject_ips),
    ]
    if direct_domains:
        blocks.insert(2, ("# 直连域名", direct_domains))
    if direct_ips:
        blocks.append(("# 直连 IP", direct_ips))
    lines = []
    for title, rows in blocks:
        rows.sort()
        if lines:
            lines.append("")
        lines.append(title)
        lines.extend(rows)
    out = Path(__file__).resolve().parent / "rule.txt"
    text = "\n".join(lines)
    if text:
        text += "\n"
    out.write_text(text, encoding="utf-8", newline="\n")
    print(f"域名 {len(domains)} -> {len(alive)}，无记录 {nx}，查询失败 {failed}")
    print(f"IP {len(nets)} -> {len(kept_ips)}")
    print(f"rule.txt {len(alive) + len(kept_ips)}")


if __name__ == "__main__":
    main()
