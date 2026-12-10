import os
import sys
import unittest

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
PY_SRC = os.path.join(ROOT, "app", "src", "main", "python")
if PY_SRC not in sys.path:
    sys.path.insert(0, PY_SRC)

from repacker.json_to_skel import bake_skin_into_default, skel_to_dict, transcode_skel_bytes, write_skeleton_data_to_binary
import tempfile


class SpineSkinBakeTest(unittest.TestCase):
    def _sample_multi_skin_skeleton(self):
        return {
            "skeleton": {"hash": "abcd1234", "spine": "4.2.0", "x": 0, "y": 0, "width": 100, "height": 100},
            "bones": [
                {"name": "root"},
                {"name": "extra_prop", "parent": "root", "skin": True},
            ],
            "slots": [
                {"name": "body_slot", "bone": "root", "attachment": "body"},
                {"name": "prop_slot", "bone": "extra_prop", "attachment": "ribbon"},
            ],
            "skins": [
                {
                    "name": "default",
                    "attachments": {
                        "body_slot": {
                            "body": {"type": "region", "path": "body_normal", "width": 64, "height": 64}
                        }
                    },
                },
                {
                    "name": "variant_b",
                    "bones": ["extra_prop"],
                    "attachments": {
                        "body_slot": {
                            "body": {"type": "region", "path": "body_damaged", "width": 64, "height": 64}
                        },
                        "prop_slot": {
                            "ribbon": {
                                "type": "mesh",
                                "uvs": [0, 0, 1, 0, 1, 1, 0, 1],
                                "triangles": [0, 1, 2, 0, 2, 3],
                                "vertices": [0, 0, 10, 0, 10, 10, 0, 10],
                                "hull": 4,
                            }
                        },
                    },
                },
            ],
            "animations": {
                "idle": {
                    "attachments": {
                        "variant_b": {
                            "prop_slot": {
                                "ribbon": {
                                    "deform": [{"time": 0.0}, {"time": 0.5, "vertices": [1.0, 2.0]}]
                                }
                            }
                        }
                    }
                }
            },
        }

    def test_bake_skin_merges_attachments_ungates_bones_and_copies_deform_timelines(self):
        data = self._sample_multi_skin_skeleton()
        changed = bake_skin_into_default(data, "variant_b")
        self.assertTrue(changed)

        default_skin = next(s for s in data["skins"] if s["name"] == "default")
        self.assertEqual("body_damaged", default_skin["attachments"]["body_slot"]["body"]["path"])
        self.assertIn("ribbon", default_skin["attachments"]["prop_slot"])

        extra_bone = next(b for b in data["bones"] if b["name"] == "extra_prop")
        self.assertFalse(extra_bone.get("skin", False))

        default_tl = data["animations"]["idle"]["attachments"]["default"]
        self.assertIn("ribbon", default_tl["prop_slot"])

    def test_binary_skel_roundtrip_bakes_named_skin_into_default(self):
        data = self._sample_multi_skin_skeleton()
        with tempfile.TemporaryDirectory() as tmp:
            skel_path = os.path.join(tmp, "sample.skel")
            write_skeleton_data_to_binary(data, skel_path, target_version="4.2.0")
            with open(skel_path, "rb") as f:
                raw = f.read()

            baked_bytes = transcode_skel_bytes(raw, "4.2.0", bake_skin="variant_b")
            decoded = skel_to_dict(baked_bytes)
            default_skin = next(s for s in decoded["skins"] if s["name"] == "default")
            self.assertEqual("body_damaged", default_skin["attachments"]["body_slot"]["body"]["path"])
            self.assertIn("ribbon", default_skin["attachments"]["prop_slot"])


if __name__ == "__main__":
    unittest.main()
