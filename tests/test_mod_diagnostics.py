import json
import os
import sys
import tempfile
import unittest
from PIL import Image

REPO_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PY_SRC = os.path.join(REPO_ROOT, "app", "src", "main", "python")
if PY_SRC not in sys.path:
    sys.path.insert(0, PY_SRC)

import mod_diagnostics  # noqa: E402
import main_script  # noqa: E402


class ModDiagnosticsTest(unittest.TestCase):
    def test_magic_bytes_detects_disguised_and_encrypted_archives(self):
        self.assertEqual("RAR5", mod_diagnostics.classify_magic_bytes(b"Rar!\x1a\x07\x01\x00extra"))
        self.assertEqual("RAR4", mod_diagnostics.classify_magic_bytes(b"Rar!\x1a\x07\x00extra"))
        self.assertEqual("7Z", mod_diagnostics.classify_magic_bytes(b"7z\xbc\xaf\x27\x1c\x00\x04"))
        self.assertEqual("ZIP", mod_diagnostics.classify_magic_bytes(b"PK\x03\x04\x14\x00\x00\x00"))
        self.assertEqual(
            "ZIP(encrypted-entry)",
            mod_diagnostics.classify_magic_bytes(b"PK\x03\x04\x14\x00\x01\x00"),
        )
        self.assertEqual("EMPTY(0B)", mod_diagnostics.classify_magic_bytes(b""))

    def test_mod_folder_anatomy_captures_atlas_png_spine_and_hex_slice(self):
        with tempfile.TemporaryDirectory() as tmp:
            atlas_path = os.path.join(tmp, "char000104.atlas")
            with open(atlas_path, "w", encoding="utf-8") as fh:
                fh.write(
                    "char000104.png\n"
                    " size: 1024, 513\n"
                    " format: RGBA8888\n"
                    " filter: Linear, Linear\n"
                    " pma: true\n"
                    "body_idle\n"
                    "  bounds: 0, 0, 128, 128\n"
                )

            png_path = os.path.join(tmp, "char000104.png")
            Image.new("RGBA", (1024, 513), (255, 0, 0, 255)).save(png_path)

            json_skel = os.path.join(tmp, "char000104.json")
            with open(json_skel, "w", encoding="utf-8") as fh:
                json.dump(
                    {
                        "skeleton": {"spine": "4.1.24"},
                        "slots": [{"name": "body"}],
                        "skins": [{"name": "default"}, {"name": "variant_b"}],
                        "animations": {"idle": {}, "touch": {}},
                    },
                    fh,
                )

            bad_bin_skel = os.path.join(tmp, "broken.skel")
            # 8-byte hash + varint len(7 for '4.1.24' + 1) + '4.1.24' + corrupt bytes
            raw = b"\x01\x02\x03\x04\x05\x06\x07\x08\x074.1.24\xff\xfe\xfd\xfc"
            with open(bad_bin_skel, "wb") as fh:
                fh.write(raw)

            report = mod_diagnostics.inspect_mod_folder_anatomy(
                tmp, error_text="Invalid or truncated .skel at byte 15"
            )
            self.assertIn("pageCount=1", report)
            self.assertIn("pma=True", report)
            self.assertIn("1024x513 mode=RGBA", report)
            self.assertIn("NON_4X_ALIGNED", report)
            self.assertIn("spine=4.1.24", report)
            self.assertIn("variant_b", report)
            self.assertIn("hexContext:", report)

    def test_failed_main_populates_drainable_anatomy_without_breaking_tuple_contract(self):
        with tempfile.TemporaryDirectory() as tmp:
            mod_dir = os.path.join(tmp, "mod")
            os.makedirs(mod_dir)
            with open(os.path.join(mod_dir, "unmatched.txt"), "w", encoding="utf-8") as fh:
                fh.write("hello")
            missing_bundle = os.path.join(tmp, "missing__data")
            out_bundle = os.path.join(tmp, "out__data")

            ok, msg = main_script.main(missing_bundle, mod_dir, out_bundle, False)
            self.assertFalse(ok)
            self.assertTrue(isinstance(msg, str) and len(msg) > 0)

            drained_ok, anatomy = main_script.drain_last_diagnostic_report()
            self.assertTrue(drained_ok)
            self.assertIn("[BD2 Repack Diagnostic Anatomy", anatomy)
            self.assertIn("unmatched.txt", anatomy)

            # Second drain should be empty
            _, second = main_script.drain_last_diagnostic_report()
            self.assertEqual("", second)


if __name__ == "__main__":
    unittest.main()
