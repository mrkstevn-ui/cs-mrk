import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class ProviderContractTests(unittest.TestCase):
    def test_all_registered_providers_are_in_domains_and_readme(self):
        plugin_src = (ROOT / "TurkProviders/src/TurkProvidersPlugin.kt").read_text(encoding="utf-8")
        registered_classes = re.findall(r'safeRegister\("[^"]+"\)\s*\{\s*([A-Za-z0-9_]+)\(\)\s*\}', plugin_src)
        domains = json.loads((ROOT / "domains.json").read_text(encoding="utf-8"))
        self.assertEqual(set(registered_classes), set(domains.keys()))

        def norm(s: str) -> str:
            return (
                s.replace("İ", "i")
                .replace("I", "i")
                .lower()
                .replace("ı", "i")
                .replace("ğ", "g")
                .replace("ü", "u")
                .replace("ş", "s")
                .replace("ö", "o")
                .replace("ç", "c")
            )

        readme = norm((ROOT / "README.md").read_text(encoding="utf-8"))
        for cls_name in registered_classes:
            self.assertIn(norm(cls_name), readme, f"{cls_name} missing from README.md")

    def test_domains_json_matches_kotlin_sources(self):
        domains = json.loads((ROOT / "domains.json").read_text(encoding="utf-8"))
        for name, cfg in domains.items():
            kt = (ROOT / cfg["file"]).read_text(encoding="utf-8")
            main_url = re.search(r'override\s+var\s+mainUrl\s*=\s*"([^"]+)"', kt)
            self.assertIsNotNone(main_url, f"{name}: missing mainUrl")
            self.assertEqual(main_url.group(1), cfg["current_url"], f"{name}: mainUrl out of sync with domains.json")
            if "api_url" in cfg:
                api_url = re.search(r'override\s+var\s+apiUrl\s*=\s*"([^"]+)"', kt)
                self.assertIsNotNone(api_url, f"{name}: missing apiUrl")
                self.assertEqual(api_url.group(1), cfg["api_url"], f"{name}: apiUrl out of sync with domains.json")

    def test_plugin_icon_exists_locally(self):
        gradle = (ROOT / "TurkProviders/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn("/main/icon.png", gradle)
        icon_path = ROOT / "icon.png"
        self.assertTrue(icon_path.is_file() and icon_path.stat().st_size > 100, "icon.png must exist in repo root")

    def test_no_deprecated_subtitle_file_constructor(self):
        for kt_file in sorted((ROOT / "TurkProviders/src").glob("*.kt")):
            src = kt_file.read_text(encoding="utf-8")
            self.assertIsNone(
                re.search(r'(?<![A-Za-z0-9_])(?<!:\s)SubtitleFile\s*\(', src),
                f"{kt_file.name} uses deprecated SubtitleFile(...) constructor instead of newSubtitleFile",
            )

    def test_critical_provider_contracts(self):
        df = (ROOT / "TurkProviders/src/DiziFilmizle.kt").read_text(encoding="utf-8")
        self.assertIn('"video_location"', df)

        hdc = (ROOT / "TurkProviders/src/HDFilmCehennemi.kt").read_text(encoding="utf-8")
        self.assertIn("/api/search?q=", hdc)

        dp = (ROOT / "TurkProviders/src/DiziPal.kt").read_text(encoding="utf-8")
        self.assertIn("/search?q=", dp)
        self.assertIn("episodesData", dp)
        self.assertIn("/anime/", dp)

        inat = (ROOT / "TurkProviders/src/InatTV.kt").read_text(encoding="utf-8")
        self.assertIn('"smarts2"', inat)
        self.assertNotIn('"sms2"', inat)

        live = (ROOT / "TurkProviders/src/LiveProvider.kt").read_text(encoding="utf-8")
        self.assertIn('"Origin"', live)

    def test_no_direct_load_extractor_bypassing_turk_extractor(self):
        for kt_file in sorted((ROOT / "TurkProviders/src").glob("*.kt")):
            if kt_file.name == "TurkExtractors.kt":
                continue
            src = kt_file.read_text(encoding="utf-8")
            self.assertIsNone(
                re.search(r'(?<![A-Za-z0-9_])loadExtractor\s*\(', src),
                f"{kt_file.name} calls loadExtractor(...) directly instead of loadTurkExtractor(...)",
            )


if __name__ == "__main__":
    unittest.main()
