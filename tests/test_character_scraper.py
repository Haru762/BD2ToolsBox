"""Dating-stage character metadata regressions."""
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

PYTHON_DIR = Path(__file__).resolve().parents[1] / "app/src/main/python"
sys.path.insert(0, str(PYTHON_DIR))

import catalog_parser
import main_script
from character_scraper import (
    CHARACTERS_SCHEMA_VERSION,
    _metadata_for,
    scrape_and_save_from_catalog,
)


ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"


class CharacterScraperMetadataTest(unittest.TestCase):
    def test_dating_stage_fallbacks_identify_aquila_and_luvencia(self):
        for file_id in ("illust_dating22", "illust_dating22_1", "illust_dating22_2"):
            with self.subTest(file_id=file_id):
                self.assertEqual(
                    {"character": "Aquila", "costume": "Sealed Desires / DATING SIM"},
                    _metadata_for(file_id, {}),
                )
        for file_id in ("illust_dating23", "illust_dating23_1", "illust_dating23_2"):
            with self.subTest(file_id=file_id):
                self.assertEqual(
                    {"character": "Luvencia", "costume": "Override Santa / DATING SIM"},
                    _metadata_for(file_id, {}),
                )

    def test_stage_metadata_falls_back_to_metadata_base_then_first_stage(self):
        self.assertEqual(
            {"character": "Base", "costume": "Base costume"},
            _metadata_for("illust_dating23_2", {
                "illust_dating23": {"character": "Base", "costume": "Base costume"},
                "illust_dating23_1": {"character": "First stage", "costume": "Stage costume"},
            }),
        )
        self.assertEqual(
            {"character": "First stage", "costume": "Stage costume"},
            _metadata_for("illust_dating24_2", {
                "illust_dating24_1": {"character": "First stage", "costume": "Stage costume"},
            }),
        )

    def test_generated_character_table_and_character_meta_use_correct_dating_owner(self):
        generated = json.loads((ASSETS / "characters.json").read_text(encoding="utf-8"))
        self.assertEqual(2, generated["schemaVersion"])
        by_id = {}
        for entry in generated["characters"]:
            by_id.setdefault(entry["file_id"], entry)
        cutscene_by_id = {
            entry["file_id"]: entry["hashed_name"]
            for entry in generated["characters"]
            if entry["type"] == "cutscene"
        }
        self.assertEqual("7c4b9e0aa011fdcdf4fcafaf0a93102b", cutscene_by_id["char003694"])
        for file_id in ("illust_dating23", "illust_dating23_1", "illust_dating23_2"):
            with self.subTest(file_id=file_id):
                self.assertEqual("Luvencia", by_id[file_id]["character"])
                self.assertEqual("Override Santa / DATING SIM", by_id[file_id]["costume"])
        for file_id in ("illust_dating22", "illust_dating22_1", "illust_dating22_2"):
            with self.subTest(file_id=file_id):
                self.assertEqual("Aquila", by_id[file_id]["character"])
        self.assertEqual("Palette", by_id["char004292"]["character"])
        self.assertEqual("Miracle Present", by_id["char004292"]["costume"])

        meta = json.loads((ASSETS / "character_meta.json").read_text(encoding="utf-8"))
        costumes = {entry["cid"]: entry for entry in meta["costumes"]}
        self.assertEqual("23", costumes["067592"]["dating"])
        self.assertEqual("", costumes["004292"]["dating"])

    def test_scraper_writes_schema_version(self):
        self.assertEqual(2, CHARACTERS_SCHEMA_VERSION)
        with tempfile.TemporaryDirectory() as output_dir, \
                mock.patch("character_scraper._scrape_metadata_map",
                           return_value=({"char000001": {"character": "Test", "costume": "Skin"}}, None)), \
                mock.patch.object(catalog_parser, "parse_catalog_for_bundle_names",
                                  return_value={"char000001": {"idle": "bundle"}}):
            success, message = scrape_and_save_from_catalog(output_dir, "version", {"catalog": True})

            self.assertTrue(success, message)
            generated = json.loads((Path(output_dir) / "characters.json").read_text(encoding="utf-8"))
            self.assertEqual(2, generated["schemaVersion"])
            self.assertEqual("version", generated["version"])

    def test_same_version_without_schema_refreshes_character_data(self):
        version = "20261202213730"
        with tempfile.TemporaryDirectory() as output_dir:
            (Path(output_dir) / "characters.json").write_text(
                json.dumps({"version": version, "characters": []}), encoding="utf-8")
            with mock.patch.object(main_script.cdn_downloader, "get_cdn_version", return_value=version), \
                    mock.patch.object(main_script.cdn_downloader, "catalog_cache_key",
                                      return_value=("HD", version)), \
                    mock.patch.object(main_script.cdn_downloader, "download_catalog",
                                      return_value=({"catalog": True}, None)), \
                    mock.patch.object(main_script.character_scraper, "scrape_and_save_from_catalog",
                                      return_value=(True, "saved")) as scrape:
                success, status, actual_version = main_script._refresh_character_data(output_dir)

            self.assertTrue(success)
            self.assertEqual("SUCCESS", status)
            self.assertEqual(version, actual_version)
            scrape.assert_called_once()

    def test_primary_skeletons_win_over_suffixed_skeletons(self):
        class FakeCatalog:
            def __init__(self, assets):
                self.assets = assets
                self.entries = [{} for _ in assets]

            def primary_key_of(self, index):
                return self.assets[index][0]

            def bundle_of(self, index):
                return {"bundle_name": self.assets[index][1]}

        assets = [
            ("cutscene_char003694.skel.bytes", "primary-cutscene"),
            ("cutscene_char003694_1.skel.bytes", "secondary-cutscene"),
            ("illust_dating16.skel.bytes", "primary-dating"),
            ("illust_dating16_c.skel.bytes", "secondary-dating"),
            ("char000502.skel.bytes", "primary-censored"),
            ("char000502_c.skel.bytes", "secondary-censored"),
        ]
        with mock.patch.object(catalog_parser, "Catalog", return_value=FakeCatalog(assets)):
            bundles = catalog_parser.parse_catalog_for_bundle_names({})

        self.assertEqual("primary-cutscene", bundles["char003694"]["cutscene"])
        self.assertEqual("primary-dating", bundles["illust_dating16"]["idle"])
        self.assertEqual("primary-censored", bundles["char000502"]["idle"])


if __name__ == "__main__":
    unittest.main()
