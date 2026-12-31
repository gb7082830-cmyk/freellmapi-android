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
    print("+", " ".join(cmd))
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

def prepare_native_libs():
    lib_dir = os.path.join(ANDROID_DIR, "lib", "arm64-v8a")
    os.makedirs(lib_dir, exist_ok=True)
    renames = {
        b"libz.so.1": b"libz_1.so",
        b"libcrypto.so.4": b"libcrypto_4.so",
        b"libssl.so.4": b"libssl_4.so",
        b"libicui18n.so.79": b"libicui18n_79.so",
        b"libicuuc.so.79": b"libicuuc_79.so",
        b"libicudata.so.79": b"libicudata_79.so",
    }
    prefix = os.environ.get("PREFIX")
    prefix_lib = os.environ.get("TERMUX_PREFIX_LIB", os.path.join(prefix, "lib") if prefix else "/usr/lib")
    node_bin = os.environ.get("NODE_BIN")
    if not node_bin:
        prefix_bin = os.path.join(prefix, "bin", "node") if prefix else "/usr/bin/node"
        node_bin = prefix_bin if os.path.exists(prefix_bin) else shutil.which("node")
    if not node_bin:
        raise RuntimeError("Set NODE_BIN to an arm64 Node executable")
    sources = [
        (node_bin, "libnode_bin.so"),
        (prefix_lib + "/libc++_shared.so", "libc++_shared.so"),
        (prefix_lib + "/libcares.so", "libcares.so"),
        (prefix_lib + "/libsqlite3.so", "libsqlite3.so"),
        (prefix_lib + "/libffi.so", "libffi.so"),
        (prefix_lib + "/libz.so.1", "libz_1.so"),
        (prefix_lib + "/libcrypto.so.4", "libcrypto_4.so"),
        (prefix_lib + "/libssl.so.4", "libssl_4.so"),
        (prefix_lib + "/libicudata.so.79", "libicudata_79.so"),
        (prefix_lib + "/libicuuc.so.79", "libicuuc_79.so"),
        (prefix_lib + "/libicui18n.so.79", "libicui18n_79.so"),
    ]
    for src, dst_name in sources:
        dst = os.path.join(lib_dir, dst_name)
        data = open(os.path.realpath(src), "rb").read()
        for old, new in renames.items():
            assert len(old) == len(new)
            data = data.replace(old + b"\x00", new + b"\x00")
        with open(dst, "wb") as f:
            f.write(data)
    print(f"Prepared {len(sources)} native libraries in {lib_dir}")

def write_aligned_apk(base_apk, dex_path, lib_dir, out_path):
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

        for fn in sorted(os.listdir(lib_dir)):
            if fn.endswith(".so"):
                with open(os.path.join(lib_dir, fn), "rb") as f:
                    write_entry(f"lib/arm64-v8a/{fn}", f.read(), zipfile.ZIP_DEFLATED, align=1)

def main():
    shutil.rmtree(BUILD_DIR, ignore_errors=True)
    os.makedirs(os.path.join(BUILD_DIR, "gen"), exist_ok=True)
    os.makedirs(os.path.join(BUILD_DIR, "classes"), exist_ok=True)
    os.makedirs(os.path.join(BUILD_DIR, "dex"), exist_ok=True)

    prepare_resources()
    prepare_assets_bundle()
    prepare_native_libs()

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
        os.path.join(ANDROID_DIR, "lib", "arm64-v8a"),
        aligned_apk,
    )

    if not os.path.exists(KEYSTORE):
        os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
        run([
            os.path.join(JAVA_BIN, "keytool"),
            "-genkeypair", "-v",
            "-keystore", KEYSTORE,
            "-storepass", "freellmapi",
            "-keypass", "freellmapi",
            "-alias", "freellmapi",
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-dname", "CN=FreeLLMAPI Local,O=FreeLLMAPI,C=US",
        ])

    run([
        "apksigner", "sign",
        "--ks", KEYSTORE,
        "--ks-pass", "pass:freellmapi",
        "--key-pass", "pass:freellmapi",
        "--ks-key-alias", "freellmapi",
        "--out", OUT_APK,
        aligned_apk,
    ])
    run(["apksigner", "verify", "--verbose", OUT_APK])
    print(f"SUCCESS: {OUT_APK} ({os.path.getsize(OUT_APK) / 1048576:.2f} MB)")

if __name__ == "__main__":
    main()
