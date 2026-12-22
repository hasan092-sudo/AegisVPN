# Shahriar VPN (Android) v1.0.0

Shahriar's own WireGuard VPN client. English UI, premium dark design,
no ads, no analytics, no traffic logging.

- Real tunnel: official WireGuard Android tunnel library
  `com.wireguard.android:tunnel` 1.0.20260102 (GoBackend), Apache-2.0.
- Import profiles: .conf file, paste config, QR image (ZXing decode).
  Works with Proton VPN Free WireGuard downloads now, and with his own
  Oracle server profile later.
- Fail-closed Kill Switch: blackhole VpnService routes all traffic into a
  dead TUN when the tunnel drops or the user disconnects while armed;
  only explicitly turning the kill switch off unblocks. Guided
  "Kill Switch Test" in Tools & Tests proves it on the phone.
- Tools: IP + DNS leak check, speed/ping test, DNS choice incl.
  AdGuard ad-blocking DNS, MTU, persistent keepalive, LAN bypass,
  IPv6 leak block, split tunneling (exclude apps), auto-connect on
  untrusted Wi-Fi + trusted list, auto-reconnect on network change,
  Quick Settings tile, home-screen widget, connection log.
- Not included (need paid servers, would be fake): Secure Core/multi-hop,
  streaming servers, port forwarding, stealth/obfuscated servers,
  dedicated IP.

Build: `bash build.sh` (JDK 17 + Android SDK in ~/workspace/toolchain,
build-tools 35.0.0). Signing keystore in ~/.shahriar-vpn-keys/ (keep safe,
never share). Unit tests: 36, incl. real WireGuard config parser checks.

Phone-only paths untested until Shahriar confirms: real tunnel to a
Proton/Oracle server, kill-switch leak test on device, Wi-Fi auto-connect,
tile/widget on his launcher.
