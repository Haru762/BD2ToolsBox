"""Dating-stage character metadata regressions."""
import json
from pathlib import Path
import sys
import unittest

PYTHON_DIR = Path(__file__).resolve().parents[1] / "app/src/main/python"
sys.path.insert(0, str(PYTHON_DIR))

from character_scraper import _metadata_for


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
        by_id = {}
        for entry in generated["characters"]:
            by_id.setdefault(entry["file_id"], entry)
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


if __name__ == "__main__":
    unittest.main()
