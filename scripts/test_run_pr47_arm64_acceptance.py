import unittest

from run_pr47_arm64_acceptance import parse_result, device_identity


class AcceptanceTest(unittest.TestCase):
    cls = "com.veilframe.app.Example"
    method = "synthetic"

    def fixture(self, end=0, final=-1, cls=None, method=None):
        cls = cls or self.cls
        method = method or self.method
        return (
            f"INSTRUMENTATION_STATUS: class={cls}\n"
            f"INSTRUMENTATION_STATUS: test={method}\n"
            "INSTRUMENTATION_STATUS: numtests=1\n"
            "INSTRUMENTATION_STATUS_CODE: 1\n"
            f"INSTRUMENTATION_STATUS: class={cls}\n"
            f"INSTRUMENTATION_STATUS: test={method}\n"
            f"INSTRUMENTATION_STATUS_CODE: {end}\n"
            f"INSTRUMENTATION_CODE: {final}\n"
        )

    def check(self, log, code=0):
        return parse_result(log, self.cls, self.method, code)["passed"]

    def test_exact_single_pass(self):
        self.assertTrue(self.check(self.fixture()))

    def test_ignored_failed_duplicate_wrong_test_and_transport_failure(self):
        for output in (self.fixture(end=-2), self.fixture(end=-3), self.fixture(end=-4),
                       self.fixture(final=0), self.fixture(cls="Other"),
                       self.fixture(method="other"), self.fixture() + self.fixture(),
                       "OK (1 test)\nINSTRUMENTATION_CODE: -1\n",
                       self.fixture() + "INSTRUMENTATION_RESULT: shortMsg=crashed\n",
                       self.fixture().replace("numtests=1", "numtests=2")):
            with self.subTest(output=output):
                self.assertFalse(self.check(output))
        self.assertFalse(self.check(self.fixture(), 1))

    def test_reject_emulated_or_missing_identity(self):
        self.assertEqual(35, device_identity("arm64-v8a", "0", "", "35"))
        for args in (("x86_64", "", "", "35"), ("arm64-v8a", "1", "", "35"),
                     ("arm64-v8a", "", "1", "35"), ("arm64-v8a", "", "", "")):
            with self.assertRaises(ValueError):
                device_identity(*args)
