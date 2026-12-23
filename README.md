# Shahriar VPN (Android) v1.1.0

Shahriar's own WireGuard VPN client. English UI, premium dark design
(layered glass, animated connect ring, bottom navigation), no ads,
no analytics, no traffic logging.

- Real tunnel: official WireGuard Android tunnel library
  `com.wireguard.android:tunnel` 1.0.20260102 (GoBackend), Apache-2.0.
- Import profiles: .conf file, paste config, clipboard, QR image.
  Works with Proton VPN Free WireGuard downloads now, and with his own
  Oracle server profile later. Export profile as QR / copy config, both
  behind private-key warnings.
- Fail-closed Kill Switch: blackhole VpnService routes all traffic into a
  dead TUN when the tunnel drops or the user disconnects while armed;
  only explicitly turning the kill switch off unblocks. Guided
  "Kill Switch Test" in Tools proves it on the phone.
- Premium client features (all real, free): fastest-server auto-select
  (endpoint reachability ping of all saved profiles), per-profile ping,
  app lock (device credential), status notification with
  connect/disconnect action, Quick Settings tile, home-screen widget,
  app shortcuts, local data-usage history with 7-day graph, connection
  history log, theme choice (system/dark/light), DNS choice incl.
  AdGuard ad/tracker-blocking DNS, MTU, persistent keepalive, LAN
  bypass, IPv6 leak block, split tunneling (exclude apps),
  auto-connect on untrusted Wi-Fi + trusted list, auto-reconnect on
  network change, IP + DNS leak check, speed/ping test.
- Not included (need paid servers, would be fake): Secure Core/multi-hop,
  streaming servers, port forwarding, stealth/obfuscated servers,
  dedicated IP.

Mock screenshots (labelled mocks, not phone screenshots):
mock-home.png, mock-profiles.png, mock-tools.png.

Build: `bash build.sh` (JDK 17 + Android SDK in ~/workspace/toolchain,
build-tools 35.0.0). Signing keystore in ~/.shahriar-vpn-keys/ (keep safe,
never share). Unit tests: 36, incl. real WireGuard config parser checks.

Phone-only paths untested until Shahriar confirms: real tunnel to a
Proton/Oracle server, kill-switch leak test on device, Wi-Fi auto-connect,
app lock, notification actions, tile/widget/shortcuts on his launcher.
