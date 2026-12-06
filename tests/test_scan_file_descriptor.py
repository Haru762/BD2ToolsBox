"""Scan UnityFS directly from a caller-owned file descriptor."""
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest import mock

APP_SRC = Path(__file__).resolve().parents[1] / "app/src"
PYTHON_DIR = APP_SRC / "main/python"
sys.path[:0] = [
    str(PYTHON_DIR), str(PYTHON_DIR / "vendor"),
    str(APP_SRC / "androidTest/assets/engine"),
]

import local_bundle_indexer as indexer
import main_script
import UnityPy
from text_asset_bundle import build_bundle


class FileDescriptorScanTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.addCleanup(setattr, indexer, "_scan_state", indexer._scan_state)
        self.output_dir = temp.name
        self.bundle = Path(self.output_dir) / "__data"
        self.bundle.write_bytes(build_bundle())

    def start_scan(self, *names):
        self.bundle_list = json.dumps([{"name": name, "hash": "hash-" + name} for name in names])
        self.assertEqual(list(names), json.loads(indexer.check_scan_needed(
            self.output_dir, self.bundle_list)))

    def test_fd_source_is_the_original_seekable_file_and_matches_path_scan(self):
        self.start_scan("fd", "path")
        load = UnityPy.load
        sources = []
        with self.bundle.open("rb") as owner:
            owner.seek(16)

            def load_stream(source, *args, **kwargs):
                self.assertIsInstance(source, io.IOBase)
                self.assertTrue(source.seekable())
                self.assertTrue(os.path.samestat(os.fstat(source.fileno()), os.fstat(owner.fileno())))
                sources.append(source)
                return load(source, *args, **kwargs)

            with mock.patch.object(UnityPy, "load", side_effect=load_stream):
                fd_result = main_script.scan_single_bundle("fd", "hash-fd", f"fd:{owner.fileno()}")
            self.assertTrue(fd_result[0], fd_result[2])
            self.assertEqual(1, fd_result[1])
            self.assertEqual(1, len(sources))
            self.assertTrue(sources[0].closed)
            owner.seek(0)
            self.assertEqual(b"UnityFS\0", owner.read(8))

        path_result = main_script.scan_single_bundle("path", "hash-path", str(self.bundle))
        self.assertEqual(fd_result, path_result)
        ok, message = indexer.finalize_scan(self.output_dir)
        self.assertTrue(ok, message)
        result = json.loads((Path(self.output_dir) / "local_bundle_index.json").read_text(
            encoding="utf-8"))
        self.assertEqual(["t18-text.txt"], result["scannedBundles"]["fd"]["assets"])
        self.assertEqual(["t18-text.txt"], result["scannedBundles"]["path"]["assets"])

    def test_parser_failure_closes_stream_without_closing_caller_fd(self):
        self.start_scan("bad")
        with self.bundle.open("rb") as owner:
            with mock.patch.object(UnityPy, "load", side_effect=ValueError("bad bundle")) as load:
                result = main_script.scan_single_bundle("bad", "hash-bad", f"fd:{owner.fileno()}")
            self.assertEqual((False, 0, "bad bundle"), result)
            load.assert_called_once()
            stream = load.call_args.args[0]
            self.assertIsInstance(stream, io.IOBase)
            self.assertTrue(stream.closed)
            owner.seek(0)
            self.assertEqual(b"UnityFS\0", owner.read(8))

    def test_parallel_scans_checkpoint_only_finished_bundles_without_per_bundle_gc(self):
        completed = ("one", "two", "three", "four")
        self.start_scan(*completed, "remaining")

        def scan(name):
            # Each caller owns its own open-file description, as Binder does per open.
            with self.bundle.open("rb") as owner:
                return main_script.scan_single_bundle(name, "hash-" + name, f"fd:{owner.fileno()}")

        with mock.patch("gc.collect") as collect:
            with ThreadPoolExecutor(max_workers=2) as executor:
                results = list(executor.map(scan, completed))
            for success, count, message in results:
                self.assertTrue(success, message)
                self.assertEqual(1, count)
            self.assertLess(collect.call_count, len(completed), "GC must not run after every bundle")

        ok, message = indexer.checkpoint_scan(self.output_dir)
        self.assertTrue(ok, message)
        self.assertEqual(["remaining"], json.loads(indexer.check_scan_needed(
            self.output_dir, self.bundle_list)))

    def test_gc_runs_once_for_sixty_four_distinct_completions_not_retries(self):
        names = [f"bundle-{i}" for i in range(65)]
        self.start_scan(*names)
        with mock.patch.object(indexer, "_scan_bundle_file", return_value=[]):
            with mock.patch("gc.collect") as collect:
                for name in names[:63]:
                    indexer.scan_single_bundle(name, "hash-" + name, "unused")
                collect.assert_not_called()
                for name in (names[63], names[63], names[64]):
                    indexer.scan_single_bundle(name, "hash-" + name, "unused")
                collect.assert_called_once()


if __name__ == "__main__":
    unittest.main()
