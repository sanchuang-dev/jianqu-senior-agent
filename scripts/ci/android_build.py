"""Branch-owned Android build plan and APK evidence; no distribution or secrets."""
import base64
import datetime
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from urllib.parse import urlsplit
import zipfile

REPO = "sanchuang-dev/jianqu-senior-agent"
TEST = "JIANQU_TEST_API_BASE_URL"
PROD = "JIANQU_PROD_API_BASE_URL"
TEST_KEYS = "JIANQU_TEST_LICENSE_PUBLIC_KEYS"
PROD_KEYS = "JIANQU_PROD_LICENSE_PUBLIC_KEYS"
IDENTITIES = {
    "debug": ("PREVIEW", "cn.sanchuang.jianqu"),
    "localDevelopment": ("DEV", "cn.sanchuang.jianqu.development"),
    "protoTest": ("TEST", "cn.sanchuang.jianqu.test"),
    "release": ("PROD", "cn.sanchuang.jianqu"),
}
BRANCHES = {"dev": "localDevelopment", "test": "protoTest", "prod": "release"}
ROOT = Path("build/ci-delivery")
PLAN = Path("build/ci-plan.json")


def origin(raw, name):
    value = raw.strip()
    if not value:
        return ""
    # Strict public HTTPS origin; never emit the rejected input (it may contain a secret).
    try:
        if not re.fullmatch(r"https://[A-Za-z0-9.-]+(?::[0-9]+)?/?", value, re.I | re.ASCII):
            raise ValueError()
        p = urlsplit(value)
        host = p.hostname
        port = p.port
        if not host or len(host) > 253 or host.endswith(".") or "." not in host:
            raise ValueError()
        if not all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label) for label in host.split(".")):
            raise ValueError()
        if not re.fullmatch(r"[a-z][a-z0-9-]*", host.rsplit(".", 1)[-1]):
            raise ValueError()
        if host.endswith((".localhost", ".local", ".invalid", ".example", ".test")):
            raise ValueError()
        if any(host == x or host.endswith("." + x) for x in ("example.com", "example.net", "example.org")):
            raise ValueError()
        try:
            ipaddress.ip_address(host)
        except ValueError:
            pass
        else:
            raise ValueError()
        if port is not None and not 1 <= port <= 65535:
            raise ValueError()
        return "https://" + host + ("" if port in (None, 443) else ":" + str(port)) + "/"
    except ValueError:
        raise ValueError(name + " must be a configured, non-example HTTPS origin (no path, userinfo, query, fragment or IP)") from None


def license_keys(raw, name):
    value = raw.strip()
    if not value:
        return ""
    try:
        keys = value.split(",")
        if len(keys) > 4 or len(keys) != len(set(keys)):
            raise ValueError()
        for key in keys:
            der = base64.b64decode(key, validate=True)
            # Fixed uncompressed P-256 SubjectPublicKeyInfo structure.
            if len(der) != 91 or not der.startswith(bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d03010703420004")) or base64.b64encode(der).decode() != key:
                raise ValueError()
        return value
    except (ValueError, TypeError):
        raise ValueError(name + " must contain canonical P-256 SPKI public keys") from None


def build_plan(event, ref, repository, test="", prod="", test_keys="", prod_keys=""):
    if event == "pull_request":
        return {"mode": "quality", "branch": None, "variants": list(IDENTITIES), "test": "", "prod": "", "testKeys": "", "prodKeys": "", "configurationReady": False}
    if event not in ("push", "workflow_dispatch") or repository != REPO or not ref.startswith("refs/heads/"):
        raise ValueError("Not an authorized branch build")
    branch = ref[len("refs/heads/"):]
    if branch not in BRANCHES:
        raise ValueError("Unsupported delivery branch")
    test, prod = origin(test, TEST), origin(prod, PROD)
    if test and test == prod:
        raise ValueError("TEST and PROD origins must be distinct")
    test_keys, prod_keys = license_keys(test_keys, TEST_KEYS), license_keys(prod_keys, PROD_KEYS)
    if test_keys and prod_keys and set(test_keys.split(",")) & set(prod_keys.split(",")):
        raise ValueError("TEST and PROD license public keys must be distinct")
    ready = branch == "dev" or bool(test and test_keys if branch == "test" else prod and prod_keys)
    return {"mode": "branch", "branch": branch, "variants": [BRANCHES[branch]], "test": test, "prod": prod, "testKeys": test_keys, "prodKeys": prod_keys, "configurationReady": ready}


def endpoints(plan, variant):
    return (
        plan["test"] if variant in ("localDevelopment", "protoTest") else "",
        plan["prod"] if variant in ("localDevelopment", "release") else "",
    )


def tasks(variants):
    return " ".join(t for v in variants for t in (
        ":app:test" + v[0].upper() + v[1:] + "UnitTest",
        ":app:lint" + v[0].upper() + v[1:],
        ":app:assemble" + v[0].upper() + v[1:],
    ))


def prepare():
    plan = build_plan(os.environ["GITHUB_EVENT_NAME"], os.environ["GITHUB_REF"], os.environ["GITHUB_REPOSITORY"],
                      os.getenv(TEST, ""), os.getenv(PROD, ""), os.getenv(TEST_KEYS, ""), os.getenv(PROD_KEYS, ""))
    PLAN.parent.mkdir(parents=True, exist_ok=True)
    PLAN.write_text(json.dumps(plan), encoding="utf-8")
    name = "jianqu-" + (plan["branch"] or "pr-quality") + ("-configuration-blocked" if plan["mode"] == "branch" and not plan["configurationReady"] else "") + "-" + os.environ["GITHUB_SHA"] + "-a" + os.environ["GITHUB_RUN_ATTEMPT"]
    # Only canonical public origins, never raw variable text, cross step boundaries.
    with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as f:
        for key, value in ((TEST, plan["test"]), (PROD, plan["prod"]), (TEST_KEYS, plan["testKeys"]), (PROD_KEYS, plan["prodKeys"]),
                           ("JIANQU_CI_VERSION_CODE", str(10000 + int(os.environ["GITHUB_RUN_NUMBER"])) if plan["mode"] == "branch" else ""),
                           ("JIANQU_GRADLE_TASKS", tasks(plan["variants"])), ("JIANQU_ARTIFACT_NAME", name)):
            f.write(key + "=" + value + "\n")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
        f.write("candidate=" + str(plan["mode"] == "branch" and plan["configurationReady"]).lower() + "\n")
        f.write("artifact=" + name + "\n")
    if plan["mode"] == "branch" and not plan["configurationReady"]:
        print("::warning::Required API origin or license public keys missing; quality build only; no APK will be exported.")


def check(ok, message):
    if not ok:
        raise ValueError(message)


def command(*args):
    return subprocess.run(args, check=True, text=True, capture_output=True).stdout


def string_field(source, name):
    found = re.search(r'\bString\s+' + re.escape(name) + r'\s*=\s*"([^"]*)"\s*;', source)
    check(found is not None, "BuildConfig missing " + name)
    return found[1]


def inspect_apk(plan, variant, sha):
    identity, expected_package = IDENTITIES[variant]
    folder = Path("app/build/outputs/apk") / variant
    output = json.loads((folder / "output-metadata.json").read_text(encoding="utf-8"))
    check(output["variantName"] == variant and output["applicationId"] == expected_package, "Unexpected Gradle output identity")
    check(len(output["elements"]) == 1, "Expected one APK")
    element = output["elements"][0]
    filename = element["outputFile"]
    check(Path(filename).name == filename and filename.endswith(".apk"), "Invalid output filename")
    apk = folder / filename
    check(apk.is_file() and apk.stat().st_size > 0, "APK missing")
    source = (Path("app/build/generated/source/buildConfig") / variant / "cn/sanchuang/jianqu/BuildConfig.java").read_text(encoding="utf-8")
    expected_test, expected_prod = endpoints(plan, variant)
    for key, expected in (("BUILD_IDENTITY", identity), ("BUILD_TYPE", variant), ("APPLICATION_ID", expected_package),
                          ("TEST_API_BASE_URL", expected_test), ("PROD_API_BASE_URL", expected_prod),
                          ("TEST_LICENSE_PUBLIC_KEYS", plan["testKeys"] if variant in ("localDevelopment","protoTest") else ""),
                          ("PROD_LICENSE_PUBLIC_KEYS", plan["prodKeys"] if variant in ("localDevelopment","release") else "")):
        check(string_field(source, key) == expected, "Unexpected generated " + key)
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0"
    badging = command(str(sdk / "aapt2"), "dump", "badging", str(apk))
    m = re.search(r"^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']*)'", badging, re.M)
    check(m is not None, "APK manifest missing package metadata")
    package, version_code, version_name = m[1], int(m[2]), m[3]
    check(package == expected_package and version_code == element["versionCode"] and version_name == element["versionName"], "Manifest and Gradle output disagree")
    check(string_field(source, "VERSION_NAME") == version_name, "Unexpected generated version")
    if plan["mode"] == "branch":
        check(version_code == 10000 + int(os.environ["GITHUB_RUN_NUMBER"]), "Unexpected CI version code")
    with zipfile.ZipFile(apk) as z:
        dex = b"".join(z.read(n) for n in z.namelist() if re.fullmatch(r"classes[0-9]*\.dex", n))
        check(bool(dex), "APK has no DEX")
        resources = z.read("resources.arsc")
        for endpoint in (expected_test, expected_prod):
            if endpoint:
                check(endpoint.encode("ascii") in dex, "Configured endpoint not found in APK DEX")
        for endpoint in (plan["test"], plan["prod"]):
            if endpoint and endpoint not in (expected_test, expected_prod):
                check(endpoint.encode("ascii") not in dex, "Foreign environment endpoint embedded")
        check(b"Lcn/sanchuang/jianqu/device/IdentityInstrumentation;" not in dex and b"Lcn/sanchuang/jianqu/device/AdmissionDeviceChecks;" not in dex, "Android test fixture in APK")
        if identity in ("TEST", "PROD"):
            for descriptor in (b"Lcn/sanchuang/jianqu/admission/LocalDeviceAccess;", b"Lcn/sanchuang/jianqu/admission/LocalCheckout;", b"Lcn/sanchuang/jianqu/demo/rental/DemoRentalPrefs;"):
                check(descriptor not in dex, "Mock implementation in remote APK")
            check(b"qr_rental_demo" not in resources and "qr_rental_demo".encode("utf-16le") not in resources, "Demo payment QR in remote APK")
    verified = subprocess.run([str(sdk / "apksigner"), "verify", "--print-certs", str(apk)], capture_output=True, text=True)
    certs = re.findall(r"certificate SHA-256 digest:\s*([0-9a-fA-F]{64})", verified.stdout)
    if identity != "PROD":
        check(verified.returncode == 0 and certs, "Debug candidate signature failed verification")
    else:
        # CI-02 will establish a trusted release signer. CI-01 must not ship a signed release.
        check(verified.returncode != 0 and filename.endswith("-unsigned.apk"), "Unexpected PROD signing state")
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    export = plan["mode"] == "branch" and plan["configurationReady"]
    label = ("quality-only" if plan["mode"] == "quality" else "configuration-blocked" if not export else
             "unsigned-candidate" if identity == "PROD" else "debug-signed-candidate")
    name = "jianqu-" + identity.lower() + ("-unsigned" if identity == "PROD" else "") + ".apk"
    result = {
        "schemaVersion": 1, "repository": REPO, "commit": sha,
        "sourceRef": os.environ["GITHUB_REF"], "event": os.environ["GITHUB_EVENT_NAME"],
        "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ.get("GITHUB_RUN_ATTEMPT", "1"),
        "builtAtUtc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "identity": identity, "variant": variant, "applicationId": package,
        "versionCode": version_code, "versionName": version_name,
        "defaultEnvironment": {"PREVIEW": None, "DEV": "MOCK", "TEST": "TEST", "PROD": "PROD"}[identity],
        "apiOrigins": {"TEST": expected_test or None, "PROD": expected_prod or None},
        "configurationReady": plan["configurationReady"], "distributionReady": False,
        "status": label, "signatureVerified": verified.returncode == 0,
        "signerCertificateSha256": certs if verified.returncode == 0 else [],
        "apk": {"file": name if export else None, "sizeBytes": apk.stat().st_size, "sha256": digest},
    }
    dest = ROOT / identity.lower() if plan["mode"] == "quality" else ROOT
    dest.mkdir(parents=True, exist_ok=True)
    if export:
        shutil.copyfile(apk, dest / name)
        (dest / "SHA256SUMS.txt").write_text(digest + "  " + name + "\n", encoding="utf-8")
    (dest / "build-meta.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(identity + ": " + label + "; SHA256 " + digest)
    return result


def collect():
    plan = json.loads(PLAN.read_text(encoding="utf-8"))
    sha = command("git", "rev-parse", "HEAD").strip()
    check(sha == os.environ["GITHUB_SHA"], "Checkout does not match workflow SHA")
    if ROOT.exists():
        shutil.rmtree(ROOT)
    results = [inspect_apk(plan, v, sha) for v in plan["variants"]]
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
        f.write("## Android build evidence\n\n")
        for r in results:
            f.write("- " + r["identity"] + ": " + r["status"] + "; " + r["applicationId"] + "; version " + r["versionName"] + "\n")
        f.write("\nBuild candidates only; separate signing and distribution gates apply.\n")


if __name__ == "__main__":
    try:
        {"prepare": prepare, "collect": collect}[sys.argv[1]]()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as e:
        # Our validation errors contain no raw endpoint inputs. Do not dump subprocess stderr.
        print("::error::" + (str(e) if isinstance(e, ValueError) else "CI build evidence failed"))
        sys.exit(1)
