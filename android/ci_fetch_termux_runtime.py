#!/usr/bin/env python3
"""Download and extract the Termux Node runtime for an Android ABI."""
import argparse
import gzip
import os
import re
import subprocess
import urllib.request
from pathlib import Path


REPOSITORY = "https://packages.termux.dev/apt/termux-main"


def parse_packages(data):
    packages = {}
    for block in data.split("\n\n"):
        fields = {}
        current = None
        for line in block.splitlines():
            if line[:1].isspace() and current:
                fields[current] += " " + line.strip()
            elif ": " in line:
                current, value = line.split(": ", 1)
                fields[current] = value
        if fields.get("Package") and fields.get("Filename"):
            packages[fields["Package"]] = fields
    return packages


def dependency_groups(value):
    for group in value.split(","):
        alternatives = []
        for alternative in group.split("|"):
            package = re.sub(r"\s*\[[^]]*\]|\s*<[^>]*>", "", alternative).strip()
            package = re.sub(r"\s*\(.*$", "", package).strip()
            package = package.split(":", 1)[0].strip()
            if package:
                alternatives.append(package)
        if alternatives:
            yield alternatives


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--arch", choices=("aarch64", "arm"), required=True)
    parser.add_argument("--destination", required=True)
    parser.add_argument("--github-env", required=True)
    args = parser.parse_args()

    destination = Path(args.destination).resolve()
    destination.mkdir(parents=True, exist_ok=True)
    index_url = f"{REPOSITORY}/dists/stable/main/binary-{args.arch}/Packages.gz"
    with urllib.request.urlopen(index_url, timeout=60) as response:
        packages = parse_packages(gzip.decompress(response.read()).decode())

    pending = ["nodejs"]
    selected = {}
    while pending:
        name = pending.pop()
        if name in selected:
            continue
        package = packages.get(name)
        if package is None:
            raise RuntimeError(f"Termux package is missing for {args.arch}: {name}")
        selected[name] = package
        for field in ("Pre-Depends", "Depends"):
            for alternatives in dependency_groups(package.get(field, "")):
                dependency = next((candidate for candidate in alternatives if candidate in packages), None)
                if dependency is None:
                    raise RuntimeError(f"No available package satisfies {alternatives} for {name}")
                if dependency not in selected:
                    pending.append(dependency)

    extract_root = destination / "root"
    extract_root.mkdir(exist_ok=True)
    for name, package in selected.items():
        archive = destination / (name + ".deb")
        url = f"{REPOSITORY}/{package['Filename']}"
        urllib.request.urlretrieve(url, archive)
        subprocess.run(["dpkg-deb", "-x", str(archive), str(extract_root)], check=True)
        archive.unlink()

    node_candidates = list(extract_root.rglob("bin/node"))
    if len(node_candidates) != 1:
        raise RuntimeError(f"Expected one Termux Node executable, found {len(node_candidates)}")
    node_bin = node_candidates[0]
    prefix = node_bin.parent.parent
    if not (prefix / "lib").is_dir():
        raise RuntimeError(f"Termux library directory missing under {prefix}")

    env_values = {
        "NODE_BIN_" + args.arch.upper(): str(node_bin),
        "TERMUX_PREFIX_" + args.arch.upper() + "_LIB": str(prefix / "lib"),
    }
    with open(args.github_env, "a", encoding="utf-8") as env_file:
        for name, value in env_values.items():
            env_file.write(f"{name}={value}\n")
    print(f"Prepared Termux Node for {args.arch} ({len(selected)} packages)")


if __name__ == "__main__":
    main()
