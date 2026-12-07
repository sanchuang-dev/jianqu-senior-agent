import json
from pathlib import Path
import tempfile
import unittest
from install_proto_channel import install, digest, update_portal


class ProtoInstallTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.portal = self.root / "portal"
        self.d = self.portal / "d"
        self.d.mkdir(parents=True)
        (self.portal / "index.html").write_text("portal")
        with (self.d / "3c.apk").open("wb") as f:
            f.truncate(317264746)
        (self.d / "jianqu.apk").write_bytes(b"old preview")
        (self.d / "index.html").write_text('<main><a href="./3c.apk">Chromium</a><a href="./jianqu.apk">Preview</a></main>')
        self.stage = self.root / "stage"
        self.stage.mkdir()

    def tearDown(self):
        self.temp.cleanup()

    def candidate(self, channel="dev", version=10100, content=b"a"):
        file = "jianqu-" + channel + ".apk"
        apk = self.stage / file
        apk.write_bytes(content * 100001)
        m = dict(repository="sanchuang-dev/jianqu-senior-agent", sourceRef="refs/heads/" + channel,
                 event="push", identity=channel.upper(), applicationId="cn.sanchuang.jianqu." + ("development" if channel == "dev" else "test"),
                 variant="localDevelopment" if channel == "dev" else "protoTest",
                 distributionReady=True, configurationReady=True, signatureVerified=True,
                 status="stable-signed-candidate", distributionChannel="proto-download",
                 commit="a"*40, runId="123", runAttempt="1", versionCode=version, versionName="0.2.2-preview",
                 signerCertificateSha256=["b"*64], apiOrigins={"TEST": "https://bcm-api.proto.3cgroup.cn/", "PROD": None},
                 apk={"file": file, "sizeBytes": apk.stat().st_size, "sha256": digest(apk)})
        (self.stage / "build-meta.json").write_text(json.dumps(m), encoding="utf-8")
        (self.stage / "SHA256SUMS.txt").write_text(digest(apk) + "  " + file + "\n")
        return m

    def test_two_channels_and_preserved_legacy(self):
        for c in ("dev", "test"):
            self.candidate(c)
            install(self.portal, self.stage, c)
        page = (self.d / "index.html").read_text()
        self.assertIn("./jianqu-dev/", page)
        self.assertIn("./jianqu-test/", page)
        self.assertEqual(page.count("jianqu-channels:start"), 1)
        self.assertEqual((self.d / "jianqu.apk").read_bytes(), b"old preview")
        self.assertEqual((self.d / "3c.apk").stat().st_size, 317264746)

    def test_new_app_hub_keeps_root_immutable_and_needs_no_legacy_apk(self):
        (self.d / "jianqu.apk").unlink()
        hub = '<main><a href="./chromium/">Chromium</a><a href="./jianqu/">Jianqu</a></main>'
        (self.d / "index.html").write_text(hub, encoding="utf-8")
        for channel in ("dev", "test"):
            self.candidate(channel)
            install(self.portal, self.stage, channel)
            self.assertEqual((self.d / "index.html").read_text(encoding="utf-8"), hub)
            self.assertTrue((self.d / ("jianqu-" + channel) / "index.html").is_file())
        self.assertTrue((self.d / "3c.apk").is_file())
        self.assertFalse((self.d / "jianqu.apk").exists())
        self.assertNotIn("jianqu-channels:start", hub)

    def test_stale_conflict_and_corruption(self):
        self.candidate()
        install(self.portal, self.stage, "dev")
        install(self.portal, self.stage, "dev")
        for version, content in ((10099,b"a"),(10100,b"b")):
            self.candidate(version=version, content=content)
            with self.assertRaises(ValueError):
                install(self.portal, self.stage, "dev")
        self.candidate(version=10101)
        (self.stage / "jianqu-dev.apk").write_bytes(b"bad")
        with self.assertRaises(ValueError):
            install(self.portal, self.stage, "dev")

    def test_wrong_channel_and_symlink(self):
        self.candidate()
        with self.assertRaises(ValueError):
            install(self.portal, self.stage, "test")
        (self.d / "jianqu-dev").symlink_to(self.stage, target_is_directory=True)
        with self.assertRaises(ValueError):
            install(self.portal, self.stage, "dev")

    def test_unexpected_portal_rejected(self):
        with self.assertRaises(ValueError):
            update_portal("<main>unrelated</main>", {"dev"})
