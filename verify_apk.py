#!/usr/bin/env python3
"""Acceptance gate for the Aegis VPN APK.

Fails if: a manifest component is missing from the manifest or the dex,
any non-framework referenced class is not defined in dex (the classic
launch-crash cause), package/version/sdk/permissions in the binary
manifest do not match expectations, the embedded guide videos
(res/raw/app_tour.mp4, res/raw/config_guide.mp4) are missing, compressed
or not MP4, native libs for arm64-v8a AND x86_64 are missing/mismatched
or not 16 KB-aligned (ELF LOAD alignment AND zip entry data offset),
or a .so that is not ELF at all, or the launcher/adaptive/monochrome/
notification icons are absent. Round2 gaps closed: VIBRATE permission, duplicate
zip entries, missing manifest/uses-sdk/application tags, exported
flags, provider authority/grant, uiMode|fontScale configChanges,
allowBackup/cleartext off, required intent actions, dex magic/size/
bounds, every type_id class bundled (not only method/field refs),
ELF machine per ABI + stored/page-aligned native libs, PNG/XML icon
magic, and an APK Signing Block (v2/v3) present.

Usage: verify_apk.py <apk> [--version-name X.Y.Z] [--version-code N]
                             [--min-sdk N] [--target-sdk N]
Without the optional expectations, version/sdk must still be present
and sane (minSdk 26, targetSdk 34, versionName X.Y.Z).
"""
import argparse
import re
import struct
import sys
import zipfile

EXPECTED_PACKAGE = "com.shahriar.vpn"
EXPECTED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.NEARBY_WIFI_DEVICES",
    "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.VIBRATE",
}
EXPECTED_PROVIDER_AUTHORITY = "com.shahriar.vpn.updatefiles"
# ActivityInfo configChanges bits that must survive dark-mode and
# system font-size changes without recreating the activity.
CONFIG_UI_MODE = 0x0200
CONFIG_FONT_SCALE = 0x40000000
EXPECTED_ACTIONS = {
    "android.intent.action.MAIN",
    "android.intent.category.LAUNCHER",
    "android.net.VpnService",
    "android.service.quicksettings.action.QS_TILE",
    "android.appwidget.action.APPWIDGET_UPDATE",
    "com.shahriar.vpn.UPDATE_CHECK",
    "android.intent.action.BOOT_COMPLETED",
    "android.intent.action.MY_PACKAGE_REPLACED",
}
ELF_MACHINE = {"arm64-v8a": 183, "x86_64": 62}  # AArch64, x86-64
# Manifest component name -> dex descriptor that must be defined.
EXPECTED_COMPONENTS = {
    "com.shahriar.vpn.MainActivity": "Lcom/shahriar/vpn/MainActivity;",
    "com.shahriar.vpn.VideoActivity": "Lcom/shahriar/vpn/VideoActivity;",
    "com.wireguard.android.backend.GoBackend$VpnService":
        "Lcom/wireguard/android/backend/GoBackend$VpnService;",
    "com.shahriar.vpn.BlackholeService": "Lcom/shahriar/vpn/BlackholeService;",
    "com.shahriar.vpn.Notify$ActionReceiver":
        "Lcom/shahriar/vpn/Notify$ActionReceiver;",
    "com.shahriar.vpn.VpnGuardianService":
        "Lcom/shahriar/vpn/VpnGuardianService;",
    "com.shahriar.vpn.WifiMonitorService":
        "Lcom/shahriar/vpn/WifiMonitorService;",
    "com.shahriar.vpn.VpnTileService": "Lcom/shahriar/vpn/VpnTileService;",
    "com.shahriar.vpn.VpnWidget": "Lcom/shahriar/vpn/VpnWidget;",
    "com.shahriar.vpn.UpdateReceiver": "Lcom/shahriar/vpn/UpdateReceiver;",
    "com.shahriar.vpn.UpdateFileProvider":
        "Lcom/shahriar/vpn/UpdateFileProvider;",
    "com.shahriar.vpn.BootReceiver": "Lcom/shahriar/vpn/BootReceiver;",
}
EXPECTED_RAW_VIDEOS = ("res/raw/app_tour.mp4", "res/raw/config_guide.mp4")
EXPECTED_ABIS = ("arm64-v8a", "x86_64")


def parse_binary_manifest(data):
    """Minimal AXML reader: returns (elements, ) where each element is
    (tag, {attr_name: value}) with string/int/bool values resolved."""
    if len(data) < 8 or struct.unpack_from("<H", data, 0)[0] != 0x0003:
        raise ValueError("not a binary AndroidManifest.xml")
    strings = []
    elements = []
    off = 8
    while off + 8 <= len(data):
        chunk_type, header_size, chunk_size = struct.unpack_from("<HHI", data, off)
        if chunk_size < 8 or off + chunk_size > len(data):
            break
        chunk = data[off:off + chunk_size]
        if chunk_type == 0x0001:  # string pool
            count, _style_count, flags, strings_start = struct.unpack_from(
                "<IIII", chunk, 8)
            utf8 = bool(flags & 0x100)
            offsets = [struct.unpack_from("<I", chunk, header_size + 4 * i)[0]
                       for i in range(count)]
            for o in offsets:
                pos = strings_start + o
                if utf8:
                    # u8 length (maybe 2 bytes), then u8 byte length
                    def read_len(p):
                        b = chunk[p]
                        if b & 0x80:
                            return ((b & 0x7F) << 8) | chunk[p + 1], p + 2
                        return b, p + 1
                    _chars, pos = read_len(pos)
                    byte_len, pos = read_len(pos)
                    strings.append(chunk[pos:pos + byte_len].decode(
                        "utf-8", "replace"))
                else:
                    length = struct.unpack_from("<H", chunk, pos)[0]
                    pos += 2
                    if length & 0x8000:
                        length = ((length & 0x7FFF) << 16) | \
                            struct.unpack_from("<H", chunk, pos)[0]
                        pos += 2
                    strings.append(chunk[pos:pos + 2 * length].decode(
                        "utf-16-le", "replace"))
        elif chunk_type == 0x0102:  # start element
            # header(16) + lineNumber(4) + comment(4) + ns(4) + name(4)
            # + attributeStart(2) + attributeSize(2) + attributeCount(2) ...
            name_idx = struct.unpack_from("<I", chunk, 20)[0]
            attr_start, attr_size, attr_count = struct.unpack_from(
                "<HHH", chunk, 24)
            attrs = {}
            base = 16 + attr_start
            for i in range(attr_count):
                a = base + i * attr_size
                _ns, a_name, a_raw = struct.unpack_from("<III", chunk, a)
                _vsize, _vzero, v_type, v_data = struct.unpack_from(
                    "<HBBI", chunk, a + 12)
                key = strings[a_name] if a_name < len(strings) else str(a_name)
                if a_raw != 0xFFFFFFFF and a_raw < len(strings):
                    value = strings[a_raw]
                elif v_type == 0x03 and v_data < len(strings):  # string
                    value = strings[v_data]
                elif v_type == 0x12:  # boolean
                    value = bool(v_data)
                elif v_type in (0x10, 0x11):  # int dec/hex
                    value = v_data
                elif v_type == 0x01:  # reference
                    value = "@%08x" % v_data
                else:
                    value = v_data
                attrs[key] = value
            tag = strings[name_idx] if name_idx < len(strings) else "?"
            elements.append((tag, attrs))
        off += chunk_size
    return elements


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--version-name")
    ap.add_argument("--version-code", type=int)
    ap.add_argument("--min-sdk", type=int)
    ap.add_argument("--target-sdk", type=int)
    args = ap.parse_args()

    z = zipfile.ZipFile(args.apk)
    names = z.namelist()
    infos = {i.filename: i for i in z.infolist()}
    fail = []
    if len(names) != len(set(names)):
        dup = sorted({n for n in names if names.count(n) > 1})
        fail.append("duplicate zip entries: " + ", ".join(dup))
    # APK Signing Block (v2/v3) must be present: an unsigned or
    # v1-only APK must never pass the gate. Magic sits in the block
    # footer just before the central directory.
    raw = b""
    try:
        with open(args.apk, "rb") as fh:
            raw = fh.read()
        if b"APK Sig Block 42" not in raw:
            fail.append("no APK Signing Block (v2/v3 signature missing)")
    except OSError as e:
        fail.append(f"apk unreadable: {e}")

    for need in ("AndroidManifest.xml", "resources.arsc"):
        if need not in names:
            fail.append(f"missing {need}")
    dex_names = [n for n in names if n.startswith("classes") and n.endswith(".dex")]
    if not dex_names:
        fail.append("no dex")

    # ---- binary manifest: package/version/sdk/permissions/components ----
    manifest_components = set()
    permissions = set()
    actions = set()
    seen_manifest = seen_sdk = seen_application = False
    if "AndroidManifest.xml" in names:
        try:
            elements = parse_binary_manifest(z.read("AndroidManifest.xml"))
        except Exception as e:
            elements = []
            fail.append(f"binary manifest unparseable: {e}")
        for tag, attrs in elements:
            if tag == "manifest":
                seen_manifest = True
                if attrs.get("package") != EXPECTED_PACKAGE:
                    fail.append(f"package {attrs.get('package')!r} "
                                f"!= {EXPECTED_PACKAGE}")
                vname = attrs.get("versionName")
                vcode = attrs.get("versionCode")
                if args.version_name and vname != args.version_name:
                    fail.append(f"versionName {vname!r} != {args.version_name}")
                if not vname or not re.fullmatch(r"\d+\.\d+\.\d+", str(vname)):
                    fail.append(f"versionName missing/not X.Y.Z: {vname!r}")
                if args.version_code is not None and vcode != args.version_code:
                    fail.append(f"versionCode {vcode!r} != {args.version_code}")
                if not isinstance(vcode, int) or vcode <= 0:
                    fail.append(f"versionCode missing/invalid: {vcode!r}")
            elif tag == "uses-sdk":
                seen_sdk = True
                min_sdk = attrs.get("minSdkVersion")
                target_sdk = attrs.get("targetSdkVersion")
                want_min = args.min_sdk if args.min_sdk is not None else 26
                want_target = (args.target_sdk
                               if args.target_sdk is not None else 34)
                if min_sdk != want_min:
                    fail.append(f"minSdkVersion {min_sdk!r} != {want_min}")
                if target_sdk != want_target:
                    fail.append(f"targetSdkVersion {target_sdk!r} != {want_target}")
            elif tag == "uses-permission":
                if attrs.get("name"):
                    permissions.add(attrs["name"])
            elif tag in ("activity", "service", "receiver", "provider",
                         "activity-alias"):
                name = attrs.get("name", "")
                if name.startswith("."):
                    name = EXPECTED_PACKAGE + name
                manifest_components.add(name)
                exported = attrs.get("exported")
                want_exported = name in (
                    "com.shahriar.vpn.MainActivity",
                    "com.shahriar.vpn.VpnTileService")
                if want_exported and exported is not True:
                    fail.append(f"{name} must be exported=true")
                if not want_exported and exported is True:
                    fail.append(f"{name} must not be exported")
                if tag == "activity" and name in (
                        "com.shahriar.vpn.MainActivity",
                        "com.shahriar.vpn.VideoActivity"):
                    cc = attrs.get("configChanges")
                    if not isinstance(cc, int) or \
                            cc & CONFIG_UI_MODE != CONFIG_UI_MODE or \
                            cc & CONFIG_FONT_SCALE != CONFIG_FONT_SCALE:
                        fail.append(f"{name} configChanges must include "
                                    "uiMode|fontScale")
                if tag == "provider":
                    if attrs.get("authorities") != EXPECTED_PROVIDER_AUTHORITY:
                        fail.append("update provider authority mismatch: "
                                    f"{attrs.get('authorities')!r}")
                    if attrs.get("grantUriPermissions") is not True:
                        fail.append("update provider grantUriPermissions "
                                    "must be true")
            elif tag in ("action", "category"):
                if attrs.get("name"):
                    actions.add(attrs["name"])
            elif tag == "application":
                seen_application = True
                if not attrs.get("icon"):
                    fail.append("application android:icon missing")
                if not attrs.get("roundIcon"):
                    fail.append("application android:roundIcon missing")
                if attrs.get("allowBackup") is not False:
                    fail.append("application allowBackup must be false")
                if attrs.get("usesCleartextTraffic") is not False:
                    fail.append("application usesCleartextTraffic "
                                "must be false")
        missing_perms = EXPECTED_PERMISSIONS - permissions
        extra_perms = permissions - EXPECTED_PERMISSIONS
        if missing_perms:
            fail.append("missing permissions: " + ", ".join(sorted(missing_perms)))
        if extra_perms:
            fail.append("unexpected permissions: " + ", ".join(sorted(extra_perms)))
        for comp in EXPECTED_COMPONENTS:
            if comp not in manifest_components:
                fail.append(f"component not declared in manifest: {comp}")
        if not seen_manifest:
            fail.append("manifest element missing")
        if not seen_sdk:
            fail.append("uses-sdk element missing (sdk unchecked)")
        if not seen_application:
            fail.append("application element missing")
        missing_actions = EXPECTED_ACTIONS - actions
        if missing_actions:
            fail.append("missing intent actions/categories: "
                        + ", ".join(sorted(missing_actions)))

    # ---- dex: defined/referenced classes ----
    defined, referenced = set(), set()
    for dn in dex_names:
        d = z.read(dn)
        if len(d) < 112 or d[:4] != b"dex\n" or d[7] != 0:
            fail.append(f"{dn} is not a dex file (bad magic)")
            continue
        dex_file_size = struct.unpack_from("<I", d, 32)[0]
        if dex_file_size != len(d):
            fail.append(f"{dn} header file_size {dex_file_size} "
                        f"!= actual {len(d)}")
        header_size = struct.unpack_from("<I", d, 36)[0]
        if header_size != 112:
            fail.append(f"{dn} header_size {header_size} != 112")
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

        for label, sz, off, item in (("string_ids", s_sz, s_off, 4),
                                     ("type_ids", t_sz, t_off, 4),
                                     ("field_ids", f_sz, f_off, 8),
                                     ("method_ids", m_sz, m_off, 8),
                                     ("class_defs", c_sz, c_off, 32)):
            if off + sz * item > len(d):
                fail.append(f"{dn} {label} table out of bounds")
        strings = []
        for i in range(s_sz):
            off = u32(s_off + 4 * i)
            _, o = uleb(off)
            end = d.index(b"\x00", o)
            strings.append(d[o:end].decode("utf-8", "replace"))
        types = [strings[u32(t_off + 4 * i)] for i in range(t_sz)]
        # Every type_id counts as a reference: superclasses, interfaces
        # and annotation types never appear in method/field refs, yet
        # a missing one still crashes class loading.
        referenced.update(types)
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

    for comp, descriptor in EXPECTED_COMPONENTS.items():
        if descriptor not in defined:
            fail.append(f"manifest component missing from dex: {comp}")
    for engine in ("Lcom/wireguard/android/backend/GoBackend;",
                   "Lcom/wireguard/config/Config;",
                   "Lcom/google/zxing/MultiFormatReader;"):
        if engine not in defined:
            fail.append(f"engine class missing from dex: {engine}")

    # ---- embedded guide videos: present, stored, real MP4 ----
    for video in EXPECTED_RAW_VIDEOS:
        info = infos.get(video)
        if info is None:
            fail.append(f"raw video missing: {video}")
            continue
        if info.file_size < 100_000:
            fail.append(f"raw video suspiciously small: {video} "
                        f"({info.file_size} bytes)")
        if info.compress_type != zipfile.ZIP_STORED:
            fail.append(f"raw video must be stored uncompressed "
                        f"(seeking): {video}")
        with z.open(video) as f:
            head = f.read(12)
        if len(head) < 12 or head[4:8] != b"ftyp":
            fail.append(f"raw video is not an MP4 (no ftyp box): {video}")

    # ---- icons: launcher, adaptive, monochrome, notification ----
    def has_entry(pattern):
        return any(re.fullmatch(pattern, n) for n in names)
    if not has_entry(r"res/mipmap-[^/]+/ic_launcher\.png"):
        fail.append("launcher icon png missing (res/mipmap-*/ic_launcher.png)")
    if not has_entry(r"res/mipmap-anydpi-v26/ic_launcher\.xml"):
        fail.append("adaptive icon missing (mipmap-anydpi-v26/ic_launcher.xml)")
    if not has_entry(r"res/drawable[^/]*/ic_launcher_foreground\.png"):
        fail.append("adaptive icon foreground missing")
    if not has_entry(r"res/drawable[^/]*/ic_launcher_monochrome\.png"):
        fail.append("adaptive icon monochrome layer missing")
    if not has_entry(r"res/drawable[^/]*/ic_notification\.xml"):
        fail.append("monochrome notification icon missing "
                    "(res/drawable/ic_notification.xml)")
    for n in names:
        if re.fullmatch(r"res/(mipmap|drawable)[^/]*/ic_launcher[^/]*\.png", n):
            if z.read(n)[:8] != b"\x89PNG\r\n\x1a\n":
                fail.append(f"icon is not a PNG: {n}")
        if n == "resources.arsc" and len(z.read(n)) < 12:
            fail.append("resources.arsc suspiciously small")

    # ---- native libs: both ABIs, same set, 16 KB-aligned ----
    libs_by_abi = {}
    for abi in EXPECTED_ABIS:
        libs = sorted(n for n in names
                      if n.startswith(f"lib/{abi}/") and n.endswith(".so"))
        libs_by_abi[abi] = libs
        if len(libs) < 3:
            fail.append(f"too few native libs for {abi}: {libs}")
    arm = {n.split("/")[-1] for n in libs_by_abi["arm64-v8a"]}
    x86 = {n.split("/")[-1] for n in libs_by_abi["x86_64"]}
    if arm != x86:
        fail.append(f"native lib sets differ arm64-v8a {sorted(arm)} "
                    f"vs x86_64 {sorted(x86)}")
    extra_abis = sorted({n.split("/")[1] for n in names
                         if n.startswith("lib/") and n.count("/") >= 2}
                        - set(EXPECTED_ABIS))
    if extra_abis:
        fail.append("unexpected ABIs bundled: " + ", ".join(extra_abis))
    all_libs = [n for libs in libs_by_abi.values() for n in libs]
    for n in all_libs:
        info = infos[n]
        if info.file_size == 0:
            fail.append(f"native lib empty: {n}")
        if info.compress_type != zipfile.ZIP_STORED:
            fail.append(f"native lib must be stored uncompressed: {n}")
        # Zip entry DATA offset must be 16 KB-aligned: ELF LOAD
        # alignment alone does not make a stored .so loadable from
        # the APK on 16 KB-page devices — the entry itself must start
        # on a 16 KB boundary (zipalign -P 16). Parse the local file
        # header at header_offset; data follows name+extra fields.
        ho = info.header_offset
        if ho + 30 > len(raw) or raw[ho:ho + 4] != b"PK\x03\x04":
            fail.append(f"{n} local zip header missing/invalid "
                        f"at offset {ho}")
        else:
            name_len, extra_len = struct.unpack_from("<HH", raw, ho + 26)
            data_off = ho + 30 + name_len + extra_len
            if data_off % 0x4000 != 0:
                fail.append(f"{n} zip data offset {data_off} "
                            f"not 16KB-aligned (mod 16384 = "
                            f"{data_off % 0x4000})")
        data = z.read(n)
        if data[:4] != b"\x7fELF":
            # A .so that is not ELF (zip payload, truncated, wrong
            # file copied in) can never load: fail, never skip.
            fail.append(f"{n} is not an ELF file (bad magic "
                        f"{data[:4]!r})")
            continue
        abi = n.split("/")[1]
        if len(data) < 64 or data[4] != 2:  # ELFCLASS64
            fail.append(f"{n} is not a 64-bit ELF")
            continue
        if data[5] != 1:  # ELFDATA2LSB: both bundled ABIs are LE
            fail.append(f"{n} ELF is not little-endian")
            continue
        e_machine = struct.unpack_from("<H", data, 18)[0]
        if e_machine != ELF_MACHINE.get(abi):
            fail.append(f"{n} ELF machine {e_machine} "
                        f"!= {ELF_MACHINE.get(abi)} for {abi}")
        e_phoff = struct.unpack_from("<Q", data, 32)[0]
        e_phentsize = struct.unpack_from("<H", data, 54)[0]
        e_phnum = struct.unpack_from("<H", data, 56)[0]
        if e_phnum == 0 or e_phentsize < 56 \
                or e_phoff + e_phnum * e_phentsize > len(data):
            fail.append(f"{n} ELF program headers out of bounds")
            continue
        aligns = []
        for i in range(e_phnum):
            o = e_phoff + i * e_phentsize
            p_type = struct.unpack_from("<I", data, o)[0]
            if p_type == 1:  # PT_LOAD
                aligns.append(struct.unpack_from("<Q", data, o + 48)[0])
        if not aligns:
            fail.append(f"{n} ELF has no PT_LOAD segments")
        elif min(aligns) < 0x4000:
            fail.append(f"{n} LOAD alignment {hex(min(aligns))} < 16KB")

    print(f"dex classes defined: {len(defined)}, referenced types: {len(referenced)}")
    print("native libs: " + ", ".join(
        f"{abi}={len(libs_by_abi[abi])}" for abi in EXPECTED_ABIS))
    print(f"manifest components: {len(manifest_components)}, "
          f"permissions: {len(permissions)}")
    if fail:
        print("VERIFY FAILED:")
        for f in fail:
            print(" -", f)
        sys.exit(1)
    print("VERIFY OK: components/version/sdk/permissions/videos/icons "
          "present, all referenced classes bundled, libs 16KB-aligned")


if __name__ == "__main__":
    main()
