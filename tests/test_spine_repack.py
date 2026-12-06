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

from PIL import Image

PYTHON_DIR = Path(__file__).resolve().parents[1] / "app/src/main/python"
sys.path[:0] = [str(PYTHON_DIR), str(PYTHON_DIR / "vendor")]

from repacker import repacker
from repacker.json_to_skel import json_to_skel, write_skeleton_data_to_binary
import spine_merger
from utils.atlas_operations import _shift_bounds, parse_atlas_file
from utils.spine_binary import animation_name_spans, spine_binary_version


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


class SpineBinaryWriterTest(unittest.TestCase):
    def document(self, version):
        return {
            "skeleton": {"spine": version, "hash": None},
            "bones": [{"name": "root"}, {"name": "arm", "parent": "root"}],
            "slots": [{"name": "slot", "bone": "root", "attachment": "mesh",
                       "dark": "112233"}],
            "ik": [{"name": "arm", "target": "root", "bones": ["arm"], "mix": 0.5}],
            "path": [{"name": "path", "target": "slot", "bones": ["arm"], "rotation": 2}],
            "transform": [{"name": "stretch", "target": "root", "bones": ["arm"],
                           "shearY": 2, "mixRotate": 0.2}],
            "skins": [
                {"name": "default", "attachments": {"slot": {
                    "mesh": {"type": "mesh", "hull": 3, "uvs": [0, 0, 1, 0, 1, 1],
                             "triangles": [0, 1, 2], "vertices": [0, 0, 1, 0, 1, 1]},
                    "point": {"type": "point", "x": 1, "y": 2, "rotation": 3},
                }}},
                {"name": "variant", "attachments": {"slot": {
                    "mesh": {"type": "linkedmesh", "skin": "default", "parent": "mesh",
                             "sequence": {"count": 2}},
                }}},
            ],
            "events": {"voice": {"audio": "voice.mp3", "int": -4, "string": "original"}},
            "animations": {
                "idle": {
                    "bones": {"arm": {"scale": [{"x": 1, "curve": "stepped"}, {"time": 1, "x": 2}]}},
                    "slots": {"slot": {"rgba2": [{"light": "11223344", "dark": "223344"}],
                                       "attachment": [{"name": "mesh"}]}},
                    "ik": {"arm": [{"curve": [0, 0, 1, 1, 0, 0, 1, 1]}, {"time": 1, "mix": 0.5}]},
                    "transform": {"stretch": [{"mixRotate": 0.5}]},
                    "path": {"path": {"position": [{"value": 0.1}]}},
                    "attachments": {"default": {"slot": {"mesh": {"deform": [
                        {"vertices": [0, 0, 1, 1], "curve": [0, 0, 1, 1]},
                        {"time": 1, "vertices": [1, 1]},
                    ]}}}},
                    "drawOrder": [{"time": 1}],
                    "events": [{"time": 0.2, "name": "voice", "string": "idle_v3"}],
                },
                "idle_v3": {},
            },
        }

    def test_41_and_42_emit_complete_records(self):
        for version in ("4.1.24", "4.2.43"):
            doc = self.document(version)
            if version == "4.2.43":
                doc["physics"] = [{"name": "spring", "bone": "arm", "mass": 0.5, "mix": 0.8}]
                doc["animations"]["idle"]["physics"] = {
                    "spring": {"mix": [{"value": 0.8}, {"time": 1, "value": 0.2}],
                               "reset": [{"time": 2}]}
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

    def test_bad_json_metadata_or_timeline_leaves_previous_output_intact(self):
        docs = [None, {}, {"skeleton": None}, {"skeleton": {}},
                {"skeleton": {"spine": None}}, {"skeleton": {"spine": "4.20.43"}}]
        doc = self.document("4.2.43")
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
                Image.new("RGBA", (2, 2), "red").save(root / "hero.png")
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

    def repack(self, astc=False):
        with mock.patch.object(repacker.UnityPy, "load", return_value=self.base):
            with contextlib.redirect_stdout(io.StringIO()):
                return repacker.repack_bundle("unused", self.mod, str(self.out), astc)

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

        with mock.patch.object(repacker, "_write_text_asset", side_effect=OSError("write text")):
            ok, why = self.repack()
        self.assertFalse(ok)
        self.assertIn("TextAsset replacement failed", why)
        self.assertIn("write text", why)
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
            Image.new("RGBA", (1, 1), color).save(tex_dir / "source.png")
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


if __name__ == "__main__":
    unittest.main()
