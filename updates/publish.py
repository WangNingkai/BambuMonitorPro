"""Build immutable manifests only from a verified published BambuMonitorPro APK."""
import concurrent.futures
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit

REPO = "daxiaamu/BambuMonitorPro"
PACKAGE = "com.daxiaamu.bambumonitor"
CERT = "462170b0ce09df313a4c7672a70bdd874c0edd4f1d830f4e4ecab451f5744f1a"
ROOT = Path(__file__).resolve().parent
HOSTS = ("ghfast.top gh-proxy.com ghproxy.net gh.llkk.cc ghp.keleyaa.com gh.monlor.com "
         "ghproxy.vip gh.jasonzeng.dev gh.3w.pm gh-proxy.org v6.gh-proxy.com v6.gh-proxy.org "
         "ghproxy.cc hub.gitmirror.com gh-proxy.net ghproxy.cfd ghproxy.homeboyc.cn "
         "gh.xxooo.cf gitproxy.click ghfile.geekbang.fun gh.ddlc.top").split()


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def asset(release):
    tag = release["tag_name"]
    require(not release["draft"] and release["published_at"] and
            re.fullmatch(r"v[0-9][\w.+-]{0,63}", tag, re.ASCII), "Invalid release")
    assets = [a for a in release["assets"] if a["name"].lower().endswith(".apk")]
    require(len(assets) == 1, "Expected exactly one APK")
    apk = assets[0]
    name = "BambuMonitorPro-" + tag[1:] + ".apk"
    require(apk["name"] == name and apk["state"] == "uploaded" and
            apk["browser_download_url"] == f"https://github.com/{REPO}/releases/download/{tag}/{name}"
            and 0 < apk["size"] <= 256 * 1024**2, "Invalid release asset")
    return apk


def inspect_apk(path):
    def run(name, *args):
        return subprocess.check_output([shutil.which(name), *args, str(path)], encoding="utf-8")
    output = run("aapt", "dump", "badging")
    match = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", output, re.M)
    require(match and match[1] == PACKAGE, "Package mismatch")
    # Build Tools 37 reports the signature scheme instead of a numbered signer.
    certs = re.findall(r"^(?:Signer #\d+|V\d+(?:\.\d+)? Signer:) certificate SHA-256 digest: ([0-9a-f]{64})$",
                       run("apksigner", "verify", "--print-certs"), re.M)
    require(certs == [CERT], "Signer mismatch")
    return int(match[2]), match[3]


def download(url, dest, size):
    cmd = ["curl", "--proto", "=https", "--proto-redir", "=https", "-fsSL",
           "--max-redirs", "5", "--connect-timeout", "7", "--max-time", "90",
           "--max-filesize", str(size), "-A", "BambuMonitorPro-release"]
    subprocess.run(cmd + ["-I", "-o", os.devnull, url], stderr=subprocess.DEVNULL, timeout=95)
    subprocess.run(cmd + ["-o", str(dest), url], check=True, timeout=95, stderr=subprocess.DEVNULL)
    require(dest.stat().st_size == size, "Wrong size")
    return hashlib.sha256(dest.read_bytes()).hexdigest()


def mirrors(official, size, sha, tmp):
    urls = ["https://" + host + "/" + official for host in HOSTS]
    urls.append(official.replace("github.com/", "xget.xi-xu.me/gh/"))

    def probe(url):
        start = time.monotonic()
        try:
            if download(url, tmp / urlsplit(url).hostname, size) == sha:
                return (time.monotonic() - start, url)
        except (ValueError, OSError, subprocess.SubprocessError):
            pass
        return None

    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        valid = sorted(filter(None, pool.map(probe, urls)))
    return [url for _, url in valid][:10]


def encode(obj):
    result = (json.dumps(obj, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode()
    require(len(result) <= 1024**2 and json.loads(result) == obj, "Bad JSON")
    return result


def build(release, code, name, sha, urls, policy):
    apk = asset(release)
    channel = "beta" if release["prerelease"] else "stable"
    require(release["tag_name"] == "v" + name and ("beta" in name.lower()) == release["prerelease"],
            "Tag, APK version or channel mismatch")
    p = policy[channel]
    revision = p["policyRevision"]
    boundary = p["maxForcedVersionCode"]
    require(all(type(n) is int for n in (code, boundary, revision, apk["size"])) and
            0 <= boundary < code <= 2100000000 and 0 <= revision < 1000 and p["reason"].strip(),
            "Invalid policy")
    hosts = {urlsplit(url).hostname for url in urls}
    require(len(hosts) == len(urls) >= 5 and "github.com" not in hosts and
            all(urlsplit(u).scheme == "https" and urlsplit(u).hostname in HOSTS + ["xget.xi-xu.me"]
                for u in urls), "Insufficient verified mirrors")
    published = dt.datetime.fromisoformat(release["published_at"].replace("Z", "+00:00"))
    require(published.tzinfo and re.fullmatch("[0-9a-f]{64}", sha), "Invalid timestamp or SHA")
    notes = release.get("body") or ""
    require(len(notes.encode("utf-16-le")) <= 131072, "Changelog too long")
    return dict(schemaVersion=1, channel=channel, versionCode=code, versionName=name,
                policyRevision=code * 1000 + revision, maxForcedVersionCode=boundary,
                publishedAt=release["published_at"], changelog=notes, sha256=sha,
                size=apk["size"], urls=urls + [apk["browser_download_url"]])


def write_metadata(root, data):
    target = root / (data["channel"] + ".json")
    revision = data["policyRevision"]
    content = encode(data)
    digest = hashlib.sha256(content).hexdigest()
    if target.exists():
        old = json.loads(target.read_bytes())
        if revision == old["policyRevision"] and digest == old["sha256"]:
            return
        require(revision > old["policyRevision"], "Rollback or conflicting revision")
        prev = json.loads((root.parent / old["manifest"]).read_bytes())
        require(data["versionCode"] > prev["versionCode"] or
                (data["sha256"], data["versionName"]) == (prev["sha256"], prev["versionName"]),
                "Cannot replace a published APK")
    manifest = f"updates/manifests/{revision}-{digest}.json"
    expiry = dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=365)
    pointer = encode(dict(schemaVersion=1, channel=data["channel"], policyRevision=revision,
                          manifest=manifest, sha256=digest, expiresAt=expiry.isoformat(timespec="seconds")))
    path = root.parent / manifest
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(content)
    target.write_bytes(pointer)


if __name__ == "__main__":
    release = json.loads(Path(sys.argv[1]).read_bytes())
    apk = asset(release)
    with tempfile.TemporaryDirectory() as directory:
        tmp = Path(directory)
        path = tmp / apk["name"]
        url = apk["browser_download_url"]
        sha = download(url, path, apk["size"])
        code, name = inspect_apk(path)
        valid = mirrors(url, apk["size"], sha, tmp)
        policy = json.loads((ROOT / "policy.json").read_bytes())
        write_metadata(ROOT, build(release, code, name, sha, valid, policy))
