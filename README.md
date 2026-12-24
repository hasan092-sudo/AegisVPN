# Shahriar VPN (Android) v1.5.0

Shahriar's own WireGuard VPN client. English UI, obsidian violet->cyan identity (S-shield logo, animated
aurora + dotted world map, glass cards), no ads,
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
- Backend reliability: truthful status (Connected only with recent
  handshake), background watchdog, automatic failover to next fastest
  saved server (blackhole during switch), smart reconnect backoff,
  auto-MTU 1280, keepalive 25s default, DNS through tunnel, health
  score from measured handshake/ping, battery-exemption flow +
  iQOO/vivo autostart guide, start-on-boot option.
- Not included (need paid servers, would be fake): Secure Core/multi-hop,
  streaming servers, port forwarding, stealth/obfuscated servers,
  dedicated IP.

Mock screenshots (labelled mocks, not phone screenshots):
mock-home.png, mock-profiles.png, mock-tools.png, mock-settings.png,
mock-logo.png, mock-multi-import.png, mock-multi-select.png, mock-blocked.png.

Build: `bash build.sh` (JDK 17 + Android SDK in ~/workspace/toolchain,
build-tools 35.0.0). Signing keystore in ~/.shahriar-vpn-keys/ (keep safe,
never share). Unit tests: 93, incl. real WireGuard config parser checks.

Phone-only paths untested until Shahriar confirms: real tunnel to a
Proton/Oracle server, kill-switch leak test on device, Wi-Fi auto-connect,
app lock, notification actions, tile/widget/shortcuts on his launcher.

v1.3.0 full audit additions: onboarding, Help/FAQ, About, profile
search/favourites/reorder, pause timer (5/15/30 min, auto-resume,
kill-switch warning), auto-connect on mobile data, custom DNS with
validation, data-usage alerts, speed-test history, MTU auto-probe,
full privacy report + share, settings backup export/import (no
private keys), GitHub update checker, share log, app-lock timeout,
haptics, screenshot protection, clipboard auto-clear after config
copy, accessibility (content descriptions, 48dp+ targets), landscape/
tablet content width, notification Pause/Resume action.

v1.4.0 multiple choice + auto-detect additions: multi-file .conf import
(pick many at once, tick-box preview with per-file detected server,
duplicate/invalid marked, imported/skipped/failed summary), multi-select
profiles (Select mode / long-press menu) with batch ping/favourite/
auto-pool/delete, fastest + failover auto pool tick choice (default all),
auto server detection on every import path (file/paste/QR/clipboard) from
endpoint hostname, filename and config comments — Proton patterns
us/sg/jp/ca/nl/ch/ro/pl/no/mx etc. map to country + code badge + suggested
name like "USA - US-FREE#1"; bare-IP/unknown stays honestly "Unknown
server" with a country picker, and a real IP check after connecting
auto-labels it. Duplicate detection (same endpoint + public key) with
replace/keep-both choice. Older profiles with empty country are
auto-labelled on launch when detection is certain.

v1.4.1 urgent fix: Disconnect/restore can never be hidden. Home shows big
Reconnect + "Disconnect — restore internet" buttons in blocked state (also
in the blocked banner, status + kill-switch notifications, widget and Quick
Settings tile); connected/reconnecting/paused states expose Disconnect too.
Restore stops tunnel + blackhole immediately and explains the real IP will
show; kill switch re-arms on next connect. Watchdog now also recovers from
the blocked state itself (failover/reconnect) instead of leaving net blocked.
All-day mode preset (auto-reconnect/failover + start on boot + notification,
battery-exemption prompt on first connect / when enabling All-day mode),
aurora/hero animation only while on screen, stats polling only in foreground.

## v1.5.0 bug-audit fix (2026-12-24)
Swipe-away survival (foreground guardian + onTaskRemoved recovery +
persisted session + process-restart recovery), kill-switch leak gap on
reconnect/failover closed, no false Connected before first handshake,
Auto MTU 1420 (was forced 1280, ~11% overhead), bogus MTU probe removed,
parallel ping with freshness, failover prefers fresh ping then nearest
country (Singapore over USA from Bangladesh), far-server speed tip,
notification/UI refresh churn removed, data alert counts today only,
boot respects pause/kill-suspended, Wi-Fi monitor throttled.
