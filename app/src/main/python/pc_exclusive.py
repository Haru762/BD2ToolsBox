"""官方 PC 独占资源（_v3 / 反和谐迷雾）自动发现与无损重打包引擎。

核心事实（2.40 双端实测）：
  1. 安卓 CDN 的 AssetBundle 已经内置完整的官方 PC 端 _v3 骨骼动画、部件贴图（原生 ASTC）
     与演出容器资产，只是手机端运行时默认请求无后缀（或 _v1）名称并叠加 CensorCloud 迷雾。
  2. 因此无需跨平台转码 PC DX11 纹素，直接在原版安卓 bundle 内做结构级提升即可零画质损失生效：
     - Spine 二进制骨骼（.skel TextAsset，兼容 4.1 / 4.2）：定位 slots 之后的动画区，
       将成对的 <base> 与 <base>_v3 互换（<base> → <base>_v0，<base>_v3 → <base>，
       总字节数保持严格不变），同时将同包内 m_Name == "<base>_v3" 的
       AnimationReferenceAsset（MonoBehaviour）目标动画名对齐为 "<base>"，杜绝二次翻转。
     - 多档位容器包（CutScenes / Battle / GachaPickupGUI）：将 AssetBundle.m_Container 中
       无后缀或 _v1 入口重定向至同包内的 _v3 资产；若同包内存在成对的 Texture2D / Sprite
       （如 pickup_char302_v1 ← pickup_char302_v3），直接复用同包 .resS 流指针，零重编码。
     - 全局反和谐迷雾包（CensorCloud/Entries）：将各骨骼 JSON TextAsset 的 "clouds" 置为空数组。
"""
import gc
import json
import os
import re
import struct

from UnityPy.helpers import TypeTreeHelper
TypeTreeHelper.read_typetree_boost = False
import UnityPy
UnityPy.config.FALLBACK_UNITY_VERSION = "2022.3.22f1"

from catalog_parser import Catalog
import catalog_indexer
from repacker.repacker import _validate_unityfs_header, _try_remove

PC_EXCLUSIVE_SCHEMA_VERSION = 1
PC_EXCLUSIVE_CACHE_PREFIX = "pc_exclusive_targets_"

# catalog 地址中不带 _v3 后缀、但 .skel 内部实际含有 _v3 动画的静默骨骼词干种子
_SILENT_V3_SKEL_SEEDS = (
    ("char068002", "standing"),
    ("illust_dating12", "dating"),
    ("illust_dating21", "dating"),
    ("illust_dating23_1", "dating"),
    ("illust_dating23_2", "dating"),
)

# 已知虽有同角色过场 _v3、但站立立绘 .skel 自身不含 _v3 动画的词干（避免无意义的下载与 NOOP）
_KNOWN_NO_V3_SKEL_STEMS = frozenset({
    "char065193",
})

_CHAR_ID_RE = re.compile(r"char(\d{6})", re.IGNORECASE)
_SKEL_DEP_RE = re.compile(
    r"^common-skeleton-data_assets_skeletondata/([a-z0-9_]+)_[0-9a-f]{32}\.bundle$",
    re.IGNORECASE,
)
_V3_CONTAINER_EXTS = frozenset({"prefab", "playable", "asset", "png"})
_ANIM_V3_RE = re.compile(rb"([\x04-\x40])([A-Za-z0-9_]{1,60}_v3)")
_FALLBACK_SUFFIX_CHARS = "01456789abcdefghijklmnopqrstuvwxyz"


# ---------------------------------------------------------------------------
# Catalog 目标自动发现与版本化磁盘缓存
# ---------------------------------------------------------------------------

def _split_v3_key(address):
    """若 address 形如 '<prefix>_v3.<ext>' 且扩展名受支持，返回 (prefix_lower, ext_lower)。"""
    low = address.lower()
    prefix, sep, ext = low.rpartition(".")
    if not sep or ext not in _V3_CONTAINER_EXTS or not prefix.endswith("_v3"):
        return None
    return prefix[:-3], ext


def _classify_container_address(address_lower):
    """按 catalog 地址归类多档位容器包。"""
    if "gachapickupgui/" in address_lower or "pickup_char" in address_lower:
        return "gacha", "gacha_pickup"
    m = _CHAR_ID_RE.search(address_lower)
    file_id = f"char{m.group(1)}" if m else "common"
    if "/battle/" in address_lower or address_lower.startswith("battle/"):
        return "battle", file_id
    if "cutscenes/" in address_lower:
        return "cutscene", file_id
    return "cutscene", file_id


def discover_targets_from_catalog(catalog_content):
    """解析 catalog，返回全部 PC 独占 / 反和谐目标列表（含 censor_cloud，调用方可按开关过滤）。"""
    catalog = Catalog(catalog_content)
    if not catalog.entries:
        return []

    bundle_info = {}
    for info in catalog.bundles.values():
        bname = info.get("bundle_name")
        if bname:
            bundle_info[bname] = info

    keys_by_bundle = {}
    skel_stem_to_bundle = {}
    special_v3_dep_skel_stems = set()
    censor_cloud_bundles = []

    for bname, info in bundle_info.items():
        dkey = (info.get("download_key") or "").lower()
        m_dep = _SKEL_DEP_RE.match(dkey)
        if m_dep:
            skel_stem_to_bundle.setdefault(m_dep.group(1).lower(), bname)
        if "censorcloud/entries" in dkey and bname not in censor_cloud_bundles:
            censor_cloud_bundles.append(bname)

    for i in range(len(catalog.entries)):
        if i in catalog.bundles:
            continue
        pk = catalog.primary_key_of(i)
        if not isinstance(pk, str):
            continue
        bundle = catalog.bundle_of(i)
        bname = bundle and bundle.get("bundle_name")
        if not bname:
            continue

        low = pk.lower()
        keys_by_bundle.setdefault(bname, []).append(pk)

        if "censorcloud/entries" in low and bname not in censor_cloud_bundles:
            censor_cloud_bundles.append(bname)

        if low.endswith(".skel.bytes"):
            seg = low.rsplit("/", 1)[-1]
            stem = seg[:-len(".skel.bytes")]
            skel_stem_to_bundle.setdefault(stem, bname)

        if "specialillust" in low and low.endswith(("_v3.prefab", "_v3.playable")):
            dep_idx = catalog.entries[i].get("dependency", -1)
            if 0 <= dep_idx < len(catalog._dependencies):
                for dep_entry in catalog._dependencies[dep_idx] or []:
                    dep_bundle = catalog.bundles.get(dep_entry)
                    if not dep_bundle:
                        continue
                    m_dep = _SKEL_DEP_RE.match((dep_bundle.get("download_key") or "").lower())
                    if m_dep:
                        special_v3_dep_skel_stems.add(m_dep.group(1).lower())

    targets_by_bundle = {}

    def add_target(bname, category, file_id, asset_hint):
        if not bname or bname in targets_by_bundle or bname not in bundle_info:
            return
        info = bundle_info[bname]
        targets_by_bundle[bname] = {
            "bundleName": str(bname),
            "bundleHash": str(info.get("bundle_hash") or ""),
            "sizeBytes": int(info.get("bundle_size") or 0),
            "category": category,
            "fileId": file_id,
            "assetHint": asset_hint,
        }

    v3_char_ids = set()
    chars_with_cutscene_skel = set()

    # 1. 同包多档位容器（CutScenes / Battle / GachaPickupGUI）
    for bname, key_list in keys_by_bundle.items():
        lower_set = {k.lower() for k in key_list}
        matched_v3_keys = []
        for pk in key_list:
            parsed = _split_v3_key(pk)
            if not parsed:
                continue
            base_prefix, ext = parsed
            has_same_bundle_base = (
                f"{base_prefix}.{ext}" in lower_set
                or f"{base_prefix}_v1.{ext}" in lower_set
                or ("gachapickupgui/" in base_prefix and ext == "png")
            )
            if has_same_bundle_base:
                matched_v3_keys.append(pk)
                m_char = _CHAR_ID_RE.search(base_prefix)
                if m_char:
                    cid = m_char.group(1)
                    v3_char_ids.add(cid)
                    if f"cutscene_char{cid}" in base_prefix:
                        chars_with_cutscene_skel.add(cid)
        if matched_v3_keys:
            first_key = sorted(matched_v3_keys)[0]
            category, file_id = _classify_container_address(first_key.lower())
            add_target(bname, category, file_id, first_key)

    # 2. _v3 角色关联的站立立绘与技能动画骨骼包（charXXXXXX + 尚未经 ReferenceAssets 命中的 cutscene_charXXXXXX）
    for cid in sorted(v3_char_ids):
        idle_stem = f"char{cid}"
        if idle_stem not in _KNOWN_NO_V3_SKEL_STEMS:
            add_target(
                skel_stem_to_bundle.get(idle_stem),
                "standing",
                idle_stem,
                f"{idle_stem}.skel.bytes",
            )
        cut_stem = f"cutscene_char{cid}"
        if cid not in chars_with_cutscene_skel and cut_stem not in _KNOWN_NO_V3_SKEL_STEMS:
            add_target(
                skel_stem_to_bundle.get(cut_stem),
                "cutscene",
                idle_stem,
                f"{cut_stem}.skel.bytes",
            )

    # 3. SpecialIllust*_v3 依赖链自动发现的约会/特别插画骨骼 + 静默 _v3 骨骼种子
    for stem in sorted(special_v3_dep_skel_stems):
        if stem in _KNOWN_NO_V3_SKEL_STEMS:
            continue
        cat_type = "dating" if stem.startswith("illust_dating") else "standing"
        add_target(skel_stem_to_bundle.get(stem), cat_type, stem, f"{stem}.skel.bytes")

    for stem, cat_type in _SILENT_V3_SKEL_SEEDS:
        if stem in _KNOWN_NO_V3_SKEL_STEMS:
            continue
        add_target(skel_stem_to_bundle.get(stem), cat_type, stem, f"{stem}.skel.bytes")

    # 4. 全局反和谐圣光/迷雾配置包（CensorCloud/Entries）
    for bname in censor_cloud_bundles:
        add_target(bname, "censor_cloud", "censor_cloud", "CensorCloud/Entries")

    category_order = {
        "standing": 0,
        "cutscene": 1,
        "battle": 2,
        "dating": 3,
        "gacha": 4,
        "censor_cloud": 5,
    }
    return sorted(
        targets_by_bundle.values(),
        key=lambda item: (
            category_order.get(item["category"], 99),
            item["fileId"],
            item["assetHint"],
            item["bundleName"],
        ),
    )


def load_cached_pc_exclusive_targets(output_dir, quality, version):
    """只读磁盘缓存的 PC 独占目标表（不加载 65MB catalog）。"""
    cached = catalog_indexer.load_cached_table(
        output_dir,
        PC_EXCLUSIVE_CACHE_PREFIX,
        quality,
        version,
        "targetsMap",
        PC_EXCLUSIVE_SCHEMA_VERSION,
    )
    if cached is None:
        return None
    items = cached.get("items")
    return items if isinstance(items, list) else None


def load_or_build_pc_exclusive_targets(output_dir, quality, version, catalog_content):
    """带版本化磁盘缓存的 [discover_targets_from_catalog]。"""
    payload = catalog_indexer._load_or_build_cached(
        output_dir,
        quality,
        version,
        PC_EXCLUSIVE_CACHE_PREFIX,
        "targetsMap",
        PC_EXCLUSIVE_SCHEMA_VERSION,
        lambda: {"items": discover_targets_from_catalog(catalog_content)},
    )
    items = payload.get("items") if isinstance(payload, dict) else None
    return items if isinstance(items, list) else []


def filter_pc_exclusive_targets(targets, include_censor_cloud=True):
    """按开关过滤全局反和谐迷雾包。"""
    if include_censor_cloud:
        return list(targets)
    return [t for t in targets if t.get("category") != "censor_cloud"]


# ---------------------------------------------------------------------------
# Spine 4.1 / 4.2 二进制 .skel 动画无损提升与 AnimationReferenceAsset 同步
# ---------------------------------------------------------------------------

def _read_uvarint(buf, pos):
    result = 0
    shift = 0
    while True:
        if pos >= len(buf):
            raise ValueError("Truncated varint in .skel")
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7
        if shift > 35:
            raise ValueError("Invalid varint shift in .skel")


def _read_skel_string(buf, pos):
    n, pos = _read_uvarint(buf, pos)
    if n == 0:
        return None, pos
    length = n - 1
    end = pos + length
    if end > len(buf):
        raise ValueError("Truncated string in .skel")
    return buf[pos:end].decode("utf-8", "replace"), end


def find_skel_after_slots_offset(raw):
    """洁净室跳过 Spine 4.1 / 4.2 二进制头部、字符串表、bones 与 slots，返回动画区前安全偏移。

    在 slots 之后（constraints / skins / events / animations），所有皮肤与附件名都经顶部
    字符串表用 varint 索引引用，只有动画名等顶层条目以内联 [len+1][ascii] 形式编码，
    从而彻底规避把骨骼/插槽/附件名误判为动画名。
    """
    if len(raw) < 32:
        raise ValueError("Buffer too small for Spine .skel")

    pos = 8  # 8B binary skeleton hash
    version, pos = _read_skel_string(raw, pos)
    if not version or not (version.startswith("4.1") or version.startswith("4.2")):
        raise ValueError(f"Unsupported or non-Spine version header: {version!r}")

    is_42 = version.startswith("4.2")
    # x, y, width, height (+ referenceScale in 4.2)
    pos += 20 if is_42 else 16
    if pos >= len(raw):
        raise ValueError("Truncated Spine header")

    nonessential = raw[pos] != 0
    pos += 1
    if nonessential:
        pos += 4  # fps float
        _, pos = _read_skel_string(raw, pos)  # imagesPath
        _, pos = _read_skel_string(raw, pos)  # audioPath

    string_count, pos = _read_uvarint(raw, pos)
    for _ in range(string_count):
        _, pos = _read_skel_string(raw, pos)

    bone_count, pos = _read_uvarint(raw, pos)
    for idx in range(bone_count):
        _, pos = _read_skel_string(raw, pos)
        if idx > 0:
            _, pos = _read_uvarint(raw, pos)  # parent bone index
        pos += 32  # rotation, x, y, scaleX, scaleY, shearX, shearY, length
        if is_42:
            pos += 2  # inherit (1B) + skinRequired (1B)
            if nonessential:
                pos += 4  # color RGBA
                _, pos = _read_skel_string(raw, pos)  # icon
                pos += 1  # visible
        else:
            _, pos = _read_uvarint(raw, pos)  # transform mode
            pos += 1  # skinRequired
            if nonessential:
                pos += 4  # color RGBA

    slot_count, pos = _read_uvarint(raw, pos)
    for _ in range(slot_count):
        _, pos = _read_skel_string(raw, pos)
        _, pos = _read_uvarint(raw, pos)  # bone index
        pos += 8  # color (4B) + darkColor (4B)
        _, pos = _read_uvarint(raw, pos)  # attachment string ref
        _, pos = _read_uvarint(raw, pos)  # blend mode
        if is_42 and nonessential:
            pos += 1  # visible

    if pos > len(raw):
        raise ValueError("Parsed offset exceeded .skel length")
    return pos


def _pick_backup_suffix(tail, base_bytes):
    """挑选与原 _v3 等长（3 字节：'_v' + 1 字符）且在 tail 中不撞名的备份后缀。"""
    for ch in _FALLBACK_SUFFIX_CHARS:
        candidate = base_bytes + f"_v{ch}".encode("ascii")
        token = bytes([len(candidate) + 1]) + candidate
        if token not in tail:
            return candidate
    raise ValueError(f"Unable to allocate collision-free 3-byte suffix for {base_bytes!r}")


def patch_skel_v3_animations(raw):
    """将 Spine .skel 二进制中的 <base>_v3 动画提升为默认 <base> 动画。

    返回 (new_raw, promoted_map)，其中 promoted_map 为 {"<base>_v3": "<base>"}。
    若无任何可提升的成对 _v3 动画，返回 (raw, {})。
    """
    after_slots = find_skel_after_slots_offset(raw)
    head = raw[:after_slots]
    tail = raw[after_slots:]

    v3_names = []
    seen = set()
    for match in _ANIM_V3_RE.finditer(tail):
        declared_len_plus_one = match.group(1)[0]
        name_bytes = match.group(2)
        if declared_len_plus_one == len(name_bytes) + 1 and name_bytes not in seen:
            seen.add(name_bytes)
            v3_names.append(name_bytes)

    if not v3_names:
        return raw, {}

    replacements = []  # [(pos, end, new_token_bytes)]
    promoted_map = {}

    for v3_bytes in v3_names:
        base_bytes = v3_bytes[:-3]
        if not base_bytes:
            continue
        v3_token = bytes([len(v3_bytes) + 1]) + v3_bytes
        base_token = bytes([len(base_bytes) + 1]) + base_bytes

        # 精确匹配带长度前缀的独立动画名，要求在 tail 内各自唯一命中 1 次：
        # 注意 base_token 是 v3_token 去掉末尾 "_v3" 加上不同首字节，二者首字节不同（L+1 vs L+4），绝不互重叠！
        v3_hits = []
        idx = tail.find(v3_token)
        while idx >= 0:
            v3_hits.append(idx)
            idx = tail.find(v3_token, idx + 1)

        base_hits = []
        idx = tail.find(base_token)
        while idx >= 0:
            base_hits.append(idx)
            idx = tail.find(base_token, idx + 1)

        if len(v3_hits) != 1 or len(base_hits) != 1:
            continue

        backup_bytes = _pick_backup_suffix(tail, base_bytes)
        backup_token = bytes([len(backup_bytes) + 1]) + backup_bytes
        replacements.append((base_hits[0], base_hits[0] + len(base_token), backup_token))
        replacements.append((v3_hits[0], v3_hits[0] + len(v3_token), base_token))
        promoted_map[v3_bytes.decode("ascii")] = base_bytes.decode("ascii")

    if not replacements:
        return raw, {}

    replacements.sort(key=lambda item: item[0])
    out = bytearray(head)
    cursor = 0
    for start, end, new_token in replacements:
        if start < cursor:
            raise ValueError("Overlapping animation token replacements in .skel")
        out.extend(tail[cursor:start])
        out.extend(new_token)
        cursor = end
    out.extend(tail[cursor:])

    if len(out) != len(raw):
        raise AssertionError(f".skel byte length drifted: {len(raw)} -> {len(out)}")
    return bytes(out), promoted_map


def _read_aligned_unity_str(buf, offset):
    if offset + 4 > len(buf):
        return None, offset
    length = struct.unpack_from("<i", buf, offset)[0]
    if length < 0 or offset + 4 + length > len(buf):
        return None, offset
    text = buf[offset + 4: offset + 4 + length].decode("utf-8", "replace")
    aligned_end = offset + 4 + ((length + 3) & ~3)
    if aligned_end > len(buf):
        return None, offset
    return text, aligned_end


def _encode_aligned_unity_str(text):
    raw = text.encode("utf-8")
    pad = (4 - (len(raw) % 4)) % 4
    return struct.pack("<i", len(raw)) + raw + (b"\x00" * pad)


def patch_animation_reference_raw(raw, promoted_map):
    """若 raw 是指向 promoted_map 中某个 '<base>_v3' 的 AnimationReferenceAsset，将其 animationName 改为 '<base>'。

    ScriptableObject MonoBehaviour 二进制布局：
      [0:12]   m_GameObject PPtr (全 0)
      [12:16]  m_Enabled (uint8/int32)
      [16:28]  m_Script PPtr (fileID int32 + pathID int64)
      [28:p1]  m_Name (4B 对齐字符串，保持 '<base>_v3' 不变)
      [p1:p1+12] skeletonDataAsset PPtr (fileID int32 + pathID int64)
      [p1+12:end] animationName (4B 对齐字符串，原为 '<base>_v3'，改为 '<base>')
    """
    if not promoted_map or len(raw) < 48 or raw[:12] != b"\x00" * 12:
        return None
    m_name, after_name = _read_aligned_unity_str(raw, 28)
    if not m_name or m_name not in promoted_map:
        return None
    anim_offset = after_name + 12
    anim_name, end_offset = _read_aligned_unity_str(raw, anim_offset)
    if anim_name != m_name or end_offset != len(raw):
        return None
    target_base = promoted_map[m_name]
    return raw[:anim_offset] + _encode_aligned_unity_str(target_base)


# ---------------------------------------------------------------------------
# AssetBundle 容器重定向、同包贴图流复用与 CensorCloud 清空
# ---------------------------------------------------------------------------

def _redirect_asset_bundle_container(env):
    """将 AssetBundle.m_Container 中无后缀或 _v1 条目重定向至同包内的 _v3 条目。"""
    redirected = 0
    for obj in env.objects:
        if obj.type.name != "AssetBundle":
            continue
        tt = obj.read_typetree()
        container = tt.get("m_Container")
        if not isinstance(container, list) or not container:
            continue

        by_lower = {}
        for key, asset_info in container:
            if isinstance(key, str):
                by_lower.setdefault(key.lower(), []).append(asset_info)

        v3_targets = {}
        for low_key, infos in by_lower.items():
            prefix, sep, ext = low_key.rpartition(".")
            if sep and prefix.endswith("_v3") and infos:
                stem = prefix[:-3]
                v3_targets[(stem, ext)] = infos

        if not v3_targets:
            continue

        changed = False
        new_container = []
        replaced_keys = set()
        for key, asset_info in container:
            if not isinstance(key, str):
                new_container.append((key, asset_info))
                continue
            low_key = key.lower()
            prefix, sep, ext = low_key.rpartition(".")
            stem_candidate = None
            if sep and not prefix.endswith(("_v2", "_v3")):
                if prefix.endswith("_v1"):
                    stem_candidate = (prefix[:-3], ext)
                else:
                    stem_candidate = (prefix, ext)

            if stem_candidate and stem_candidate in v3_targets:
                if low_key not in replaced_keys:
                    replaced_keys.add(low_key)
                    for v3_info in v3_targets[stem_candidate]:
                        new_container.append((key, dict(v3_info)))
                    changed = True
                    redirected += 1
            else:
                new_container.append((key, asset_info))

        if changed:
            tt["m_Container"] = new_container
            obj.save_typetree(tt)
    return redirected


def _promote_same_bundle_textures_and_sprites(env):
    """同包内存在 <stem>_v3 与 <stem> / <stem>_v1 的 Texture2D / Sprite 时，直接复用 _v3 的流指针/属性。"""
    patched = 0
    for type_name in ("Texture2D", "Sprite"):
        objs_by_lower = {}
        for obj in env.objects:
            if obj.type.name != type_name:
                continue
            tt = obj.read_typetree()
            name = tt.get("m_Name")
            if isinstance(name, str) and name:
                objs_by_lower[name.lower()] = (obj, tt)

        for low_name, (_v3_obj, v3_tt) in list(objs_by_lower.items()):
            if not low_name.endswith("_v3"):
                continue
            stem = low_name[:-3]
            for target_low in (stem, f"{stem}_v1"):
                target_entry = objs_by_lower.get(target_low)
                if not target_entry:
                    continue
                base_obj, base_tt = target_entry
                merged_tt = dict(v3_tt)
                merged_tt["m_Name"] = base_tt["m_Name"]
                base_obj.save_typetree(merged_tt)
                patched += 1
    return patched


def _clear_censor_clouds_and_patch_skels(env):
    """处理包内所有 TextAsset（Spine .skel 动画提升 + CensorCloud JSON 迷雾清空）及关联 MonoBehaviour。"""
    skel_patched = 0
    cloud_cleared = 0
    all_promoted = {}

    for obj in env.objects:
        if obj.type.name != "TextAsset":
            continue
        data = obj.read()
        name = getattr(data, "m_Name", "") or ""
        script = getattr(data, "m_Script", None)
        if not isinstance(script, str) or not script:
            continue

        raw = script.encode("utf-8", "surrogateescape")

        # 1. Spine .skel 二进制骨骼
        if name.lower().endswith((".skel", ".skel.bytes")) or (
            len(raw) >= 32 and (b"4.2" in raw[8:20] or b"4.1" in raw[8:20])
        ):
            try:
                new_raw, promoted = patch_skel_v3_animations(raw)
            except ValueError:
                promoted = {}
                new_raw = raw
            if promoted:
                data.m_Script = new_raw.decode("utf-8", "surrogateescape")
                data.save()
                skel_patched += len(promoted)
                all_promoted.update(promoted)
                continue

        # 2. CensorCloud JSON 配置（{"skeletonName": "...", "clouds": [...]}）
        if raw[:1] == b"{" and b'"clouds"' in raw and b'"skeletonName"' in raw:
            try:
                parsed = json.loads(raw.decode("utf-8"))
            except Exception:
                parsed = None
            if (
                isinstance(parsed, dict)
                and "skeletonName" in parsed
                and isinstance(parsed.get("clouds"), list)
                and len(parsed["clouds"]) > 0
            ):
                parsed["clouds"] = []
                cleared_text = json.dumps(parsed, ensure_ascii=False, separators=(",", ":"))
                data.m_Script = cleared_text
                data.save()
                cloud_cleared += 1

    anim_ref_patched = 0
    if all_promoted:
        for obj in env.objects:
            if obj.type.name != "MonoBehaviour":
                continue
            raw_mb = obj.get_raw_data()
            patched_mb = patch_animation_reference_raw(raw_mb, all_promoted)
            if patched_mb is not None:
                obj.set_raw_data(patched_mb)
                anim_ref_patched += 1

    return skel_patched, anim_ref_patched, cloud_cleared


def apply_pc_exclusive_bundle(original_bundle_path, output_path, progress_callback=None):
    """对单个原版安卓 bundle 应用 PC 独占（_v3 / 去迷雾）无损转换并写出 LZ4 游戏缓存格式。

    返回:
      (True, 摘要字符串)   —— 成功写出重打包后的 __data
      (True, "NOOP")       —— 该 bundle 内未检出任何可提升的 _v3 / 迷雾条目（调用方可直接跳过装入）
      (False, 错误原因)     —— 加载、转换或头部校验失败
    """
    report = progress_callback or (lambda _msg: None)
    env = None
    try:
        if not os.path.isfile(original_bundle_path):
            return False, f"原版 bundle 文件不存在: {original_bundle_path}"

        report("正在解析原版资源包...")
        env = UnityPy.load(original_bundle_path)

        skel_anims, anim_refs, clouds = _clear_censor_clouds_and_patch_skels(env)
        redirected = _redirect_asset_bundle_container(env)
        tex_promoted = _promote_same_bundle_textures_and_sprites(env)

        total_changes = skel_anims + redirected + tex_promoted + clouds
        if total_changes == 0:
            report("该资源包无需转换，已跳过")
            return True, "NOOP"

        os.makedirs(os.path.dirname(output_path), exist_ok=True)
        part_path = output_path + ".part"
        report("正在重打包为游戏缓存格式...")
        try:
            with open(part_path, "wb") as f:
                env.file.save(f, packer="lz4")
        except Exception as e:
            _try_remove(part_path)
            return False, f"保存 bundle 失败: {e}"

        valid, reason = _validate_unityfs_header(part_path)
        if not valid:
            _try_remove(part_path)
            return False, f"写出后 UnityFS 完整性校验未通过: {reason}"

        try:
            os.replace(part_path, output_path)
        except OSError as e:
            _try_remove(part_path)
            return False, f"原子替换输出文件失败: {e}"

        summary = (
            f"OK: skel_anims={skel_anims}, anim_refs={anim_refs}, "
            f"container={redirected}, textures={tex_promoted}, clouds={clouds}"
        )
        report(summary)
        return True, summary
    except Exception:
        import traceback
        err = traceback.format_exc()
        report(f"处理 PC 独占资源包异常: {err}")
        return False, err
    finally:
        if env is not None:
            del env
        gc.collect()
