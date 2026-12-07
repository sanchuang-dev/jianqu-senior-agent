"""Narrow Proto publisher. Only the two Jianqu channels and marked download-page links."""
import argparse
import fcntl
import hashlib
import html
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

PORTAL = Path("/srv/proto/portal/current")
BEGIN = "<!-- jianqu-channels:start -->"
END = "<!-- jianqu-channels:end -->"
PACKAGES = {"dev": "cn.sanchuang.jianqu.development", "test": "cn.sanchuang.jianqu.test"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def regular(path):
    return path.is_file() and not path.is_symlink()


def metadata(stage, channel):
    require(channel in PACKAGES, "Unsupported channel")
    apk = "jianqu-" + channel + ".apk"
    files = {apk, "build-meta.json", "SHA256SUMS.txt"}
    require(all(regular(stage / name) for name in files), "Missing or unsafe staged files")
    m = json.loads((stage / "build-meta.json").read_text(encoding="utf-8"))
    require(m["repository"] == "sanchuang-dev/jianqu-senior-agent"
            and m["sourceRef"] == "refs/heads/" + channel
            and m["event"] in ("push", "workflow_dispatch")
            and m["identity"] == channel.upper() and m["applicationId"] == PACKAGES[channel]
            and m["variant"] == ("localDevelopment" if channel == "dev" else "protoTest")
            and m["distributionReady"] is True and m["configurationReady"] is True
            and m["signatureVerified"] is True and m["status"] == "stable-signed-candidate"
            and m["distributionChannel"] == "proto-download", "Wrong channel or unverified candidate")
    require(re.fullmatch("[a-f0-9]{40}", m["commit"]) is not None, "Invalid commit")
    require(re.fullmatch("[0-9]+", str(m["runId"])) and re.fullmatch("[1-9][0-9]*", str(m["runAttempt"])), "Invalid run")
    require(type(m["versionCode"]) is int and 10001 <= m["versionCode"] <= 2100000000, "Invalid version code")
    require(isinstance(m["versionName"], str) and re.fullmatch("[A-Za-z0-9._+-]{1,80}", m["versionName"]), "Invalid version name")
    pins = m["signerCertificateSha256"]
    require(len(pins) == 1 and re.fullmatch("[a-f0-9]{64}", pins[0]), "Invalid signer pin")
    test, prod = m["apiOrigins"]["TEST"], m["apiOrigins"]["PROD"]
    require(channel == "dev" or (test and not prod), "Missing or foreign Test origin")
    a = m["apk"]
    require(a["file"] == apk and type(a["sizeBytes"]) is int and 100000 < a["sizeBytes"] < 100000000
            and (stage / apk).stat().st_size == a["sizeBytes"] and digest(stage / apk) == a["sha256"], "APK size or digest mismatch")
    require((stage / "SHA256SUMS.txt").read_text(encoding="utf-8") == a["sha256"] + "  " + apk + "\n", "Checksum file mismatch")
    return m, files


def replace_atomic(path, value):
    require(not path.is_symlink(), "Unsafe target symlink")
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=".jianqu-index-", delete=False) as f:
        tmp = Path(f.name)
        f.write(value.encode("utf-8"))
        f.flush()
        os.fsync(f.fileno())
    try:
        tmp.chmod(0o644)
        os.replace(tmp, path)
    finally:
        if tmp.exists():
            tmp.unlink()


def update_portal(page, available):
    # New Com Design App Hub owns /d/index.html; the channel publisher only owns
    # /d/jianqu-{dev,test}/. Do not append cards or alter the new product UI.
    if 'href="./chromium/"' in page and 'href="./jianqu/"' in page:
        require(page.count('href="./jianqu/"') == 1, "Invalid App Hub link")
        return page
    # Compatibility path while the old page remains published.
    require('href="./3c.apk"' in page and 'href="./jianqu.apk"' in page, "Unexpected existing download page")
    require(page.count(BEGIN) == page.count(END) and page.count(BEGIN) <= 1, "Invalid channel markers")
    block = BEGIN + '\n    <article style="margin-top:16px"><h2>闺蜜机 · 开发与联调</h2><p>非生产环境，按渠道独立安装；不作为紧急求助设备。</p>\n'
    for c in ("dev", "test"):
        if c in available:
            block += '      <a class="download" style="margin-top:8px" href="./jianqu-' + c + '/">' + ("Dev · MOCK" if c == "dev" else "Test · Proto") + ' 下载</a>\n'
    block += "    </article>\n    " + END
    if BEGIN in page:
        start = page.index(BEGIN)
        end = page.index(END, start) + len(END)
        return page[:start] + block + page[end:]
    require(page.count("</main>") == 1, "Unexpected page structure")
    return page.replace("</main>", block + "\n  </main>")


def install(portal, stage, channel):
    m, files = metadata(stage, channel)
    target = portal / "d"
    require(regular(portal / "index.html") and target.is_dir() and not target.is_symlink(), "Unexpected portal root")
    require(regular(target / "3c.apk") and (target / "3c.apk").stat().st_size == 317264746, "Original Chromium APK differs")
    require(regular(target / "index.html"), "Missing download index")
    # The legacy APK is not a prerequisite once the App Hub replaces its card.
    current_page = (target / "index.html").read_text(encoding="utf-8")
    if 'href="./jianqu/"' not in current_page:
        require(regular(target / "jianqu.apk"), "Legacy preview missing")
    # Cross-channel lock protects the legacy shared page; App Hub is read-only.
    lock = target / ".jianqu-channels.lock"
    fd = os.open(lock, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as lf:
        fcntl.flock(lf, fcntl.LOCK_EX)
        dest = target / ("jianqu-" + channel)
        require(not dest.is_symlink(), "Unsafe channel symlink")
        dest.mkdir(mode=0o755, exist_ok=True)
        require(dest.is_dir(), "Invalid channel directory")
        index = dest / "index.html"
        version = m["versionCode"]
        version_dir = str(version) + "-" + m["commit"] + "-a" + str(m["runAttempt"])
        tag = '<!-- jianqu-version:' + str(version) + ':' + m["apk"]["sha256"] + ' -->'
        if index.exists() or index.is_symlink():
            require(regular(index), "Unsafe channel page")
            old = re.search(r"<!-- jianqu-version:([0-9]+):([a-f0-9]{64}) -->", index.read_text(encoding="utf-8"))
            require(old and (int(old[1]) < version or (int(old[1]) == version and old[2] == m["apk"]["sha256"])), "Refusing stale or conflicting version")
        release = dest / version_dir
        require(not release.is_symlink(), "Unsafe release directory")
        if release.exists():
            require(release.is_dir() and all(regular(release / n) and digest(release / n) == digest(stage / n) for n in files), "Immutable release conflict")
        else:
            with tempfile.TemporaryDirectory(dir=dest, prefix=".jianqu-stage-") as td:
                tmp = Path(td) / "release"
                tmp.mkdir(mode=0o755)
                for n in files:
                    shutil.copyfile(stage / n, tmp / n)
                    (tmp / n).chmod(0o644)
                    require(digest(tmp / n) == digest(stage / n), "Staged copy differs")
                os.rename(tmp, release)
        # Channel index is the atomic latest pointer; version files never overwritten.
        page = '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex,nofollow"><title>闺蜜机 ' + channel.upper() + '</title><main><h1>闺蜜机 ' + channel.upper() + '</h1><p>非生产版本 · ' + html.escape(m["versionName"]) + ' · build ' + str(version) + '</p><p><a href="./' + version_dir + '/' + m["apk"]["file"] + '">下载 APK</a></p><p><a href="./' + version_dir + '/build-meta.json">构建信息</a> · <a href="./' + version_dir + '/SHA256SUMS.txt">校验值</a></p><p><a href="../">返回下载中心</a></p></main>' + tag + '</html>\n'
        root_index = target / "index.html"
        original = root_index.read_text(encoding="utf-8")
        available = {c for c in PACKAGES if regular(target / ("jianqu-" + c) / "index.html")} | {channel}
        updated = update_portal(original, available)
        replace_atomic(index, page)
        if original != updated:
            replace_atomic(root_index, updated)
        require(digest(release / m["apk"]["file"]) == m["apk"]["sha256"], "Installed hash differs")
        print("JIANQU_CHANNEL=" + channel + "/" + version_dir)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("stage")
    parser.add_argument("channel", choices=PACKAGES)
    args = parser.parse_args()
    stage = Path(args.stage)
    require(re.fullmatch(r"/srv/proto/\.jianqu-channel-stage\.[A-Za-z0-9]+", str(stage)) and stage.is_dir() and not stage.is_symlink(), "Invalid staging directory")
    install(PORTAL, stage, args.channel)
