"""Regression tests for catalog fast-index caching and selective UnityFS metadata scanning."""
import base64
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest import mock

APP_SRC = Path(__file__).resolve().parents[1] / "app/src"
PYTHON_DIR = APP_SRC / "main/python"
sys.path[:0] = [
    str(PYTHON_DIR),
    str(PYTHON_DIR / "vendor"),
    str(APP_SRC / "androidTest/assets/engine"),
]

from catalog_parser import ASCII_STRING, BUNDLE_PROVIDER, JSON_OBJECT, Catalog, parse_bundles_fast
import cdn_downloader


def _enc_ascii(text: str) -> bytes:
    raw = text.encode("ascii")
    return bytes([ASCII_STRING]) + struct.pack("<i", len(raw)) + raw


def _enc_json(obj: dict) -> bytes:
    asm = b"Unity.ResourceManager"
    typ = b"AssetBundleRequestOptions"
    body = json.dumps(obj).encode("utf-16")
    return bytes([JSON_OBJECT, len(asm)]) + asm + bytes([len(typ)]) + typ + struct.pack("<i", len(body)) + body


def _make_synthetic_catalog(bundle_count: int = 8, asset_count: int = 50) -> dict:
    keys = bytearray()
    key_offsets = []
    total = bundle_count + asset_count
    for i in range(total):
        key_offsets.append(len(keys))
        keys.extend(_enc_ascii(f"bundle_{i}.bundle" if i < bundle_count else f"assets/item_{i}.prefab"))

    buckets = bytearray(struct.pack("<i", len(key_offsets)))
    for idx, off in enumerate(key_offsets):
        buckets.extend(struct.pack("<iii", off, 1, idx))

    extras = bytearray()
    entries = bytearray(struct.pack("<i", total))
    for i in range(total):
        if i < bundle_count:
            data_idx = len(extras)
            extras.extend(
                _enc_json(
                    {
                        "m_BundleName": f"b{i:031x}",
                        "m_Hash": f"h{i:031x}",
                        "m_BundleSize": 4096 + i,
                    }
                )
            )
            entries.extend(struct.pack("<7i", 0, 0, -1, 0, data_idx, i, 0))
        else:
            entries.extend(struct.pack("<7i", 0, 1, 0, 0, -1, i, 0))

    return {
        "m_ProviderIds": [BUNDLE_PROVIDER, "OtherProvider"],
        "m_BucketDataString": base64.b64encode(buckets).decode(),
        "m_KeyDataString": base64.b64encode(keys).decode(),
        "m_ExtraDataString": base64.b64encode(extras).decode(),
        "m_EntryDataString": base64.b64encode(entries).decode(),
        "m_InternalIds": [],
    }


class CatalogFastIndexTest(unittest.TestCase):
    def test_parse_bundles_fast_matches_full_catalog_and_caches_by_identity(self):
        content = _make_synthetic_catalog(bundle_count=12, asset_count=80)
        full = Catalog(content)
        expected = {v["bundle_name"]: v for v in full.bundles.values()}

        fast = parse_bundles_fast(content)
        self.assertEqual(expected, fast)

        with mock.patch.object(cdn_downloader, "parse_bundles_fast", wraps=parse_bundles_fast) as spy:
            idx1 = cdn_downloader._get_bundle_index(content, "HD", "ver-test-1")
            idx2 = cdn_downloader._get_bundle_index(content, "HD", "ver-test-1")
            self.assertIs(idx1, idx2)
            self.assertEqual(1, spy.call_count)

            # A distinct catalog dict with the same (quality, version) must not return stale data.
            other = _make_synthetic_catalog(bundle_count=3, asset_count=5)
            idx3 = cdn_downloader._get_bundle_index(other, "HD", "ver-test-1")
            self.assertEqual(3, len(idx3))
            self.assertEqual(2, spy.call_count)


class SelectiveMetadataScanTest(unittest.TestCase):
    def _build_bundle_with_large_ress(self) -> bytes:
        """Build a real LZ4 multi-block UnityFS bundle: small CAB metadata + 4 MiB .resS."""
        import os
        import UnityPy
        from UnityPy.streams import EndianBinaryReader
        from text_asset_bundle import build_bundle

        base_bytes = build_bundle()
        env = UnityPy.load(io.BytesIO(base_bytes))
        bf = env.file
        cab_name = next(iter(bf.files.keys()))
        # Use incompressible pseudo-random bytes so LZ4 produces >30 distinct 128 KiB blocks
        # (~4 MiB compressed on disk) just like real ASTC texture streams.
        ress_payload = os.urandom(4 * 1024 * 1024)
        ress_reader = EndianBinaryReader(ress_payload)
        ress_reader.flags = 0
        bf.files[cab_name + ".resS"] = ress_reader
        return bf.save(packer="lz4")

    def test_selective_metadata_scan_skips_ress_blocks_and_matches_full_scan(self):
        try:
            import local_bundle_indexer as indexer
            import UnityPy
            from UnityPy.files.BundleFile import metadata_only_scan
        except ImportError:
            self.skipTest("UnityPy runtime dependencies not installed in this Python interpreter")

        bundle_bytes = self._build_bundle_with_large_ress()

        class CountingStream(io.BytesIO):
            def __init__(self, data: bytes):
                super().__init__(data)
                self.bytes_read = 0

            def read(self, size: int = -1) -> bytes:
                out = super().read(size)
                self.bytes_read += len(out)
                return out

            def readinto(self, b):
                n = super().readinto(b)
                if n:
                    self.bytes_read += n
                return n

        # Full scan reads everything (> 2 MiB)
        full_stream = CountingStream(bundle_bytes)
        with metadata_only_scan(False):
            env_full = UnityPy.load(full_stream)
            full_names = sorted(
                indexer._read_name_fast(o).strip().lower()
                for o in env_full.objects
                if o.type.name in indexer.SCAN_TYPES and indexer._read_name_fast(o)
            )

        # Selective scan skips all 2 MiB of .resS blocks
        fast_stream = CountingStream(bundle_bytes)
        fast_names = indexer._scan_bundle_source(fast_stream)

        self.assertEqual(full_names, fast_names)
        self.assertEqual(["t18-text.txt"], fast_names)
        self.assertGreater(full_stream.bytes_read, 4 * 1024 * 1024)
        # Only the header + the single 128 KiB block overlapping CAB metadata is read (< 256 KiB vs > 4 MiB).
        self.assertLess(fast_stream.bytes_read, 256 * 1024)

        # Also verify scan_single_bundle_ranges reads only metadata range via range reader
        range_bytes_read = 0

        class FakeRangeReader:
            def readRange(self, offset: int, length: int) -> bytes:
                nonlocal range_bytes_read
                chunk = bundle_bytes[offset : offset + length]
                range_bytes_read += len(chunk)
                return chunk

        with tempfile.TemporaryDirectory() as tmp:
            bundle_list = json.dumps([{"name": "b_range", "hash": "h_range"}])
            indexer.check_scan_needed(tmp, bundle_list)
            ok, count, msg = indexer.scan_single_bundle_ranges(
                "b_range", "h_range", len(bundle_bytes), FakeRangeReader()
            )
            self.assertTrue(ok, msg)
            self.assertEqual(1, count)
            self.assertLess(range_bytes_read, 512 * 1024)


if __name__ == "__main__":
    unittest.main()
