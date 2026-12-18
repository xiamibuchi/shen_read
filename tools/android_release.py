"""Validate the Android release version and sign the three APKs built by Gradle."""

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
from shutil import copyfile
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile


ROOT = Path(__file__).resolve().parents[1]
VERSION = re.compile(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}")
APP_ID = "io.shenread.app"
APK_ABIS = {
    "arm64-v8a": {"arm64-v8a"},
    "x86_64": {"x86_64"},
    "universal": {"arm64-v8a", "x86_64"},
}


def read_version(properties):
    names = re.findall(r"^shenreadVersionName=(.*)$", properties, re.MULTILINE)
    codes = re.findall(r"^shenreadVersionCode=(.*)$", properties, re.MULTILINE)
    if len(names) != 1 or not VERSION.fullmatch(names[0]):
        raise ValueError("Set one shenreadVersionName in MAJOR.MINOR.PATCH format in gradle.properties.")
    if len(codes) != 1 or not re.fullmatch(r"[1-9][0-9]{0,9}", codes[0]) or int(codes[0]) > 2_100_000_000:
        raise ValueError("Set one shenreadVersionCode between 1 and 2100000000 in gradle.properties.")
    return names[0], int(codes[0])


def git(*args):
    return subprocess.check_output(["git", "-C", str(ROOT), *args], text=True, encoding="utf-8")


def check_version():
    name, code = read_version(git("show", "HEAD:gradle.properties"))
    version = tuple(map(int, name.split(".")))
    for tag in git("tag", "--list", "v*").splitlines():
        if not VERSION.fullmatch(tag[1:]):
            continue
        if version <= tuple(map(int, tag[1:].split("."))):
            raise ValueError(f"shenreadVersionName must be newer than {tag}.")
        _, previous_code = read_version(git("show", f"refs/tags/{tag}:gradle.properties"))
        if code <= previous_code:
            raise ValueError(f"shenreadVersionCode must be larger than {previous_code} ({tag}).")
    print(f"name={name}\ncode={code}\ntag=v{name}")


def apk_sources(directory, name, code):
    metadata = json.loads((directory / "output-metadata.json").read_text(encoding="utf-8"))
    if metadata["applicationId"] != APP_ID or metadata["variantName"] != "release":
        raise ValueError(f"Expected release APKs for {APP_ID}.")
    sources = {}
    for item in metadata["elements"]:
        filters = item["filters"]
        if item["type"] == "UNIVERSAL" and not filters:
            variant = "universal"
        elif item["type"] == "ONE_OF_MANY" and len(filters) == 1 and filters[0]["filterType"] == "ABI":
            variant = filters[0]["value"]
        else:
            raise ValueError("Unexpected APK output in Gradle metadata. Build with -PsplitAbis=true.")
        if variant not in APK_ABIS or variant in sources:
            raise ValueError(f"Unexpected or duplicate APK variant: {variant}")
        if (item["versionName"], item["versionCode"]) != (name, code):
            raise ValueError(f"Gradle built {variant} with a different version.")
        filename = item["outputFile"]
        if Path(filename).name != filename or not filename.endswith(".apk"):
            raise ValueError(f"Unexpected APK filename: {filename}")
        source = directory / filename
        with ZipFile(source) as apk:
            abis = {entry.split("/")[1] for entry in apk.namelist() if re.fullmatch(r"lib/[^/]+/[^/]+\.so", entry)}
        if abis != APK_ABIS[variant]:
            raise ValueError(f"APK {variant} contains unexpected ABIs: {sorted(abis)}")
        sources[variant] = source
    if sources.keys() != APK_ABIS.keys():
        raise ValueError("Expected exactly one APK each for arm64-v8a, x86_64 and universal.")
    return sources


def sdk_tool(directory, name):
    return str(directory / (name + ".exe" if os.name == "nt" else name))


def require_environment(name):
    value = os.environ.get(name)
    if not value:
        raise ValueError(f"Missing release environment setting: {name}")
    return value


def sign(packages, build_tools, output):
    name, code = read_version((ROOT / "gradle.properties").read_text(encoding="utf-8"))
    sources = apk_sources(packages, name, code)
    fingerprint = require_environment("ANDROID_SIGNING_CERT_SHA256").replace(":", "").strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", fingerprint):
        raise ValueError("ANDROID_SIGNING_CERT_SHA256 must contain a SHA-256 certificate fingerprint.")
    for setting in ("ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD"):
        require_environment(setting)
    try:
        keystore = base64.b64decode(require_environment("ANDROID_KEYSTORE_BASE64"), validate=True)
    except ValueError as error:
        raise ValueError("ANDROID_KEYSTORE_BASE64 must be the keystore encoded as a single Base64 line.") from error

    apksigner = ["java", "-jar", str(build_tools / "lib/apksigner.jar")]
    aapt2 = sdk_tool(build_tools, "aapt2")
    zipalign = sdk_tool(build_tools, "zipalign")
    checksums = []
    with TemporaryDirectory(prefix="shenread-signing-") as temporary:
        staging = Path(temporary)
        keyfile = staging / "release.jks"
        keyfile.write_bytes(keystore)
        aligned = staging / "aligned.apk"
        dist = staging / "release"
        dist.mkdir()
        for variant, source in sorted(sources.items()):
            filename = f"ShenRead-v{name}-{variant}.apk"
            signed = dist / filename
            subprocess.run([zipalign, "-f", "-P", "16", "4", str(source), str(aligned)], check=True)
            subprocess.run(
                apksigner + [
                    "sign", "--ks", str(keyfile), "--ks-key-alias", os.environ["ANDROID_KEY_ALIAS"],
                    "--ks-pass", "env:ANDROID_KEYSTORE_PASSWORD", "--key-pass", "env:ANDROID_KEY_PASSWORD",
                    "--v1-signing-enabled", "false", "--v2-signing-enabled", "false",
                    "--v3-signing-enabled", "true", "--v4-signing-enabled", "false",
                    "--out", str(signed), str(aligned),
                ],
                check=True,
            )
            certificates = subprocess.check_output(
                apksigner + ["verify", "--verbose", "--print-certs", str(signed)], text=True,
            )
            digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", certificates, re.M)
            if [digest.lower() for digest in digests] != [fingerprint] or not re.search(
                r"^Verified using v3 scheme .*: true$", certificates, re.M,
            ):
                raise ValueError(f"Unexpected signing certificate or missing APK v3 signature: {filename}")
            package = subprocess.check_output([aapt2, "dump", "badging", str(signed)], encoding="utf-8").splitlines()[0]
            if not package.startswith(f"package: name='{APP_ID}' versionCode='{code}' versionName='{name}' "):
                raise ValueError(f"Unexpected package name or version in {filename}")
            with signed.open("rb") as file:
                checksums.append(f"{hashlib.file_digest(file, 'sha256').hexdigest()}  {filename}")
            print(f"Verified {filename}: versionCode {code}, ABIs {', '.join(sorted(APK_ABIS[variant]))}")

        (dist / "SHA256SUMS.txt").write_text("\n".join(checksums) + "\n", encoding="ascii", newline="\n")
        output.mkdir()
        for file in dist.iterdir():
            copyfile(file, output / file.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("version")
    signing = commands.add_parser("sign")
    signing.add_argument("--packages", type=Path, required=True)
    signing.add_argument("--build-tools", type=Path, required=True)
    signing.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == "version":
            check_version()
        else:
            sign(args.packages, args.build_tools, args.output)
    except subprocess.CalledProcessError as error:
        print(f"Android release tool exited with code {error.returncode}.", file=sys.stderr)
        return 1
    except (OSError, ValueError, BadZipFile) as error:
        print(f"Android release: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
