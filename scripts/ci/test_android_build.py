import unittest
import base64
from android_build import build_plan, endpoints, origin, tasks, REPO

# Public test-only SPKI shapes; runtime Java verifies actual EC key material.
SPKI = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d03010703420004")
TEST_KEY = base64.b64encode(SPKI + bytes.fromhex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")).decode()
PROD_KEY = base64.b64encode(SPKI + bytes.fromhex("7cf27b188d034f7e8a52380304b51ac3c08969e277f21b35a60b48fc4766997807775510db8ed040293d9ac69f7430dbba7dade63ce982299e04b79d227873d1")).decode()


class BuildContractTest(unittest.TestCase):
    def test_pr_never_injects_repository_variables(self):
        p = build_plan("pull_request", "refs/pull/1/merge", REPO, "bad", "bad")
        self.assertEqual(p["mode"], "quality")
        self.assertEqual(len(p["variants"]), 4)
        for v in p["variants"]:
            self.assertEqual(endpoints(p, v), ("", ""))
        self.assertEqual(len(tasks(p["variants"]).split()), 12)

    def test_branch_identity_and_scope(self):
        for branch, v in (("dev","localDevelopment"),("test","protoTest"),("prod","release")):
            p = build_plan("push", "refs/heads/" + branch, REPO, "https://proto.company.dev", "https://prod.company.dev", TEST_KEY, PROD_KEY)
            self.assertEqual(p["variants"], [v])
            self.assertTrue(p["configurationReady"])
            self.assertEqual(len(tasks(p["variants"]).split()), 3)
            self.assertEqual(endpoints(p,v), (
                "https://proto.company.dev/" if branch != "prod" else "",
                "https://prod.company.dev/" if branch != "test" else "",
            ))

    def test_missing_remote_origin_blocks_candidates(self):
        for branch in ("test", "prod"):
            p = build_plan("workflow_dispatch", "refs/heads/" + branch, REPO)
            self.assertFalse(p["configurationReady"])
        self.assertTrue(build_plan("push", "refs/heads/dev", REPO)["configurationReady"])

    def test_license_key_configuration(self):
        for branch in ("test","prod"):
            self.assertFalse(build_plan("push","refs/heads/"+branch,REPO,"https://proto.company.dev","https://prod.company.dev")["configurationReady"])
        with self.assertRaises(ValueError):
            build_plan("push","refs/heads/test",REPO,"https://proto.company.dev","https://prod.company.dev",TEST_KEY,TEST_KEY)
        with self.assertRaises(ValueError):
            build_plan("push","refs/heads/test",REPO,"https://proto.company.dev","", "not-a-key","")

    def test_canonical_origin_and_collision(self):
        self.assertEqual(origin(" HTTPS://PROTO.COMPANY.DEV:443/ ", "TEST"), "https://proto.company.dev/")
        self.assertEqual(origin("https://proto.company.dev:8443", "TEST"), "https://proto.company.dev:8443/")
        for branch in ("dev", "test", "prod"):
            with self.assertRaises(ValueError):
                build_plan("push", "refs/heads/" + branch, REPO, "https://proto.company.dev", "HTTPS://PROTO.COMPANY.DEV:443/")

    def test_reject_invalid_and_placeholder_origins(self):
        for value in ("http://company.dev", "https://company.dev/api", "https://company.dev?x=1",
                      "https://user:secret@company.dev", "https://company.dev#x", "https://localhost",
                      "https://127.0.0.1", "https://[::1]", "https://bad-.company.dev",
                      "https://company.dev:", "https://company.dev:0", "https://company.dev:65536",
                      "https://company.dev.", "https://test.example.invalid", "https://example.com",
                      "https://company.local", "https://company.dev\ninjected=yes"):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    origin(value, "TEST")

    def test_unsupported_ref_never_builds_delivery(self):
        for ref in ("refs/heads/main", "refs/heads/feat/ci-01", "refs/tags/prod"):
            with self.assertRaises(ValueError):
                build_plan("workflow_dispatch", ref, REPO)
        with self.assertRaises(ValueError):
            build_plan("push","refs/heads/dev","fork/jianqu")
        with self.assertRaises(ValueError):
            build_plan("pull_request_target","refs/heads/dev",REPO)


if __name__ == "__main__":
    unittest.main()
