#!/usr/bin/env python3
"""Guard getifaddrs on Android API levels where the NDK does not expose it."""
from pathlib import Path
import re

source = Path("app/src/main/cpp/byedpi/main.c")
text = source.read_text(encoding="utf-8")

pattern = re.compile(
    r"(#ifndef _WIN32\s+)"
    r"(struct ifaddrs\s+\*ifap,\s*\*ifa;.*?freeifaddrs\(ifap\);)"
    r"(\s+if\s*\(err\s*&&\s*prefer_family\s*==\s*AF_INET6\))",
    re.DOTALL,
)

match = pattern.search(text)
if not match:
    if "#if !defined(__ANDROID__) || __ANDROID_API__ >= 24" in text:
        print("Android API compatibility guard already applied.")
        raise SystemExit(0)
    raise SystemExit("Could not safely locate the getifaddrs block in get_addr_ifname().")

replacement = (
    match.group(1)
    + "#if !defined(__ANDROID__) || __ANDROID_API__ >= 24\n"
    + match.group(2)
    + "\n#endif"
    + match.group(3)
)
patched = text[:match.start()] + replacement + text[match.end():]
source.write_text(patched, encoding="utf-8")
print("Applied Android API 21-23 getifaddrs compatibility guard.")
