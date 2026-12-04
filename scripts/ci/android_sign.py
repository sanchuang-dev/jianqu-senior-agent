"""Sign a verified CI candidate, using environment-scoped key material; never print secrets."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import zipfile

from android_build import REPO, BRANCHES, IDENTITIES, check, origin

APKTOOL = Path(os.environ.get("ANDROID_HOME", "")) / "build-tools/35.0.0"
KEY_FIELDS = ("JIANQU_KEYSTORE_B64", "JIANQU_KEYSTORE_PASSWORD", "JIANQU_KEY_ALIAS", "JIANQU_KEY_PASSWORD")
PIN = "JIANQU_SIGNER_SHA256"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(args, env=None):
    # Do not dump output from signing tools; failures may contain secret-dependent information.
    return subprocess.run([str(x) for x in args], env=env, check=True, text=True, capture_output=True).stdout


def signed_cert(apk):
    output = run([APKTOOL / "apksigner", "verify", "--min-sdk-version", "30", "--print-certs", apk])
    pins = re.findall(r"certificate SHA-256 digest:\s*([a-fA-F0-9]{64})", output)
    check(len(pins) == 1, "Expected a single verified signer")
    return pins[0].lower()


def payload(apk):
    # Signature entries may change during signing; all non-signature file contents must match.
    with zipfile.ZipFile(apk) as z:
        names = [i.filename for i in z.infolist() if not i.is_dir()]
        check(len(names) == len(set(names)), "Duplicate APK zip entries")
        return {n: hashlib.sha256(z.read(n)).hexdigest() for n in names
                if not re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)", n, re.I)}


def sign(source, output, key, env, expected_pin):
    check(re.fullmatch(r"[a-f0-9]{64}", expected_pin) is not None, "Invalid certificate fingerprint pin")
    output.parent.mkdir(parents=True, exist_ok=True)
    check(not output.exists(), "Refusing to overwrite signed output")
    # APK from AGP is already aligned; verify before and after signing.
    run([APKTOOL / "zipalign", "-c", "-p", "4", source])
    run([APKTOOL / "apksigner", "sign", "--ks", key, "--ks-key-alias", env["JIANQU_KEY_ALIAS"],
         "--ks-pass", "env:JIANQU_KEYSTORE_PASSWORD", "--key-pass", "env:JIANQU_KEY_PASSWORD",
         "--min-sdk-version", "30", "--out", output, source], env)
    run([APKTOOL / "zipalign", "-c", "-p", "4", output])
    pin = signed_cert(output)
    check(pin == expected_pin, "Signed certificate does not match the pinned environment signer")
    check(payload(source) == payload(output), "APK payload changed during signing")
    return pin


def validate_meta(meta, root, ref, commit, run_id, attempt):
    branch = ref.removeprefix("refs/heads/")
    check(ref == "refs/heads/" + branch and branch in BRANCHES, "Invalid signing branch")
    variant = BRANCHES[branch]
    identity, package = IDENTITIES[variant]
    check(meta["repository"] == REPO and meta["sourceRef"] == ref and meta["commit"] == commit
          and str(meta["runId"]) == str(run_id) and str(meta["runAttempt"]) == str(attempt),
          "Candidate source/run does not match signing job")
    check(meta["identity"] == identity and meta["variant"] == variant and meta["applicationId"] == package,
          "Candidate identity mismatch")
    check(meta["configurationReady"] is True and meta["distributionReady"] is False, "Candidate not signable")
    check(meta["status"] == ("unsigned-candidate" if branch == "prod" else "debug-signed-candidate"),
          "Unexpected unsigned candidate status")
    expected = "jianqu-" + identity.lower() + ("-unsigned" if branch == "prod" else "") + ".apk"
    check(meta["apk"]["file"] == expected, "Unexpected candidate file name")
    apk = root / expected
    check(apk.is_file() and not apk.is_symlink() and apk.stat().st_size == meta["apk"]["sizeBytes"]
          and sha(apk) == meta["apk"]["sha256"], "Candidate APK fingerprint mismatch")
    test, prod = meta["apiOrigins"]["TEST"], meta["apiOrigins"]["PROD"]
    check(not test or origin(test, "TEST") == test, "Invalid TEST origin")
    check(not prod or origin(prod, "PROD") == prod, "Invalid PROD origin")
    check(not test or test != prod, "Origin collision")
    check(branch == "dev" or (branch == "test" and test and not prod)
          or (branch == "prod" and prod and not test), "Missing or cross-environment origin")
    return apk


def configured():
    values = [bool(os.environ.get(k)) for k in (*KEY_FIELDS, PIN)]
    if not any(values):
        return False
    check(all(values), "Incomplete environment signing configuration")
    return True


def export():
    check(os.environ["GITHUB_REPOSITORY"] == REPO, "Untrusted repository")
    root = Path("build/candidate")
    meta = json.loads((root / "build-meta.json").read_text(encoding="utf-8"))
    apk = validate_meta(meta, root, os.environ["GITHUB_REF"], os.environ["GITHUB_SHA"],
                        os.environ["GITHUB_RUN_ID"], os.environ["GITHUB_RUN_ATTEMPT"])
    if not configured():
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
            f.write("\nStable signing blocked: environment key and certificate pin not configured. No signed delivery artifact.\n")
        print("::warning::Stable signing blocked; configure the environment signing secrets and certificate pin.")
        return
    pin = os.environ[PIN].strip().lower()
    out = Path("build/signed")
    name = "jianqu-" + meta["identity"].lower() + ".apk"
    with tempfile.TemporaryDirectory(prefix="jianqu-sign-", dir=os.environ.get("RUNNER_TEMP")) as td:
        key = Path(td) / "keystore.p12"
        key.write_bytes(base64.b64decode(os.environ["JIANQU_KEYSTORE_B64"], validate=True))
        key.chmod(0o600)
        child = os.environ.copy()
        child.pop("JIANQU_KEYSTORE_B64", None)
        actual = sign(apk, out / name, key, child, pin)
    meta["unsignedCandidateSha256"] = meta["apk"]["sha256"]
    meta["apk"] = {"file": name, "sizeBytes": (out / name).stat().st_size, "sha256": sha(out / name)}
    meta["signatureVerified"] = True
    meta["signerCertificateSha256"] = [actual]
    meta["status"] = "stable-signed-candidate"
    meta["distributionReady"] = True  # cryptographic readiness, not publication or OEM acceptance
    meta["distributionChannel"] = "github-release" if meta["identity"] == "PROD" else "proto-download"
    (out / "build-meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (out / "SHA256SUMS.txt").write_text(meta["apk"]["sha256"] + "  " + name + "\n", encoding="utf-8")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
        f.write("ready=true\n")
        f.write("signer=" + actual + "\n")
    print("Stable signature verified; signed artifact ready for approved distribution.")


def self_test():
    # Actual APK signing on GitHub runner, ephemeral key never uploaded or reused for distribution.
    with tempfile.TemporaryDirectory(prefix="jianqu-sign-test-") as td:
        path = Path(td)
        key = path / "test.p12"
        cert = path / "certificate.der"
        password = secrets.token_hex(24)
        env = os.environ.copy()
        env.update(JIANQU_KEY_ALIAS="test", JIANQU_KEYSTORE_PASSWORD=password, JIANQU_KEY_PASSWORD=password,
                   JIANQU_TEST_KEY_PASSWORD=password)
        run(["keytool", "-genkeypair", "-alias", "test", "-keyalg", "RSA", "-keysize", "2048",
             "-validity", "2", "-dname", "CN=CI ephemeral test", "-storetype", "PKCS12", "-keystore", key,
             "-storepass:env", "JIANQU_TEST_KEY_PASSWORD", "-keypass:env", "JIANQU_TEST_KEY_PASSWORD"], env)
        run(["keytool", "-exportcert", "-alias", "test", "-keystore", key, "-storepass:env",
             "JIANQU_TEST_KEY_PASSWORD", "-file", cert], env)
        pin = sha(cert)
        for variant, filename in (("localDevelopment", "app-localDevelopment.apk"), ("release", "app-release-unsigned.apk")):
            source = Path("app/build/outputs/apk") / variant / filename
            output = path / (variant + ".apk")
            check(sign(source, output, key, env, pin) == pin, "Ephemeral signing check failed")
        try:
            sign(Path("app/build/outputs/apk/localDevelopment/app-localDevelopment.apk"), path / "bad.apk",
                 key, env, "0" * 64)
        except ValueError as e:
            check("pinned" in str(e), "Wrong-pin test failed for unexpected reason")
        else:
            raise ValueError("Wrong signer pin accepted")
    print("Ephemeral APK signing, payload preservation, and wrong-pin rejection passed.")


if __name__ == "__main__":
    try:
        {"sign": export, "self-test": self_test}[sys.argv[1]]()
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError, zipfile.BadZipFile):
        print("::error::APK signing or validation failed; no delivery authorized.")
        sys.exit(1)
