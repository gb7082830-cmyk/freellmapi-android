#!/usr/bin/env python3
"""Build and sign a self-contained FreeLLMAPI Android APK."""
import os
import shutil
import struct
import subprocess
import zipfile

ROOT = os.environ.get(
    "FREELLMAPI_ROOT",
    os.path.abspath(os.path.join(os.path.dirname(__file__), os.pardir)),
)
ANDROID_DIR = os.path.join(ROOT, "android")
BUILD_DIR = os.path.join(ANDROID_DIR, "build")
ANDROID_SDK = os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
if not ANDROID_SDK:
    raise RuntimeError("Set ANDROID_SDK_ROOT or ANDROID_HOME to the Android SDK")
ANDROID_JAR = os.environ.get(
    "ANDROID_JAR",
    os.path.join(ANDROID_SDK, "platforms", "android-35", "android.jar"),
)
KEYSTORE = os.environ.get(
    "FREELLMAPI_KEYSTORE",
    os.path.join(ANDROID_SDK, "freellmapi-release.jks"),
)
KEYSTORE_PASSWORD = os.environ.get("FREELLMAPI_KEYSTORE_PASSWORD", "freellmapi")
KEY_PASSWORD = os.environ.get("FREELLMAPI_KEY_PASSWORD", KEYSTORE_PASSWORD)
KEY_ALIAS = os.environ.get("FREELLMAPI_KEY_ALIAS", "freellmapi")
JAVA_HOME = os.environ.get("JAVA_HOME")
if not JAVA_HOME:
    prefix = os.environ.get("PREFIX")
    JAVA_HOME = os.path.join(prefix, "lib/jvm/java-21-openjdk") if prefix else "/usr/lib/jvm/java-21-openjdk"
JAVA_BIN = os.path.join(JAVA_HOME, "bin")
OUT_APK = os.environ.get(
    "FREELLMAPI_OUT_APK",
    os.path.join(ROOT, "freellmapi-0.16.92.apk"),
)

def run(cmd):
    redacted = []
    hide_next = False
    for arg in cmd:
        if hide_next:
            redacted.append("[REDACTED]")
            hide_next = False
        else:
            redacted.append(arg)
            hide_next = arg in ("-storepass", "-keypass", "--ks-pass", "--key-pass")
    print("+", " ".join(redacted))
    env = os.environ.copy()
    build_tools = os.path.join(ANDROID_SDK, "build-tools")
    tool_dirs = sorted(
        (os.path.join(build_tools, name) for name in os.listdir(build_tools))
        if os.path.isdir(build_tools)
        else [],
        reverse=True,
    )
    env["PATH"] = JAVA_BIN + ":" + (tool_dirs[0] + ":" if tool_dirs else "") + env.get("PATH", "")
    subprocess.run(cmd, check=True, env=env)

def prepare_resources():
    mipmap = os.path.join(ANDROID_DIR, "res", "mipmap-xxxhdpi")
    os.makedirs(mipmap, exist_ok=True)
    shutil.copy2(
        os.path.join(ROOT, "desktop", "assets", "appicon_1024.png"),
        os.path.join(mipmap, "ic_launcher.png"),
    )

def prepare_assets_bundle():
    assets_dir = os.path.join(ANDROID_DIR, "assets")
    os.makedirs(assets_dir, exist_ok=True)
    bundle_zip = os.path.join(assets_dir, "freellmapi-bundle.zip")
    app_assets = os.path.join(ANDROID_DIR, "app-assets", "freellmapi")
    os.makedirs(app_assets, exist_ok=True)
    server_mjs = os.path.join(app_assets, "server.mjs")
    bundled_server = os.path.join(ROOT, "desktop", "build", "server.mjs")
    if not os.path.exists(bundled_server):
        raise RuntimeError(
            "Desktop server bundle missing; run npm install --ignore-scripts, "
            "npm run build -w client, and node desktop/scripts/bundle-server.mjs"
        )
    shutil.copy2(bundled_server, server_mjs)
    prefix = os.environ.get("PREFIX")
    cert_pem = os.environ.get(
        "SSL_CERT_FILE",
        os.path.join(prefix, "etc", "tls", "cert.pem") if prefix else "/etc/ssl/certs/ca-certificates.crt",
    )
    client_dist = os.path.join(ROOT, "client", "dist")

    with zipfile.ZipFile(bundle_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        zf.write(server_mjs, "server.mjs")
        zf.write(cert_pem, "cert.pem")
        for dirpath, _, filenames in os.walk(client_dist):
            for fn in sorted(filenames):
                full = os.path.join(dirpath, fn)
                rel = os.path.relpath(full, client_dist)
                zf.write(full, os.path.join("client-dist", rel))
    print(f"Created {bundle_zip} ({os.path.getsize(bundle_zip) / 1048576:.2f} MB)")

def prepare_native_libs(abi):
    if abi not in ("arm64-v8a", "armeabi-v7a"):
        raise ValueError(f"Unsupported Android ABI: {abi}")
    lib_dir = os.path.join(ANDROID_DIR, "lib", abi)
    shutil.rmtree(lib_dir, ignore_errors=True)
    os.makedirs(lib_dir, exist_ok=True)
    arch_key = {"arm64-v8a": "AARCH64", "armeabi-v7a": "ARM"}[abi]
    prefix = os.environ.get("PREFIX")
    prefix_lib = os.environ.get(
        "TERMUX_PREFIX_" + arch_key + "_LIB",
        os.environ.get("TERMUX_PREFIX_LIB", os.path.join(prefix, "lib") if prefix else "/usr/lib"),
    )
    node_bin = os.environ.get("NODE_BIN_" + arch_key, os.environ.get("NODE_BIN"))
    if not node_bin:
        prefix_bin = os.path.join(prefix, "bin", "node") if prefix else "/usr/bin/node"
        node_bin = prefix_bin if os.path.exists(prefix_bin) else shutil.which("node")
    if not node_bin:
        raise RuntimeError(f"Set NODE_BIN_{arch_key} to a {abi} Node executable")

    def library_path(name, versioned=False):
        direct = os.path.join(prefix_lib, name)
        if not versioned and os.path.exists(direct):
            return direct
        if versioned:
            stem = name.removesuffix(".so")
            candidates = [
                os.path.join(prefix_lib, entry)
                for entry in os.listdir(prefix_lib)
                if entry.startswith(stem + ".so.")
                and entry[len(stem + ".so."):].split(".")[0].isdigit()
            ]
            if candidates:
                return sorted(candidates, key=lambda path: os.path.basename(path))[0]
            if os.path.exists(direct):
                return direct
        raise FileNotFoundError(f"Android runtime library not found: {name} in {prefix_lib}")

    sources = [(node_bin, "libnode_bin.so")]
    for name in ("libc++_shared.so", "libcares.so", "libsqlite3.so", "libffi.so"):
        sources.append((library_path(name), name))

    renames = {}
    for name in ("libz.so", "libcrypto.so", "libssl.so", "libicudata.so", "libicuuc.so", "libicui18n.so"):
        src = library_path(name, versioned=True)
        old = os.path.basename(src).encode()
        new = old.replace(b".so.", b"_") + b".so"
        if len(old) != len(new):
            raise RuntimeError(f"Cannot safely rename native library {old!r} to {new!r}")
        renames[old] = new
        sources.append((src, new.decode()))

    for src, dst_name in sources:
        dst = os.path.join(lib_dir, dst_name)
        data = open(os.path.realpath(src), "rb").read()
        for old, new in renames.items():
            assert len(old) == len(new)
            data = data.replace(old + b"\x00", new + b"\x00")
        with open(dst, "wb") as f:
            f.write(data)
    print(f"Prepared {len(sources)} native libraries in {lib_dir}")
    return lib_dir

def write_aligned_apk(base_apk, dex_path, lib_dirs, out_path):
    """Merge base.apk, classes.dex, and native libs, aligning stored entries to 4 bytes."""
    with zipfile.ZipFile(base_apk, "r") as zin, zipfile.ZipFile(out_path, "w") as zout:
        def write_entry(info_or_name, data, compress_type, align=4):
            if isinstance(info_or_name, zipfile.ZipInfo):
                zi = zipfile.ZipInfo(info_or_name.filename)
                zi.date_time = (2026, 1, 1, 0, 0, 0)
                zi.external_attr = info_or_name.external_attr
            else:
                zi = zipfile.ZipInfo(info_or_name)
                zi.date_time = (2026, 1, 1, 0, 0, 0)
            zi.compress_type = compress_type
            if compress_type == zipfile.ZIP_STORED and align > 1:
                # Local file header = 30 bytes + filename len + extra len
                cur_offset = zout.fp.tell()
                header_len = 30 + len(zi.filename.encode("utf-8"))
                rem = (cur_offset + header_len) % align
                if rem != 0:
                    pad = align - rem
                    zi.extra = b"\x00" * pad
            zout.writestr(zi, data, compress_type=compress_type)

        for item in zin.infolist():
            data = zin.read(item.filename)
            if item.filename == "resources.arsc":
                write_entry(item, data, zipfile.ZIP_STORED, align=4)
            else:
                write_entry(item, data, item.compress_type, align=1)

        with open(dex_path, "rb") as f:
            write_entry("classes.dex", f.read(), zipfile.ZIP_DEFLATED, align=1)

        for abi, lib_dir in lib_dirs:
            for fn in sorted(os.listdir(lib_dir)):
                if fn.endswith(".so"):
                    with open(os.path.join(lib_dir, fn), "rb") as f:
                        write_entry(f"lib/{abi}/{fn}", f.read(), zipfile.ZIP_DEFLATED, align=1)

def main():
    shutil.rmtree(BUILD_DIR, ignore_errors=True)
    os.makedirs(os.path.join(BUILD_DIR, "gen"), exist_ok=True)
    os.makedirs(os.path.join(BUILD_DIR, "classes"), exist_ok=True)
    os.makedirs(os.path.join(BUILD_DIR, "dex"), exist_ok=True)

    prepare_resources()
    prepare_assets_bundle()
    abis = [
        abi.strip()
        for abi in os.environ.get("ANDROID_ABIS", "arm64-v8a").split(",")
        if abi.strip()
    ]
    lib_dirs = [(abi, prepare_native_libs(abi)) for abi in abis]

    res_zip = os.path.join(BUILD_DIR, "res.zip")
    base_apk = os.path.join(BUILD_DIR, "base.apk")
    run(["aapt2", "compile", "--dir", os.path.join(ANDROID_DIR, "res"), "-o", res_zip])
    run([
        "aapt2", "link",
        "-o", base_apk,
        "-I", ANDROID_JAR,
        "--manifest", os.path.join(ANDROID_DIR, "AndroidManifest.xml"),
        "--java", os.path.join(BUILD_DIR, "gen"),
        "-A", os.path.join(ANDROID_DIR, "assets"),
        "--auto-add-overlay",
        res_zip,
    ])

    java_files = []
    for root_dir in [os.path.join(BUILD_DIR, "gen"), os.path.join(ANDROID_DIR, "src")]:
        for dp, _, fns in os.walk(root_dir):
            for fn in fns:
                if fn.endswith(".java"):
                    java_files.append(os.path.join(dp, fn))

    run([
        os.path.join(JAVA_BIN, "javac"),
        "--release", "11",
        "-classpath", ANDROID_JAR,
        "-d", os.path.join(BUILD_DIR, "classes"),
        *java_files,
    ])

    class_files = []
    for dp, _, fns in os.walk(os.path.join(BUILD_DIR, "classes")):
        for fn in fns:
            if fn.endswith(".class"):
                class_files.append(os.path.join(dp, fn))

    run([
        "d8",
        "--min-api", "26",
        "--lib", ANDROID_JAR,
        "--output", os.path.join(BUILD_DIR, "dex"),
        *class_files,
    ])

    aligned_apk = os.path.join(BUILD_DIR, "aligned.apk")
    write_aligned_apk(
        base_apk,
        os.path.join(BUILD_DIR, "dex", "classes.dex"),
        lib_dirs,
        aligned_apk,
    )

    if not os.path.exists(KEYSTORE):
        os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
        run([
            os.path.join(JAVA_BIN, "keytool"),
            "-genkeypair", "-v",
            "-keystore", KEYSTORE,
            "-storepass", KEYSTORE_PASSWORD,
            "-keypass", KEY_PASSWORD,
            "-alias", KEY_ALIAS,
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-dname", "CN=FreeLLMAPI Local,O=FreeLLMAPI,C=US",
        ])

    run([
        "apksigner", "sign",
        "--ks", KEYSTORE,
        "--ks-pass", "pass:" + KEYSTORE_PASSWORD,
        "--key-pass", "pass:" + KEY_PASSWORD,
        "--ks-key-alias", KEY_ALIAS,
        "--out", OUT_APK,
        aligned_apk,
    ])
    run(["apksigner", "verify", "--verbose", OUT_APK])
    print(f"SUCCESS: {OUT_APK} ({os.path.getsize(OUT_APK) / 1048576:.2f} MB)")

if __name__ == "__main__":
    main()
