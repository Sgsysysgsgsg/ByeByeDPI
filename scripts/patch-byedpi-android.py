#!/usr/bin/env python3
"""Keep the ByeDPI submodule buildable with the app's Android API 21 minSdk.

getifaddrs/freeifaddrs are declared by Android's NDK only from API 24.
On API 21-23, interface-name scoped IPv6 addresses cannot be resolved by
this optional path; numeric IPv6 scope IDs continue to work via the fallback.
"""
from pathlib import Path

source = Path("app/src/main/cpp/byedpi/main.c")
text = source.read_text(encoding="utf-8")

old = """#ifndef _WIN32

struct ifaddrs *ifap, *ifa;

if (getifaddrs(&ifap) || !ifap) {

uniperror("getifaddrs");

return -1;

}

for (ifa = ifap; ifa; ifa = ifa->ifa_next) {

if (strcmp(ifa->ifa_name, name)) {

continue;

}

if (!err && prefer_family

&& prefer_family != ifa->ifa_addr->sa_family) {

continue;

}

memcpy(addr, ifa->ifa_addr, SA_SIZE(ifa->ifa_addr));

err = 0;

}

freeifaddrs(ifap);

if (err && prefer_family == AF_INET6) {
"""
new = """#ifndef _WIN32

#if !defined(__ANDROID__) || __ANDROID_API__ >= 24
struct ifaddrs *ifap, *ifa;

if (getifaddrs(&ifap) || !ifap) {

uniperror("getifaddrs");

return -1;

}

for (ifa = ifap; ifa; ifa = ifa->ifa_next) {

if (strcmp(ifa->ifa_name, name)) {

continue;

}

if (!err && prefer_family

&& prefer_family != ifa->ifa_addr->sa_family) {

continue;

}

memcpy(addr, ifa->ifa_addr, SA_SIZE(ifa->ifa_addr));

err = 0;

}

freeifaddrs(ifap);
#endif

if (err && prefer_family == AF_INET6) {
"""

if old not in text:
    raise SystemExit("Expected get_addr_ifname block was not found; refusing to patch an unknown upstream layout.")

source.write_text(text.replace(old, new, 1), encoding="utf-8")
print("Applied Android API 21-23 getifaddrs compatibility guard.")
