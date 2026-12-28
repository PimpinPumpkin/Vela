"""Name the servers of a list that have no https in the app's network_security_config.xml: Android refuses every other plain http address.
  python3 http_hosts.py traffic_cameras.bin network_security_config.xml
The camera block of the file is written anew, server by server, never a blanket permission. A server that also answers over https belongs into
host-rules.csv with the action `https` instead."""
import re, sys

from build import host, read_list


def main():
    hosts = sorted({host(r.url) for r in read_list(sys.argv[1])[1] if r.url.startswith("http://")})
    with open(sys.argv[2], encoding="utf-8", newline="") as f:
        text = f.read()
    start = text.index("<domain-config", text.index("<!-- Traffic cameras"))
    end = text.index("    </domain-config>", start)
    block = text[start:text.index("\n", start) + 1] + "".join(f'        <domain includeSubdomains="false">{h}</domain>\n' for h in hosts)
    with open(sys.argv[2], "w", encoding="utf-8", newline="") as f:
        f.write(text[:start] + block + text[end:])
    print(f"plain http: {len(hosts)} servers named")


if __name__ == "__main__":
    main()
