import unittest
from android_build import build_plan, endpoints, origin, tasks, REPO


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
            p = build_plan("push", "refs/heads/" + branch, REPO, "https://proto.company.dev", "https://prod.company.dev")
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
