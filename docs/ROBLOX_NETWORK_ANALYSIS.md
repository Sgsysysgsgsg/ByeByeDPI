# Roblox connectivity investigation

## Scope

This fork investigates Roblox connection failures on Android. A successful HTTP/SOCKS strategy test is not proof that a Roblox experience can join: Roblox uses HTTPS for account/content traffic and dynamically assigned UDP traffic for live experiences.

## Findings from source review

- The Android VPN routes IPv4 through the local ByeDPI SOCKS endpoint and can optionally route IPv6.
- The HEV tunnel is configured with UDP forwarding enabled (`udp: udp`).
- Startup probes the local SOCKS endpoint over TCP, starts the HEV tunnel, and now checks that the HEV worker thread remains alive after a short startup window. This catches an early tunnel exit, but thread liveness alone does not prove Roblox UDP traffic reaches an experience server.
- The fork originally pinned `hev-socks5-tunnel` to commit `4d6c334` from 2026-02-06. Upstream commit `fc3f900` from 2026-11-21 fixes UDP frame allocation to use the actual SOCKS address length. This is a relevant correctness fix for a game that depends on UDP, but it is not proof that it caused the current ISP-specific failure.
- The fork originally pinned `hufrea/byedpi` to `ba53229` from 2026-03-26. The pin is now advanced to upstream `e268477` (2026-11-04) to include intervening native-engine fixes.

## Changes made

- Updated the two native submodule pins to current upstream commits:
  - `hufrea/byedpi`: `e2684772fbda45f2ff4fc220922a010370534216`
  - `heiher/hev-socks5-tunnel`: `fc3f90040b8d4b537341c96538669a9b2e35d514`
- Added an Android release build workflow that checks out submodules recursively and uploads APK artifacts.

## What still needs device-side validation

1. Build the APK and install it on the target Android device.
2. Run Roblox with the diagnostic VPN enabled.
3. Record whether login/home loads, whether the Play action launches, and whether the experience joins.
4. Capture sanitized logcat output around the connection attempt. Do not include account credentials, cookies, authorization headers, or personal identifiers.
5. Compare TCP/HTTPS reachability with UDP experience connectivity. A green HTTPS strategy result alone must not be presented as a successful Roblox test.

## References

- Roblox general connection guidance: https://en.help.roblox.com/hc/en-us/articles/203312880-General-Connection-Problems
- Roblox firewall/router guidance: https://en.help.roblox.com/hc/en-us/articles/203312840-Firewall-and-Router-Issues


## Diagnostics foundation (2026-12-02)

Added `NetworkDiagnostics` as the first implementation slice:

- Captures the active network transport (where Android exposes it), interface name, DNS resolver addresses, validated-internet state, and metered state.
- Performs an independent hostname lookup for `roblox.com`.
- Performs a TCP handshake check to `1.1.1.1:443`.
- Performs a real DNS-over-UDP request/reply to the active network's first advertised resolver on port 53. A successful response proves only that this DNS UDP exchange worked; it does **not** prove Roblox's dynamic game UDP path works.
- Reports PASS / FAIL / INCONCLUSIVE separately with elapsed time and a plain-text report suitable for later UI/log export.

This utility is deliberately not yet wired into a screen or automatic strategy switching. The next integration step is to call it from the diagnostics screen/service, persist sanitized results, and only then use measured outcomes to rank strategies. Network-change callbacks and a controlled UDP echo endpoint are also still needed before claiming game-UDP reachability.

## SOCKS5 UDP relay probe (2026-12-02)

Added `Socks5UdpProbe` and invoked it asynchronously after the native tunnel reports startup:

- Negotiates SOCKS5 no-auth with the configured local proxy.
- Issues the SOCKS5 `UDP ASSOCIATE` command and parses the relay endpoint.
- Sends a DNS A query for `roblox.com` to Cloudflare DNS inside a SOCKS5 UDP datagram.
- Waits for a response and validates the DNS transaction ID and response bit.
- Writes a sanitized pass/fail diagnostic to Logcat under `NativeSession`.

This is an end-to-end check of the SOCKS5 UDP relay, not a proof that HEV forwarded a Roblox game packet or that Roblox's dynamic UDP game endpoints are reachable. A DNS UDP failure may also reflect filtering of UDP/53 specifically. The check is diagnostic and does not prevent the app from starting.


The startup path now treats an HEV worker that exits during the startup window as a startup failure instead of reporting the VPN as running. The SOCKS5 UDP probe runs asynchronously afterward and is shown in the app's Diagnostics report.
