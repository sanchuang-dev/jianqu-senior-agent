"""Run on GitHub runner only: verify signed candidate, pin SSH host and publish."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

from android_build import REPO, origin, check
from android_sign import signed_cert
from install_proto_channel import metadata, digest

HOST_PIN = "SHA256:wRPdG4mucUA07fKN1V/Fes+r38VK0zYWXZ4BYm/6Niw"
BASE = "https://proto.3cgroup.cn/d/"


def run(*args):
    return subprocess.run(args, text=True, capture_output=True, check=True).stdout


def main():
    channel = os.environ["GITHUB_REF_NAME"]
    check(os.environ["GITHUB_REPOSITORY"] == REPO and channel in ("dev", "test")
          and os.environ["GITHUB_REF"] == "refs/heads/" + channel
          and os.environ["GITHUB_EVENT_NAME"] in ("push", "workflow_dispatch"), "Untrusted distribution context")
    if os.environ.get("JIANQU_PROTO_PUBLISH_ENABLED") != "true":
        print("::warning::Proto distribution not enabled; signed candidate retained.")
        return
    root = Path("build/signed")
    m, files = metadata(root, channel)
    check(m["commit"] == os.environ["GITHUB_SHA"] and str(m["runId"]) == os.environ["GITHUB_RUN_ID"]
          and str(m["runAttempt"]) == os.environ["GITHUB_RUN_ATTEMPT"], "Wrong source run")
    check(m["versionCode"] == 10000 + int(os.environ["GITHUB_RUN_NUMBER"]), "Unexpected build version")
    apk = root / m["apk"]["file"]
    pin = os.environ.get("JIANQU_EXPECTED_SIGNER", "")
    check(m["signerCertificateSha256"] == [pin] and signed_cert(apk) == pin, "Wrong environment signer")
    for name, value in m["apiOrigins"].items():
        check(not value or origin(value, name) == value, "Invalid API origin")
    check(not m["apiOrigins"]["TEST"] or m["apiOrigins"]["TEST"] != m["apiOrigins"]["PROD"], "Origin collision")
    def fresh():
        head = json.loads(run("gh", "api", "repos/" + REPO + "/git/ref/heads/" + channel))["object"]["sha"]
        check(head == m["commit"], "Branch moved; refuse stale publication")
    fresh()
    host, user, port = (os.environ.get(k, "") for k in ("SSH_HOST", "SSH_USER", "SSH_PORT"))
    port = port or "22"
    check(re.fullmatch("[A-Za-z0-9.-]+", host) and re.fullmatch("[a-z_][a-z0-9_-]*", user)
          and re.fullmatch("[0-9]{1,5}", port) and 1 <= int(port) <= 65535 and os.environ.get("SSHPASS"), "Missing or invalid organization Proto SSH configuration")
    with tempfile.TemporaryDirectory() as td:
        known = Path(td) / "known_hosts"
        known.write_text(run("ssh-keyscan", "-T", "12", "-p", port, "-t", "ed25519", host), encoding="utf-8")
        fingerprints = run("ssh-keygen", "-lf", str(known), "-E", "sha256").splitlines()
        check(bool(fingerprints) and all(line.split()[1] == HOST_PIN for line in fingerprints), "Proto SSH host fingerprint mismatch")
        opts = ["-o", "StrictHostKeyChecking=yes", "-o", "UserKnownHostsFile=" + str(known),
                "-o", "PreferredAuthentications=password", "-o", "PubkeyAuthentication=no", "-o", "ConnectTimeout=15"]
        target = user + "@" + host
        def remote(command):
            return run("sshpass", "-e", "ssh", "-T", "-p", port, *opts, target, command)
        stage = remote("command -v python3 >/dev/null && test -s /srv/proto/portal/current/d/3c.apk && mktemp -d /srv/proto/.jianqu-channel-stage.XXXXXX").strip()
        check(re.fullmatch(r"/srv/proto/\.jianqu-channel-stage\.[A-Za-z0-9]+", stage), "Invalid remote staging path")
        try:
            run("sshpass", "-e", "scp", "-q", "-P", port, *opts,
                *(str(root / n) for n in sorted(files)), "scripts/ci/install_proto_channel.py", target + ":" + stage + "/")
            fresh()
            remote("python3 " + stage + "/install_proto_channel.py " + stage + " " + channel)
        finally:
            remote("rm -rf -- " + stage)
        path = BASE + "jianqu-" + channel + "/"
        version_dir = str(m["versionCode"]) + "-" + m["commit"] + "-a" + str(m["runAttempt"]) + "/"
        def fetch(url, destination):
            run("curl", "--fail", "--silent", "--show-error", "--retry", "3", "--connect-timeout", "15", "--max-time", "180", "--output", str(destination), url)
        downloaded = Path(td) / "public.apk"
        fetch(path + version_dir + apk.name, downloaded)
        check(digest(downloaded) == m["apk"]["sha256"], "Public APK hash mismatch")
        for name in ("build-meta.json", "SHA256SUMS.txt"):
            fetch(path + version_dir + name, Path(td) / name)
            check(digest(Path(td) / name) == digest(root / name), "Public evidence mismatch")
        fetch(path, Path(td) / "channel.html")
        check(version_dir + apk.name in (Path(td) / "channel.html").read_text(encoding="utf-8"), "Channel page points elsewhere")
        fetch(BASE, Path(td) / "index.html")
        page = (Path(td) / "index.html").read_text(encoding="utf-8")
        app_hub = 'href="./chromium/"' in page and 'href="./jianqu/"' in page
        legacy = ('href="./jianqu-' + channel + '/"' in page
                  and 'href="./3c.apk"' in page and 'href="./jianqu.apk"' in page)
        check(app_hub or legacy, "Download index verification failed")
        if app_hub:
            fetch(BASE + "jianqu/", Path(td) / "jianqu.html")
            detail = (Path(td) / "jianqu.html").read_text(encoding="utf-8")
            check('href="../jianqu-' + channel + '/"' in detail
                  and 'data-channel="' + channel + '"' in detail,
                  "App Hub channel link verification failed")
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write("\nVerified Proto download: " + path + "\n\nAPK SHA256: " + m["apk"]["sha256"] + "\n")
        print("Proto HTTPS download and metadata verified: " + path)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError):
        print("::error::Proto publication blocked or failed; inspect channel state before retry.")
        sys.exit(1)
