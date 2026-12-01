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

# error.h uses strerror() and strerror_r(); both are declared by string.h.
header = Path("app/src/main/cpp/byedpi/error.h")
header_text = header.read_text(encoding="utf-8")
if "#include <string.h>" not in header_text:
    anchor = "#include <stdarg.h>"
    if anchor not in header_text:
        raise SystemExit("Could not safely locate the standard include block in error.h.")
    header_text = header_text.replace(
        anchor, anchor + "\\n#include <string.h>", 1
    )
    header.write_text(header_text, encoding="utf-8")
    print("Added string.h declarations for strerror/strerror_r.")
else:
    print("error.h already includes string.h.")
