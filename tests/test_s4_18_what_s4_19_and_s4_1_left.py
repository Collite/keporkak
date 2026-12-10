"""KP/P4/S4.18 T1, T7 — `scripts/check-rules.py` reads an office's `qa:` as the daemon's loader does (contracts.md §2.2 "For
S4.18", Amendment 87; S4.1's Found line 9).

S4.1 left the script reading nothing of `qa:` but `vendor`: it let through another key, and a `qa.kubeconfig` that is no
path, which `ReadPool.kt` refuses when the daemon loads the pool. Now the script refuses both, in the loader's words:
`vendor`, `kubeconfig` as a path — absolute or `~/…`, holding no `:` — and no other key. The file itself is read by neither.
"""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
DSK_KUBECONFIG = "kubeconfig: ~/.config/keporkak/secrets/kube/live.yaml"
NO_PATH = "qa.kubeconfig must be a path, absolute or ~/…, holding no ':'"


class AnOfficesQaAsTheLoaderReadsIt(unittest.TestCase):
    """The office's `qa:` block, edited in a copy of the pool, through `check-rules.py --pool`."""

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(dir=ROOT / "build")
        self.addCleanup(self.temp.cleanup)
        self.pool = Path(self.temp.name) / "pool"
        shutil.copytree(ROOT / "pool", self.pool)
        self.offices = (self.pool / "offices.yaml").read_text()

    def edit(self, old, new):
        """The copy's `offices.yaml` as the repository's, with [old] replaced by [new] once."""
        self.assertEqual(self.offices.count(old), 1)
        (self.pool / "offices.yaml").write_text(self.offices.replace(old, new))

    def failures(self):
        result = subprocess.run([sys.executable, "scripts/check-rules.py", "--pool", str(self.pool)], cwd=ROOT, text=True, capture_output=True)
        self.assertEqual(result.stderr, "")
        return [line.removeprefix("FAIL ") for line in result.stdout.splitlines() if line.startswith("FAIL ")]

    def test_a_kubeconfig_absolute_or_under_the_home_passes(self):
        self.assertEqual(self.failures(), [])
        self.edit(DSK_KUBECONFIG, "kubeconfig: /etc/keporkak/kube/live.yaml")
        self.assertEqual(self.failures(), [])

    def test_a_kubeconfig_that_is_no_path_fails_in_the_loaders_words(self):
        for value in ("kube/live.yaml", "~kp/live.yaml", '"/etc/kube:live.yaml"', "5", "[/etc/kube/live.yaml]", "null"):
            with self.subTest(value=value):
                self.edit(DSK_KUBECONFIG, f"kubeconfig: {value}")
                self.assertEqual(self.failures(), [f"pool/offices.yaml: dsk: {NO_PATH}"])

    def test_another_key_of_qa_fails_in_the_loaders_words(self):
        self.edit("qa: {vendor: claude}", "qa: {vendor: claude, context: bp-dsk, namespace: qa}")
        self.assertEqual(self.failures(), ["pool/offices.yaml: panda: unknown field 'qa.context'", "pool/offices.yaml: panda: unknown field 'qa.namespace'"])

    def test_the_kotlin_loader_says_the_same_words(self):
        loader = (ROOT / "kp-rules/src/main/kotlin/kp/rules/ReadPool.kt").read_text()
        self.assertIn(f'"{NO_PATH}"', loader)
        self.assertIn("\"unknown field 'qa.$it'\"", loader)


if __name__ == "__main__":
    unittest.main()
