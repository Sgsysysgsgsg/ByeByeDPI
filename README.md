# Roblox Unblock

A standalone Android client that routes **Roblox only** through Cloudflare WARP using MASQUE / CONNECT-IP.

- Android `VpnService` creates the local TUN interface.
- The Android per-app allowlist contains only `com.roblox.client`.
- Other applications continue using the device's normal network.
- WARP identity is encrypted with Android Keystore.
- No Telegram, MTProto, SOCKS5, Workers, ByeDPI, HEV, or alternate proxy mode is part of the product runtime or UI.
- WARP selects its network location automatically; there is no country picker.

Architecture: Roblox → Android TUN → Rust MASQUE engine → Cloudflare WARP edge.

The TUN and engine run locally on Android, but the encrypted WARP tunnel requires connectivity to Cloudflare. It is not an offline local proxy.

## Build
```bash
git clone --recurse-submodules https://github.com/Sgsysysgsgsg/ByeByeDPI.git
./gradlew --no-daemon assembleDebug
```

## Attribution
This is an independently branded derivative. Upstream copyright notices and license terms for the MASQUE engine and dependencies remain applicable. The upstream Mirrly project is GPL-3.0; included MASQUE components also contain MIT-licensed usque-derived code. Branding changes do not remove attribution or source-distribution obligations.

A successful build proves compilation and packaging only. Real WARP registration, tunnel connectivity, Roblox gameplay, and app-only traffic isolation require physical-device testing.
