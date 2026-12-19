from __future__ import annotations

import json
import os
import struct
import sys
import tempfile
import threading
import unittest
from concurrent.futures import Future, ThreadPoolExecutor
from types import SimpleNamespace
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
from utils.spine_binary import animation_record_spans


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
                        animation_payloads: dict[str, bytes] | None = None) -> bytes:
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
    payloads = animation_payloads or {}
    for anim in anim_names:
        buf.extend(_skel_str(anim))
        # Timeline allocation hint followed by the actual arrays.
        buf.extend(payloads.get(anim, bytes(10 if is_42 else 9)))
    return bytes(buf)


def _draw_order_animation(version: str, *times: float) -> bytes:
    return (b"\x01" + bytes(7 if version.startswith("4.2") else 6)
            + _uvarint(len(times)) + b"".join(struct.pack(">fB", time, 0) for time in times) + b"\x00")


def _animation_payloads(raw: bytes) -> dict[str, bytes]:
    return {name: raw[name_end:anim_end] for name, _, name_end, anim_end in animation_record_spans(raw)}


def _unity_str(text: str) -> bytes:
    encoded = text.encode("utf-8")
    return struct.pack("<i", len(encoded)) + encoded + bytes(-len(encoded) % 4)


def _build_animation_reference(m_name: str, anim_name: str | None = None, *,
                               skel_file_id: int = 0, skel_path_id: int = 987654321) -> bytes:
    header = (b"\x00" * 12) + struct.pack("<i", 1) + struct.pack("<iq", 0, 123456789)
    skeleton = struct.pack("<iq", skel_file_id, skel_path_id)
    return header + _unity_str(m_name) + skeleton + _unity_str(
        m_name if anim_name is None else anim_name)


def _read_animation_reference_names(raw: bytes) -> tuple[str | None, str | None]:
    m_name, after_name = pc_exclusive._read_aligned_unity_str(raw, 28)
    anim_name, _end = pc_exclusive._read_aligned_unity_str(raw, after_name + 12)
    return m_name, anim_name


class _FakeTextAsset:
    def __init__(self, name: str, raw: bytes):
        self.type = SimpleNamespace(name="TextAsset")
        self.m_Name = name
        self.m_Script = raw.decode("utf-8", "surrogateescape")
        self.save_count = 0

    def read(self):
        return self

    def save(self):
        self.save_count += 1


class _FakeMonoBehaviour:
    def __init__(self, raw: bytes):
        self.type = SimpleNamespace(name="MonoBehaviour")
        self.raw = raw
        self.save_count = 0

    def get_raw_data(self):
        return self.raw

    def set_raw_data(self, raw: bytes):
        self.raw = raw
        self.save_count += 1


class PcExclusiveEngineTest(unittest.TestCase):

    def test_skel_42_promotes_payloads_without_changing_names_or_header(self):
        version = "4.2.43"
        animations = ["idle", "idle_v1", "idle_v2", "idle_v3", "unrelated", "motion", "motion_v3"]
        v3_payload = _draw_order_animation(version, 1, 2)
        raw = _build_minimal_skel(
            version=version,
            slot_attachment_names=["bra_v3", "bra"],
            anim_names=animations,
            animation_payloads={"idle": _draw_order_animation(version, 0.25),
                                "idle_v2": _draw_order_animation(version, 0.5),
                                "idle_v3": v3_payload, "unrelated": _draw_order_animation(version, 3)},
        )
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertGreater(len(patched), len(raw))
        self.assertEqual({"idle": "idle_v3", "idle_v1": "idle_v3", "idle_v2": "idle_v3",
                          "motion": "motion_v3"}, promoted)
        offset = pc_exclusive.find_skel_animations_offset(raw)
        self.assertEqual(raw[:offset], patched[:offset])
        old, new = _animation_payloads(raw), _animation_payloads(patched)
        self.assertEqual(animations, list(new))
        for name in animations:
            self.assertEqual(old[promoted.get(name, name)], new[name])

    def test_skel_41_promotes_v1_and_v2_even_without_base(self):
        version = "4.1.24"
        animations = ["A_cut_v0", "A_cut_v1", "A_cut_v2", "A_cut_v3"]
        payload = _draw_order_animation(version, 1.5)
        raw = _build_minimal_skel(
            version=version,
            slot_attachment_names=["cape_v3"],
            anim_names=animations,
            nonessential=True,
            animation_payloads={"A_cut_v3": payload},
        )
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual({"A_cut_v1": "A_cut_v3", "A_cut_v2": "A_cut_v3"}, promoted)
        new = _animation_payloads(patched)
        self.assertEqual(animations, list(new))
        self.assertEqual([bytes(9), payload, payload, payload], list(new.values()))

    def test_skel_skips_ambiguous_source_or_target_names(self):
        version = "4.2.43"
        names = ["idle", "idle", "idle_v2", "idle_v3", "motion_v2", "motion_v3", "motion_v3"]
        idle = _draw_order_animation(version, 1, 2)
        raw = _build_minimal_skel(version, [], names, animation_payloads={"idle_v3": idle})
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual({"idle_v2": "idle_v3"}, promoted)
        self.assertEqual(names, [name for name, _, _, _ in animation_record_spans(patched)])
        self.assertEqual([bytes(10), bytes(10), idle, idle, bytes(10), bytes(10), bytes(10)],
                         [patched[end:anim_end] for _, _, end, anim_end in animation_record_spans(patched)])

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
            # The v3 animation has an event with a value that looks like its name.
            timeline = b"\x01" + bytes(8 if is_42 else 7) + b"\x01" + bytes(10)
            timeline += (b"" if is_42 else b"\x01") + _skel_str("idle_v3") + bytes(8)
            raw = _build_minimal_skel(version, ["region", "idle_v3"], ["idle", "idle_v3"], True,
                                      ik + transform + path + physics + default + skin + event,
                                      {"idle_v3": timeline})
            with self.subTest(version=version):
                offset = pc_exclusive.find_skel_animations_offset(raw)
                self.assertEqual(raw[offset:offset + 1 + len(_skel_str("idle"))],
                                 b"\x02" + _skel_str("idle"))
                patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
                self.assertEqual({"idle": "idle_v3"}, promoted)
                self.assertEqual(raw[:offset], patched[:offset])
                self.assertEqual([name for name, _, _ in pc_exclusive.animation_name_spans(patched)],
                                 ["idle", "idle_v3"])
                self.assertEqual(patched[offset:],
                                 b"\x02" + _skel_str("idle") + timeline + _skel_str("idle_v3") + timeline)
                with self.assertRaises(ValueError):
                    pc_exclusive.patch_skel_v3_animations(raw[:-1])

    def test_skel_long_utf8_animation_names_keep_varint_boundaries(self):
        base = "caf\u00e9" * 25
        raw = _build_minimal_skel("4.2.43", [], [base, base + "_v3"])
        patched, promoted = pc_exclusive.patch_skel_v3_animations(raw)
        self.assertEqual({base: base + "_v3"}, promoted)
        self.assertEqual(raw, patched)

    def test_animation_reference_asset_rewrites_target_animation_keeping_asset_name(self):
        raw_mb = _build_animation_reference("A_cut_v2")

        patched = pc_exclusive.patch_animation_reference_raw(raw_mb, {"A_cut_v2": "A_cut_v3"})
        self.assertIsNotNone(patched)
        parsed_name, after_name = pc_exclusive._read_aligned_unity_str(patched, 28)
        parsed_anim, end_pos = pc_exclusive._read_aligned_unity_str(patched, after_name + 12)
        self.assertEqual("A_cut_v2", parsed_name)
        self.assertEqual("A_cut_v3", parsed_anim)
        self.assertEqual(len(patched), end_pos)

        # Unrelated MonoBehaviour must return None
        self.assertIsNone(pc_exclusive.patch_animation_reference_raw(raw_mb, {"other_v3": "other"}))

    def test_animation_reference_parser_validates_layout_and_upgrades_all_lower_tiers(self):
        cases = (
            ("loop", "loop_v3"),
            ("loop_B", "loop_B_v3"),
            ("A_cut", "A_cut_v3"),
            ("x", "x_v3"),
            ("loop_v1", "loop_v3"),
            ("loop_v2", "loop_v3"),
        )
        rewrite_map = dict(cases)
        for m_name, target in cases:
            with self.subTest(m_name=m_name):
                raw = _build_animation_reference(m_name)
                parsed = pc_exclusive.parse_animation_reference_raw(raw)
                self.assertIsNotNone(parsed)
                self.assertEqual((m_name, m_name), parsed[:2])
                _parsed_name, after_name = pc_exclusive._read_aligned_unity_str(raw, 28)
                expected_padding = (-len(m_name.encode("utf-8"))) % 4
                self.assertEqual(
                    expected_padding,
                    after_name - 28 - 4 - len(m_name.encode("utf-8")),
                )
                self.assertEqual(after_name + 12, parsed[2])

                patched = pc_exclusive.patch_animation_reference_raw(raw, rewrite_map)
                self.assertIsNotNone(patched)
                self.assertEqual((m_name, target), _read_animation_reference_names(patched))

    def test_animation_reference_parser_rejects_non_animation_and_malformed_behaviours(self):
        control_playable = _build_animation_reference("ControlPlayableAsset", skel_path_id=0)
        white_balance = _build_animation_reference(
            "WhiteBalance", anim_name="white_balance", skel_path_id=123
        )
        invalid_header = bytearray(_build_animation_reference("loop"))
        invalid_header[:12] = b"\x01" + bytes(11)
        cases = {
            "ControlPlayableAsset": control_playable,
            "WhiteBalance": white_balance,
            "empty m_Name": bytes(48),
            "truncated skeleton PPtr": b"\x00" * 28 + _unity_str("abcdefghijklmnop"),
            "zero skel path ID": _build_animation_reference("loop", skel_path_id=0),
            "mismatched animation name": _build_animation_reference("loop", anim_name="other"),
            "non-null GameObject PPtr": bytes(invalid_header),
            "too short": _build_animation_reference("loop")[:47],
        }
        for label, raw in cases.items():
            with self.subTest(behaviour=label):
                self.assertIsNone(pc_exclusive.parse_animation_reference_raw(raw))
                self.assertIsNone(
                    pc_exclusive.patch_animation_reference_raw(raw, {"loop": "loop_v3"})
                )

    def test_animation_reference_patch_is_noop_when_target_matches_current_animation(self):
        raw = _build_animation_reference("loop")
        self.assertEqual(("loop", "loop"), _read_animation_reference_names(raw))
        self.assertIsNone(pc_exclusive.patch_animation_reference_raw(raw, {"loop": "loop"}))

    def test_cutscene_bundle_promotes_skel_payloads_and_animation_references_together(self):
        animations = [
            "A_cut", "A_cut_v3", "B_cut", "B_cut_v3",
            "loop", "loop_v1", "loop_v2", "loop_v3", "loop_1", "loop_1_v3",
            "loop_2", "loop_2_v3", "loop_B", "loop_B_v3",
            "cut_B_body", "cut_B_body_v3", "motion_v2", "motion_v3", "rail",
        ]
        version = "4.2.43"
        raw_skel = _build_minimal_skel(
            version, [], animations, animation_payloads={
                "loop_v3": _draw_order_animation(version, 0.75, 1.25),
                "motion_v3": _draw_order_animation(version, 0.5),
            },
        )
        skel = _FakeTextAsset("cutscene_char003502.skel", raw_skel)
        cloud_json = _FakeTextAsset(
            "cutscene_char003502_clouds",
            b'{"skeletonName":"cutscene_char003502","clouds":[{"name":"cloud"}]}',
        )
        ref_names = (
            "A_cut_v2", "A_cut_v3",  # Only an AnimationReferenceAsset pair.
            "loop", "loop_v1", "loop_v2", "loop_v3", "motion_v2", "rail",
        )
        refs = {name: _FakeMonoBehaviour(_build_animation_reference(name)) for name in ref_names}
        env = SimpleNamespace(objects=[skel, cloud_json, *refs.values()])
        skel_count, ref_count, cloud_count = pc_exclusive._clear_censor_clouds_and_patch_skels(env)
        patched_skel = skel.m_Script.encode("utf-8", "surrogateescape")
        self.assertEqual(1, skel.save_count)
        offset = pc_exclusive.find_skel_animations_offset(raw_skel)
        self.assertEqual(raw_skel[:offset], patched_skel[:offset])
        old, new = _animation_payloads(raw_skel), _animation_payloads(patched_skel)
        self.assertEqual(animations, list(new))
        for target, source in (("loop", "loop_v3"), ("loop_v1", "loop_v3"),
                               ("loop_v2", "loop_v3"), ("motion_v2", "motion_v3")):
            self.assertNotEqual(old[target], new[target])
            self.assertEqual(old[source], new[target])
        for name in animations:
            if name.endswith("_v3"):
                self.assertEqual(old[name], new[name])

        upgraded = {
            "A_cut_v2": "A_cut_v3",
            "loop": "loop_v3",
            "loop_v1": "loop_v3",
            "loop_v2": "loop_v3",
            "motion_v2": "motion_v3",  # From the skeleton promotion, no _v3 ref asset.
        }
        for name, target in upgraded.items():
            with self.subTest(reference=name):
                self.assertEqual((name, target), _read_animation_reference_names(refs[name].raw))

        untouched = ("A_cut_v3", "loop_v3", "rail")
        for name in untouched:
            with self.subTest(reference=name):
                parsed = pc_exclusive.parse_animation_reference_raw(refs[name].raw)
                self.assertEqual((name, name), parsed[:2])
                self.assertEqual(0, refs[name].save_count)

        self.assertEqual((10, len(upgraded), 1), (skel_count, ref_count, cloud_count))
        for name in upgraded:
            self.assertEqual(1, refs[name].save_count)
        self.assertEqual(1, cloud_json.save_count)
        self.assertEqual('{"skeletonName":"cutscene_char003502","clouds":[]}',
                         cloud_json.m_Script)

    def test_standing_and_dating_skel_bundles_still_promote_v3_animations(self):
        for asset_name in ("char003502.skel", "illust_dating12.skel"):
            with self.subTest(asset_name=asset_name):
                raw_skel = _build_minimal_skel(
                    "4.2.43", [], ["idle", "idle_v2", "idle_v3", "motion", "motion_v3"]
                )
                skel = _FakeTextAsset(asset_name, raw_skel)
                env = SimpleNamespace(objects=[skel])

                counts = pc_exclusive._clear_censor_clouds_and_patch_skels(env)

                self.assertEqual((3, 0, 0), counts)
                self.assertEqual(1, skel.save_count)
                self.assertEqual(raw_skel, skel.m_Script.encode("utf-8", "surrogateescape"))

    def test_container_redirects_base_v1_and_v2_entries_to_v3_by_extension(self):
        stems = [
            ("CutScenes/Char003502/CutScene003502", "prefab"),
            ("CutScenes/Char003502/Char003502", "playable"),
            ("Battle/A_cut", "asset"),
            ("GachaPickupGUI/pickup_char003502", "png"),
        ]
        container = []
        expected = []
        for stem, extension in stems:
            v3_info = {"asset": {"m_FileID": 0, "m_PathID": len(container) + 3},
                       "preloadIndex": 3, "preloadSize": 2}
            for suffix in ("", "_v1", "_v2", "_V3"):
                key = f"{stem}{suffix}.{extension}"
                info = v3_info if suffix == "_V3" else {"asset": {"m_PathID": len(container)}}
                container.append((key, info))
                expected.append((key, v3_info))
        unrelated = ("Battle/A_cut_v2.prefab", {"asset": {"m_PathID": 42}})
        container.append(unrelated)
        expected.append(unrelated)
        bundle = SimpleNamespace(type=SimpleNamespace(name="AssetBundle"),
                                 read_typetree=lambda: {"m_Container": container},
                                 save_typetree=mock.Mock())

        self.assertEqual(len(stems) * 3, pc_exclusive._redirect_asset_bundle_container(
            SimpleNamespace(objects=[bundle])))
        bundle.save_typetree.assert_called_once_with({"m_Container": expected})

    def test_same_bundle_textures_and_sprites_promote_v2_and_keep_original_names(self):
        stem = "pickup_char003502"
        v3_fields = {
            "Texture2D": {"m_StreamData": {"offset": 50, "size": 4, "path": "CAB-example.resS"},
                          "m_Width": 32, "m_Height": 64},
            "Sprite": {"m_RD": {"texture": {"m_FileID": 0, "m_PathID": 123}}},
        }
        objects = {}
        for kind, fields in v3_fields.items():
            for suffix in ("", "_v1", "_v2", "_v3"):
                name = f"{stem}{suffix}"
                tree = {"m_Name": name, **(fields if suffix == "_v3" else {})}
                objects[kind, suffix] = SimpleNamespace(
                    type=SimpleNamespace(name=kind), read_typetree=mock.Mock(return_value=tree),
                    save_typetree=mock.Mock(),
                )
        env = SimpleNamespace(objects=list(objects.values()))

        self.assertEqual(6, pc_exclusive._promote_same_bundle_textures_and_sprites(env))
        for (kind, suffix), obj in objects.items():
            with self.subTest(kind=kind, suffix=suffix):
                if suffix == "_v3":
                    obj.save_typetree.assert_not_called()
                else:
                    obj.save_typetree.assert_called_once_with({"m_Name": stem + suffix, **v3_fields[kind]})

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

    def test_apply_pc_exclusive_bundle_saves_when_only_animation_references_change(self):
        base = _FakeMonoBehaviour(_build_animation_reference("loop"))
        v3 = _FakeMonoBehaviour(_build_animation_reference("loop_v3"))
        objects = [
            SimpleNamespace(type=SimpleNamespace(name="MonoBehaviour"),
                            get_raw_data=ref.get_raw_data, set_raw_data=ref.set_raw_data)
            for ref in (base, v3)
        ]
        env = SimpleNamespace(
            objects=objects,
            file=SimpleNamespace(save=mock.Mock(side_effect=lambda file_obj, packer: file_obj.write(b"bundle"))),
        )

        with tempfile.TemporaryDirectory() as tmp:
            original = os.path.join(tmp, "original.bundle")
            output = os.path.join(tmp, "out", "__data")
            with open(original, "wb") as f:
                f.write(b"original")
            with (mock.patch.object(pc_exclusive.UnityPy, "load", return_value=env),
                  mock.patch.object(pc_exclusive, "_validate_unityfs_header",
                                    return_value=(True, ""))):
                ok, summary = pc_exclusive.apply_pc_exclusive_bundle(original, output)

            self.assertTrue(ok, summary)
            self.assertIn("anim_refs=1", summary)
            with open(output, "rb") as f:
                self.assertEqual(b"bundle", f.read())
            env.file.save.assert_called_once()

    def test_apply_pc_exclusive_bundle_closes_unity_spill_file_in_finally(self):
        spill = tempfile.TemporaryFile()
        env = SimpleNamespace(
            objects=[],
            file=SimpleNamespace(_spill_file=spill),
            files={},
        )
        with tempfile.TemporaryDirectory() as tmp:
            original = os.path.join(tmp, "original.bundle")
            output = os.path.join(tmp, "out", "__data")
            with open(original, "wb") as f:
                f.write(b"original")
            with mock.patch.object(pc_exclusive.UnityPy, "load", return_value=env):
                ok, summary = pc_exclusive.apply_pc_exclusive_bundle(original, output)
            self.assertTrue(ok)
            self.assertEqual("NOOP", summary)
            self.assertTrue(spill.closed)

    def test_rules_revision_invalidates_stale_cache_while_keeping_schema_v1(self):
        with tempfile.TemporaryDirectory() as tmp:
            cache_file = os.path.join(tmp, "pc_exclusive_targets_HD_20261218114851.json")
            # 模拟旧版无 rulesRevision 的缓存文件
            with open(cache_file, "w", encoding="utf-8") as f:
                json.dump({"schemaVersion": 1, "targetsMap": {"items": [{"bundleName": "old"}]}}, f)

            self.assertIsNone(pc_exclusive.load_cached_pc_exclusive_targets(tmp, "HD", "20261218114851"))

            fresh_items = [{"bundleName": "00d12b35a39f", "fileId": "illust_dating24_1", "category": "dating"}]
            with mock.patch.object(pc_exclusive, "discover_targets_from_catalog", return_value=fresh_items):
                rebuilt = pc_exclusive.load_or_build_pc_exclusive_targets(tmp, "HD", "20261218114851", {})

            self.assertEqual(fresh_items, rebuilt)
            # 验证磁盘缓存仍保持 schemaVersion=1 兼容 Kotlin 端，且带上最新 rulesRevision
            with open(cache_file, "r", encoding="utf-8") as f:
                saved = json.load(f)
            self.assertEqual(1, saved["schemaVersion"])
            self.assertEqual(pc_exclusive.PC_EXCLUSIVE_RULES_REVISION, saved["targetsMap"]["rulesRevision"])
            self.assertEqual(fresh_items, pc_exclusive.load_cached_pc_exclusive_targets(tmp, "HD", "20261218114851"))

    def test_silent_seeds_and_known_no_v3_stems_include_dating24_and_exclude_noop_standing(self):
        seeds = dict(pc_exclusive._SILENT_V3_SKEL_SEEDS)
        self.assertEqual("dating", seeds.get("illust_dating24_1"))
        self.assertEqual("dating", seeds.get("illust_dating24_2"))
        self.assertIn("char004292", pc_exclusive._KNOWN_NO_V3_SKEL_STEMS)
        self.assertIn("char068092", pc_exclusive._KNOWN_NO_V3_SKEL_STEMS)


if __name__ == "__main__":
    unittest.main()
