#!/usr/bin/env python3
"""从 Shadowrocket 配置抽出域名和 IP 段，写成同目录的 domain.txt 与 ip.txt。

用法: python rule_conf.py <conf文件或网址>
"""

import ipaddress
import sys
import urllib.request
from pathlib import Path


def policy_suffix(policy):
    name = policy.strip().upper()
    if name == "DIRECT":
        return ",DIRECT"
    if name.startswith("REJECT"):
        return ",REJECT"
    return ""


def main():
    if len(sys.argv) != 2:
        sys.exit("用法: python rule_conf.py <conf文件或网址>")
    src = sys.argv[1]
    if src.startswith(("http://", "https://")):
        req = urllib.request.Request(src, headers={"User-Agent": "prism-rule-conf"})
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
    domain_order = []
    ips = {}
    ip_order = []
    for raw in text.splitlines():
        line = raw.split("#", 1)[0].split("//", 1)[0].strip()
        parts = [part.strip() for part in line.split(",")]
        if len(parts) < 3:
            continue
        kind = parts[0].upper()
        if kind == "DOMAIN-SUFFIX":
            host = parts[1].lower().lstrip(".")
            if not host or "/" in host or " " in host:
                continue
            if host not in domains:
                domain_order.append(host)
            domains[host] = host + policy_suffix(parts[2])
        elif kind == "IP-CIDR":
            try:
                net = ipaddress.ip_network(parts[1], strict=False)
            except ValueError:
                continue
            key = str(net)
            if key not in ips:
                ip_order.append(key)
            ips[key] = key + policy_suffix(parts[2])

    out = Path(__file__).resolve().parent
    domain_text = "\n".join(domains[key] for key in domain_order)
    ip_text = "\n".join(ips[key] for key in ip_order)
    if domain_text:
        domain_text += "\n"
    if ip_text:
        ip_text += "\n"
    with (out / "domain.txt").open("w", encoding="utf-8", newline="\n") as f:
        f.write(domain_text)
    with (out / "ip.txt").open("w", encoding="utf-8", newline="\n") as f:
        f.write(ip_text)
    print(f"domain.txt {len(domain_order)}")
    print(f"ip.txt {len(ip_order)}")


if __name__ == "__main__":
    main()
