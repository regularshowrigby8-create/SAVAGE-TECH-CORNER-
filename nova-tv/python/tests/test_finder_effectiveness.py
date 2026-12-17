"""Offline tests for the finder effectiveness checker.

The network probes in the checker degrade to `unverified` offline; these tests
cover the parts that must hold with no network: the classification mirror, the
filter tally wording, the seed/list readers, and the kill-double scenario
(which talks only to a local HTTP server).
"""
from __future__ import annotations

import importlib.util
import pathlib
import tempfile
import unittest

SCRIPTS = pathlib.Path(__file__).resolve().parent.parent / "scripts"
ROOT = pathlib.Path(__file__).resolve().parent.parent.parent


def load_checker():
    path = SCRIPTS / "finder_effectiveness_checker.py"
    spec = importlib.util.spec_from_file_location("finder_effectiveness_checker", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


CHECKER = load_checker()


class ClassificationTest(unittest.TestCase):
    def test_peerflix_torrents_are_rejected(self):
        for stream in CHECKER.PEERFLIX_FIXTURE["streams"]:
            playable, reason = CHECKER.classify(stream)
            self.assertFalse(playable)
            self.assertEqual(reason, "torrent-only")

    def test_froststream_and_fenix_not_web_ready(self):
        for stream in CHECKER.FROSTSTREAM_FIXTURE["streams"]:
            self.assertEqual(CHECKER.classify(stream), (False, "not-web-ready"))
        urls = [s for s in CHECKER.FENIX_FIXTURE["streams"] if "url" in s]
        for stream in urls:
            self.assertEqual(CHECKER.classify(stream), (False, "not-web-ready"))
        external = [s for s in CHECKER.FENIX_FIXTURE["streams"] if "externalUrl" in s][0]
        self.assertEqual(CHECKER.classify(external), (False, "external-page"))

    def test_hls_mp4_and_extensionless_resolver_are_playable(self):
        self.assertTrue(CHECKER.classify({"url": "https://cdn.example/a/master.m3u8?t=1"})[0])
        self.assertTrue(CHECKER.classify({"url": "https://cdn.example/film.mp4"})[0])
        self.assertTrue(CHECKER.classify({"url": "https://cdn.example/resolve/abc123"})[0])

    def test_embed_page_is_not_a_stream(self):
        for stream in CHECKER.PAGE_FIXTURE["streams"]:
            self.assertFalse(CHECKER.classify(stream)[0])


class TallyTest(unittest.TestCase):
    def test_four_fixtures_worded_as_the_ui_words_them(self):
        counts = CHECKER.tally([
            CHECKER.PEERFLIX_FIXTURE, CHECKER.FROSTSTREAM_FIXTURE,
            CHECKER.FENIX_FIXTURE, CHECKER.PAGE_FIXTURE,
        ])
        self.assertEqual(counts["candidates"], 10)
        self.assertEqual(counts["playable"], 0)
        self.assertEqual(counts["torrent"], 3)
        self.assertEqual(counts["notWebReady"], 4)
        self.assertEqual(counts["other"], 3)
        self.assertEqual(
            CHECKER.tally_summary(counts),
            "Checked 10 sources · 0 playable · 3 torrent · 4 not web ready · 3 other",
        )

    def test_tally_fixture_check_passes(self):
        self.assertEqual(CHECKER.check_tally_fixtures()["status"], "proven")


class ReaderTest(unittest.TestCase):
    def test_embedded_list_pages_drop_the_retired_404_lists(self):
        pages = CHECKER.embedded_list_pages(ROOT)
        self.assertGreaterEqual(len(pages), 7)
        joined = " ".join(pages)
        for dead in ("Stremio/stremio-addons-list", "varun-raj/awesome-stremio-addons", "itsmepvr/awesome-stremio"):
            self.assertNotIn(dead, joined)
        self.assertIn("api.github.com/search/repositories", joined)
        self.assertIn("Stremio/addon-helloworld", joined)
        self.assertIn("mrcanelas/tmdb-addon", joined)

    def test_search_engines_are_off_by_default(self):
        source = (ROOT / "android/app/src/main/java/dev/nova/tv/finder/WebCrawler.kt").read_text()
        self.assertIn("allowSearchEngines: Boolean = false", source)

    def test_twelve_server_seeds_keep_the_canaries(self):
        seeds = CHECKER.embedded_server_seeds(ROOT)
        self.assertEqual(len(seeds), 12)
        self.assertIn("https://hianime.to", seeds)
        self.assertIn("https://9anime.pl", seeds)

    def test_seed_file_retires_dead_mirrors(self):
        seeds = CHECKER.seeds_file(ROOT)
        self.assertEqual(seeds.get("schema"), 1)
        retired_server = [e for e in seeds.get("server_seeds", []) if e.get("status") == "retired"]
        live_server = [e for e in seeds.get("server_seeds", []) if e.get("status") == "live"]
        self.assertEqual(len(retired_server), 11)
        self.assertEqual([e["url"] for e in live_server], ["https://9anime.org.lv"])
        retired_lists = [e for e in seeds.get("list_pages", []) if e.get("status") == "retired"]
        self.assertEqual(len(retired_lists), 4)
        self.assertFalse(seeds.get("web_search", {}).get("default_enabled", True))

    def test_curated_parser_reads_a_non_empty_allowlist(self):
        with tempfile.TemporaryDirectory() as directory:
            root = pathlib.Path(directory)
            target = root / "android/app/src/main/java/dev/nova/tv/finder"
            target.mkdir(parents=True)
            (target / "CuratedHttpSources.kt").write_text(
                'object CuratedHttpSources {\n'
                '    val MANIFEST_BASES: List<String> = listOf("https://a.example", "https://b.example/")\n'
                '}\n'
            )
            self.assertEqual(CHECKER.curated_bases(root), ["https://a.example", "https://b.example/"])
            self.assertEqual(CHECKER.curated_bases(ROOT), [])

    def test_empty_allowlist_contradicts_only_in_strict_mode(self):
        strict = CHECKER.check_curated(ROOT, strict=True)
        plain = CHECKER.check_curated(ROOT, strict=False)
        self.assertEqual(strict[0]["status"], "contradicted")
        self.assertEqual(plain[0]["status"], "unverified")


class KillDoubleTest(unittest.TestCase):
    def test_killing_stremio_addons_leaves_backup_routes_passing(self):
        result = CHECKER.check_kill_double()
        self.assertEqual(result["status"], "proven", result["detail"])
        self.assertIn("A=503", result["detail"])
        self.assertIn("backup=100%", result["detail"])


if __name__ == "__main__":
    unittest.main()
