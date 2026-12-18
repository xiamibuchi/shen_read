"""Prepare Cloudflare Pages static files from the published GitHub dictionary release."""

import argparse
import hashlib
import json
import re
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import urlopen


def https_url(url):
    parsed = urlsplit(url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.query or parsed.fragment:
        raise ValueError("Expected a public HTTPS URL")
    return parsed


def asset_name(url):
    name = https_url(url).path.rsplit("/", 1)[-1]
    if re.fullmatch(r"(?:zh-zh|zh-en|en-zh)-v[1-9][0-9]*(?:\.mdx|-licenses\.zip)", name) is None:
        raise ValueError(f"Unexpected dictionary asset name: {name}")
    return name


def fetch(url):
    https_url(url)
    with urlopen(url, timeout=30) as response:
        data = response.read(25 * 1024 * 1024 + 1)
    if len(data) > 25 * 1024 * 1024:
        raise ValueError("File exceeds the Cloudflare Pages 25 MiB asset limit")
    return data


def mirror(index_url, base_url, output):
    if https_url(base_url).path != "/dictionaries":
        raise ValueError("The Pages base URL must end in /dictionaries")
    index = json.loads(fetch(index_url))
    if index["formatVersion"] != 1:
        raise ValueError("Unsupported dictionary catalog version")

    directory = output / "dictionaries"
    directory.mkdir(parents=True, exist_ok=True)
    for row in index["dictionaries"]:
        upstream = row["url"]
        name = asset_name(upstream)
        data = fetch(upstream)
        if len(data) != row["bytes"] or hashlib.sha256(data).hexdigest() != row["sha256"]:
            raise ValueError(f"Dictionary does not match the GitHub catalog: {name}")
        (directory / name).write_bytes(data)
        row["url"] = f"{base_url}/{name}"
        row["fallbackUrl"] = upstream
        license_url = row["licenseUrl"]
        license_name = asset_name(license_url)
        (directory / license_name).write_bytes(fetch(license_url))
        row["licenseUrl"] = f"{base_url}/{license_name}"

    (directory / "index.json").write_text(json.dumps(index, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (output / "_headers").write_text(
        "/dictionaries/*\n  Cache-Control: public, max-age=31536000, immutable\n"
        "/dictionaries/index.json\n  ! Cache-Control\n  Cache-Control: no-cache\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--index-url", required=True)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    mirror(args.index_url, args.base_url.rstrip("/"), args.output)
