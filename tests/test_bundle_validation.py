"""Install validation checks UnityFS structure without reading object payloads."""
import io
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock

APP_SRC = Path(__file__).resolve().parents[1] / "app/src"
PYTHON_DIR = APP_SRC / "main/python"
sys.path[:0] = [
    str(PYTHON_DIR), str(PYTHON_DIR / "vendor"),
    str(APP_SRC / "androidTest/assets/engine"),
]

import main_script
from text_asset_bundle import build_bundle


class BundleValidationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.bundle = Path(temp.name) / "__data"
        self.bundle.write_bytes(build_bundle())

    def test_real_bundle_and_trailing_bytes_are_supported(self):
        with self.bundle.open("ab") as stream:
            stream.write(b"trailing bytes")
        self.assertEqual((True, "ok"), main_script.validate_bundle(self.bundle))

    def test_tables_only_with_buffered_stream_and_no_full_gc(self):
        asset = SimpleNamespace(read=mock.Mock())
        env = SimpleNamespace(objects=[asset])
        with mock.patch.object(main_script.UnityPy, "load", return_value=env) as load:
            with mock.patch("gc.collect") as collect:
                self.assertEqual((True, "ok"), main_script.validate_bundle(self.bundle))
        stream = load.call_args.args[0]
        self.assertIsInstance(stream, io.BufferedReader)
        self.assertTrue(stream.closed)
        asset.read.assert_not_called()
        collect.assert_not_called()

    def test_truncated_or_empty_bundle_is_not_valid(self):
        with mock.patch.object(main_script.UnityPy, "load",
                               return_value=SimpleNamespace(objects=[])) as load:
            self.assertFalse(main_script.validate_bundle(self.bundle)[0])
            load.reset_mock()
            self.bundle.write_bytes(self.bundle.read_bytes()[:-1])
            self.assertFalse(main_script.validate_bundle(self.bundle)[0])
            load.assert_not_called()


if __name__ == "__main__":
    unittest.main()
