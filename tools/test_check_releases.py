import unittest

import check_releases as c


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.releases = {tag: {"prerelease": tag == c.PREVIEW, "assets": []}
                         for tag in (*c.PAIRS, *c.HISTORICAL)}
        self.readme = ""
        self.files = {}
        for tag, release in self.releases.items():
            if tag not in c.PAIRS:
                self.readme += f"[{tag.split('-')[0]}]({c.WEB}/tag/{tag})\n"
                continue
            label = "3.0 正式版" if tag == c.STABLE else "4.0 RC2 预发行"
            self.readme += f"| [**{label}**]({c.WEB}/tag/{tag}) |"
            manifest = ""
            for i, name in enumerate((*c.PAIRS[tag], "SHA256SUMS.txt")):
                url = f"{c.WEB}/download/{tag}/{name}"
                self.readme += f" [下载]({url}) |"
                digest = str(i) * 64
                release["assets"].append({"browser_download_url": url, "state": "uploaded",
                                          "digest": f"sha256:{digest}"})
                if name == "SHA256SUMS.txt":
                    self.files[url] = manifest
                else:
                    manifest += f"{digest}  {name}\n"
            self.readme += "\n"

    def errors(self, latest=c.STABLE):
        return c.check(self.readme, self.releases, latest, self.files.__getitem__)

    def test_valid(self):
        self.assertEqual(self.errors(), [])

    def test_wrong_latest_and_flags(self):
        self.releases[c.PREVIEW]["prerelease"] = False
        self.releases[c.HISTORICAL[0]]["prerelease"] = True
        self.assertEqual(len(self.errors(c.PREVIEW)), 3)

    def test_stale_historical_title(self):
        self.readme = self.readme.replace("[v2.2]", "[2.2 预览版]")
        self.assertTrue(self.errors())

    def test_wrong_bridge(self):
        self.readme = self.readme.replace(c.PAIRS[c.STABLE][1], c.PAIRS[c.PREVIEW][1])
        self.assertTrue(self.errors())

    def test_swapped_bridges(self):
        stable, preview = (f"{c.WEB}/download/{tag}/{pair[1]}" for tag, pair in c.PAIRS.items())
        self.readme = self.readme.replace(stable, "TEMP").replace(preview, stable).replace("TEMP", preview)
        self.assertEqual(len(self.errors()), 2)

    def test_wrong_preview_label(self):
        self.readme = self.readme.replace("4.0 RC2 预发行", "4.0 RC2 正式版")
        self.assertIn("仍在预发行", "\n".join(self.errors()))

    def test_missing_manifest_and_digest_mismatch(self):
        self.releases[c.STABLE]["assets"].pop()
        self.releases[c.PREVIEW]["assets"][0]["digest"] = "sha256:" + "f" * 64
        problems = "\n".join(self.errors())
        self.assertIn("缺少 SHA256SUMS", problems)
        self.assertIn("附件不匹配", problems)

    def test_unpublished_download(self):
        self.readme += f"[下载]({c.WEB}/download/{c.STABLE}/unknown.apk)"
        self.assertTrue(self.errors())
