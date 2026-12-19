import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

PYTHON_ROOT = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "python"
VENDOR_ROOT = PYTHON_ROOT / "vendor"
if str(VENDOR_ROOT) not in sys.path:
    sys.path.insert(0, str(VENDOR_ROOT))
if str(PYTHON_ROOT) not in sys.path:
    sys.path.insert(0, str(PYTHON_ROOT))

import mod_diagnostics
import pc_exclusive
import main_script


class TempdirRecoveryTest(unittest.TestCase):
    def setUp(self):
        self._orig_tempdir = tempfile.tempdir
        self._orig_tmpdir_env = os.environ.get("TMPDIR")
        self._work = tempfile.mkdtemp(prefix="bd2_tempdir_test_")

    def tearDown(self):
        tempfile.tempdir = self._orig_tempdir
        if self._orig_tmpdir_env is None:
            os.environ.pop("TMPDIR", None)
        else:
            os.environ["TMPDIR"] = self._orig_tmpdir_env
        shutil.rmtree(self._work, ignore_errors=True)

    def test_recreates_deleted_cached_tempdir_and_restores_temporaryfile(self):
        fake_chaquopy_tmp = os.path.join(self._work, "cache", "chaquopy", "tmp")
        os.makedirs(fake_chaquopy_tmp, exist_ok=True)
        os.environ["TMPDIR"] = fake_chaquopy_tmp
        tempfile.tempdir = fake_chaquopy_tmp

        # 模拟系统缓存清理删掉整个 chaquopy/tmp 目录
        shutil.rmtree(os.path.join(self._work, "cache"))
        self.assertFalse(os.path.exists(fake_chaquopy_tmp))
        with self.assertRaises(FileNotFoundError):
            tempfile.TemporaryFile()

        repaired = mod_diagnostics.ensure_python_tempdir()
        self.assertEqual(fake_chaquopy_tmp, repaired)
        self.assertTrue(os.path.isdir(fake_chaquopy_tmp))
        with tempfile.TemporaryFile() as fh:
            fh.write(b"ok")
            fh.seek(0)
            self.assertEqual(b"ok", fh.read())

    def test_recreates_missing_env_tmpdir_even_when_tempfile_cache_is_none(self):
        fake_chaquopy_tmp = os.path.join(self._work, "cache2", "chaquopy", "tmp")
        os.environ["TMPDIR"] = fake_chaquopy_tmp
        tempfile.tempdir = None
        self.assertFalse(os.path.exists(fake_chaquopy_tmp))

        repaired = mod_diagnostics.ensure_python_tempdir()
        self.assertEqual(fake_chaquopy_tmp, repaired)
        self.assertEqual(fake_chaquopy_tmp, tempfile.tempdir)
        self.assertTrue(os.path.isdir(fake_chaquopy_tmp))

    def test_falls_back_to_output_dir_when_tmpdir_cannot_be_created(self):
        # 用普通文件占坑路径，模拟 TMPDIR 无法 mkdirs 的极端异常
        blocker = os.path.join(self._work, "not_a_dir")
        Path(blocker).write_bytes(b"block")
        bad_tmp = os.path.join(blocker, "chaquopy", "tmp")
        fallback_parent = os.path.join(self._work, "out_parent")
        os.makedirs(fallback_parent, exist_ok=True)

        os.environ["TMPDIR"] = bad_tmp
        tempfile.tempdir = bad_tmp

        repaired = mod_diagnostics.ensure_python_tempdir(fallback_dir=fallback_parent)
        self.assertEqual(os.path.join(fallback_parent, ".bd2_tmp"), repaired)
        self.assertTrue(os.path.isdir(repaired))
        with tempfile.TemporaryFile() as fh:
            fh.write(b"fallback-ok")

    def test_pc_exclusive_and_restore_bundle_self_heal_before_load_and_save(self):
        fake_tmp = os.path.join(self._work, "cache3", "chaquopy", "tmp")
        os.environ["TMPDIR"] = fake_tmp
        tempfile.tempdir = fake_tmp
        src_bundle = os.path.join(self._work, "orig__data")
        Path(src_bundle).write_bytes(b"UnityFS\x00" + b"\x00" * 64)
        out_bundle = os.path.join(self._work, "staged", "__data")

        class FakeBundleFile:
            def save(self, stream, packer="lz4"):
                # 模拟 UnityPy BundleFile.save_fs 调用 tempfile.TemporaryFile()
                with tempfile.TemporaryFile() as scratch:
                    scratch.write(b"UnityFS\x00\x00\x00\x00\x072022.3.22f1\x000.0.0\x00")
                stream.write(b"UnityFS\x00\x00\x00\x00\x072022.3.22f1\x000.0.0\x00" + b"\x00" * 32)

        class FakeEnv:
            def __init__(self):
                self.file = FakeBundleFile()
                self.objects = []
                self.files = {}

        def fake_load(_path):
            # 模拟 BundleFile.read_fs 大包溢出调用 tempfile.TemporaryFile()
            with tempfile.TemporaryFile() as spill:
                spill.write(b"spill")
            # 模拟 load 和 save 之间缓存又被系统清掉！
            shutil.rmtree(fake_tmp, ignore_errors=True)
            return FakeEnv()

        # 1) pc_exclusive.apply_pc_exclusive_bundle
        with mock.patch.object(pc_exclusive.UnityPy, "load", side_effect=fake_load), \
             mock.patch.object(pc_exclusive, "_clear_censor_clouds_and_patch_skels", return_value=(1, 0, 0)), \
             mock.patch.object(pc_exclusive, "_redirect_asset_bundle_container", return_value=0), \
             mock.patch.object(pc_exclusive, "_promote_same_bundle_textures_and_sprites", return_value=0), \
             mock.patch.object(pc_exclusive, "_validate_unityfs_header", return_value=(True, None)):
            ok, msg = pc_exclusive.apply_pc_exclusive_bundle(src_bundle, out_bundle)
            self.assertTrue(ok, msg)
            self.assertTrue(os.path.isfile(out_bundle))

        # 2) main_script.restore_bundle
        shutil.rmtree(fake_tmp, ignore_errors=True)
        out_restore = os.path.join(self._work, "restored", "__data")
        with mock.patch("UnityPy.load", side_effect=fake_load):
            ok2, msg2 = main_script.restore_bundle(src_bundle, out_restore)
            self.assertTrue(ok2, msg2)
            self.assertTrue(os.path.isfile(out_restore))

    def test_hotfix_overlay_cold_start_and_live_reload_locate_builtin_vendor(self):
        """在独立子进程中模拟 Chaquopy 冷启动与运行中热重载，确保 overlay 不会丢失 vendor/UnityPy。"""
        overlay = os.path.join(self._work, "python_hotfix", "vc52_r1")
        os.makedirs(os.path.join(overlay, "repacker"), exist_ok=True)
        for rel in (
            "mod_diagnostics.py",
            "local_bundle_indexer.py",
            "pc_exclusive.py",
            "unpacker.py",
            "repacker/repacker.py",
            "main_script.py",
        ):
            shutil.copy2(PYTHON_ROOT / rel, Path(overlay) / rel)

        # 子进程 1：冷启动（overlay 已位于 sys.path[0]，builtin 在 sys.path[1]，vendor 尚未入 sys.path）
        probe_cold = f"""
import importlib, os, sys
builtin = {str(PYTHON_ROOT)!r}
overlay = {overlay!r}
sys.path = [overlay, builtin] + [p for p in sys.path if p not in (overlay, builtin) and 'app/src/main/python' not in p]
ms = importlib.import_module('main_script')
assert os.path.abspath(ms.__file__).startswith(os.path.abspath(overlay)), ms.__file__
assert os.path.abspath(sys.modules['mod_diagnostics'].__file__).startswith(os.path.abspath(overlay))
assert os.path.abspath(sys.modules['pc_exclusive'].__file__).startswith(os.path.abspath(overlay))
assert os.path.abspath(sys.modules['unpacker'].__file__).startswith(os.path.abspath(overlay))
assert os.path.abspath(sys.modules['repacker.repacker'].__file__).startswith(os.path.abspath(overlay))
assert hasattr(sys.modules['mod_diagnostics'], 'ensure_python_tempdir')
print('COLD_OK')
"""
        out1 = subprocess.check_output([sys.executable, "-c", probe_cold], text=True)
        self.assertIn("COLD_OK", out1)

        # 子进程 2：在线热重载（先从 builtin 加载全套模块，再按 PythonRuntime._RELOAD_ORDER 切换 overlay）
        probe_hot = f"""
import importlib, os, sys
builtin = {str(PYTHON_ROOT)!r}
overlay = {overlay!r}
sys.path = [builtin] + [p for p in sys.path if p not in (overlay, builtin) and 'app/src/main/python' not in p]
import main_script
sys.path.insert(0, overlay)
importlib.invalidate_caches()
for mod_name in (
    'utils.file_operations', 'utils.image_operations', 'utils.spine_binary', 'utils.atlas_operations',
    'texture2ddecoder', 'maintenance_info_pb2', 'catalog_parser', 'spine_merger',
    'mod_diagnostics', 'cdn_downloader', 'catalog_indexer', 'resolver',
    'local_bundle_indexer', 'pc_exclusive', 'unpacker', 'character_scraper',
    'repacker.astc_runtime', 'repacker.json_to_skel', 'repacker.repacker', 'repacker', 'main_script',
):
    mod = sys.modules.get(mod_name)
    if mod is not None:
        importlib.reload(mod)
for name in ('mod_diagnostics', 'local_bundle_indexer', 'pc_exclusive', 'unpacker', 'repacker.repacker', 'main_script'):
    assert os.path.abspath(sys.modules[name].__file__).startswith(os.path.abspath(overlay)), (name, sys.modules[name].__file__)
print('HOT_OK')
"""
        out2 = subprocess.check_output([sys.executable, "-c", probe_hot], text=True)
        self.assertIn("HOT_OK", out2)

    def test_enable_fast_lz4_packer_switches_compression_helper_idempotently(self):
        from UnityPy.enums import CompressionFlags
        from UnityPy.helpers import CompressionHelper

        self.assertTrue(mod_diagnostics.enable_fast_lz4_packer())
        self.assertTrue(mod_diagnostics.enable_fast_lz4_packer())
        self.assertTrue(getattr(CompressionHelper.compress_lz4, "_bd2_fast_lz4", False))
        self.assertIs(CompressionHelper.compress_lz4, CompressionHelper.COMPRESSION_MAP[CompressionFlags.LZ4])
        self.assertIs(CompressionHelper.compress_lz4, CompressionHelper.COMPRESSION_MAP[CompressionFlags.LZ4HC])

        payload = b"BD2-FAST-LZ4-TEST-" * 2048
        compressed = CompressionHelper.compress_lz4(payload)
        decompressed = CompressionHelper.decompress_lz4(compressed, len(payload))
        self.assertEqual(payload, decompressed)

    def test_pc_exclusive_skips_gc_for_small_bundle_and_runs_for_large(self):
        small_src = os.path.join(self._work, "small.bundle")
        Path(small_src).write_bytes(b"x" * 1024)
        out_path = os.path.join(self._work, "out", "__data")
        fake_env = mock.MagicMock(objects=[], files={}, file=None)

        with mock.patch.object(pc_exclusive.UnityPy, "load", return_value=fake_env), \
             mock.patch.object(pc_exclusive.gc, "collect") as gc_mock:
            ok, msg = pc_exclusive.apply_pc_exclusive_bundle(small_src, out_path)
            self.assertTrue(ok)
            self.assertEqual("NOOP", msg)
            gc_mock.assert_not_called()

        with mock.patch.object(pc_exclusive.UnityPy, "load", return_value=fake_env), \
             mock.patch.object(pc_exclusive.os.path, "getsize", return_value=12 * 1024 * 1024), \
             mock.patch.object(pc_exclusive.gc, "collect") as gc_mock:
            ok2, msg2 = pc_exclusive.apply_pc_exclusive_bundle(small_src, out_path)
            self.assertTrue(ok2)
            self.assertEqual("NOOP", msg2)
            gc_mock.assert_called_once()


if __name__ == "__main__":
    unittest.main()
