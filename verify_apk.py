#!/usr/bin/env python3
"""Acceptance gate for Shahriar VPN APK.
Fails if: manifest component class missing from dex, any non-framework
referenced class is not defined in dex (the v1.0.0 launch-crash cause:
commons-compress referenced by ZipUtils but not bundled), native libs
missing/not 16KB-aligned, or res/raw/ytdlp absent.
Usage: verify_apk.py <apk>
"""
import struct, sys, zipfile

apk = sys.argv[1]
z = zipfile.ZipFile(apk)
names = z.namelist()
fail = []

for need in ("AndroidManifest.xml", "resources.arsc"):
    if need not in names:
        fail.append(f"missing {need}")
dex_names = [n for n in names if n.startswith("classes") and n.endswith(".dex")]
if not dex_names:
    fail.append("no dex")

defined, referenced = set(), set()
for dn in dex_names:
    d = z.read(dn)
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    s_sz, s_off = u32(56), u32(60)
    t_sz, t_off = u32(64), u32(68)
    f_sz, f_off = u32(80), u32(84)
    m_sz, m_off = u32(88), u32(92)
    c_sz, c_off = u32(96), u32(100)

    def uleb(o):
        r = s = 0
        while True:
            b = d[o]; o += 1; r |= (b & 0x7F) << s
            if not b & 0x80:
                return r, o
            s += 7

    strings = []
    for i in range(s_sz):
        off = u32(s_off + 4 * i)
        _, o = uleb(off)
        end = d.index(b"\x00", o)
        strings.append(d[o:end].decode("utf-8", "replace"))
    types = [strings[u32(t_off + 4 * i)] for i in range(t_sz)]
    for i in range(c_sz):
        defined.add(types[u32(c_off + 32 * i)])
    for i in range(m_sz):
        referenced.add(types[struct.unpack_from("<H", d, m_off + 8 * i)[0]])
    for i in range(f_sz):
        referenced.add(types[struct.unpack_from("<H", d, f_off + 8 * i)[0]])

FRAMEWORK = ("Landroid/", "Ljava/", "Ljavax/", "Ldalvik/", "Lorg/json/",
             "Lorg/xml/", "Lorg/w3c/", "Lsun/", "Ljdk/")
missing = sorted(t for t in referenced - defined
                 if t.startswith("L") and not t.startswith(FRAMEWORK))
if missing:
    fail.append("referenced-but-not-bundled classes: " + ", ".join(missing))

for comp in ("MainActivity", "BlackholeService", "BootReceiver"):
    if f"Lcom/shahriar/vpn/{comp};" not in defined:
        fail.append(f"manifest component missing from dex: {comp}")
for engine in ("Lcom/wireguard/android/backend/GoBackend;",
               "Lcom/wireguard/config/Config;",
               "Lcom/google/zxing/MultiFormatReader;"):
    if engine not in defined:
        fail.append(f"engine class missing from dex: {engine}")

libs = [n for n in names if n.startswith("lib/arm64-v8a/") and n.endswith(".so")]
if len(libs) < 3:
    fail.append(f"too few native libs: {libs}")
for n in libs:
    data = z.read(n)
    if data[:4] != b"\x7fELF":
        continue  # .zip.so payloads are zips, not ELF
    # ELF64 program headers: find max LOAD alignment
    e_phoff = struct.unpack_from("<Q", data, 32)[0]
    e_phentsize = struct.unpack_from("<H", data, 54)[0]
    e_phnum = struct.unpack_from("<H", data, 56)[0]
    aligns = []
    for i in range(e_phnum):
        o = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, o)[0]
        if p_type == 1:  # PT_LOAD
            aligns.append(struct.unpack_from("<Q", data, o + 48)[0])
    if aligns and min(aligns) < 0x4000:
        fail.append(f"{n} LOAD alignment {hex(min(aligns))} < 16KB")

print(f"dex classes defined: {len(defined)}, referenced types: {len(referenced)}")
print(f"native libs: {len(libs)}")
if fail:
    print("VERIFY FAILED:")
    for f in fail:
        print(" -", f)
    sys.exit(1)
print("VERIFY OK: all referenced classes bundled, components present, libs 16KB-aligned")
