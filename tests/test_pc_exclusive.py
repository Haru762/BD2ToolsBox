from __future__ import annotations

import json
import os
import struct
import sys
import tempfile
import threading
import unittest
from concurrent.futures import Future, ThreadPoolExecutor
from unittest import mock

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PY_DIR = os.path.join(ROOT, "app", "src", "main", "python")
VENDOR_DIR = os.path.join(PY_DIR, "vendor")
for p in (PY_DIR, VENDOR_DIR):
    if p not in sys.path:
        sys.path.insert(0, p)

import catalog_parser
import cdn_downloader
import main_script
import maintenance_info_pb2
import pc_exclusive


class CdnVersionCacheTest(unittest.TestCase):

    def setUp(self):
        cdn_downloader.clear_cdn_version_cache()
        self.addCleanup(cdn_downloader.clear_cdn_version_cache)

    @staticmethod
    def _maintenance(hd, sd):
        response = maintenance_info_pb2.MaintenanceInfoResponse()
        response.market_info.bundle_version = hd
        response.market_info.bundle_version_sd = sd
        return response.SerializeToString()

    def test_hd_sd_and_fhd_share_one_fetch(self):
        with mock.patch.object(cdn_downloader, "_fetch_maintenance_binary",
                               return_value=self._maintenance("hd-1", "sd-1")) as fetch:
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-1")
            self.assertEqual(cdn_downloader.get_cdn_version("SD"), "sd-1")
            self.assertEqual(cdn_downloader.get_cdn_version("FHD"), "hd-1")
            fetch.assert_called_once_with()

    def test_force_refresh_replaces_both_versions(self):
        with mock.patch.object(cdn_downloader, "_fetch_maintenance_binary", side_effect=[
            self._maintenance("hd-1", "sd-1"),
            self._maintenance("hd-2", "sd-2"),
        ]) as fetch:
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-1")
            self.assertEqual(cdn_downloader.get_cdn_version("SD", force_refresh=True), "sd-2")
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-2")
            self.assertEqual(fetch.call_count, 2)

    def test_pc_exclusive_entrypoint_can_force_maintenance_refresh(self):
        with (tempfile.TemporaryDirectory() as output_dir,
              mock.patch.object(cdn_downloader, "_fetch_maintenance_binary", side_effect=[
                  self._maintenance("hd-1", "sd-1"),
                  self._maintenance("hd-2", "sd-2"),
              ]) as fetch,
              mock.patch.object(pc_exclusive, "load_cached_pc_exclusive_targets", return_value=[])):
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-1")
            ok, cached = main_script.list_pc_exclusive_targets(output_dir, "FHD", True, None)
            self.assertTrue(ok, cached)
            self.assertEqual(json.loads(cached)["version"], "hd-1")
            fetch.assert_called_once_with()

            ok, refreshed = main_script.list_pc_exclusive_targets(output_dir, "FHD", True, None, True)
            self.assertTrue(ok, refreshed)
            self.assertEqual(json.loads(refreshed)["version"], "hd-2")
            self.assertEqual(fetch.call_count, 2)

    def test_maintenance_requests_fallback_uses_short_connect_and_read_timeouts(self):
        with (mock.patch.object(cdn_downloader, "_maintenance_via_java", side_effect=ImportError),
              mock.patch.object(cdn_downloader.requests, "put") as put):
            put.return_value.text = '{"data":"AQI="}'

            self.assertEqual(cdn_downloader._fetch_maintenance_binary(), b"\x01\x02")
            put.assert_called_once_with(
                cdn_downloader.MAINTENANCE_URL,
                headers=cdn_downloader._MAINTENANCE_HEADERS,
                data="EAQ=",
                timeout=(4.5, 6.0),
            )

    def test_maintenance_java_uses_short_connect_and_read_timeouts(self):
        connection = mock.Mock()
        connection.getResponseCode.return_value = 503
        url = mock.Mock()
        url.return_value.openConnection.return_value = connection

        with mock.patch.dict(sys.modules, {"java.net": mock.Mock(URL=url)}):
            self.assertIsNone(cdn_downloader._maintenance_via_java())

        url.assert_called_once_with(cdn_downloader.MAINTENANCE_URL)
        connection.setConnectTimeout.assert_called_once_with(4500)
        connection.setReadTimeout.assert_called_once_with(6000)
        connection.disconnect.assert_called_once_with()

    def test_cache_expires_at_a_monotonic_deadline(self):
        with (mock.patch.object(cdn_downloader.time, "monotonic", return_value=100.0) as clock,
              mock.patch.object(cdn_downloader, "_fetch_maintenance_binary", side_effect=[
                  self._maintenance("hd-1", "sd-1"),
                  self._maintenance("hd-2", "sd-2"),
              ]) as fetch):
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-1")
            clock.return_value = 699.999
            self.assertEqual(cdn_downloader.get_cdn_version("SD"), "sd-1")
            clock.return_value = 700.0
            self.assertEqual(cdn_downloader.get_cdn_version("SD"), "sd-2")
            self.assertEqual(fetch.call_count, 2)

    def test_failed_or_empty_maintenance_fetch_is_retried(self):
        failures = [None, b"", b"\xff", self._maintenance("", ""), OSError("failed lookup")]
        with mock.patch.object(cdn_downloader, "_fetch_maintenance_binary",
                               side_effect=failures + [self._maintenance("hd-2", "sd-2")]) as fetch:
            for _ in failures:
                self.assertIsNone(cdn_downloader.get_cdn_version("HD"))
            self.assertEqual(cdn_downloader.get_cdn_version("HD"), "hd-2")
            self.assertEqual(cdn_downloader.get_cdn_version("SD"), "sd-2")
            self.assertEqual(fetch.call_count, len(failures) + 1)

    def test_concurrent_misses_share_an_in_flight_failure(self):
        fetch_started = threading.Event()
        waiter_joined = threading.Event()
        release_fetch = threading.Event()

        class ObservedFuture(Future):
            def result(self, timeout=None):
                waiter_joined.set()
                return super().result(timeout=5)

        def fail_fetch():
            fetch_started.set()
            release_fetch.wait(5)
            return None

        with (mock.patch.object(cdn_downloader, "Future", ObservedFuture),
              mock.patch.object(cdn_downloader, "_fetch_maintenance_binary",
                                side_effect=fail_fetch) as fetch,
              ThreadPoolExecutor(max_workers=2) as pool):
            hd = pool.submit(cdn_downloader.get_cdn_version, "HD")
            try:
                self.assertTrue(fetch_started.wait(5))
                sd = pool.submit(cdn_downloader.get_cdn_version, "SD")
                self.assertTrue(waiter_joined.wait(5))
            finally:
                release_fetch.set()
            self.assertIsNone(hd.result(timeout=5))
            self.assertIsNone(sd.result(timeout=5))
            fetch.assert_called_once_with()


def _uvarint(n: int) -> bytes:
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def _skel_str(s: str | None) -> bytes:
    if s is None:
        return b"\x00"
    raw = s.encode("utf-8")
    return _uvarint(len(raw) + 1) + raw


def _build_minimal_skel(version: str, slot_attachment_names: list[str], anim_names: list[str],
                        nonessential: bool = False, records: bytes = b"",
                        first_animation: bytes = b"") -> bytes:
    """Constructs a clean synthetic Spine 4.1 / 4.2 binary .skel up through animations."""
    is_42 = version.startswith("4.2")
    buf = bytearray()
    buf.extend(b"\x01\x02\x03\x04\x05\x06\x07\x08")  # 8B hash
    buf.extend(_skel_str(version))
    buf.extend(struct.pack(">ffff", 0.0, 0.0, 100.0, 100.0))
    if is_42:
        buf.extend(struct.pack(">f", 100.0))  # referenceScale
    buf.append(1 if nonessential else 0)
    if nonessential:
        buf.extend(struct.pack(">f", 30.0))
        buf.extend(_skel_str("./images/"))
        buf.extend(_skel_str(""))

    # String table (contains slot/skin attachment names, including deceptive *_v3 names!)
    buf.extend(_uvarint(len(slot_attachment_names)))
    for s in slot_attachment_names:
        buf.extend(_skel_str(s))

    # 1 root bone
    buf.extend(_uvarint(1))
    buf.extend(_skel_str("root_v3"))  # bone name ending with _v3 BEFORE after_slots must NOT be touched!
    buf.extend(struct.pack(">8f", 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0))
    if is_42:
        buf.extend(b"\x00\x00")
        if nonessential:
            buf.extend(b"\xff\xff\xff\xff")
            buf.extend(_skel_str(None))
            buf.append(1)
    else:
        buf.extend(_uvarint(0))
        buf.append(0)
        if nonessential:
            buf.extend(b"\xff\xff\xff\xff")

    # 1 slot
    buf.extend(_uvarint(1))
    buf.extend(_skel_str("body_slot_v3"))  # slot name ending with _v3 BEFORE after_slots must NOT be touched!
    buf.extend(_uvarint(0))
    buf.extend(b"\xff\xff\xff\xff\x00\x00\x00\x00")
    buf.extend(_uvarint(1 if slot_attachment_names else 0))
    buf.extend(_uvarint(0))
    if is_42 and nonessential:
        buf.append(1)

    # IK, transform, path, (physics), default skin, other skins, events.
    buf.extend(records or bytes(7 if is_42 else 6))

    # Animations section
    buf.extend(_uvarint(len(anim_names)))
    for i, anim in enumerate(anim_names):
        buf.extend(_skel_str(anim))
        # Timeline allocation hint followed by the actual arrays.
        buf.extend(first_animation if i == 0 and first_animation else bytes(10 if is_42 else 9))
    return bytes(buf)


class PcExclusiveEngineTest(unittest.TestCase):

    def test_skel_42_promotes_v3_without_double_swap_or_header_corruption(self):
        raw = _build_minimal_skel(
            version="4.2.43",
            slot_attachment_names=["bra_v3", "bra"],
            anim_names=["idle", "idle_v2", "idle_v3", "motion", "motion_v3"],
            nonessential=False,
        )
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual(len(raw), len(patched))
        self.assertEqual({"idle_v3": "idle", "motion_v3": "motion"}, promoted)

        # Header bone/slot/string-table tokens before after_slots remain untouched
        after_slots = pc_exclusive.find_skel_after_slots_offset(raw)
        self.assertEqual(raw[:after_slots], patched[:after_slots])

        # In animation tail: original "idle" became "idle_v0", and "idle_v3" became "idle"
        tail = patched[after_slots:]
        self.assertIn(_skel_str("idle_v0"), tail)
        self.assertIn(_skel_str("idle"), tail)
        self.assertNotIn(_skel_str("idle_v3"), tail)
        self.assertIn(_skel_str("motion_v0"), tail)
        self.assertIn(_skel_str("motion"), tail)
        self.assertNotIn(_skel_str("motion_v3"), tail)

    def test_skel_41_with_nonessential_fields_and_suffix_collision_avoidance(self):
        # Pre-occupy "A_cut_v0" so backup suffix allocator picks "A_cut_v1" cleanly
        raw = _build_minimal_skel(
            version="4.1.24",
            slot_attachment_names=["cape_v3"],
            anim_names=["A_cut", "A_cut_v0", "A_cut_v3"],
            nonessential=True,
        )
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual(len(raw), len(patched))
        self.assertEqual({"A_cut_v3": "A_cut"}, promoted)
        tail = patched[pc_exclusive.find_skel_after_slots_offset(patched):]
        self.assertIn(_skel_str("A_cut_v1"), tail)
        self.assertIn(_skel_str("A_cut"), tail)
        self.assertNotIn(_skel_str("A_cut_v3"), tail)

    def test_skel_without_v3_animations_is_noop_even_if_header_has_v3_strings(self):
        raw = _build_minimal_skel(
            version="4.2.43",
            slot_attachment_names=["B_strap_light_v3"],
            anim_names=["cut_A", "loop"],
        )
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual({}, promoted)
        self.assertEqual(raw, patched)

    def test_skel_follows_records_instead_of_matching_strings_in_events_or_skins(self):
        for version in ("4.1.24", "4.2.43"):
            is_42 = version.startswith("4.2")
            ik = (b"\x01" + _skel_str("idle_v3") + b"\x00"
                  + (b"\x01\x00\x00\xe2" + bytes(8) if is_42
                     else b"\x00\x01\x00\x00" + bytes(12)))
            transform = b"\x01" + _skel_str("idle") + b"\x01"
            transform += (b"\x01\x00\x00\x88" + bytes(8) + b"\x45" + bytes(12)
                          if is_42 else b"\x00\x01\x00\x00" + bytes(50))
            path = b"\x01" + _skel_str("path") + b"\x02\x00\x01\x00\x00"
            path += (b"\x80" if is_42 else bytes(3)) + bytes(24)
            physics = (b"\x01" + _skel_str("physics") + b"\x03\x00\xfe"
                       + bytes(49) + b"\x80" + bytes(4)) if is_42 else b""
            # Default skin uses an unweighted bounding box, another skin has no slots.
            default = b"\x01\x00\x01\x01" + (b"\x01\x02" if is_42 else b"\x00\x01\x02\x00")
            default += bytes(16 + 4)
            skin = b"\x01" + (_skel_str("idle_v3") + bytes(4) if is_42 else b"\x02")
            skin += b"\x01\x00" + bytes(5 if is_42 else 4)
            event = (b"\x01" + (_skel_str("idle_v3") if is_42 else b"\x02")
                     + bytes(5) + _skel_str("idle") + _skel_str("event.ogg") + bytes(8))
            # The first animation has an event with a value that looks like its name.
            timeline = b"\x01" + bytes(8 if is_42 else 7) + b"\x01" + bytes(10)
            timeline += (b"" if is_42 else b"\x01") + _skel_str("idle_v3") + bytes(8)
            raw = _build_minimal_skel(version, ["region", "idle_v3"], ["idle", "idle_v3"], True,
                                      ik + transform + path + physics + default + skin + event,
                                      timeline)
            with self.subTest(version=version):
                offset = pc_exclusive.find_skel_animations_offset(raw)
                self.assertEqual(raw[offset:offset + 1 + len(_skel_str("idle"))],
                                 b"\x02" + _skel_str("idle"))
                patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
                self.assertEqual({"idle_v3": "idle"}, promoted)
                self.assertEqual(raw[:offset], patched[:offset])
                self.assertEqual([name for name, _, _ in pc_exclusive.animation_name_spans(patched)],
                                 ["idle_v0", "idle"])
                self.assertEqual(patched[offset:],
                                 b"\x02" + _skel_str("idle_v0") + timeline + _skel_str("idle")
                                 + bytes(10 if is_42 else 9))
                with self.assertRaises(ValueError):
                    pc_exclusive.patch_skel_v3_animations(raw[:-1])

    def test_skel_long_utf8_animation_names_keep_varint_boundaries(self):
        base = "caf\u00e9" * 25
        raw = _build_minimal_skel("4.2.43", [], [base, base + "_v3"])
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual({base + "_v3": base}, promoted)
        self.assertEqual(len(raw), len(patched))
        self.assertEqual([base + "_v0", base],
                         [name for name, _, _ in pc_exclusive.animation_name_spans(patched)])

    def test_animation_reference_asset_rewrites_target_animation_keeping_asset_name(self):
        header = (b"\x00" * 12) + struct.pack("<i", 1) + struct.pack("<iq", 0, 123456789)
        m_name = pc_exclusive._encode_aligned_unity_str("A_cut_v3")
        skel_pptr = struct.pack("<iq", 0, 987654321)
        anim_name = pc_exclusive._encode_aligned_unity_str("A_cut_v3")
        raw_mb = header + m_name + skel_pptr + anim_name

        patched = pc_exclusive.patch_animation_reference_raw(raw_mb, {"A_cut_v3": "A_cut"})
        self.assertIsNotNone(patched)
        parsed_name, after_name = pc_exclusive._read_aligned_unity_str(patched, 28)
        parsed_anim, end_pos = pc_exclusive._read_aligned_unity_str(patched, after_name + 12)
        self.assertEqual("A_cut_v3", parsed_name)
        self.assertEqual("A_cut", parsed_anim)
        self.assertEqual(len(patched), end_pos)

        # Unrelated MonoBehaviour must return None
        self.assertIsNone(pc_exclusive.patch_animation_reference_raw(raw_mb, {"other_v3": "other"}))

    def test_catalog_parser_preserves_cutscene_and_skel_precedence_for_240_layout(self):
        # Verify segment-first matching on 2.40 CutScenes/Character/CharXXXXXX/... paths
        addr_cut = "CutScenes/Character/Char003502/SkeletonData/cutscene_char003502/cutscene_char003502.skel.bytes"
        seg = addr_cut.rsplit("/", 1)[-1]
        m = catalog_parser._FILE_ID_IN_ADDRESS.search(seg)
        self.assertIsNotNone(m)
        self.assertEqual("cutscene_char003502", m.group(1).lower())

    def test_filter_pc_exclusive_targets_respects_censor_cloud_toggle(self):
        sample = [
            {"bundleName": "b1", "category": "standing"},
            {"bundleName": "b2", "category": "censor_cloud"},
        ]
        self.assertEqual(2, len(pc_exclusive.filter_pc_exclusive_targets(sample, True)))
        self.assertEqual(
            [{"bundleName": "b1", "category": "standing"}],
            pc_exclusive.filter_pc_exclusive_targets(sample, False),
        )

    def test_apply_pc_exclusive_bundle_missing_file_fails_cleanly(self):
        with tempfile.TemporaryDirectory() as tmp:
            ok, msg = pc_exclusive.apply_pc_exclusive_bundle(
                os.path.join(tmp, "missing_bundle"),
                os.path.join(tmp, "out", "__data"),
            )
            self.assertFalse(ok)
            self.assertIn("不存在", msg)


if __name__ == "__main__":
    unittest.main()
