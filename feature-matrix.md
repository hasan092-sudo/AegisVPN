# Aegis VPN feature matrix — who has what (2026-12-24)

Basis: design-research.md (Proton 2025 redesign, Mullvad, Nord 2026, Express,
Surfshark, Windscribe, IVPN, WG Tunnel/GitHub, Urban) + vendor feature pages
known at research time. ✓ has · — missing/not offered · P paid-server-only
(needs their server network/plan, cannot be built client-side honestly) ·
Aegis-before = v1.8.0 state. "Real-free" = implementable in our client with
the user's own free config.

| Feature | Proton | Mullvad | Nord | Express | Surfshark | Windscribe | IVPN | Urban | WG Tunnel | Aegis before | Class |
|---|---|---|---|---|---|---|---|---|---|---|---|
| WireGuard protocol | ✓ | ✓ | ✓(NordLynx) | ✓(Lightway) | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Kill switch (fail-closed) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ + proof test | real |
| Always-on / lockdown guidance | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Split tunnelling (exclude apps) | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | real |
| Split inverse (only chosen apps in VPN) | — | ✓ | — | — | — | ✓ | — | — | ✓ | — → added v1.9 | real |
| Auto-connect untrusted Wi-Fi | ✓ | — | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | real |
| Trusted networks list | ✓ | — | ✓ | — | ✓ | ✓ | — | — | ✓ | ✓ | real |
| Always-protect (untrusted) SSID list | — | — | — | — | — | ✓ | — | — | ✓ | — → added v1.9 | real |
| Auto-connect mobile data | ✓ | — | ✓ | — | ✓ | ✓ | — | — | ✓ | ✓ | real |
| Start on boot | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Fastest server auto-select | ✓ | — | ✓ | ✓ | ✓ | ✓ | — | — | — | ✓ | real |
| Ping per server / ping all | ✓ | — | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Ping history graph | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Recents / favourites / sort / search | ✓ | — | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Profile groups / tags | ✓(profiles) | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Import .conf / QR / paste / clipboard | — | ✓ | — | — | — | ✓ | ✓ | — | ✓ | ✓ | real |
| Import ZIP of configs | — | ✓ | — | — | — | — | — | — | ✓ | — → added v1.9 | real |
| Export profile QR / copy config | — | — | — | — | — | — | — | — | ✓ | ✓ (warned) | real |
| Custom DNS | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | — | ✓ | ✓ | real |
| Ad/tracker-blocking DNS | ✓(NetShield P) | ✓ | ✓ | — | ✓ | ✓ | ✓ | — | — | ✓ default-ON ad-block switch forcing AdGuard DNS + Private DNS bypass warning | real (DNS; same-domain/own-DoH ads remain) |
| Malware-blocking DNS preset | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | — | — | — → added v1.9 | real (DNS) |
| Family/adult-filter DNS preset | — | ✓ | — | — | — | ✓ | — | — | — | — → added v1.9 | real (DNS) |
| LAN bypass / local network access | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| IPv6 leak block | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Custom MTU / keepalive | — | ✓ | — | — | — | — | ✓ | — | ✓ | ✓ | real |
| Auto failover / reconnect backoff | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | ✓ | ✓ | real |
| Pause VPN timer | — | — | ✓ | — | ✓ | — | — | — | — | ✓ 5/15/30 | real |
| Pause custom minutes | — | — | ✓ | — | — | — | — | — | — | — → added v1.9 | real |
| Data usage stats + graph | — | — | — | — | — | ✓ | — | — | ✓ | ✓ | real |
| Data limit alert | — | — | — | — | — | ✓ | — | — | — | ✓ | real |
| Data limit auto-pause | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Speed test + history | ✓ | — | — | ✓ | — | — | — | — | — | ✓ | real |
| IP / DNS / IPv6 leak check | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | real |
| Privacy/diagnostics report share | — | — | — | — | — | — | — | — | — | ✓ | real |
| Connection log + export | ✓ | — | — | — | — | ✓ | — | — | ✓ | ✓ | real |
| Clear log | ✓ | ✓ | — | — | — | ✓ | — | — | ✓ | — → added v1.9 | real |
| Settings backup export/import | — | — | — | — | — | ✓ | — | — | ✓ | ✓ | real |
| Password-encrypted backup | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| App lock (biometric/PIN) | ✓ | — | — | — | — | — | — | — | — | ✓ | real |
| Screenshot protection | — | — | — | — | — | — | — | — | — | ✓ | real |
| Clipboard auto-clear (config copy) | — | — | — | — | — | — | — | — | — | ✓ | real |
| Widget / QS tile / shortcuts | ✓ | — | ✓ | — | — | ✓ | — | — | ✓ | ✓ | real |
| Notification connect/disconnect/pause | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | real |
| Update checker | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | real |
| Themes dark/light | ✓ | — | ✓ | ✓ | ✓ | ✓ | — | — | ✓ | ✓ | real |
| UI design styles (12) | — | — | — | — | — | ✓(themes) | — | — | — | — → added v1.9 | real |
| Animation styles (12) + speed | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Accent colour / custom colour | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Corner radius / glass / font / density | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Haptics + strength | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Battery saver mode | — | — | — | — | — | — | — | — | — | — → added v1.9 | real |
| Protocol/security info screen | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | — → added v1.9 | real |
| Obfuscation/stealth explainer (honest) | ✓(Stealth P) | ✓(bridges) | ✓(obfuscated P) | — | — | ✓ | — | — | — | — → explainer v1.9 | P (real stealth needs server) |
| Multi-hop / Secure Core / Double VPN | P | P | P | — | P | P | P | — | — | — | P omitted |
| Streaming-optimised servers | P | — | P | P | P | P | — | — | — | — | P omitted |
| Port forwarding | P | — | — | — | — | P | — | — | — | — | P omitted |
| Dedicated/static IP | P | — | P | — | P | P | — | — | — | — | P omitted |
| Server load % | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | — | — | P (their server data; ping shown instead) |
| Own server network / country list | P | P | P | P | P | P | P | peer | — | — | P (user's own free config instead) |
| Data compression / saver | — | — | — | — | — | — | — | — | — | — | not real over WireGuard; omitted honestly |
| Language selector | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | — | English only | omitted until complete translation exists (no half-translated UI) |

## Added in v1.9.0 (this build)
Animation styles ×12 + speed + stagger; UI design styles ×12; accent
swatches + custom HSV; corner radius; glass opacity; font size; density;
background drift speed; press effect; haptic strength; split-tunnel inverse
(only chosen apps); always-protect SSID list; profile tags; ZIP import;
malware + family DNS presets; ping history graph; pause custom minutes;
data-limit auto-pause; clear log; password-encrypted settings backup;
battery saver mode; protocol & security info + obfuscation honest explainer.

## Omitted honestly (paid-server-only / not real client-side)
Multi-hop/Secure Core, streaming servers, port forwarding, dedicated IP,
server load %, own country network, real stealth/obfuscation (needs server
support — explainer added instead), data compression, half-translated
language selector.
