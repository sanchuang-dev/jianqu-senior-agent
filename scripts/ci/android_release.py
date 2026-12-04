"""Explicit prod-only immutable Release publication. No Dev/Test releases."""
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from android_build import REPO, check, origin
from android_sign import sha


def gh(*args):
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True).stdout


def main():
    check(os.environ["GITHUB_REPOSITORY"] == REPO and os.environ["GITHUB_REF"] == "refs/heads/prod"
          and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch", "Invalid release context")
    check(os.environ.get("JIANQU_RELEASE_ENABLED") == "true", "Production release environment not enabled")
    head = os.environ["GITHUB_SHA"]
    root = Path("build/signed")
    meta = json.loads((root / "build-meta.json").read_text(encoding="utf-8"))
    pin = os.environ.get("JIANQU_SIGNER_SHA256", "").strip().lower()
    check(re.fullmatch(r"[a-f0-9]{64}", pin) is not None, "Missing production certificate pin")
    check(meta["repository"] == REPO and meta["sourceRef"] == "refs/heads/prod" and meta["commit"] == head
          and str(meta["runId"]) == os.environ["GITHUB_RUN_ID"] and str(meta["runAttempt"]) == os.environ["GITHUB_RUN_ATTEMPT"]
          and meta["identity"] == "PROD" and meta["applicationId"] == "cn.sanchuang.jianqu"
          and meta["variant"] == "release" and meta["status"] == "stable-signed-candidate"
          and meta["distributionReady"] is True and meta["distributionChannel"] == "github-release"
          and meta["signatureVerified"] is True and meta["signerCertificateSha256"] == [pin],
          "Not an authorized prod signed candidate")
    prod = meta["apiOrigins"]["PROD"]
    check(bool(prod) and origin(prod, "PROD") == prod and not meta["apiOrigins"]["TEST"], "Invalid production origin")
    apk = root / "jianqu-prod.apk"
    check(meta["apk"]["file"] == apk.name and meta["apk"]["sizeBytes"] == apk.stat().st_size
          and meta["apk"]["sha256"] == sha(apk), "Signed artifact mismatch")
    check((root / "SHA256SUMS.txt").read_text(encoding="utf-8") == sha(apk) + "  " + apk.name + "\n",
          "Checksum file mismatch")
    version = meta["versionName"]
    code = meta["versionCode"]
    check(re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version) is not None, "Set an explicit non-preview production version first")
    check(type(code) is int and 10001 <= code <= 2100000000, "Invalid version code")
    current = json.loads(gh("api", "repos/" + REPO + "/git/ref/heads/prod"))["object"]["sha"]
    check(current == head, "Production branch moved; rerun from current prod")
    tag = f"jianqu-v{version}-{code}-{head[:7]}"
    # Refuse stale reruns and existing production version codes; never replace an asset.
    tags = json.loads(gh("api", "--paginate", "--slurp", "repos/" + REPO + "/tags?per_page=100"))
    for page in tags:
        for item in page:
            match = re.fullmatch(r"jianqu-v[0-9]+\.[0-9]+\.[0-9]+-([0-9]+)-[a-f0-9]{7}", item["name"])
            if match:
                check(int(match[1]) < code, "Existing release has an equal or higher version code")
    # Draft first: only publish after all assets are attached. Failure leaves a draft for review.
    gh("release", "create", tag, str(apk), str(root / "build-meta.json"), str(root / "SHA256SUMS.txt"),
       "--repo", REPO, "--target", head, "--draft", "--title", "闺蜜机 " + version,
       "--notes", "Production build identity; signed APK. Device/OEM and commercial service acceptance remain separate.")
    # Confirm prod has not moved before exposing the draft.
    check(json.loads(gh("api", "repos/" + REPO + "/git/ref/heads/prod"))["object"]["sha"] == head,
          "Production branch moved; draft retained, not published")
    gh("release", "edit", tag, "--repo", REPO, "--draft=false")
    print("Published " + tag)


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, OSError, subprocess.CalledProcessError):
        print("::error::Production publication blocked or failed. Inspect release state before retry.")
        sys.exit(1)
