import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import publish


class PublishTest(unittest.TestCase):
    def setUp(self):
        self.policy = json.loads((publish.ROOT / "policy.json").read_bytes())
        self.configure("1.5.0", False)

    def configure(self, name, beta):
        filename = f"BambuMonitorPro-{name}.apk"
        base = f"https://github.com/{publish.REPO}/releases/download/v{name}/{filename}"
        self.release = dict(draft=False, prerelease=beta, tag_name="v" + name,
                            published_at="2026-12-18T10:00:00Z", body="## Changes",
                            assets=[dict(name=filename, state="uploaded", size=3, browser_download_url=base)])
        self.urls = [f"https://{host}/{base}" for host in publish.HOSTS[:5]]
        self.name = name

    def build(self):
        return publish.build(self.release, 29, self.name, "a" * 64, self.urls, self.policy)

    def test_signer_formats(self):
        package = f"package: name='{publish.PACKAGE}' versionCode='45' versionName='1.4.37'"
        for prefix in ("Signer #1", "V3.0 Signer:"):
            line = f"{prefix} certificate SHA-256 digest: {publish.CERT}\n"
            with patch("publish.subprocess.check_output", side_effect=[package, line]):
                self.assertEqual(publish.inspect_apk("app.apk"), (45, "1.4.37"))
            for bad in ("", line.replace(publish.CERT, "0" * 64), line * 2):
                with patch("publish.subprocess.check_output", side_effect=[package, bad]):
                    self.assertRaisesRegex(ValueError, "Signer mismatch", publish.inspect_apk, "app.apk")

    def test_channels(self):
        self.policy["stable"].update(maxForcedVersionCode=11, policyRevision=3)
        data = self.build()
        self.assertEqual(data["policyRevision"], 29003)
        self.assertEqual(data["maxForcedVersionCode"], 11)
        self.assertEqual(len(data["urls"]), 6)
        self.configure("1.5.0-beta1", True)
        self.assertEqual(self.build()["channel"], "beta")
        self.release["prerelease"] = False
        self.assertRaises(ValueError, self.build)

    def test_rejections(self):
        self.urls.pop()
        self.assertRaises(ValueError, self.build)
        self.urls.append(self.urls[0])
        self.assertRaises(ValueError, self.build)
        self.configure("1.5.0", False)
        self.release["assets"] *= 2
        self.assertRaises(ValueError, self.build)
        self.configure("1.5.0", False)
        self.policy["stable"]["maxForcedVersionCode"] = 29
        self.assertRaises(ValueError, self.build)

    def test_pointer(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "updates"
            data = self.build()
            publish.write_metadata(root, data)
            ptr = json.loads((root / "stable.json").read_bytes())
            raw = (root.parent / ptr["manifest"]).read_bytes()
            self.assertEqual(publish.hashlib.sha256(raw).hexdigest(), ptr["sha256"])
            self.assertEqual(json.loads(raw), data)
            changed = copy.deepcopy(data)
            changed["changelog"] = "new text"
            self.assertRaises(ValueError, publish.write_metadata, root, changed)
            changed["policyRevision"] -= 1
            self.assertRaises(ValueError, publish.write_metadata, root, changed)
            self.assertEqual(json.loads((root / "stable.json").read_bytes()), ptr)


if __name__ == "__main__":
    unittest.main()
