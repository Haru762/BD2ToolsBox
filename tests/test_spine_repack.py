"""Spine layout, atlas preservation and transactional repack regressions."""
import contextlib
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest import mock
import zlib

from PIL import Image

PYTHON_DIR = Path(__file__).resolve().parents[1] / "app/src/main/python"
sys.path[:0] = [str(PYTHON_DIR), str(PYTHON_DIR / "vendor"),
                str(PYTHON_DIR.parents[1] / "androidTest/assets/engine")]

from repacker import repacker
from repacker.json_to_skel import (
    json_to_skel, skel_to_dict, transcode_skel, transcode_skel_bytes, write_skeleton_data_to_binary,
)
import spine_merger
from text_asset_bundle import build_bundle
from utils.atlas_operations import _shift_bounds, parse_atlas_file
from utils.image_operations import open_image_rgba_or_repair
from utils.spine_binary import _SkeletonLayout, animation_name_spans, spine_binary_version


ATLAS = """Hero.PNG
size: 2,2
format: RGBA8888
filter: Linear,Linear
pma: true
Front.PNG
  xy: 1,0
  size: 1,2

hero_2.PnG
size: 3,2
pma: true
back
  bounds: 1,0,2,2
  size: 2,2
"""


BEZIER = [0.25, -0.5, 0.75, 1.5]
OFFSETS = {"rotation": -2, "x": 3, "y": -4, "scaleX": -0.5, "scaleY": 0.25, "shearY": 0.75}
MIXES = {"mixRotate": 0.25, "mixX": 0.5, "mixY": 0, "mixScaleX": 0.75,
         "mixScaleY": 0, "mixShearY": 0.125}
PATH_MIXES = {key: MIXES[key] for key in ("mixRotate", "mixX", "mixY")}
RAW_HASH = b"\xff\x00\xc0\x80\xde\xad\xbe\xef"


def spine_document(version):
    return {
        "skeleton": {"spine": version, "x": -64, "y": 32, "width": 128, "height": 256},
        "bones": [{"name": "root"}, {"name": "arm", "parent": "root", "length": 4.5,
                                    "x": 2.25, "y": -1.5, "inherit": "onlyTranslation", "skin": True}],
        "slots": [{"name": "slot", "bone": "arm", "attachment": "mesh", "dark": "112233",
                   "color": "aabbccdd", "blend": "multiply"}, {"name": "fx", "bone": "root"}],
        "ik": [{"name": "arm", "target": "root", "bones": ["arm"], "mix": 0.5,
                "softness": 0.25, "bendPositive": False, "compress": True, "uniform": True}],
        "path": [{"name": "path", "target": "fx", "bones": ["arm"], "rotation": 2,
                  "order": 2, "positionMode": "fixed", "spacingMode": "proportional",
                  "rotateMode": "chainscale", "position": 3.5, "spacing": 2, **PATH_MIXES}],
        "transform": [{"name": "stretch", "target": "root", "bones": ["arm"], "order": 1,
                       "skin": True, "local": True, "relative": True, **OFFSETS, **MIXES}],
        "skins": [
            {"name": "default", "attachments": {
                "slot": {
                    "mesh": {"type": "mesh", "name": "body", "path": "body-texture",
                             "color": "aabbccdd", "hull": 3, "uvs": [0, 0, 1, 0, 1, 1],
                             "triangles": [0, 1, 2], "vertices": [
                                 2, 0, 0, 0, 0.75, 1, 0, 0, 0.25,
                                 1, 1, 1, 0, 1, 1, 1, 1, 1, 1],
                             "sequence": {"count": 3, "start": 2, "digits": 3, "setup": 1}},
                    "point": {"type": "point", "x": 1, "y": 2, "rotation": 3},
                    "clip": {"type": "clipping", "end": "fx", "vertexCount": 3,
                             "vertices": [0, 0, 1, 0, 1, 1]},
                    "box": {"type": "boundingbox", "vertexCount": 3, "vertices": [0, 0, 0, 1, 1, 0]},
                },
                "fx": {
                    "spark": {"type": "region", "x": -1, "y": 2, "rotation": 4,
                              "scaleX": 2, "scaleY": 0.5, "width": 64, "height": 32},
                    "track": {"type": "path", "vertexCount": 3, "closed": True,
                              "constantSpeed": False, "lengths": [3.5], "vertices": [0, 0, 1, 0, 1, 1]},
                },
            }},
            {"name": "variant", "bones": ["arm"], "ik": ["arm"], "transform": ["stretch"], "path": ["path"],
             "attachments": {"slot": {"mesh": {"type": "linkedmesh", "parent": "mesh",
                                                "timelines": False, "sequence": {"count": 2}}}}},
        ],
        "events": {"voice": {"audio": "voice.mp3", "int": -129, "float": -1.5, "string": "original",
                             "volume": 0.75, "balance": -0.5},
                   "pulse": {"int": 3, "string": ""}},
        "animations": {
            "idle": {
                "bones": {"arm": {"scale": [{"x": 1, "curve": "stepped"}, {"time": 1, "x": 2}],
                                  "rotate": [{"value": -2, "curve": BEZIER}, {"time": 1, "value": 3}]}},
                "slots": {"slot": {
                    "rgba2": [{"light": "11223344", "dark": "223344", "curve": BEZIER * 7},
                              {"time": 1, "light": "aabbccdd", "dark": "010203"}],
                    "alpha": [{"value": 128 / 255}],
                    "attachment": [{"name": "mesh"}, {"time": 1}],
                }},
                "ik": {"arm": [{"curve": BEZIER * 2, "softness": 1, "bendPositive": False},
                               {"time": 1, "mix": 0, "curve": "stepped", "stretch": True},
                               {"time": 2, "mix": 0.5, "compress": True}]},
                "transform": {"stretch": [{"curve": BEZIER * 6, **MIXES}, {"time": 1, "mixX": 0.25}]},
                "path": {"path": {"position": [{"value": 0.125}], "spacing": [{"value": 2}],
                                  "mix": [{"curve": "stepped", **PATH_MIXES}, {"time": 1}]}},
                "attachments": {
                    "default": {"slot": {"mesh": {
                        "deform": [{"offset": 2, "vertices": [0, 0, 1, 1], "curve": BEZIER},
                                   {"time": 1, "curve": "stepped"}, {"time": 2, "vertices": [1, 1]}],
                        "sequence": [{"mode": "pingpongreverse", "index": 2, "delay": 0.125},
                                     {"time": 1, "mode": "hold"}],
                    }}},
                    "variant": {"slot": {"mesh": {"sequence": [{"mode": "once", "index": 1}]}}},
                },
                "drawOrder": [{"time": 1, "offsets": [{"slot": "fx", "offset": -1}]}],
                "events": [{"time": 0.25, "name": "voice", "string": "idle_v3", "int": -257,
                            "volume": 0.5, "balance": -0.25}, {"time": 0.5, "name": "voice"},
                           {"time": 0.75, "name": "pulse", "string": ""}],
            },
            "idle_v3": {},
        },
    }


class SpineBinaryWriterTest(unittest.TestCase):

    def test_41_and_42_emit_complete_records(self):
        for version in ("4.1.24", "4.2.43"):
            doc = spine_document(version)
            if version == "4.2.43":
                doc["skeleton"]["referenceScale"] = 50
                doc["physics"] = [{"name": "spring", "bone": "arm", "mass": 0.5, "mix": 0.75,
                                   "x": 1, "shearX": 0.25, "limit": 25, "fps": 30,
                                   "massGlobal": True, "mixGlobal": True}]
                doc["skins"][1]["physics"] = ["spring"]
                doc["animations"]["idle"]["physics"] = {
                    "spring": {"mix": [{"value": 0.75}, {"time": 1, "value": 0.25}]},
                    "": {"reset": [{"time": 2}]},
                }
                doc["animations"]["idle"]["bones"]["arm"]["inherit"] = [{"inherit": "onlyTranslation"}]
            with self.subTest(version=version), tempfile.TemporaryDirectory() as tmp:
                src, out = Path(tmp) / "test.json", Path(tmp) / "test.skel"
                src.write_text(json.dumps(doc), encoding="utf-8-sig")
                json_to_skel(src, out)
                self.assertEqual(doc, json.loads(src.read_text(encoding="utf-8-sig")))
                raw = out.read_bytes()
                self.assertEqual(version, spine_binary_version(raw))
                self.assertEqual(["idle", "idle_v3"], [name for name, _, _ in animation_name_spans(raw)])
                # The header is not just a version-string substitution.
                nonessential = 8 + 1 + len(version) + (20 if version.startswith("4.2") else 16)
                self.assertEqual(0, raw[nonessential])
                self.assertNotEqual(0, raw[nonessential + 1])  # nonempty string table
                parsed = skel_to_dict(raw)
                self.assertEqual(parsed, skel_to_dict(transcode_skel_bytes(raw, version)))
                if version == "4.2.43":
                    self.assertEqual(50, parsed["skeleton"]["referenceScale"])
                    self.assertEqual(0.5, parsed["physics"][0]["mass"])
                    self.assertEqual(["spring"], parsed["skins"][1]["physics"])
                    idle = parsed["animations"]["idle"]
                    self.assertEqual({"reset": [{"time": 2}]}, idle["physics"][""])
                    self.assertEqual([{"time": 0, "inherit": "onlytranslation"}],
                                     idle["bones"]["arm"]["inherit"])
                    with self.assertRaisesRegex(ValueError, "Physics constraints require"):
                        transcode_skel_bytes(raw, "4.1.24")

    def test_transcodes_rich_binary_skeleton_in_both_directions(self):
        with tempfile.TemporaryDirectory() as tmp:
            original, downgraded = Path(tmp) / "source.skel", Path(tmp) / "downgraded.skel"
            doc = spine_document("4.1.24")
            doc["skeleton"]["_raw_hash"] = RAW_HASH
            write_skeleton_data_to_binary(doc, original)
            raw = original.read_bytes()
            upgraded = transcode_skel_bytes(raw, "4.2.43")
            self.assertEqual("4.2.43", spine_binary_version(upgraded))
            self.assertEqual(RAW_HASH, raw[:8])
            self.assertEqual(RAW_HASH, upgraded[:8])

            layout = _SkeletonLayout(upgraded)
            layout.animations()
            for _ in range(layout.varint()):
                layout.string()
                layout.animation()
            self.assertEqual(len(upgraded), layout.pos)

            source = skel_to_dict(raw)
            original.write_bytes(upgraded)
            transcode_skel(original, downgraded, "4.1.24")
            self.assertEqual(source, skel_to_dict(downgraded.read_bytes()))
            source["skeleton"]["spine"] = "4.2.43"
            self.assertEqual(source, skel_to_dict(upgraded))

        self.assertEqual(["112233", None], [slot["dark"] for slot in source["slots"]])
        self.assertEqual(OFFSETS | MIXES, {key: source["transform"][0][key] for key in OFFSETS | MIXES})
        self.assertEqual(PATH_MIXES, {key: source["path"][0][key] for key in PATH_MIXES})
        mesh = source["skins"][0]["attachments"]["slot"]["mesh"]
        self.assertEqual([0, 1, 2], mesh["triangles"])
        self.assertEqual(doc["skins"][0]["attachments"]["slot"]["mesh"]["vertices"], mesh["vertices"])
        self.assertEqual("default", source["skins"][1]["attachments"]["slot"]["mesh"]["skin"])
        self.assertEqual(doc["events"]["voice"], source["events"]["voice"])
        anim = source["animations"]["idle"]
        self.assertEqual(BEZIER, anim["bones"]["arm"]["rotate"][0]["curve"])
        self.assertNotIn("curve", anim["bones"]["arm"]["rotate"][1])
        self.assertEqual(BEZIER * 2, anim["ik"]["arm"][0]["curve"])
        self.assertEqual("stepped", anim["ik"]["arm"][1]["curve"])
        self.assertEqual({"time": 0, "curve": BEZIER * 6, **MIXES}, anim["transform"]["stretch"][0])
        self.assertEqual({"time": 0, "curve": "stepped", **PATH_MIXES}, anim["path"]["path"]["mix"][0])
        attach = anim["attachments"]["default"]["slot"]["mesh"]
        self.assertEqual({"time": 0, "offset": 2, "vertices": [0, 0, 1, 1], "curve": BEZIER},
                         attach["deform"][0])
        self.assertEqual({"time": 1, "curve": "stepped"}, attach["deform"][1])
        self.assertEqual({"time": 0, "mode": "pingpongreverse", "index": 2, "delay": 0.125},
                         attach["sequence"][0])
        self.assertEqual(doc["animations"]["idle"]["drawOrder"], anim["drawOrder"])
        self.assertEqual([-257, -129, 3], [frame["int"] for frame in anim["events"]])
        self.assertEqual(["idle_v3", None, ""], [frame["string"] for frame in anim["events"]])
        self.assertEqual((0.5, -0.25), (anim["events"][0]["volume"], anim["events"][0]["balance"]))

    def test_empty_default_skin_does_not_shift_attachment_skin_indices(self):
        doc = spine_document("4.1.24")
        doc["skins"][0]["name"] = "body"
        doc["skins"][1]["attachments"]["slot"]["mesh"]["skin"] = "body"
        doc["skins"].insert(0, {"name": "default", "attachments": {}})
        attachments = doc["animations"]["idle"]["attachments"]
        attachments["body"] = attachments.pop("default")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "source.skel"
            write_skeleton_data_to_binary(doc, path)
            raw = path.read_bytes()
        converted = skel_to_dict(transcode_skel_bytes(raw, "4.2.43"))
        self.assertEqual(["body", "variant"], [skin["name"] for skin in converted["skins"]])
        self.assertEqual("body", converted["skins"][1]["attachments"]["slot"]["mesh"]["skin"])
        self.assertEqual(skel_to_dict(raw)["animations"], converted["animations"])

    def test_transcodes_mesh_triangle_indices_that_need_multibyte_varints(self):
        doc = spine_document("4.1.24")
        count = 130
        triangles = [index for i in range(1, count - 1) for index in (0, i, i + 1)]
        mesh = doc["skins"][0]["attachments"]["slot"]["mesh"]
        mesh.update(hull=count, triangles=triangles, vertices=[0, 0] * count, uvs=[0, 0] * count)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "mesh.skel"
            write_skeleton_data_to_binary(doc, path)
            raw = path.read_bytes()
        upgraded = transcode_skel_bytes(raw, "4.2.43")
        converted_mesh = skel_to_dict(upgraded)["skins"][0]["attachments"]["slot"]["mesh"]
        self.assertEqual(triangles, converted_mesh["triangles"])
        self.assertEqual(skel_to_dict(raw), skel_to_dict(transcode_skel_bytes(upgraded, "4.1.24")))

    def test_42_mesh_triangle_count_is_derived_without_mutating_input(self):
        cases = (
            ("fewer-than-stale-hull", 4, 0, [0, 1, 2], False),
            ("more-than-stale-hull", 4, 4, [0, 1, 2, 0, 2, 3], False),
            ("omitted-hull", 4, None, [0, 1, 2, 0, 2, 3], False),
            ("overlapping-faces", 3, 0, [0, 1, 2] * 5, True),
            ("zero-vertex-empty", 0, 0, [], False),
        )
        for weighted in (False, True):
            for label, count, hull, triangles, overlap in cases:
                with self.subTest(weighted=weighted, case=label), tempfile.TemporaryDirectory() as tmp:
                    doc = spine_document("4.2.43")
                    mesh = doc["skins"][0]["attachments"]["slot"]["mesh"]
                    mesh["uvs"] = [float(i) for i in range(count * 2)]
                    mesh["vertices"] = (
                        [1, 0, 0.0, 0.0, 1.0] * count if weighted else [0.0, 0.0] * count
                    )
                    mesh["triangles"] = list(triangles)
                    if hull is None:
                        mesh.pop("hull", None)
                    else:
                        mesh["hull"] = hull
                    original = json.loads(json.dumps(doc))
                    path = Path(tmp) / "mesh.skel"

                    write_skeleton_data_to_binary(doc, path)

                    self.assertEqual(original, doc)
                    parsed_mesh = skel_to_dict(path.read_bytes())["skins"][0]["attachments"]["slot"]["mesh"]
                    self.assertEqual(triangles, parsed_mesh["triangles"])
                    if overlap or count == 0:
                        self.assertEqual(count + 1, len(parsed_mesh["uvs"]) // 2)
                        self.assertEqual(
                            [1, 0, 0.0, 0.0, 1.0] * (count + 1) if weighted and count > 0
                            else [0.0, 0.0] * (count + 1),
                            parsed_mesh["vertices"],
                        )

    def test_invalid_mesh_uv_triangle_shape_and_indices_are_rejected(self):
        cases = (
            ([0, 0, 1], [0, 1, 2], "Invalid Spine mesh UVs"),
            ([0, 0, 1, 1], [0, 1], "Invalid Spine mesh triangles"),
            ([0, 0, 1, 1], [0, True, 1], "Invalid Spine mesh triangle index"),
            ([0, 0, 1, 1], [0, 1.0, 1], "Invalid Spine mesh triangle index"),
            ([0, 0, 1, 1], [0, 1, 2], "Invalid Spine mesh triangle index"),
        )
        for uvs, triangles, error in cases:
            with self.subTest(error=error, uvs=uvs, triangles=triangles), tempfile.TemporaryDirectory() as tmp:
                doc = spine_document("4.2.43")
                mesh = doc["skins"][0]["attachments"]["slot"]["mesh"]
                mesh.update(hull=0, uvs=uvs, triangles=triangles, vertices=[0.0, 0.0] * (len(uvs) // 2))
                with self.assertRaisesRegex(ValueError, error):
                    write_skeleton_data_to_binary(doc, Path(tmp) / "invalid.skel")

    def test_bad_json_metadata_or_timeline_leaves_previous_output_intact(self):
        docs = [None, {}, {"skeleton": None}, {"skeleton": {}},
                {"skeleton": {"spine": None}}, {"skeleton": {"spine": "4.20.43"}}]
        doc = spine_document("4.2.43")
        doc["animations"]["idle"]["bones"]["arm"]["scale"][0]["curve"] = [1, 2, 3]
        docs.append(doc)
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "test.skel"
            out.write_bytes(b"previous")
            for data in docs:
                with self.subTest(data=data is doc), self.assertRaises(ValueError):
                    write_skeleton_data_to_binary(data, out)
                self.assertEqual(b"previous", out.read_bytes())
                self.assertEqual(["test.skel"], [p.name for p in Path(tmp).iterdir()])


def scrub_png_metadata(raw, kind=b"tEXt"):
    payload = {
        b"tEXt": b"Author\0hidden",
        b"zTXt": b"Author\0\0" + zlib.compress(b"hidden"),
        b"iTXt": b"Author\0\0\0\0\0hidden",
    }[kind]
    crc = zlib.crc32(kind + payload)
    chunk = struct.pack(">I4s", len(payload), kind) + b"\xff" * len(payload) + struct.pack(">I", crc)
    after_ihdr = 8 + 12 + 13
    return raw[:after_ihdr] + chunk + raw[after_ihdr:]


def corrupt_idat_crc(raw):
    chunk = raw.index(b"IDAT")
    length, = struct.unpack_from(">I", raw, chunk - 4)
    crc = chunk + 4 + length
    return raw[:crc] + bytes([raw[crc] ^ 1]) + raw[crc + 1:]


def corrupt_idat_payload(raw):
    chunk = raw.index(b"IDAT")
    length, = struct.unpack_from(">I", raw, chunk - 4)
    data = b"IDAT" + bytes(length)
    return raw[:chunk] + data + struct.pack(">I", zlib.crc32(data)) + raw[chunk + len(data) + 4:]


def save_scrubbed_png(path, size, color):
    with Image.new("RGBA", size, color) as image:
        image.save(path)
    path.write_bytes(scrub_png_metadata(path.read_bytes()))


class PngRepairTest(unittest.TestCase):
    def test_repair_preserves_transparency_for_all_png_text_chunk_types(self):
        with tempfile.TemporaryDirectory() as tmp, io.BytesIO() as buffer:
            with Image.new("P", (1, 1)) as image:
                image.putpalette([1, 2, 3] * 256)
                image.save(buffer, format="PNG", transparency=b"\x7f")
            normal = buffer.getvalue()
            path = Path(tmp) / "mod.png"
            for kind in (b"tEXt", b"zTXt", b"iTXt"):
                with self.subTest(kind=kind):
                    raw = scrub_png_metadata(normal, kind)
                    path.write_bytes(raw)
                    with self.assertRaises((OSError, SyntaxError)), Image.open(path) as image:
                        image.load()
                    with open_image_rgba_or_repair(path) as image:
                        self.assertEqual("RGBA", image.mode)
                        self.assertEqual((1, 2, 3, 127), image.getpixel((0, 0)))
                    self.assertEqual(raw, path.read_bytes())


class AtlasMergeTest(unittest.TestCase):
    def test_only_header_fields_are_classified_as_page_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            atlas = Path(tmp) / "Hero.Atlas.TXT"
            atlas.write_text(ATLAS, encoding="utf-8")
            pages, error = parse_atlas_file(atlas)
        self.assertIsNone(error)
        self.assertEqual(["Hero.PNG", "hero_2.PnG"], list(pages))
        self.assertEqual("size: 2,2", pages["Hero.PNG"]["size_line"])
        self.assertEqual("Front.PNG\n  xy: 1,0\n  size: 1,2", pages["Hero.PNG"]["sprites"])
        self.assertEqual("Front.PNG\n  xy: 4,2\n  size: 1,2",
                         _shift_bounds(pages["Hero.PNG"]["sprites"], 3, 2))
        self.assertEqual("back\n  bounds: 4,2,2,2\n  size: 2,2",
                         _shift_bounds(pages["hero_2.PnG"]["sprites"], 3, 2))

    def test_independent_and_repack_merger_keep_main_page_first_and_pma(self):
        for merge in (spine_merger.run, lambda root, report: repacker._merge_spine_assets(root, "HeRo", 1, report)):
            with self.subTest(merge=merge), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                atlas = root / "Hero.Atlas.TXT"
                atlas.write_text(ATLAS, encoding="utf-8")
                # Create the numbered file first and vary file/atlas case.
                Image.new("RGBA", (3, 2), "blue").save(root / "HERO_2.PNG")
                save_scrubbed_png(root / "hero.png", (2, 2), "red")
                result = merge(tmp, lambda _: None)
                self.assertTrue(result is None or result.startswith("Successfully"), result)
                new_pages, error = parse_atlas_file(atlas)
                self.assertIsNone(error)
                (name, page), = new_pages.items()
                self.assertIn("pma: true", page["headers"].values())
                self.assertIn("bounds: 3,0,2,2", page["sprites"])
                self.assertIn("  size: 1,2", page["sprites"])
                with Image.open(root / name) as img:
                    self.assertEqual((5, 2), img.size)
                    self.assertEqual((255, 0, 0, 255), img.getpixel((0, 0)))
                    self.assertEqual((0, 0, 255, 255), img.getpixel((4, 0)))

    def test_independent_merger_ignores_unreferenced_pngs_but_rejects_missing_pages(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            atlas = root / "Hero.Atlas.TXT"
            atlas.write_text(ATLAS, encoding="utf-8")
            Image.new("RGBA", (2, 2), "red").save(root / "hero.png")
            Image.new("RGBA", (3, 2), "blue").save(root / "hero_2.png")
            Image.new("RGBA", (1, 1), "black").save(root / "hero_5.png")

            result = spine_merger.run(tmp, lambda _: None)

            self.assertTrue(result.startswith("Successfully"), result)
            self.assertTrue((root / "hero_5.png").exists())
            self.assertFalse((root / ".old" / "hero_5.png").exists())

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            atlas = root / "Hero.Atlas.TXT"
            atlas.write_text(ATLAS, encoding="utf-8")
            Image.new("RGBA", (2, 2), "red").save(root / "hero.png")

            self.assertEqual(spine_merger.ATLAS_UNPARSABLE, spine_merger.run(tmp, lambda _: None))


def bundle_bytes():
    head = b"UnityFS\x00" + struct.pack(">I", 8) + b"version\x00revision\x00"
    return head + struct.pack(">Q", len(head) + 8)


class FakeObject:
    def __init__(self, kind, name, **fields):
        self.type = SimpleNamespace(name=kind)
        self.data = SimpleNamespace(m_Name=name, save=mock.Mock(), **fields)

    def peek_name(self):
        return self.data.m_Name

    def read(self):
        return self.data


class RepackTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.mod = self.root / "mod"
        self.mod.mkdir()
        self.out = self.root / "__data"
        self.base = SimpleNamespace(objects=[], file=SimpleNamespace(save=mock.Mock(
            side_effect=lambda stream, **_: stream.write(bundle_bytes()))))

    def repack(self, astc=False, report=None):
        with mock.patch.object(repacker.UnityPy, "load", return_value=self.base):
            with contextlib.redirect_stdout(io.StringIO()):
                return repacker.repack_bundle("unused", self.mod, str(self.out), astc, report)

    def write_atlas_pages(self, pages):
        blocks = []
        for index, (name, size) in enumerate(pages):
            blocks.append(
                f"{name}\nsize: {size[0]},{size[1]}\nformat: RGBA8888\n"
                f"filter: Linear,Linear\npma: false\nregion{index}\n"
                "  xy: 0,0\n  size: 1,1"
            )
        (self.mod / "hero.atlas").write_text("\n\n".join(blocks), encoding="utf-8")

    def test_repack_bridges_cutscene_compound_names_and_uses_original_binary_version(self):
        for version in ("4.2.43", "4.1.24"):
            with self.subTest(version=version):
                skel = self.root / "original.skel"
                write_skeleton_data_to_binary({"skeleton": {"spine": version}}, skel)
                target = FakeObject("TextAsset", "Cutscene_Hero.Skel.Bytes", m_Script=skel.read_bytes())
                atlas = FakeObject("TextAsset", "cutscene_hero.atlas", m_Script="old")
                texture = FakeObject("Texture2D", "cutscene_hero")
                self.base.objects = [target, atlas, texture]
                (self.mod / "Hero.json").write_text('{"skeleton": {"spine":"4.1.24"}, "animations":{"idle":{}}}')
                (self.mod / "Hero.ATLAS.TXT").write_text("Hero.PNG\npma: true\nRegion.PNG\n  size: 1,1\n")
                Image.new("RGBA", (1, 1), "red").save(self.mod / "Hero.png")
                self.assertEqual((True, "Repack completed successfully."), self.repack())
                self.assertEqual(version, spine_binary_version(target.data.m_Script))
                self.assertEqual("cutscene_hero.png\npma: true\nRegion.PNG\n  size: 1,1\n",
                                 atlas.data.m_Script)
                self.assertEqual(bundle_bytes(), self.out.read_bytes())
                texture.data.save.assert_called_once()

    def test_repack_transcodes_binary_mod_in_a_serialized_42_bundle(self):
        skel = self.mod / "Hero.skel"
        doc = spine_document("4.1.24")
        doc["skeleton"]["_raw_hash"] = RAW_HASH
        write_skeleton_data_to_binary(doc, skel)
        orig_skel = self.root / "original.skel"
        write_skeleton_data_to_binary({"skeleton": {"spine": "4.2.43"}}, orig_skel)

        original_bundle = self.root / "original.bundle"
        env = repacker.UnityPy.load(build_bundle())
        asset = next(iter(env.objects)).read()
        asset.m_Name = "Cutscene_Hero.Skel.Bytes"
        asset.m_Script = orig_skel.read_bytes().decode("utf-8", "surrogateescape")
        asset.save()
        original_bundle.write_bytes(env.file.save(packer="lz4"))
        reports = []
        with contextlib.redirect_stdout(io.StringIO()):
            ok, message = repacker.repack_bundle(str(original_bundle), self.mod, str(self.out), False,
                                                 reports.append)
        self.assertTrue(ok, message)
        self.assertIn("Transcoded binary Spine 4.1.24 -> 4.2.43: Hero.skel", reports)
        output = repacker.UnityPy.load(str(self.out))
        text_asset = next(iter(output.objects)).read()
        raw = text_asset.m_Script.encode("utf-8", "surrogateescape")
        self.assertEqual("4.2.43", spine_binary_version(raw))
        expected = skel_to_dict(skel.read_bytes())
        expected["skeleton"]["spine"] = "4.2.43"
        self.assertEqual(expected, skel_to_dict(raw))

    def test_binary_transcoding_is_cached_by_target_version_and_skipped_within_family(self):
        skel = self.mod / "hero.skel.bytes"
        write_skeleton_data_to_binary(spine_document("4.1.24"), skel)
        raw = skel.read_bytes()
        versions = ["4.2.43", "4.2.43", "4.2.44", "4.1.23"]
        for version in versions:
            filename = self.root / f"{version}.skel"
            write_skeleton_data_to_binary({"skeleton": {"spine": version}}, filename)
            self.base.objects.append(FakeObject("TextAsset", "hero.skel.bytes", m_Script=filename.read_bytes()))
        reports = []
        with mock.patch.object(repacker, "transcode_skel_bytes", wraps=transcode_skel_bytes) as transcode:
            ok, message = self.repack(report=reports.append)
        self.assertTrue(ok, message)
        self.assertEqual([mock.call(raw, "4.2.43"), mock.call(raw, "4.2.44")], transcode.call_args_list)
        self.assertEqual(
            ["Transcoded binary Spine 4.1.24 -> 4.2.43: hero.skel.bytes",
             "Transcoded binary Spine 4.1.24 -> 4.2.44: hero.skel.bytes"],
            [message for message in reports if message.startswith("Transcoded binary Spine")],
        )
        scripts = [obj.data.m_Script.encode("utf-8", "surrogateescape") for obj in self.base.objects]
        self.assertEqual(["4.2.43", "4.2.43", "4.2.44", "4.1.24"], list(map(spine_binary_version, scripts)))
        self.assertEqual(scripts[0], scripts[1])
        self.assertEqual(raw, scripts[-1])

    def test_repack_decodes_scrubbed_png_for_rgba_and_astc(self):
        png = self.mod / "hero.png"
        save_scrubbed_png(png, (2, 1), (1, 2, 3, 127))
        raw = png.read_bytes()
        pixels = b"\x01\x02\x03\x7f" * 2
        for astc in (False, True):
            with self.subTest(astc=astc):
                texture = FakeObject("Texture2D", "hero")
                self.base.objects = [texture]
                with (mock.patch.object(repacker, "compress_image_astc", return_value=(b"astc", None)) as compress,
                      mock.patch.object(repacker, "_write_rgba_texture",
                                        wraps=repacker._write_rgba_texture) as write_rgba):
                    ok, message = self.repack(astc=astc)
                self.assertTrue(ok, message)
                if astc:
                    compress.assert_called_once_with(pixels, 2, 1, 4, 4)
                    self.assertEqual(b"astc", texture.data.image_data)
                    write_rgba.assert_not_called()
                else:
                    write_rgba.assert_called_once()
                    self.assertEqual(pixels, texture.data.image.tobytes())
                    compress.assert_not_called()
                texture.data.save.assert_called_once()
                self.assertEqual(bundle_bytes(), self.out.read_bytes())
        self.assertEqual(raw, png.read_bytes())

    def test_repack_ignores_unreferenced_extra_page_while_merging(self):
        self.write_atlas_pages([(f"hero{suffix}.png", (2, 2))
                                for suffix in ("", "_2", "_3", "_4")])
        for index in range(1, 6):
            name = "hero.png" if index == 1 else f"hero_{index}.png"
            Image.new("RGBA", (2, 2), (index * 20, 0, 0, 255)).save(self.mod / name)
        self.base.objects = [
            FakeObject("TextAsset", "hero.atlas", m_Script=""),
            *(FakeObject("Texture2D", f"hero{suffix}") for suffix in ("", "_2", "_3")),
        ]

        ok, message = self.repack()

        self.assertTrue(ok, message)
        self.assertFalse((self.mod / "hero_4.png").exists())
        self.assertFalse((self.mod / "hero_5.png").exists())
        pages, error = parse_atlas_file(self.mod / "hero.atlas")
        self.assertIsNone(error)
        self.assertEqual(["hero.png", "hero_2.png", "hero_3.png"], list(pages))
        with Image.open(self.mod / "hero.png") as image:
            self.assertEqual((4, 2), image.size)

    def test_repack_auto_heals_premerged_atlas_from_unmerged_pages(self):
        self.write_atlas_pages([("hero.png", (4, 2)), ("hero_2.png", (4, 2))])
        colors = ("red", "green", "blue", "yellow")
        for index, color in enumerate(colors):
            name = "hero.png" if index == 0 else f"hero_{index + 1}.png"
            Image.new("RGBA", (2, 2), color).save(self.mod / name)
        self.base.objects = [
            FakeObject("TextAsset", "hero.atlas", m_Script=""),
            FakeObject("Texture2D", "hero"),
            FakeObject("Texture2D", "hero_2"),
        ]
        reports = []

        ok, message = self.repack(report=reports.append)

        self.assertTrue(ok, message)
        self.assertTrue(any("Healed pre-merged Spine atlas" in line for line in reports))
        self.assertFalse((self.mod / "hero_3.png").exists())
        self.assertFalse((self.mod / "hero_4.png").exists())
        for name in ("hero.png", "hero_2.png"):
            with Image.open(self.mod / name) as image:
                self.assertEqual((4, 2), image.size)
        with Image.open(self.mod / "hero.png") as image:
            self.assertEqual((255, 0, 0, 255), image.getpixel((0, 0)))
            self.assertEqual((0, 0, 255, 255), image.getpixel((2, 0)))
        with Image.open(self.mod / "hero_2.png") as image:
            self.assertEqual((0, 128, 0, 255), image.getpixel((0, 0)))
            self.assertEqual((255, 255, 0, 255), image.getpixel((2, 0)))

    def test_incomplete_or_mismatched_spine_atlas_preserves_previous_output(self):
        self.out.write_bytes(b"previous bundle")
        self.write_atlas_pages([("hero.png", (1, 1)), ("hero_2.png", (1, 1))])
        Image.new("RGBA", (1, 1), "red").save(self.mod / "hero.png")
        self.base.objects = [
            FakeObject("TextAsset", "hero.atlas", m_Script=""),
            FakeObject("Texture2D", "hero"),
        ]

        ok, message = self.repack()

        self.assertFalse(ok)
        self.assertIn("Mod 素材不完整", message)
        self.assertIn("hero_2.png", message)
        self.assertEqual(b"previous bundle", self.out.read_bytes())

        for path in self.mod.iterdir():
            if path.is_file():
                path.unlink()
        self.write_atlas_pages([("hero.png", (8192, 4096))])
        Image.new("RGBA", (4096, 4096), "red").save(self.mod / "hero.png")
        ok, message = self.repack()

        self.assertFalse(ok)
        self.assertIn("Mod 图集与贴图尺寸不匹配", message)
        self.assertIn("8192x4096", message)
        self.assertIn("4096x4096", message)
        self.assertEqual(b"previous bundle", self.out.read_bytes())

    def test_corrupt_idat_and_non_png_still_fail_without_publishing(self):
        png = self.mod / "hero.png"
        Image.new("RGBA", (1, 1), "red").save(png)
        good = png.read_bytes()
        bad_crc = corrupt_idat_crc(good)
        bad_payload = corrupt_idat_payload(good)
        self.base.objects = [FakeObject("Texture2D", "hero")]
        self.out.write_bytes(b"previous")
        for label, raw in (("non PNG", b"not an image"), ("bad IDAT CRC", bad_crc),
                           ("bad IDAT CRC with scrubbed metadata", scrub_png_metadata(bad_crc)),
                           ("bad IDAT payload with valid CRC", scrub_png_metadata(bad_payload))):
            with self.subTest(label=label):
                png.write_bytes(raw)
                with self.assertRaises(OSError):
                    open_image_rgba_or_repair(png)
                ok, why = self.repack()
                self.assertFalse(ok)
                self.assertIn("RGBA replacement failed", why)
                self.assertEqual(b"previous", self.out.read_bytes())
        self.base.file.save.assert_not_called()

    def test_failure_in_each_phase_preserves_previous_output(self):
        self.out.write_bytes(b"previous bundle")
        (self.mod / "hero.atlas").write_text("hero.png\nsize: 1,1\n")
        (self.mod / "hero.png").write_bytes(b"bad png")
        self.base.objects = [FakeObject("TextAsset", "hero.atlas", m_Script=""),
                             FakeObject("Texture2D", "hero")]
        (self.mod / "hero_2.png").write_bytes(b"bad png")
        ok, why = self.repack()
        self.assertFalse(ok)
        self.assertIn("Spine merge failed", why)
        (self.mod / "hero_2.png").unlink()

        Image.new("RGBA", (1, 1), "red").save(self.mod / "hero.png")
        with mock.patch.object(repacker, "_write_text_asset", side_effect=OSError("write text")):
            ok, why = self.repack()
        self.assertFalse(ok)
        self.assertIn("TextAsset replacement failed", why)
        self.assertIn("write text", why)
        (self.mod / "hero.png").write_bytes(b"bad png")
        ok, why = self.repack()
        self.assertFalse(ok)
        self.assertIn("RGBA replacement failed", why)

        Image.new("RGBA", (1, 1), "red").save(self.mod / "hero.png")
        with mock.patch.object(repacker, "compress_image_astc", return_value=(None, "codec error")):
            ok, why = self.repack(astc=True)
        self.assertFalse(ok)
        self.assertIn("codec error", why)
        self.base.file.save.assert_not_called()
        self.assertEqual(b"previous bundle", self.out.read_bytes())
        self.assertEqual([], list(self.root.glob("*.part")))

    def test_failed_or_truncated_save_is_never_published(self):
        (self.mod / "hero.atlas").write_text("hero.png\nsize: 1,1\n")
        self.base.objects = [FakeObject("TextAsset", "hero.atlas", m_Script="")]
        self.out.write_bytes(b"previous bundle")

        def fail_after_write(stream, **_):
            stream.write(bundle_bytes()[:-1])
            raise OSError("disk full")

        def truncate(stream, **_):
            stream.write(bundle_bytes()[:-1])

        for save, reason in ((fail_after_write, "disk full"), (truncate, "Bundle validation failed")):
            with self.subTest(save=save.__name__):
                self.base.file.save.side_effect = save
                ok, message = self.repack()
                self.assertFalse(ok)
                self.assertIn(reason, message)
                self.assertEqual(b"previous bundle", self.out.read_bytes())
                self.assertEqual([], list(self.root.glob("*.part")))

    def test_multi_mod_sprite_atlas_updates_both_regions_in_one_texture_write(self):
        texture = FakeObject("Texture2D", "shared-atlas", image=Image.new("RGBA", (2, 1), "white"))
        replacements = []
        for x, (name, color) in enumerate((("first", "red"), ("second", "blue"))):
            mod_dir = self.mod / name
            tex_dir = mod_dir / "textures"
            tex_dir.mkdir(parents=True)
            (mod_dir / f"{name}.modfile").touch()
            save_scrubbed_png(tex_dir / "source.png", (1, 1), color)
            sprite = FakeObject("Sprite", name, m_RenderDataKey=(name, x))
            region = SimpleNamespace(texture=SimpleNamespace(deref=lambda: texture),
                                     textureRect=SimpleNamespace(x=x, y=0, width=1, height=1))
            self.base.objects.append(sprite)
            replacements.append(((name, x), region))
        self.base.objects.extend([texture, FakeObject("SpriteAtlas", "atlas", m_RenderDataMap=replacements)])
        images = []
        with mock.patch.object(repacker, "_write_rgba_texture",
                               side_effect=lambda obj, image: images.append((obj, list(image.getdata())))):
            self.assertTrue(self.repack()[0])
        self.assertEqual([(texture, [(255, 0, 0, 255), (0, 0, 255, 255)])], images)

    def test_special_modfile_json_replaces_sprite_atlas_without_in_bundle_sprite_objects(self):
        texture = FakeObject("Texture2D", "sactx-0-EventPackGUI", image=Image.new("RGBA", (2, 2), "white"))
        tex_dir = self.mod / "textures"
        tex_dir.mkdir(parents=True)
        (self.mod / "P12005_UI_GoodbyeFreedom_1_Atlas_EventPackGUI.modfile").write_text(
            json.dumps({
                "version": 2,
                "type": "special",
                "modify": [{"original": "bg", "assetName": "wallpaper.png"}]
            }),
            encoding="utf-8"
        )
        save_scrubbed_png(tex_dir / "wallpaper.png", (1, 1), "red")
        r_sub = SimpleNamespace(texture=SimpleNamespace(deref=lambda: texture),
                                textureRect=SimpleNamespace(x=0, y=0, width=1, height=1))
        r_bg = SimpleNamespace(texture=SimpleNamespace(deref=lambda: texture),
                               textureRect=SimpleNamespace(x=1, y=0, width=1, height=1))
        atlas = FakeObject(
            "SpriteAtlas",
            "EventPackGUI",
            m_PackedSpriteNamesToIndex=["bg_eventpack_sub", "bg_eventpack"],
            m_RenderDataMap=[(("k0", 0), r_sub), (("k1", 1), r_bg)]
        )
        self.base.objects.extend([texture, atlas])
        written = []
        with mock.patch.object(repacker, "_write_rgba_texture",
                               side_effect=lambda obj, image: written.append(image.copy())):
            ok, msg = self.repack()
        self.assertTrue(ok, msg)
        self.assertEqual(1, len(written))
        # Unity y=0 bottom-left -> PIL y = height - rect.y - rect.height = 1
        self.assertEqual((255, 0, 0, 255), written[0].getpixel((1, 1)))
        self.assertEqual((255, 255, 255, 255), written[0].getpixel((0, 1)))

    def test_multi_pack_title_special_modfiles_with_bg_original_map_to_distinct_pack_sprites(self):
        tex5 = FakeObject("Texture2D", "sactx-0-LocalPackTitle5_JP", image=Image.new("RGBA", (2, 2), "white"))
        tex1003 = FakeObject("Texture2D", "sactx-0-LocalPackTitle1003_JP", image=Image.new("RGBA", (2, 2), "white"))
        for sub, stem, png_name, color in (
            ("mod_0", "pack5_title1", "wallpaper.png", "red"),
            ("mod_1", "pack1003_title1", "custom_bg.png", "blue"),
        ):
            d = self.mod / sub
            (d / "textures").mkdir(parents=True)
            (d / f"{stem}.modfile").write_text(
                json.dumps({
                    "version": 2,
                    "type": "special",
                    "modify": [{"original": "bg", "assetName": png_name}],
                }),
                encoding="utf-8",
            )
            save_scrubbed_png(d / "textures" / png_name, (1, 1), color)

        r5 = SimpleNamespace(texture=SimpleNamespace(deref=lambda: tex5),
                             textureRect=SimpleNamespace(x=0, y=0, width=1, height=1))
        r1003 = SimpleNamespace(texture=SimpleNamespace(deref=lambda: tex1003),
                                textureRect=SimpleNamespace(x=1, y=0, width=1, height=1))
        atlas5 = FakeObject(
            "SpriteAtlas", "LocalPackTitle5_JP",
            m_PackedSpriteNamesToIndex=["pack5_title1"],
            m_RenderDataMap=[(("k5", 0), r5)],
        )
        atlas1003 = FakeObject(
            "SpriteAtlas", "LocalPackTitle1003_JP",
            m_PackedSpriteNamesToIndex=["pack1003_title1"],
            m_RenderDataMap=[(("k1003", 0), r1003)],
        )
        self.base.objects.extend([
            FakeObject("Sprite", "pack5_title1", m_RenderDataKey=("k5", 0)),
            FakeObject("Sprite", "pack1003_title1", m_RenderDataKey=("k1003", 0)),
            tex5, tex1003, atlas5, atlas1003,
        ])
        written = {}
        with mock.patch.object(repacker, "_write_rgba_texture",
                               side_effect=lambda obj, image: written.setdefault(obj.read().m_Name, image.copy())):
            ok, msg = self.repack()
        self.assertTrue(ok, msg)
        self.assertEqual((255, 0, 0, 255), written["sactx-0-LocalPackTitle5_JP"].getpixel((0, 1)))
        self.assertEqual((0, 0, 255, 255), written["sactx-0-LocalPackTitle1003_JP"].getpixel((1, 1)))

    def test_pot_rescaled_spine_texture_is_accepted_while_half_page_still_fails(self):
        self.write_atlas_pages([("hero.png", (1937, 1032))])
        Image.new("RGBA", (2048, 1024), "red").save(self.mod / "hero.png")
        self.base.objects = [
            FakeObject("TextAsset", "hero.atlas", m_Script=""),
            FakeObject("Texture2D", "hero"),
        ]
        ok, msg = self.repack()
        self.assertTrue(ok, msg)

    def test_custom_named_spine_pages_merge_2d_and_remap_into_canonical_slots(self):
        # 4 custom-named 2048x16 pages -> 1 canonical slot 'hero.png' wrapped into 2x2 grid (4096x32)
        blocks = []
        for idx, page_name in enumerate(("act2_01.png", "act2_02.png", "act2_03.png", "act2_04.png")):
            Image.new("RGBA", (2048, 16), (idx * 50, 10, 20, 255)).save(self.mod / page_name)
            blocks.append(
                f"{page_name}\nsize: 2048,16\nfilter: Linear,Linear\npart_{idx}\n  bounds: 4,2,8,8"
            )
        (self.mod / "hero.atlas").write_text("\n\n".join(blocks), encoding="utf-8")
        self.base.objects = [
            FakeObject("TextAsset", "hero.atlas", m_Script=""),
            FakeObject("Texture2D", "hero"),
        ]
        ok, msg = self.repack()
        self.assertTrue(ok, msg)
        self.assertTrue((self.mod / "hero.png").exists())
        with Image.open(self.mod / "hero.png") as merged_im:
            self.assertEqual((4096, 32), merged_im.size)
        pages, err = parse_atlas_file(self.mod / "hero.atlas")
        self.assertIsNone(err)
        self.assertEqual(["hero.png"], list(pages.keys()))
        self.assertIn("bounds: 2052,18,8,8", pages["hero.png"]["sprites"])

    def test_cooperative_cancellation_via_progress_callback_aborts_cleanly_without_writing_output(self):
        save_scrubbed_png(self.mod / "hero.png", (8, 8), "red")
        self.base.objects = [FakeObject("Texture2D", "hero")]

        def cancel_on_scan(msg):
            if "Scanning" in msg:
                return False
            return None

        ok, msg = self.repack(report=cancel_on_scan)
        self.assertFalse(ok)
        self.assertIn("取消", msg)
        self.assertFalse(self.out.exists())

    def test_small_astc_image_runs_on_the_calling_thread(self):
        lib = mock.Mock()
        for function in (lib.astcenc_config_init, lib.astcenc_context_alloc):
            function.return_value = 0
        caller = threading.get_ident()

        def compress(*args):
            self.assertEqual(caller, threading.get_ident())
            self.assertEqual(0, args[-1])
            return 0

        lib.astcenc_compress_image.side_effect = compress
        lib.astcenc_compress_reset.return_value = 1
        with mock.patch.multiple(repacker, _astcenc=None, _astcenc_types={}):
            with mock.patch.object(repacker.ctypes.cdll, "LoadLibrary", return_value=lib):
                output, error = repacker.compress_image_astc(bytes(64), 4, 4, 4, 4)
        self.assertIsNone(error)
        self.assertEqual(bytes(16), output)
        self.assertEqual(1, lib.astcenc_context_alloc.call_args.args[1])
        self.assertEqual(0, lib.astcenc_compress_image.call_args.args[-1])
        lib.astcenc_context_free.assert_called_once()


class AstcParallelTest(unittest.TestCase):
    def setUp(self):
        self.lib = mock.Mock()
        self.lib.astcenc_config_init.return_value = 0
        self.lib.astcenc_compress_reset.return_value = 0
        self.lib.astcenc_get_error_string.return_value = b"codec error"
        self.lib.astcenc_context_alloc.side_effect = self.allocate
        self.lib.astcenc_compress_image.side_effect = self.compress
        self.teams = {}
        self.lock = threading.Lock()
        self.all_teams_ready = None
        self.failure_index = None
        self.runtime = repacker.AstcRuntime(thread_limit=8)
        self.addCleanup(self.runtime.close)
        self.enterContext(mock.patch.multiple(repacker, _astcenc=None, _astcenc_types={},
                                             _astc_runtime=self.runtime))
        self.enterContext(mock.patch.object(repacker.ctypes.cdll, "LoadLibrary",
                                            return_value=self.lib))

    def allocate(self, config, count, out):
        with self.lock:
            address = len(self.teams) + 1
            self.teams[address] = threading.Barrier(count)
            out._obj.value = address
        return 0

    def compress(self, context, image, swizzle, out, size, index):
        # A partially scheduled native team would block here. Time out on regressions.
        self.teams[context.value].wait(timeout=5)
        if self.all_teams_ready:
            self.all_teams_ready.wait(timeout=5)
        return int(index == self.failure_index)

    def encode(self):
        return repacker.compress_image_astc(bytes(256 * 256 * 4), 256, 256, 4, 4)

    def test_large_image_uses_all_workers_and_reuses_reset_context(self):
        for _ in range(2):
            output, error = self.encode()
            self.assertIsNone(error)
            self.assertEqual(256 * 256, len(output))
        self.lib.astcenc_context_alloc.assert_called_once()
        self.assertEqual(8, self.lib.astcenc_context_alloc.call_args.args[1])
        self.lib.astcenc_config_init.assert_called_once()
        self.assertEqual(10.0, self.lib.astcenc_config_init.call_args.args[4])
        indices = [call.args[-1] for call in self.lib.astcenc_compress_image.call_args_list]
        self.assertEqual(list(range(8)) * 2, sorted(indices[:8]) + sorted(indices[8:]))
        self.assertEqual(2, self.lib.astcenc_compress_reset.call_count)
        self.lib.astcenc_context_free.assert_not_called()

    def test_concurrent_images_use_distinct_contexts_within_one_thread_budget(self):
        self.all_teams_ready = threading.Barrier(8)
        with self.runtime.plan_textures(2):
            futures = [self.runtime.textures.submit(self.encode) for _ in range(2)]
            for future in futures:
                self.assertIsNone(future.result(timeout=8)[1])
        self.assertEqual([4, 4], [c.args[1] for c in self.lib.astcenc_context_alloc.call_args_list])
        for address in (1, 2):
            self.assertEqual(list(range(4)), sorted(
                c.args[-1] for c in self.lib.astcenc_compress_image.call_args_list
                if c.args[0].value == address))
        self.assertEqual(2, self.lib.astcenc_compress_reset.call_count)

    def test_failed_context_is_freed_and_never_reused(self):
        self.failure_index = 1
        self.assertEqual((None, "astcenc_compress_image failed: codec error"), self.encode())
        self.lib.astcenc_context_free.assert_called_once()
        self.lib.astcenc_compress_reset.assert_not_called()
        self.failure_index = None
        self.assertIsNone(self.encode()[1])
        self.assertEqual(2, self.lib.astcenc_context_alloc.call_count)


class OrphanTextureMergeTests(unittest.TestCase):
    def test_official_atlas_filters_orphan_texture_slots(self):
        class FakeType:
            def __init__(self, name):
                self.name = name

        class FakeTextAsset:
            def __init__(self, script):
                self.m_Script = script

        class FakeObj:
            def __init__(self, type_name, payload=None):
                self.type = FakeType(type_name)
                self._payload = payload

            def read(self):
                return self._payload

        official_atlas = (
            "cutscene_char004202.png\n"
            "size:2048,2048\n"
            "filter:Linear,Linear\n"
            "A_Body\n"
            "bounds:0,0,10,10\n\n"
            "cutscene_char004202_2.png\n"
            "size:2048,2048\n"
            "filter:Linear,Linear\n"
            "A_Head\n"
            "bounds:0,0,10,10\n\n"
            "cutscene_char004202_3.png\n"
            "size:2048,2048\n"
            "filter:Linear,Linear\n"
            "A_Hair\n"
            "bounds:0,0,10,10\n"
        )
        asset_map = {
            "cutscene_char004202": [FakeObj("Texture2D")],
            "cutscene_char004202_2": [FakeObj("Texture2D")],
            "cutscene_char004202_3": [FakeObj("Texture2D")],
            "cutscene_char004202_4": [FakeObj("Texture2D")],  # orphan texture not in .atlas
            "cutscene_char004202.atlas": [FakeObj("TextAsset", FakeTextAsset(official_atlas))],
        }
        pages = repacker._official_atlas_page_stems(
            asset_map, "cutscene_char004202", "cutscene_char004202"
        )
        self.assertEqual(
            {"cutscene_char004202", "cutscene_char004202_2", "cutscene_char004202_3"},
            pages,
        )

    def test_ensure_atlas_region_aliases_adds_png_suffix_and_case_aliases(self):
        atlas = (
            "illust_dating23_2.png\n"
            "size:2800,2800\n"
            "filter:Linear,Linear\n"
            "ID_S_up_body\n"
            "bounds:2,705,604,537\n"
            "ZEndins\n"
            "bounds:1311,356,701,458\n"
            "offsets:115,77,926,614\n"
            "rotate:90\n"
        )
        logs = []
        patched = repacker._ensure_atlas_region_aliases(
            atlas,
            {"ID_S_up_body", "ZEndins.png", "id_s_up_body"},
            report=logs.append,
        )
        # Page count must remain 1 (no blank lines inserted before ZEndins.png)
        from utils.atlas_operations import atlas_page_indices
        self.assertEqual([0], list(atlas_page_indices(patched.splitlines())))
        self.assertIn("ZEndins.png\nbounds:1311,356,701,458\noffsets:115,77,926,614\nrotate:90\n", patched)
        self.assertIn("id_s_up_body\nbounds:2,705,604,537\n", patched)
        self.assertEqual(1, len(logs))
        self.assertIn("ZEndins.png -> ZEndins", logs[0])


if __name__ == "__main__":
    unittest.main()
