"""Run python3 tools/check_releases.py to compare the homepage with public releases."""

from functools import lru_cache
import json
from pathlib import Path
import re
import sys
from urllib.request import Request, urlopen

REPO = "Excape1024/AirYoke"
API = f"https://api.github.com/repos/{REPO}/releases"
WEB = f"https://github.com/{REPO}/releases"

# Update these channels and the README together. A tag suffix is not a release status.
STABLE = "v3.0"
PREVIEW = "v4.0.0-rc.2"
HISTORICAL = ("v2.2-preview", "v2.3.5-preview")
PAIRS = {
    STABLE: ("AirYoke-v3.0.apk", "AirYoke-v2.3.5-preview-Windows-x64.zip"),
    PREVIEW: ("AirYoke-v4.0.0-rc.2-Android-preview.apk", "AirYoke-v4.0.0-rc.2-Windows-x64.zip"),
}


def fetch(url):
    request = Request(url, headers={"User-Agent": "AirYoke-release-check"})
    with urlopen(request, timeout=30) as response:
        return response.read().decode("utf-8-sig")


def published():
    releases = {}
    page = 1
    while True:
        batch = json.loads(fetch(f"{API}?per_page=100&page={page}"))
        releases.update((r["tag_name"], r) for r in batch if not r["draft"])
        if len(batch) < 100:
            return releases
        page += 1


def check(readme, releases, latest, read=fetch):
    errors = []
    if latest != STABLE:
        errors.append(f"Latest 为 {latest}，首页预期为 {STABLE}")
    for tag in (*PAIRS, *HISTORICAL):
        if tag not in releases:
            errors.append(f"{tag} 未公开发行")
    for tag, release in releases.items():
        if release["prerelease"] != (tag == PREVIEW):
            errors.append(f"{tag} 的预发行状态与首页配置不一致")

    assets = {a["browser_download_url"]: a for r in releases.values()
              for a in r["assets"] if a["state"] == "uploaded"}
    markdown_link = re.compile(r"\[([^\]\n]*)\]\((https://[^\s)]+)\)")
    for label, url in markdown_link.findall(readme):
        if url.startswith(f"{WEB}/download/") and url not in assets:
            errors.append(f"README 下载地址没有对应附件 {url}")
        if url.startswith(f"{WEB}/tag/"):
            tag = url.split("#")[0].rsplit("/", 1)[-1]
            if tag not in releases:
                errors.append(f"README 发行页不存在 {tag}")
            elif tag == PREVIEW and re.search(r"正式|稳定版|stable", label, re.I):
                errors.append(f"{tag} 仍在预发行，README 标记为 {label}")
            elif tag != PREVIEW and re.search(
                    r"预览|预发|测试版|preview|pre-release", label, re.I):
                errors.append(f"{tag} 已正式发行，README 仍标记为 {label}")

    # Check the four download columns together. Swapping two valid ZIP URLs must fail.
    rows = [[url for _, url in markdown_link.findall(line)]
            for line in readme.splitlines() if line.lstrip().startswith("|")]
    for tag, pair in PAIRS.items():
        base = f"{WEB}/download/{tag}/"
        manifest = base + "SHA256SUMS.txt"
        expected = [f"{WEB}/tag/{tag}", base + pair[0], base + pair[1], manifest]
        if expected not in rows:
            errors.append(f"请核对 README 中 {tag} 同一行的发行页、APK、桥接和校验清单")
        if manifest not in assets:
            errors.append(f"{tag} 缺少 SHA256SUMS.txt")
            continue
        sums = re.findall(r"^([a-fA-F0-9]{64})[ \t]+\*?([^\r\n]+)", read(manifest), re.M)
        for name in pair:
            listed = [f"sha256:{digest.lower()}" for digest, file in sums if file == name]
            digest = assets.get(base + name, {}).get("digest")
            if not digest or listed != [digest]:
                errors.append(f"{tag} 校验清单与 GitHub 附件不匹配 {name}")
    return errors


def main():
    root = Path(__file__).resolve().parents[1]
    try:
        releases = published()
        latest = json.loads(fetch(f"{API}/latest"))["tag_name"]
        read_manifest = lru_cache(maxsize=len(PAIRS))(fetch)

        errors = []
        for path in ("README.md", "docs/English.md"):
            contents = (root / path).read_text(encoding="utf-8")
            for problem in check(contents, releases, latest, read_manifest):
                errors.append(f"{path}  {problem}")
    except (OSError, ValueError, KeyError) as exc:
        sys.exit(f"无法完成检查，请检查网络和 GitHub API 后重试。{exc}")
    if errors:
        sys.exit("\n".join(errors))
    print(f"正式版 {STABLE}、预发行 {PREVIEW}、README 下载链接和双端 SHA-256 清单检查通过。")


if __name__ == "__main__":
    main()
