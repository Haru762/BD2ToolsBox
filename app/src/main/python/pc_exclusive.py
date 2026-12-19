"""官方 PC 独占资源（_v3 / 反和谐迷雾）自动发现与无损重打包引擎。

核心事实：
  1. 安卓 CDN 的 AssetBundle 已经内置完整的官方 PC 端 _v3 骨骼动画、部件贴图（原生 ASTC）
     与演出容器资产，只是手机端运行时请求无后缀、_v1 或 _v2 名称并叠加 CensorCloud 迷雾。
  2. 因此无需跨平台转码 PC DX11 纹素，直接在原版安卓 bundle 内做结构级提升即可零画质损失生效：
     - 保留 Spine 4.1 / 4.2 .skel 中的所有动画名，将 <base>_v3 的动画数据复制到已有的
       <base> / <base>_v1 / <base>_v2，使直接查找这些名称时也能播放 PC 动画。
     - <base>_v3 AnimationReferenceAsset 保持不变，低档位引用的 animationName 升级
       为 <base>_v3，不影响 3.5 版 _v3 prefab / 控制器对原动画名的查找。
     - 多档位容器包（CutScenes / Battle / GachaPickupGUI）：将 AssetBundle.m_Container 中
       无后缀、_v1 或 _v2 入口重定向至同包内的 _v3 资产；若同包内存在成对的 Texture2D /
       Sprite（如 pickup_char302_v2 ← pickup_char302_v3），直接复用 .resS 流指针，零重编码。
     - 全局反和谐迷雾包（CensorCloud/Entries）：将各骨骼 JSON TextAsset 的 "clouds" 置为空数组。
"""
import gc
import json
import os
import re
import struct
from collections import Counter

from UnityPy.helpers import TypeTreeHelper
TypeTreeHelper.read_typetree_boost = False
import UnityPy
UnityPy.config.FALLBACK_UNITY_VERSION = "2022.3.22f1"

from catalog_parser import Catalog
import catalog_indexer
from mod_diagnostics import enable_fast_lz4_packer, ensure_python_tempdir
from repacker.repacker import _validate_unityfs_header, _try_remove
from utils.spine_binary import (
    animation_name_spans, animation_record_spans, find_skel_after_slots_offset,
    find_skel_animations_offset,
)

PC_EXCLUSIVE_SCHEMA_VERSION = 1
PC_EXCLUSIVE_RULES_REVISION = 2
PC_EXCLUSIVE_CACHE_PREFIX = "pc_exclusive_targets_"

# catalog 地址中不带 _v3 后缀、但 .skel 内部实际含有 _v3 动画的静默骨骼词干种子
_SILENT_V3_SKEL_SEEDS = (
    ("char068002", "standing"),
    ("illust_dating12", "dating"),
    ("illust_dating21", "dating"),
    ("illust_dating23_1", "dating"),
    ("illust_dating23_2", "dating"),
    ("illust_dating24_1", "dating"),
    ("illust_dating24_2", "dating"),
)

# 已知虽有同角色过场 _v3、但站立立绘 .skel 自身不含 _v3 动画的词干（避免无意义的下载与 NOOP）
_KNOWN_NO_V3_SKEL_STEMS = frozenset({
    "char004292",
    "char065193",
    "char068092",
})

_CHAR_ID_RE = re.compile(r"char(\d{6})", re.IGNORECASE)
_SKEL_DEP_RE = re.compile(
    r"^common-skeleton-data_assets_skeletondata/([a-z0-9_]+)_[0-9a-f]{32}\.bundle$",
    re.IGNORECASE,
)
_V3_CONTAINER_EXTS = frozenset({"prefab", "playable", "asset", "png"})
_PROMOTION_SUFFIXES = ("", "_v1", "_v2")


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
                or f"{base_prefix}_v2.{ext}" in lower_set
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
    if cached.get("rulesRevision") != PC_EXCLUSIVE_RULES_REVISION:
        return None
    items = cached.get("items")
    return items if isinstance(items, list) else None


def load_or_build_pc_exclusive_targets(output_dir, quality, version, catalog_content):
    """带版本化磁盘缓存的 [discover_targets_from_catalog]。

    保持外层 schemaVersion=1 以兼容已发布 APK 的 Kotlin 端 LocalCatalogCacheReader，
    同时通过 targetsMap.rulesRevision 在热更调整筛选规则后自动淘汰旧缓存。
    """
    cached_items = load_cached_pc_exclusive_targets(output_dir, quality, version)
    if cached_items is not None:
        return cached_items
    stale_path = os.path.join(
        output_dir,
        catalog_indexer.cache_file_name(PC_EXCLUSIVE_CACHE_PREFIX, quality, version),
    )
    _try_remove(stale_path)
    payload = catalog_indexer._load_or_build_cached(
        output_dir,
        quality,
        version,
        PC_EXCLUSIVE_CACHE_PREFIX,
        "targetsMap",
        PC_EXCLUSIVE_SCHEMA_VERSION,
        lambda: {
            "rulesRevision": PC_EXCLUSIVE_RULES_REVISION,
            "items": discover_targets_from_catalog(catalog_content),
        },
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

def patch_skel_v3_animations(raw):
    """Copy _v3 payloads to existing lower-tier animations without changing names."""
    spans = animation_record_spans(raw)
    counts = Counter(name for name, _, _, _ in spans)
    view = memoryview(raw)
    promoted = {}
    replacements = {}
    for name, _, name_end, anim_end in spans:
        if not name.endswith("_v3") or counts[name] != 1:
            continue
        base = name[:-3]
        v3_payload = view[name_end:anim_end]
        for suffix in _PROMOTION_SUFFIXES:
            target = base + suffix
            if counts[target] == 1:
                replacements[target] = v3_payload
                promoted[target] = name

    if not promoted:
        return raw, {}
    output = bytearray()
    cursor = 0
    for name, _, name_end, anim_end in spans:
        if name in replacements:
            output.extend(view[cursor:name_end])
            output.extend(replacements[name])
            cursor = anim_end
    output.extend(view[cursor:])
    return bytes(output), promoted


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


def parse_animation_reference_raw(raw):
    """严格解析 AnimationReferenceAsset MonoBehaviour 的 ScriptableObject 原始布局。"""
    if len(raw) < 48 or raw[:12] != b"\x00" * 12:
        return None

    m_name, after_name = _read_aligned_unity_str(raw, 28)
    if not m_name or after_name + 12 > len(raw):
        return None
    _skel_file_id, skel_path_id = struct.unpack_from("<iq", raw, after_name)
    if skel_path_id == 0:
        return None

    anim_offset = after_name + 12
    anim_name, end_offset = _read_aligned_unity_str(raw, anim_offset)
    if anim_name != m_name or end_offset != len(raw):
        return None
    return m_name, anim_name, anim_offset


def patch_animation_reference_raw(raw, rewrite_map):
    """按 m_Name -> animationName 映射更新合法 AnimationReferenceAsset 的动画引用。

    ScriptableObject MonoBehaviour 二进制布局：
      [0:12]   m_GameObject PPtr (全 0)
      [12:16]  m_Enabled (uint8/int32)
      [16:28]  m_Script PPtr (fileID int32 + pathID int64)
      [28:p1]  m_Name (4B 对齐字符串，保持不变)
      [p1:p1+12] skeletonDataAsset PPtr (fileID int32 + pathID int64)
      [p1+12:end] animationName (4B 对齐字符串)
    """
    if not rewrite_map:
        return None
    parsed = parse_animation_reference_raw(raw)
    if parsed is None:
        return None
    m_name, anim_name, anim_offset = parsed
    if m_name not in rewrite_map or rewrite_map[m_name] == anim_name:
        return None
    return raw[:anim_offset] + _encode_aligned_unity_str(rewrite_map[m_name])


# ---------------------------------------------------------------------------
# AssetBundle 容器重定向、同包贴图流复用与 CensorCloud 清空
# ---------------------------------------------------------------------------

def _redirect_asset_bundle_container(env):
    """将 AssetBundle.m_Container 中无后缀、_v1 或 _v2 条目重定向至同包内的 _v3 条目。"""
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
            if sep and not prefix.endswith("_v3"):
                if prefix.endswith(("_v1", "_v2")):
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
    """同包的低档位 Texture2D / Sprite 直接复用 _v3 的流指针和属性。"""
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
            for suffix in _PROMOTION_SUFFIXES:
                target_entry = objs_by_lower.get(stem + suffix)
                if not target_entry:
                    continue
                base_obj, base_tt = target_entry
                merged_tt = dict(v3_tt)
                merged_tt["m_Name"] = base_tt["m_Name"]
                base_obj.save_typetree(merged_tt)
                patched += 1
    return patched


def _clear_censor_clouds_and_patch_skels(env):
    """提升 .skel 动画内容和动画引用，并清空 CensorCloud。"""
    skel_patched = 0
    cloud_cleared = 0
    all_promoted = {}
    animation_refs = []
    v3_ref_upgrades = {}

    for obj in env.objects:
        if obj.type.name != "MonoBehaviour":
            continue
        raw_mb = obj.get_raw_data()
        parsed = parse_animation_reference_raw(raw_mb)
        if parsed is None:
            continue
        animation_refs.append((obj, raw_mb))
        m_name, _anim_name, _anim_offset = parsed
        if m_name.endswith("_v3"):
            base = m_name[:-3]
            if base:
                for suffix in _PROMOTION_SUFFIXES:
                    v3_ref_upgrades[base + suffix] = m_name

    for obj in env.objects:
        if obj.type.name != "TextAsset":
            continue
        data = obj.read()
        name = getattr(data, "m_Name", "") or ""
        script = getattr(data, "m_Script", None)
        if not isinstance(script, (str, bytes)) or not script:
            continue

        raw = script.encode("utf-8", "surrogateescape") if isinstance(script, str) else script

        if (
            name.lower().endswith((".skel", ".skel.bytes")) or (
                len(raw) >= 32 and (b"4.2" in raw[8:20] or b"4.1" in raw[8:20])
            )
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
    rewrite_map = {**all_promoted, **v3_ref_upgrades}
    for obj, raw_mb in animation_refs:
        patched_mb = patch_animation_reference_raw(raw_mb, rewrite_map)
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
    orig_size = 0
    try:
        if not os.path.isfile(original_bundle_path):
            return False, f"原版 bundle 文件不存在: {original_bundle_path}"
        try:
            orig_size = os.path.getsize(original_bundle_path)
        except OSError:
            orig_size = 0

        out_dir = os.path.dirname(os.path.abspath(output_path))
        ensure_python_tempdir(out_dir)

        report("正在解析原版资源包...")
        env = UnityPy.load(original_bundle_path)

        skel_anims, anim_refs, clouds = _clear_censor_clouds_and_patch_skels(env)
        redirected = _redirect_asset_bundle_container(env)
        tex_promoted = _promote_same_bundle_textures_and_sprites(env)

        total_changes = skel_anims + anim_refs + redirected + tex_promoted + clouds
        if total_changes == 0:
            report("该资源包无需转换，已跳过")
            return True, "NOOP"

        os.makedirs(out_dir, exist_ok=True)
        ensure_python_tempdir(out_dir)
        enable_fast_lz4_packer()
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
        _close_unity_env(env)
        if env is not None:
            del env
        if orig_size >= 8 * 1024 * 1024:
            gc.collect()


def _close_unity_env(env):
    """显式关闭 UnityPy 大包溢出临时文件，避免 GC 时产生 ResourceWarning 或延迟释放 fd。"""
    if env is None:
        return
    seen = set()
    candidates = []
    top_file = getattr(env, "file", None)
    if top_file is not None:
        candidates.append(top_file)
    files_map = getattr(env, "files", None)
    if isinstance(files_map, dict):
        candidates.extend(files_map.values())
    for item in candidates:
        if item is None or id(item) in seen:
            continue
        seen.add(id(item))
        spill = getattr(item, "_spill_file", None)
        if spill is not None:
            try:
                spill.close()
            except Exception:
                pass
            item._spill_file = None
