# ---------------------------------------------------------------------------
# 来源与许可
#
# 本文件的纹理 ASTC 编码调用方式（libastcenc 的 ctypes 结构布局与调用序列）
# 与 Spine 资产合并的输出格式对齐 Arm astc-encoder 与 Spine atlas 的公开规格。
# 历史上参考过 kxdekxde/browndust2-repacker-android（GPL-3.0）项目的做法，
# 本文件为全新实现：模块结构、文件索引、合并计划、压缩管线与内存管理均为
# 本项目原创，不再保留其任何代码。
# 本项目整体按 GPL-3.0 分发（见仓库根 LICENSE）。
# ---------------------------------------------------------------------------
"""Unity bundle 重打包器：把 mod 的资产替换进原版 bundle。

管线（repack_bundle）：
  1. Spine 预处理 —— mod 贴图页多于原版时先两两横向拼接对齐页数
  2. 文件分类 —— json（转 skel）/ png（ASTC 或 RGBA32）/ 其它文本
  3. 逐类替换 —— 写回 Texture2D / TextAsset 对象
  4. lz4 保存

内存是这个模块的第一约束：一个 bundle 里可能有一百多张贴图，逐张
处理完成即写回即释放，峰值压在几张图的量级。
"""
import atexit
import ctypes
import gc
import json
import math
import os
import re
import tempfile
import threading
from ctypes import (POINTER, Structure, byref, c_float, c_int, c_size_t,
                    c_ubyte, c_uint, c_void_p)
from concurrent.futures import FIRST_COMPLETED, wait
from contextlib import closing

from PIL import Image

from .astc_runtime import AstcRuntime, astc_thread_limit
from .json_to_skel import json_to_skel, skel_referenced_regions, transcode_skel_bytes
from mod_diagnostics import enable_fast_lz4_packer, ensure_python_tempdir
from resolver import SPECIAL_ILLUST_ADDRESS_TO_ASSET, asset_name_candidates
from utils.atlas_operations import (
    _shift_bounds, atlas_page_indices, page_header_lines, page_pma, parse_atlas_file,
)
from utils.file_operations import find_file_case_insensitive  # noqa: F401 兼容导入
from utils.image_operations import open_image_rgba_or_repair
from utils.spine_binary import spine_binary_version

from UnityPy.helpers import TypeTreeHelper
TypeTreeHelper.read_typetree_boost = False
import UnityPy
UnityPy.config.FALLBACK_UNITY_VERSION = '2022.3.22f1'

# Unity 的纹理格式枚举值（写回 Texture2D 用）
TEXTURE_FORMAT_ASTC_RGB_4X4 = 48
TEXTURE_FORMAT_RGBA32 = 4


# ---------------------------------------------------------------------------
# libastcenc 的 ctypes 绑定
# ---------------------------------------------------------------------------

_astcenc = None          # 加载成功 = 库句柄；加载失败 = False（只试一次）
_astcenc_types = {}
_astcenc_lock = threading.Lock()
_astc_runtime = AstcRuntime(astc_thread_limit())
atexit.register(_astc_runtime.close)


def _load_astcenc():
    """懒加载 libastcenc.so 并声明用到的 C 接口。失败记 False 不重试。"""
    if _astcenc is not None:
        return _astcenc or None
    with _astcenc_lock:
        if _astcenc is not None:
            return _astcenc or None
        return _bind_astcenc()


def _bind_astcenc():
    global _astcenc
    try:
        lib = ctypes.cdll.LoadLibrary("libastcenc.so")
    except OSError as e:
        print(f"FATAL: Could not load libastcenc.so. Make sure it's in jniLibs. Error: {e}")
        _astcenc = False
        return None

    t = _astcenc_types
    t['SUCCESS'] = 0
    t['PRF_LDR_SRGB'] = 0
    t['PRE_FAST'] = 10.0
    t['TYPE_U8'] = 0
    t['FLG_USE_DECODE_UNORM8'] = 1 << 1

    class Swizzle(Structure):
        _fields_ = [("r", c_uint), ("g", c_uint), ("b", c_uint), ("a", c_uint)]
    class Config(Structure):
        # 布局是 astc-encoder 4.x 的公开 ABI；字段名照上游头文件
        _fields_ = [
            ("profile", c_uint), ("flags", c_uint), ("block_x", c_uint),
            ("block_y", c_uint), ("block_z", c_uint), ("cw_r_weight", c_float),
            ("cw_g_weight", c_float), ("cw_b_weight", c_float), ("cw_a_weight", c_float),
            ("a_scale_radius", c_uint), ("rgbm_m_scale", c_float),
            ("tune_partition_count_limit", c_uint), ("tune_2partition_index_limit", c_uint),
            ("tune_3partition_index_limit", c_uint), ("tune_4partition_index_limit", c_uint),
            ("tune_block_mode_limit", c_uint), ("tune_refinement_limit", c_uint),
            ("tune_candidate_limit", c_uint), ("tune_2partitioning_candidate_limit", c_uint),
            ("tune_3partitioning_candidate_limit", c_uint), ("tune_4partitioning_candidate_limit", c_uint),
            ("tune_db_limit", c_float), ("tune_mse_overshoot", c_float),
            ("tune_2partition_early_out_limit_factor", c_float),
            ("tune_3partition_early_out_limit_factor", c_float),
            ("tune_2plane_early_out_limit_correlation", c_float),
            ("tune_search_mode0_enable", c_float),
            ("progress_callback", c_void_p),
        ]
    class Image(Structure):
        _fields_ = [
            ("dim_x", c_uint), ("dim_y", c_uint), ("dim_z", c_uint),
            ("data_type", c_uint), ("data", POINTER(c_void_p)),
        ]
    t['Config'], t['Image'], t['Swizzle'] = Config, Image, Swizzle

    lib.astcenc_config_init.argtypes = [c_uint, c_uint, c_uint, c_uint, c_float, c_uint, POINTER(Config)]
    lib.astcenc_config_init.restype = c_int
    lib.astcenc_context_alloc.argtypes = [POINTER(Config), c_uint, POINTER(c_void_p)]
    lib.astcenc_context_alloc.restype = c_int
    lib.astcenc_compress_image.argtypes = [c_void_p, POINTER(Image), POINTER(Swizzle), POINTER(c_ubyte), c_size_t, c_uint]
    lib.astcenc_compress_image.restype = c_int
    lib.astcenc_compress_reset.argtypes = [c_void_p]
    lib.astcenc_compress_reset.restype = c_int
    lib.astcenc_context_free.argtypes = [c_void_p]
    lib.astcenc_context_free.restype = None
    lib.astcenc_get_error_string.argtypes = [c_int]
    lib.astcenc_get_error_string.restype = ctypes.c_char_p

    _astcenc = lib
    return lib


def _astcenc_error(lib, status):
    return lib.astcenc_get_error_string(status).decode('utf-8')


def compress_image_astc(image_bytes, width, height, block_x, block_y):
    """把 RGBA 字节压成 ASTC 块数据。返回 (数据, None) 或 (None, 错误)。

    用途：mod 的 PNG 转 ASTC 写回 Texture2D。图先上下翻转（Unity 纹理
    行序与 PNG 相反）由调用方做，这里只管压缩。
    """
    lib = _load_astcenc()
    if not lib:
        return None, "libastcenc.so could not be loaded."
    t = _astcenc_types

    with _astc_runtime.reserve_threads(allow_parallel=width * height >= 256 * 256) as threads:
        key = (lib, block_x, block_y, threads)
        context = _astc_runtime.take_context(key)
        if context is None:
            config = t['Config']()
            status = lib.astcenc_config_init(
                t['PRF_LDR_SRGB'], block_x, block_y, 1, t['PRE_FAST'],
                t['FLG_USE_DECODE_UNORM8'], byref(config))
            if status != t['SUCCESS']:
                return None, f"astcenc_config_init failed: {_astcenc_error(lib, status)}"

            context = c_void_p()
            status = lib.astcenc_context_alloc(byref(config), threads, byref(context))
            if status != t['SUCCESS']:
                return None, f"astcenc_context_alloc failed: {_astcenc_error(lib, status)}"

        reusable = False
        try:
            data_ptr = (c_void_p * 1)(ctypes.cast(image_bytes, c_void_p))
            image = t['Image'](width, height, 1, t['TYPE_U8'], data_ptr)
            swizzle = t['Swizzle'](r=0, g=1, b=2, a=3)
            blocks_x = (width + block_x - 1) // block_x
            blocks_y = (height + block_y - 1) // block_y
            buf_size = blocks_x * blocks_y * 16
            out = (c_ubyte * buf_size)()

            def compress(index):
                return lib.astcenc_compress_image(context, byref(image), byref(swizzle),
                                                  out, buf_size, index)

            for status in _astc_runtime.run_team(threads, compress):
                if status != t['SUCCESS']:
                    return None, f"astcenc_compress_image failed: {_astcenc_error(lib, status)}"
            reusable = lib.astcenc_compress_reset(context) == t['SUCCESS']
            return bytes(out), None
        finally:
            if reusable:
                _astc_runtime.recycle_context(key, context)
            else:
                lib.astcenc_context_free(context)


# ---------------------------------------------------------------------------
# 工作目录索引
# ---------------------------------------------------------------------------

# T62：目录级媒体扫描隔离标记（.nomedia）与历史忽略项不参与资源枚举/索引/重打包。
IGNORED_ENTRY_NAMES = frozenset({'.nomedia', '.modfile'})


def should_ignore_entry(name):
    """该条目是否应从 MOD 资源枚举/索引/重打包输入中排除。

    `.nomedia` 是 T62 新增的目录级媒体扫描隔离标记：它必须**恰好**是 `.nomedia`
    （`.nomedia.txt` 不算），且不参与生成产物内容、不导致假「MOD 已修改」。
    """
    return name in IGNORED_ENTRY_NAMES


def _parse_special_modfile(filepath):
    """Parse optional BrownDustX v2 JSON `.modfile` modify mappings.

    Example:
      {"version": 2, "type": "special", "modify": [{"original": "bg", "assetName": "wallpaper.png"}]}
    Returns list of (original_sprite_lower, asset_leaf_lower) tuples.
    """
    try:
        if not os.path.isfile(filepath) or os.path.getsize(filepath) <= 2:
            return []
        with open(filepath, "r", encoding="utf-8-sig") as f:
            doc = json.load(f)
        if not isinstance(doc, dict):
            return []
        modify = doc.get("modify")
        if not isinstance(modify, list):
            return []
        rules = []
        for item in modify:
            if not isinstance(item, dict):
                continue
            orig = str(item.get("original") or "").strip().lower()
            asset = os.path.basename(str(item.get("assetName") or "").replace("\\", "/")).strip().lower()
            if orig and asset:
                rules.append((orig, asset))
        return rules
    except Exception:
        return []


def _build_file_index(working_dir):
    """一次遍历建好文件索引，取代反复 os.walk。

    返回 {'skel_json': {词干: (类型, 路径, 目录)}, 'spine_stems': {词干: 目录},
          'modfile_stems': [词干], 'dir_modfiles': {目录: [词干]},
          'dir_special_modifies': {目录: [(mf_stem, orig_sprite, asset_leaf)]},
          'all_files': [路径]}。
    `.old` 备份目录、与 `Mod/` 并存的 BepInEx `Original/` 备份目录及 `.nomedia`/`.modfile` 标记跳过。
    """
    index = {
        'skel_json': {}, 'spine_stems': {},
        'modfile_stems': [], 'dir_modfiles': {},
        'dir_special_modifies': {}, 'all_files': []
    }
    for root, dirs, files in os.walk(working_dir):
        lower_dirs = {d.lower() for d in dirs}
        skip_original = 'mod' in lower_dirs and 'original' in lower_dirs
        dirs[:] = sorted(
            d for d in dirs
            if d.lower() != '.old' and not (skip_original and d.lower() == 'original')
        )
        abs_root = os.path.abspath(root)
        for f in sorted(files):
            lowered = f.lower()
            if lowered.endswith('.modfile') and lowered != '.modfile':
                mf_stem = os.path.splitext(lowered)[0]
                index['modfile_stems'].append(mf_stem)
                index['dir_modfiles'].setdefault(abs_root, []).append(mf_stem)
                mf_path = os.path.join(root, f)
                for orig_sprite, asset_leaf in _parse_special_modfile(mf_path):
                    index['dir_special_modifies'].setdefault(abs_root, []).append(
                        (mf_stem, orig_sprite, asset_leaf)
                    )
                continue
            if lowered == '.bd2_bake_skin.txt' or should_ignore_entry(f) or lowered.endswith(('.png~', '.jsonbk', '.skelbk', '.ini')):
                continue
            filepath = os.path.join(root, f)
            index['all_files'].append(filepath)
            if lowered.endswith(('.skel', '.skel.bytes', '.json')):
                is_json = lowered.endswith('.json')
                stem = lowered[:lowered.rindex('.json' if is_json else '.skel')]
                ftype = 'json' if is_json else 'skel'
                index['skel_json'].setdefault(stem, (ftype, filepath, root))
                index['spine_stems'].setdefault(stem, root)
            elif lowered.endswith(('.atlas', '.atlas.txt')):
                stem = lowered[:lowered.rindex('.atlas')]
                index['spine_stems'].setdefault(stem, root)
    return index


def _asset_objects(asset_map, target_asset_name, type_name=None):
    """按名取对象列表，可再按类型过滤。"""
    objects = list(asset_map.get(target_asset_name, []))
    if type_name:
        objects = [obj for obj in objects if obj.type.name == type_name]
    return objects


# ---------------------------------------------------------------------------
# Spine 贴图合并（mod 页数 > 原版时压回原页数）
# ---------------------------------------------------------------------------

class RepackFailure(ValueError):
    pass


def _normalize_atlas_page_headers(script: str, asset_map=None) -> str:
    """将 .atlas 文本中的贴图页头文件名（如 Char000104.PNG）统一规范化为小写。

    Unity bundle 内的原版 Texture2D m_Name 均为小写，规范化页头后用户无需再手动
    把 .atlas 内引用的 .png 改成小写。
    """
    lines = script.splitlines(keepends=True)
    for index in atlas_page_indices(lines):
        line = lines[index]
        name = line.strip().lstrip('\ufeff').lower()
        if not name.endswith('.png'):
            continue
        if asset_map:
            stem = os.path.basename(name.replace('\\', '/'))[:-4]
            target = _find_texture_target(asset_map, stem)
            if target:
                name = target if target.endswith('.png') else target + '.png'
        ending = line[len(line.rstrip('\r\n')):]
        lines[index] = name + ending
    return ''.join(lines)


def _collect_skeleton_region_refs(atlas_filepath):
    """Collect atlas region names referenced by the sibling .skel or .json skeleton."""
    directory = os.path.dirname(atlas_filepath)
    if not directory or not os.path.isdir(directory):
        return set()
    base = os.path.basename(atlas_filepath)
    low = base.lower()
    if low.endswith('.atlas.txt'):
        stem = low[:-10]
    elif low.endswith('.atlas'):
        stem = low[:-6]
    else:
        return set()
    candidates = {name.lower(): os.path.join(directory, name)
                  for name in os.listdir(directory)
                  if os.path.isfile(os.path.join(directory, name))}
    for ext in ('.skel', '.skel.bytes'):
        skel_path = candidates.get(stem + ext)
        if skel_path:
            try:
                with open(skel_path, 'rb') as f:
                    return skel_referenced_regions(f.read())
            except Exception:
                return set()
    json_path = candidates.get(stem + '.json')
    if json_path:
        try:
            with open(json_path, 'r', encoding='utf-8-sig') as f:
                data = json.load(f)
            refs = set()
            skins = data.get('skins')
            skin_list = skins if isinstance(skins, list) else (
                [{'attachments': v} for v in skins.values()] if isinstance(skins, dict) else ()
            )
            for skin in skin_list:
                if not isinstance(skin, dict):
                    continue
                for atts in (skin.get('attachments') or {}).values():
                    if not isinstance(atts, dict):
                        continue
                    for att_name, att in atts.items():
                        if not isinstance(att, dict):
                            continue
                        kind = att.get('type', 'region')
                        if kind in ('region', 'mesh') and not att.get('sequence'):
                            ref = att.get('path') or att_name
                            if isinstance(ref, str) and ref:
                                refs.add(ref)
            return refs
        except Exception:
            return set()
    return set()


def _normalize_region_key(name):
    low = name.strip().lower()
    return low[:-4] if low.endswith('.png') else low


def _ensure_atlas_region_aliases(atlas_text, referenced_regions, report=None):
    """Clone atlas region entries for skeleton refs that only differ by .png suffix or case.

    PC BrownDustX falls back to stripping '.png' when looking up atlas regions, whereas native
    Android Spine-Unity AtlasAttachmentLoader throws 'Region not found in atlas' and black-screens.
    """
    if not atlas_text or not referenced_regions:
        return atlas_text
    lines = atlas_text.splitlines(True)
    if not lines:
        return atlas_text
    default_eol = '\r\n' if '\r\n' in atlas_text else '\n'
    starts = list(atlas_page_indices(lines))
    if not starts:
        return atlas_text

    exact_regions = set()
    norm_regions = {}  # norm_key -> (insert_after_line_idx, attr_lines, canonical_name)
    for start, end in zip(starts, starts[1:] + [len(lines)]):
        idx = start + 1
        while idx < end and ':' in lines[idx]:
            idx += 1
        while idx < end:
            stripped = lines[idx].strip()
            if not stripped:
                idx += 1
                continue
            region_name = stripped
            attr_start = idx + 1
            attr_end = attr_start
            while attr_end < end and lines[attr_end].strip() and ':' in lines[attr_end]:
                attr_end += 1
            exact_regions.add(region_name)
            norm_key = _normalize_region_key(region_name)
            if norm_key and norm_key not in norm_regions:
                attr_lines = []
                for ln in lines[attr_start:attr_end]:
                    attr_lines.append(ln if ln.endswith(('\n', '\r')) else ln + default_eol)
                norm_regions[norm_key] = (attr_end, attr_lines, region_name)
            idx = attr_end

    missing = sorted(r for r in referenced_regions if r not in exact_regions)
    if not missing:
        return atlas_text

    inserts = {}  # line_idx -> list[str]
    added = []
    for ref in missing:
        hit = norm_regions.get(_normalize_region_key(ref))
        if not hit:
            continue
        insert_at, attr_lines, canonical = hit
        block = [ref + default_eol, *attr_lines]
        inserts.setdefault(insert_at, []).extend(block)
        added.append(f"{ref} -> {canonical}")

    if not inserts:
        return atlas_text

    # Ensure line immediately preceding an insertion ends with a newline.
    out = []
    for i, ln in enumerate(lines):
        if i in inserts:
            if out and not out[-1].endswith(('\n', '\r')):
                out[-1] = out[-1] + default_eol
            out.extend(inserts[i])
        out.append(ln)
    if len(lines) in inserts:
        if out and not out[-1].endswith(('\n', '\r')):
            out[-1] = out[-1] + default_eol
        out.extend(inserts[len(lines)])

    if report:
        preview = ", ".join(added[:5]) + ("..." if len(added) > 5 else "")
        report(f"Added {len(added)} atlas region alias(es) to match skeleton references: {preview}")
    return ''.join(out)


def _official_atlas_page_stems(asset_map, stem, target_stem):
    """Return lower-cased texture stems actually referenced by the original bundle's .atlas."""
    candidates = []
    for base in (target_stem, stem):
        if not base:
            continue
        low = base.lower()
        for suffix in ('.atlas', '.atlas.txt'):
            key = f'{low}{suffix}'
            if key not in candidates:
                candidates.append(key)
    pages = set()
    for key in candidates:
        for obj in asset_map.get(key, ()):
            if obj.type.name != 'TextAsset':
                continue
            try:
                script = getattr(obj.read(), 'm_Script', None)
            except Exception:
                continue
            if isinstance(script, bytes):
                text = script.decode('utf-8', errors='replace')
            elif isinstance(script, str):
                text = script
            else:
                continue
            lines = text.splitlines()
            for idx in atlas_page_indices(lines):
                page_name = _atlas_page_name(lines[idx])
                if page_name:
                    pages.add(page_name[:-4] if page_name.endswith('.png') else page_name)
    return pages


def _find_texture_target(asset_map, stem):
    for name in asset_name_candidates(stem):
        for candidate in (name, name + '.png'):
            if _asset_objects(asset_map, candidate, "Texture2D"):
                return candidate
    return None


_PAGE_NUMBER = r'(?:_([2-9]|[1-9]\d+))?'


def _atlas_in_dir(directory, stem):
    names = {name.lower(): name for name in sorted(os.listdir(directory))
             if os.path.isfile(os.path.join(directory, name))}
    stem = stem.lower()
    name = names.get(f"{stem}.atlas") or names.get(f"{stem}.atlas.txt")
    return os.path.join(directory, name) if name else None


def _atlas_page_name(name):
    basename = os.path.basename(name.replace('\\', '/')).lower()
    return basename if basename.endswith('.png') else basename + '.png'


def _ordered_atlas_pages(atlas_db):
    pages, seen = [], set()
    for key, page in atlas_db.items():
        name = _atlas_page_name(key)
        if name in seen:
            raise RepackFailure(f"Duplicate Spine atlas page basename: {name}")
        seen.add(name)
        pages.append((name, page))
    return pages


def _declared_page_size(page):
    """Return a valid positive ``size: W, H`` atlas declaration, if present."""
    line = page.get('headers', {}).get('size')
    if not line:
        return None
    _, separator, value = line.partition(':')
    if not separator:
        return None
    parts = value.split(',')
    if len(parts) != 2:
        return None
    try:
        width, height = (int(part.strip()) for part in parts)
    except ValueError:
        return None
    return (width, height) if width > 0 and height > 0 else None


def _is_power_of_two(n):
    return n > 0 and (n & (n - 1)) == 0


def _is_compatible_atlas_page_size(declared_size, image_size):
    """Return True if actual PNG dimensions are safe for the declared Spine atlas header.

    Spine computes normalized UVs `[0..1]` by dividing region pixel bounds by the
    atlas `size: W, H` header. Thus:
      1) Exact match or uniform aspect-ratio scaling (0.5x/2x SD/HD) is always valid.
      2) Full-canvas rescaling to a nearby Power-of-Two texture (e.g. 1937x1032 ->
         2048x1024) preserves normalized UVs without garbling, whereas missing-page
         half-width mismatches (e.g. 8192x4096 -> 4096x4096, ratio 0.5) must fail.
    """
    if image_size == declared_size:
        return True
    width, height = declared_size
    image_width, image_height = image_size
    if image_width * height == image_height * width:
        return True
    if _is_power_of_two(image_width) and _is_power_of_two(image_height):
        if 0.65 * width <= image_width <= 1.6 * width and 0.65 * height <= image_height <= 1.6 * height:
            return True
    return False


def _page_order(stem, path):
    name = os.path.basename(path)
    if name.lower() == f"{stem.lower()}.png":
        return 0
    match = re.search(r'_(\d+)\.png$', name, re.IGNORECASE)
    return int(match.group(1)) if match else float('inf')


def _layout_atlas_bucket(group, images, max_row_width=4096):
    """Compute (canvas_size, placements) for merging `group` PNG pages into one atlas page.

    - When `len(group) <= 2` or single-row width `<= max_row_width`, stack horizontally
      in 1 row (preserving legacy behavior & unit test dimensions).
    - When `len(group) >= 3` and single-row width exceeds `max_row_width`, wrap into a
      compact 2D grid (`cols = ceil(sqrt(n))`) so merged pages stay within mobile GPU
      texture limits (e.g. 4 x 2048x2048 -> 4096x4096 instead of 8192x2048).
    """
    total_w = sum(images[name].width for name in group)
    if len(group) <= 2 or total_w <= max_row_width:
        placements = []
        x = 0
        max_h = 0
        for name in group:
            im = images[name]
            placements.append((name, x, 0))
            x += im.width
            if im.height > max_h:
                max_h = im.height
        return (x, max_h), placements

    cols = max(2, int(math.ceil(math.sqrt(len(group)))))
    placements = []
    canvas_w = 0
    y = 0
    for start in range(0, len(group), cols):
        row = group[start:start + cols]
        x = 0
        row_h = 0
        for name in row:
            im = images[name]
            placements.append((name, x, y))
            x += im.width
            if im.height > row_h:
                row_h = im.height
        if x > canvas_w:
            canvas_w = x
        y += row_h
    return (canvas_w, y), placements


def _merge_spine_assets(mod_dir_path, base_name, target_count, report, out_stem=None):
    """把 <base>_N.png（或 .atlas 引用的自定义命名贴图页）合并/重命名为 <= target_count 张官方槽位贴图。

    合并策略：按序轮流分桶（第 i 张进 i % slot_count 桶），桶内拼接（超 4096 宽度的多图自动
    排为 2D 网格防超移动端 GPU 上限），同步偏移 bounds/xy 并重写 .atlas 页头。返回 None 成功、字符串失败。
    """
    report(f"Starting Spine asset merge for '{base_name}' in temporary directory.")
    base_lower = base_name.lower()
    out_lower = (out_stem or base_name).lower()

    atlas_path = _atlas_in_dir(mod_dir_path, base_name)
    if not atlas_path or target_count < 1:
        return f"Missing PNG or atlas pages for {base_name}."

    atlas_db, err = parse_atlas_file(atlas_path)
    if err or not atlas_db:
        return f"FAILED: Could not parse atlas file: {err}"
    atlas_db_lower = {}
    for name, page in atlas_db.items():
        page_name = _atlas_page_name(name)
        if page_name in atlas_db_lower:
            return f"Atlas pages have duplicate basenames for {base_name}."
        atlas_db_lower[page_name] = page

    png_pattern = re.compile(rf'^{re.escape(base_name)}{_PAGE_NUMBER}\.png$', re.IGNORECASE)
    pngs = [
        os.path.join(mod_dir_path, f)
        for f in os.listdir(mod_dir_path)
        if os.path.isfile(os.path.join(mod_dir_path, f))
        and (png_pattern.match(f) or f.lower() in atlas_db_lower)
    ]
    if not pngs:
        return f"Missing PNG or atlas pages for {base_name}."

    disk_by_name = {}
    for path in pngs:
        name = os.path.basename(path).lower()
        if name in disk_by_name:
            return f"PNG pages have duplicate basenames for {base_name}."
        disk_by_name[name] = path
    missing = [name for name in atlas_db_lower if name not in disk_by_name]
    if missing:
        return f"Atlas pages do not match PNGs for {base_name}: missing {', '.join(missing)}."

    slot_count = min(len(atlas_db_lower), target_count)
    expected_slot_names = [
        f"{out_lower}.png" if i == 0 else f"{out_lower}_{i + 1}.png"
        for i in range(slot_count)
    ]
    names_already_canonical = set(atlas_db_lower.keys()).issubset(set(expected_slot_names))

    # Extra matching PNGs are often stale leftovers from a previous merge. Ignore
    # them, but validate referenced pages before returning from a no-op merge so
    # corruption still fails in the Spine preprocessing phase when a merge was due.
    unreferenced = [path for name, path in disk_by_name.items() if name not in atlas_db_lower]
    should_validate = len(pngs) > target_count
    if len(atlas_db_lower) <= target_count and names_already_canonical:
        if should_validate:
            images = {}
            try:
                for name in atlas_db_lower:
                    images[name] = open_image_rgba_or_repair(disk_by_name[name])
            except Exception as e:
                return (f"FAILED: Could not decode image file '{os.path.basename(disk_by_name[name])}'. "
                        f"The PNG stream might be corrupted or in an unsupported format. Error: {e}")
            finally:
                for image in images.values():
                    image.close()
        for path in unreferenced:
            os.remove(path)
        return None

    for path in unreferenced:
        os.remove(path)
    all_follow_stem = all(png_pattern.match(name) for name in atlas_db_lower)
    pngs = [disk_by_name[name] for name in atlas_db_lower]
    if all_follow_stem:
        # _2 排在 _10 前面；主图（无后缀）排最前
        pngs.sort(key=lambda path: _page_order(base_name, path))

    if len(pngs) <= target_count and names_already_canonical:
        return None

    report(f"Merging {len(pngs)} textures down to {slot_count}.")

    # 全部先解码（要拼的图必须在内存里凑齐；坏图尽早报）
    images = {}
    try:
        for p in pngs:
            images[os.path.basename(p).lower()] = open_image_rgba_or_repair(p)
    except Exception as e:
        for img in images.values():
            img.close()
        return (f"FAILED: Could not decode image file '{os.path.basename(p)}'. "
                f"The PNG stream might be corrupted or in an unsupported format. Error: {e}")

    # 轮流分桶：桶 i 收第 i、i+slot_count、… 张
    buckets = [[] for _ in range(slot_count)]
    for i, p in enumerate(pngs):
        buckets[i % slot_count].append(os.path.basename(p).lower())

    merged_names = {f"{out_lower}.png" if i == 0 else f"{out_lower}_{i + 1}.png"
                    for i in range(slot_count)}

    try:
        if any(len({page_pma(atlas_db_lower[name]) for name in group}) > 1 for group in buckets):
            return "Cannot merge premultiplied and straight-alpha atlas pages."
        blocks = []
        temp_outputs = []
        try:
            for i, group in enumerate(buckets):
                if not group:
                    continue
                out_name = f"{out_lower}.png" if i == 0 else f"{out_lower}_{i + 1}.png"
                page = atlas_db_lower[group[0]]
                out_path = os.path.join(mod_dir_path, out_name)
                size, placements = _layout_atlas_bucket(group, images)
                sprite_parts = []
                temp = tempfile.NamedTemporaryFile(
                    mode='wb', dir=mod_dir_path, prefix='.spine-merge-',
                    suffix='.png', delete=False
                )
                temp.close()
                temp_outputs.append((temp.name, out_path))
                with Image.new('RGBA', size) as merged:
                    for name, dx, dy in placements:
                        img = images[name]
                        merged.paste(img, (dx, dy))
                        sprites = atlas_db_lower[name]['sprites']
                        if sprites:
                            sprite_parts.append(_shift_bounds(sprites, dx, dy) if (dx or dy) else sprites)
                    merged.save(temp.name)
                blocks.append('\n'.join([out_name, *page_header_lines(page, size), *sprite_parts]))

            for temp_path, out_path in temp_outputs:
                os.replace(temp_path, out_path)
                report(f"Saved merged image: {out_path}")
        finally:
            for temp_path, _ in temp_outputs:
                if os.path.exists(temp_path):
                    _try_remove(temp_path)

        with open(atlas_path, 'w', encoding='utf-8') as f:
            f.write('\n\n'.join(blocks))
        report(f"Wrote final atlas file to: {atlas_path}")

        # 删掉没进合并产物的原图（产物名与原图名可能重合，只删多余的）
        report("Cleaning up original, unmerged texture files...")
        for p in pngs:
            name = os.path.basename(p)
            if name not in merged_names and (name.lower() not in merged_names
                                             or not os.path.exists(p)
                                             or not os.path.samefile(p, os.path.join(mod_dir_path, name.lower()))):
                if os.path.exists(p):
                    os.remove(p)
        return None
    finally:
        for img in images.values():
            img.close()
        del images


# ---------------------------------------------------------------------------
# 纹理压缩 worker
# ---------------------------------------------------------------------------

def _compress_texture_worker(args):
    """解码一张 PNG → 上下翻转 → ASTC 压缩。

    args: (mod路径, 目标资产名, block_x, block_y)
    返回 {success, target_asset_name, mod_filepath, compressed_data, width, height, error}
    """
    mod_filepath, target_asset_name, block_x, block_y = args
    result = {
        'success': False, 'target_asset_name': target_asset_name,
        'mod_filepath': mod_filepath, 'compressed_data': None,
        'width': 0, 'height': 0, 'error': None,
    }
    try:
        with closing(open_image_rgba_or_repair(mod_filepath)) as img:
            result['width'], result['height'] = img.size
            # Unity 纹理行序与 PNG 相反，压之前先翻
            with closing(img.transpose(Image.FLIP_TOP_BOTTOM)) as flipped:
                pixels = flipped.tobytes()
        compressed, err = compress_image_astc(
            pixels, result['width'], result['height'], block_x, block_y)
        if err:
            result['error'] = err
        else:
            result['success'] = True
            result['compressed_data'] = compressed
    except Exception as e:
        result['error'] = str(e)
    return result


# ---------------------------------------------------------------------------
# 主入口
# ---------------------------------------------------------------------------

def _write_astc_texture(obj, compressed, width, height):
    """把 ASTC 数据写回一个 Texture2D 对象。"""
    data = obj.read()
    data.m_TextureFormat = TEXTURE_FORMAT_ASTC_RGB_4X4
    data.image_data = compressed
    data.m_CompleteImageSize = len(compressed)
    data.m_Width = width
    data.m_Height = height
    data.m_MipCount = 1
    _detach_stream(data)
    data.save()


def _write_rgba_texture(obj, image):
    """把 PIL 图写回一个 Texture2D 对象（RGBA32，未压缩）。"""
    data = obj.read()
    data.m_TextureFormat = TEXTURE_FORMAT_RGBA32
    data.image = image
    data.m_MipCount = 1
    _detach_stream(data)
    data.save()


def _write_text_asset(obj, script_text):
    """把文本写回一个 TextAsset 对象。"""
    data = obj.read()
    data.m_Script = script_text
    data.save()


def _replace_sprite_atlas_entries(env, replacements, use_astc, report, edited_textures):
    """Compose all matching sprites into each atlas page before writing that page.

    ObjectReader.read() still reads the original bytes after save(), so writing
    a page once per sprite would silently lose every edit except the last one.
    Supports both in-bundle Sprite objects AND `.spriteatlasv2` bundles whose
    Sprite objects live in an external bundle (`m_FileID != 0`), using
    `SpriteAtlas.m_PackedSpriteNamesToIndex` positional mapping.
    """
    if not replacements:
        return False
    wanted, aliases = {}, []
    for png_path, stems in replacements:
        for stem in stems:
            if wanted.setdefault(stem, png_path) != png_path:
                raise RepackFailure(f"Multiple mod images target SpriteAtlas sprite {stem!r}")
            if len(_sprite_names(stem)) > 1:
                aliases.append(stem)

    import unpacker  # noqa: F401  registers the ASTC decoder used by UnityPy

    matches = []
    atlases = []
    for obj in env.objects:
        if obj.type.name == "SpriteAtlas":
            atlases.append(obj)
        elif obj.type.name == "Sprite":
            name = _peek_name(obj)
            lower = name.lower() if name else ""
            if lower in wanted or (lower == "bg_eventpack" and ("bg" in wanted or aliases)):
                data = obj.read()
                matches.append((data.m_RenderDataKey, lower))
    if not atlases:
        return False

    pages = {}
    regions = []
    seen_atlas_idx = set()
    for a_idx, atlas in enumerate(atlases):
        sa_data = atlas.read()
        rdm_list = list(sa_data.m_RenderDataMap)
        if matches:
            for r_idx, (key, region) in enumerate(rdm_list):
                for wanted_key, sprite in matches:
                    if key == wanted_key and (a_idx, r_idx) not in seen_atlas_idx:
                        seen_atlas_idx.add((a_idx, r_idx))
                        regions.append((sprite, region))
        # Fallback for SpriteAtlasV2 bundles where Sprite objects are external (m_FileID=1):
        # m_PackedSpriteNamesToIndex[i] corresponds 1-to-1 with m_RenderDataMap[i].
        packed_names = getattr(sa_data, "m_PackedSpriteNamesToIndex", None)
        if packed_names is None and hasattr(atlas, "read_typetree"):
            try:
                packed_names = (atlas.read_typetree() or {}).get("m_PackedSpriteNamesToIndex")
            except Exception:
                packed_names = None
        if packed_names and len(packed_names) == len(rdm_list):
            for r_idx, raw_name in enumerate(packed_names):
                if (a_idx, r_idx) in seen_atlas_idx:
                    continue
                lower = str(raw_name or "").strip().lower()
                if not lower:
                    continue
                if lower in wanted or (lower == "bg_eventpack" and ("bg" in wanted or aliases)):
                    seen_atlas_idx.add((a_idx, r_idx))
                    _, region = rdm_list[r_idx]
                    regions.append((lower, region))

    if not regions:
        return False

    exact = {sprite for sprite, _ in regions if sprite in wanted}
    for sprite, region in regions:
        png = wanted.get(sprite)
        if png is None and sprite == "bg_eventpack":
            png = wanted.get("bg")
        if png is None:
            fallbacks = {wanted[name] for name in aliases if name not in exact}
            if not fallbacks:
                continue
            if len(fallbacks) != 1:
                raise RepackFailure(f"Multiple mod images target SpriteAtlas sprite '{sprite}'")
            png = fallbacks.pop()
        tex = region.texture.deref()
        if id(tex) in edited_textures:
            raise RepackFailure(f"Conflicting Texture2D and SpriteAtlas edits for '{sprite}'")
        _, edits = pages.setdefault(id(tex), (tex, []))
        edits.append((region.textureRect, sprite, png))

    for tex, regions in pages.values():
        data = tex.read()
        with data.image as image, image.convert('RGBA') as base:
            if base.getbbox() is None:
                raise RepackFailure(f"Base SpriteAtlas texture '{data.m_Name}' decoded empty")
            for rect, sprite, png in regions:
                width, height = round(rect.width), round(rect.height)
                x, y = round(rect.x), round(base.height - rect.y - rect.height)
                if width <= 0 or height <= 0 or x < 0 or y < 0 or x + width > base.width or y + height > base.height:
                    raise RepackFailure(f"Invalid SpriteAtlas rectangle for '{sprite}'")
                with open_image_rgba_or_repair(png) as mod:
                    if mod.size == (width, height):
                        base.paste(mod, (x, y))
                    else:
                        with mod.resize((width, height), Image.LANCZOS) as resized:
                            base.paste(resized, (x, y))
                report(f"Replaced SpriteAtlas sprite '{sprite}' in '{data.m_Name}'")
            if use_astc:
                with base.transpose(Image.FLIP_TOP_BOTTOM) as flipped:
                    compressed, error = compress_image_astc(flipped.tobytes(), base.width, base.height, 4, 4)
                if error or not compressed:
                    raise RepackFailure(f"SpriteAtlas ASTC failed for '{data.m_Name}': {error or 'no data'}")
                _write_astc_texture(tex, compressed, base.width, base.height)
            else:
                _write_rgba_texture(tex, base)
    return bool(pages)


def _sprite_names(stem):
    return (stem, 'bg_eventpack') if stem.endswith('_atlas_eventpackgui') else (stem,)


def _peek_name(obj):
    peek = getattr(obj, 'peek_name', None)
    return peek() if peek else getattr(obj.read(), 'm_Name', None)


def _detach_stream(data):
    """纹理数据改为内联后，流数据字段必须清零（否则读端还去找老偏移）。"""
    if getattr(data, 'm_StreamData', None) is not None:
        data.m_StreamData.offset = 0
        data.m_StreamData.size = 0
        data.m_StreamData.path = ""


def _read_bake_skin_marker(mod_filepath: str):
    """Read optional .bd2_bake_skin.txt marker placed in extracted mod directory (or parent)."""
    current = os.path.dirname(os.path.abspath(mod_filepath))
    for _ in range(3):
        marker = os.path.join(current, ".bd2_bake_skin.txt")
        if os.path.isfile(marker):
            try:
                with open(marker, "r", encoding="utf-8") as f:
                    skin = f.read().strip()
                return skin if skin and skin != "default" else None
            except OSError:
                return None
        parent = os.path.dirname(current)
        if not parent or parent == current:
            break
        current = parent
    return None


def _replace_text_assets(items, asset_map, report, edited):
    """Replace all planned TextAssets or abort the repack."""
    succeeded = 0
    for mod_filepath, target_name, is_json in items:
        mod_filename = os.path.basename(mod_filepath)
        bake_skin = _read_bake_skin_marker(mod_filepath)
        try:
            objects = _asset_objects(asset_map, target_name, "TextAsset")
            if is_json:
                converted = {}
                ensure_python_tempdir()
                with tempfile.TemporaryDirectory(prefix='bd2-skel-') as tmp:
                    temp_path = os.path.join(tmp, 'converted.skel')
                    for obj in objects:
                        version = spine_binary_version(obj.read().m_Script)
                        if version not in converted:
                            if bake_skin:
                                json_to_skel(mod_filepath, temp_path, target_version=version, bake_skin=bake_skin)
                            else:
                                json_to_skel(mod_filepath, temp_path, target_version=version)
                            with open(temp_path, 'rb') as f:
                                converted[version] = f.read().decode("utf-8", "surrogateescape")
                            if bake_skin:
                                report(f"Baked Spine skin '{bake_skin}' -> default: {mod_filename}")
                        _write_text_asset(obj, converted[version])
            elif target_name.lower().endswith((".skel", ".skel.bytes")):
                with open(mod_filepath, "rb") as f:
                    raw = f.read()
                mod_version = spine_binary_version(raw)
                mod_family = mod_version.split(".")[:2]
                converted = {}
                for obj in objects:
                    version = spine_binary_version(obj.read().m_Script)
                    if version not in converted:
                        script = raw
                        if bake_skin:
                            script = transcode_skel_bytes(raw, version, bake_skin=bake_skin)
                            report(f"Baked Spine skin '{bake_skin}' -> default ({version}): {mod_filename}")
                        elif mod_family != version.split(".")[:2]:
                            script = transcode_skel_bytes(raw, version)
                            report(f"Transcoded binary Spine {mod_version} -> {version}: {mod_filename}")
                        converted[version] = script.decode("utf-8", "surrogateescape")
                    _write_text_asset(obj, converted[version])
            else:
                with open(mod_filepath, "rb") as f:
                    script = f.read().decode("utf-8", "surrogateescape")
                if target_name.endswith((".atlas", ".atlas.txt")):
                    script = _normalize_atlas_page_headers(script, asset_map)
                    refs = _collect_skeleton_region_refs(mod_filepath)
                    if refs:
                        script = _ensure_atlas_region_aliases(script, refs, report=report)
                for obj in objects:
                    _write_text_asset(obj, script)
            succeeded += len(objects)
            edited = edited or bool(objects)
            report(f"Successfully replaced: {mod_filename} -> {len(objects)} object(s)")
        except Exception as e:
            raise RepackFailure(f"TextAsset replacement failed for '{mod_filename}': {e}") from e
    return succeeded, edited


def _process_astc_textures(items, asset_map, report, edited):
    """Keep at most one in-flight image per worker and never save partial results."""
    workers = min(_astc_runtime.texture_limit, len(items))
    report(f"Phase 3: ASTC compression ({len(items)} textures, {workers} workers)...")

    def write_result(result):
        name = os.path.basename(result['mod_filepath'])
        if not result['success'] or not result['compressed_data']:
            raise RepackFailure(f"ASTC compression failed for '{name}': {result['error'] or 'no data'}")
        try:
            for obj in _asset_objects(asset_map, result['target_asset_name'], 'Texture2D'):
                _write_astc_texture(obj, result['compressed_data'], result['width'], result['height'])
        except Exception as e:
            raise RepackFailure(f"ASTC write failed for '{name}': {e}") from e

    args = iter((path, target, 4, 4) for path, target in items)
    with _astc_runtime.plan_textures(workers):
        executor = _astc_runtime.textures
        pending = set()
        completed = 0
        try:
            for _ in range(workers):
                pending.add(executor.submit(_compress_texture_worker, next(args)))
            while pending:
                done, pending = wait(pending, return_when=FIRST_COMPLETED)
                while done:
                    write_result(done.pop().result())
                    completed += 1
                    report(f"  ASTC progress: {completed}/{len(items)}")
                    job = next(args, None)
                    if job is not None:
                        pending.add(executor.submit(_compress_texture_worker, job))
        finally:
            for future in pending:
                future.cancel()
            # Active jobs still own images from this repack's temporary directory.
            wait(pending)
    return edited or bool(items)


UNITYFS_SIGNATURE = b"UnityFS\x00"
_UNITYFS_HEAD_WINDOW = 256    # 头解析窗口：签名 + 版本串 + size 足够，不整读大文件


def _validate_unityfs_header(path):
    """校验 path 是结构完整的 UnityFS bundle（.part 落盘后的写前自检）。

    只读文件头（前 256 字节）与文件大小。按 UnityFS 头部布局解析：
    签名(8B "UnityFS\\x00") + format version(int32 大端) + unity version
    字符串(null 结尾) + revision 字符串(null 结尾) + size(int64 大端，
    即 bundle 总长度)，并断言 size == 文件实际字节数。进程中途被杀留下的
    半个文件必然缺尾部数据，size 对不上即可拦截，不会覆盖好文件。

    返回 (是否有效, 原因)：失败 (False, 中文原因)，成功 (True, "")。
    """
    try:
        actual_size = os.path.getsize(path)
    except OSError as e:
        return False, f"无法读取文件大小: {e}"
    try:
        with open(path, "rb") as f:
            head = f.read(_UNITYFS_HEAD_WINDOW)
    except OSError as e:
        return False, f"无法读取文件头: {e}"

    if head[:8] != UNITYFS_SIGNATURE:
        return False, '文件头签名不是 UnityFS（缺 b"UnityFS\\x00" 开头）'

    try:
        pos = 8
        int.from_bytes(head[pos:pos + 4], "big")     # format version，只步进不判定
        pos += 4
        for field in ("unity version", "unity revision"):
            end = head.find(b"\x00", pos)
            if end < 0:
                return False, (f"文件头中 {field} 字符串未在 "
                               f"{_UNITYFS_HEAD_WINDOW} 字节窗口内以 \\x00 结尾")
            pos = end + 1
        if pos + 8 > len(head):
            return False, "文件头截断，剩余字节不足 8 字节的 size 字段"
        declared_size = int.from_bytes(head[pos:pos + 8], "big")
    except (ValueError, IndexError) as e:
        return False, f"文件头解析失败: {e}"

    if declared_size != actual_size:
        return False, (f"UnityFS 头声明的 bundle 总长 {declared_size} 与文件实际"
                       f"字节数 {actual_size} 不一致，文件不完整")
    return True, ""


def _try_remove(path):
    """尽力删除残留临时文件；失败不影响主流程的报错信息。"""
    try:
        if os.path.exists(path):
            os.remove(path)
    except OSError:
        pass


def repack_bundle(original_bundle_path, modded_assets_folder, output_path,
                  use_astc, progress_callback=None):
    """把 mod 资产替换进原版 bundle，lz4 保存到 output_path。

    返回 (成功, 消息)。任何资产都没替换上按失败处理（多半是 mod 文件名
    与 bundle 内资产对不上）。
    """
    try:
        return _repack_bundle_inner(original_bundle_path, modded_assets_folder, output_path,
                                    use_astc, progress_callback)
    finally:
        try:
            large_bundle = os.path.getsize(original_bundle_path) > 64 * 1024 * 1024
        except OSError:
            large_bundle = False
        if large_bundle:
            gc.collect()


class _CallbackCancelled(BaseException):
    """Raised when the host callback requests immediate task cancellation."""


def _repack_bundle_inner(original_bundle_path, modded_assets_folder, output_path,
                         use_astc, progress_callback):
    def report(m):
        print(m)
        if progress_callback:
            try:
                if progress_callback(m) is False:
                    raise _CallbackCancelled()
            except _CallbackCancelled:
                raise
            except BaseException as cb_exc:
                raise _CallbackCancelled() from cb_exc
    env = None
    try:
        working_dir = modded_assets_folder
        report(f"Using mod directory: {working_dir}")

        out_dir = os.path.dirname(os.path.abspath(output_path))
        ensure_python_tempdir(out_dir)

        report("Loading original game file...")
        env = UnityPy.load(original_bundle_path)
        edited = False

        report("Scanning for moddable assets...")
        asset_map = {}
        bundle_sprite_names = set()
        sprite_atlas_objs = []
        for obj in env.objects:
            tname = obj.type.name
            if tname == "SpriteAtlas":
                sprite_atlas_objs.append(obj)
                continue
            if tname not in ("TextAsset", "Texture2D", "Sprite"):
                continue
            try:
                name = _peek_name(obj)
                if name:
                    low_name = name.strip().lower()
                    if tname == "Sprite":
                        bundle_sprite_names.add(low_name)
                    else:
                        asset_map.setdefault(low_name, []).append(obj)
            except Exception as e:
                report(f"Could not read asset name: {e}")
        if not bundle_sprite_names and sprite_atlas_objs:
            for sa_obj in sprite_atlas_objs:
                try:
                    sa_data = sa_obj.read()
                    pnames = getattr(sa_data, "m_PackedSpriteNamesToIndex", None)
                    if pnames is None and hasattr(sa_obj, "read_typetree"):
                        pnames = (sa_obj.read_typetree() or {}).get("m_PackedSpriteNamesToIndex")
                    for raw_n in pnames or ():
                        s = str(raw_n or "").strip().lower()
                        if s:
                            bundle_sprite_names.add(s)
                except Exception:
                    pass

        # ---- Spine 预处理：mod 页数超出原版时先合并 ----
        report("Building file index...")
        file_index = _build_file_index(working_dir)

        spine_stems = dict(file_index.get('spine_stems') or {
            stem: d for stem, (_t, _p, d) in file_index['skel_json'].items()
        })
        if spine_stems:
            report(f"Detected {len(spine_stems)} unique Spine mods for pre-processing: {list(spine_stems.keys())}")
            for stem, mod_dir in spine_stems.items():
                report(f"--- Processing: {stem} ---")
                main_target = _find_texture_target(asset_map, stem)
                target_stem = main_target or stem
                if target_stem.endswith('.png'):
                    target_stem = target_stem[:-4]
                name_pattern = re.compile(rf'^{re.escape(target_stem)}{_PAGE_NUMBER}$')
                original_tex_names = {
                    name
                    for key, objects in asset_map.items()
                    for name in (key[:-4] if key.endswith('.png') else key,)
                    if name_pattern.fullmatch(name) and any(o.type.name == 'Texture2D' for o in objects)
                }
                official_atlas_pages = _official_atlas_page_stems(asset_map, stem, target_stem)
                active_original_pages = original_tex_names & official_atlas_pages
                if active_original_pages:
                    orphan_pages = sorted(original_tex_names - active_original_pages)
                    if orphan_pages:
                        report(
                            f"Ignored {len(orphan_pages)} orphan texture(s) not referenced by official atlas "
                            f"for {stem}: {', '.join(orphan_pages)}"
                        )
                    original_pages = len(active_original_pages)
                else:
                    original_pages = len(original_tex_names)
                atlas_path = _atlas_in_dir(mod_dir, stem)
                mod_png_pattern = re.compile(rf'^{re.escape(stem)}{_PAGE_NUMBER}\.png$', re.IGNORECASE)
                pre_atlas_names = set()
                if atlas_path:
                    pre_db, pre_err = parse_atlas_file(atlas_path)
                    if not pre_err and pre_db:
                        pre_atlas_names = {_atlas_page_name(k) for k in pre_db}
                mod_pngs = [
                    os.path.join(mod_dir, f) for f in os.listdir(mod_dir)
                    if os.path.isfile(os.path.join(mod_dir, f))
                    and (mod_png_pattern.match(f) or f.lower() in pre_atlas_names)
                ]
                mod_pages = len(mod_pngs)
                report(f"Found {original_pages} matching textures in the original game file for {stem}.")
                report(f"Mod has {mod_pages} textures for {stem}.")

                # Partial mods remain valid: only do cross-file validation when the
                # atlas and at least one page PNG are both present.
                if not atlas_path or not mod_pngs:
                    report("No complete atlas/PNG pair to pre-process.")
                    continue

                def read_atlas_pages():
                    atlas_db, atlas_error = parse_atlas_file(atlas_path)
                    if atlas_error or not atlas_db:
                        raise RepackFailure(
                            f"Spine atlas parse failed for '{stem}': {atlas_error or 'empty atlas'}")
                    return _ordered_atlas_pages(atlas_db)

                atlas_pages_ordered = read_atlas_pages()
                disk_by_name = {}
                for path in mod_pngs:
                    name = os.path.basename(path).lower()
                    if name in disk_by_name:
                        raise RepackFailure(f"Duplicate Spine PNG basename for '{stem}': {name}")
                    disk_by_name[name] = path

                atlas_page_names = {name for name, _ in atlas_pages_ordered}
                missing = [name for name, _ in atlas_pages_ordered if name not in disk_by_name]
                if missing:
                    raise RepackFailure(
                        f"Mod 素材不完整：图集 '{os.path.basename(atlas_path)}' 引用了贴图 "
                        f"{', '.join(missing)}，但包内缺失该文件，强行装入会导致人物贴图错位花屏；"
                        "请重新完整解压原 Mod 压缩包")

                measured_sizes = {}
                if len(disk_by_name) > len(atlas_pages_ordered):
                    declared_sizes = [
                        _declared_page_size(page) for _, page in atlas_pages_ordered
                    ]
                    can_check_heal = all(size is not None for size in declared_sizes)
                    if can_check_heal:
                        try:
                            for path in mod_pngs:
                                with open_image_rgba_or_repair(path) as image:
                                    measured_sizes[os.path.basename(path).lower()] = image.size
                        except Exception:
                            # The ordinary merge path below owns its established error
                            # wording when a merge was required; otherwise final PNG
                            # replacement reports the decode failure.
                            measured_sizes.clear()
                            if mod_pages > original_pages > 0:
                                report("Could not inspect pages for pre-merged atlas healing; trying standard merge.")
                                merge_error = _merge_spine_assets(
                                    mod_dir, stem, original_pages, report)
                                if merge_error:
                                    raise RepackFailure(f"Spine merge failed for '{stem}': {merge_error}")
                                file_index = _build_file_index(working_dir)
                                atlas_pages_ordered = read_atlas_pages()
                                mod_pngs = [
                                    os.path.join(mod_dir, f) for f in os.listdir(mod_dir)
                                    if mod_png_pattern.match(f)
                                    and os.path.isfile(os.path.join(mod_dir, f))
                                ]
                                disk_by_name = {
                                    os.path.basename(path).lower(): path for path in mod_pngs
                                }
                                atlas_page_names = {name for name, _ in atlas_pages_ordered}

                    if can_check_heal and measured_sizes:
                        already_aligned = all(
                            measured_sizes.get(name) == size
                            for (name, _), size in zip(atlas_pages_ordered, declared_sizes)
                        )
                        if not already_aligned:
                            ordered_pngs = sorted(mod_pngs, key=lambda p: _page_order(stem, p))
                            buckets = [[] for _ in atlas_pages_ordered]
                            for index, path in enumerate(ordered_pngs):
                                buckets[index % len(buckets)].append(path)
                            bucket_sizes = []
                            for bucket in buckets:
                                bucket_names = [os.path.basename(path).lower() for path in bucket]
                                bucket_sizes.append((
                                    sum(measured_sizes[name][0] for name in bucket_names),
                                    max(measured_sizes[name][1] for name in bucket_names),
                                ))
                            if bucket_sizes == declared_sizes:
                                temp_outputs = []
                                output_paths = []
                                try:
                                    for (page_name, _), bucket in zip(atlas_pages_ordered, buckets):
                                        target_path = os.path.join(mod_dir, page_name)
                                        temp = tempfile.NamedTemporaryFile(
                                            mode='wb', dir=mod_dir, prefix='.spine-heal-',
                                            suffix='.png', delete=False)
                                        temp.close()
                                        temp_outputs.append(temp.name)
                                        with Image.new('RGBA', bucket_sizes[len(output_paths)]) as merged:
                                            offset = 0
                                            for path in bucket:
                                                with open_image_rgba_or_repair(path) as image:
                                                    merged.paste(image, (offset, 0))
                                                    offset += image.width
                                            merged.save(temp.name)
                                        output_paths.append((temp.name, target_path, page_name))
                                    for temp_path, target_path, _ in output_paths:
                                        os.replace(temp_path, target_path)
                                    output_names = {name for name, _ in atlas_pages_ordered}
                                    keep_paths = {os.path.abspath(path) for _, path, _ in output_paths}
                                    for path in mod_pngs:
                                        if os.path.basename(path).lower() not in output_names \
                                                or os.path.abspath(path) not in keep_paths:
                                            if os.path.exists(path):
                                                os.remove(path)
                                    measured_sizes = {
                                        name: size for (name, _), size
                                        in zip(atlas_pages_ordered, bucket_sizes)
                                    }
                                    report(f"Healed pre-merged Spine atlas for '{stem}'.")
                                    file_index = _build_file_index(working_dir)
                                    mod_pngs = [path for _, path, _ in output_paths]
                                    disk_by_name = {
                                        name: os.path.join(mod_dir, name)
                                        for name, _ in atlas_pages_ordered
                                    }
                                    atlas_page_names = set(disk_by_name)
                                finally:
                                    for path in temp_outputs:
                                        if os.path.exists(path):
                                            os.remove(path)

                    if len(disk_by_name) > len(atlas_pages_ordered):
                        # Anything not named by the atlas is a stale leftover, not
                        # another atlas page. Keep only the declared set.
                        for name in set(disk_by_name) - atlas_page_names:
                            os.remove(disk_by_name[name])
                        file_index = _build_file_index(working_dir)
                        mod_pngs = [
                            os.path.join(mod_dir, f) for f in os.listdir(mod_dir)
                            if mod_png_pattern.match(f)
                            and os.path.isfile(os.path.join(mod_dir, f))
                        ]
                        disk_by_name = {
                            os.path.basename(path).lower(): path for path in mod_pngs
                        }

                target_png_pattern = re.compile(rf'^{re.escape(target_stem)}{_PAGE_NUMBER}\.png$', re.IGNORECASE)
                has_unmapped_custom_pages = any(
                    not mod_png_pattern.match(name)
                    and not target_png_pattern.match(name)
                    and _find_texture_target(asset_map, os.path.splitext(name)[0]) is None
                    for name, _ in atlas_pages_ordered
                )

                # Run the standard page-count merge (or custom page-name remap) before
                # anti-garble decoding. It preserves the existing "Spine merge failed"
                # diagnosis for bad inputs that require merging.
                if original_pages > 0 and (len(disk_by_name) > original_pages or has_unmapped_custom_pages):
                    report("Mod texture count exceeds original, starting merge process into temp directory...")
                    merge_error = _merge_spine_assets(mod_dir, stem, original_pages, report, out_stem=target_stem)
                    if merge_error:
                        raise RepackFailure(f"Spine merge failed for '{stem}': {merge_error}")
                    report(f"Merge successful for {stem}.")
                    file_index = _build_file_index(working_dir)
                    atlas_pages_ordered = read_atlas_pages()
                    current_atlas_names = {name for name, _ in atlas_pages_ordered}
                    mod_pngs = [
                        os.path.join(mod_dir, f) for f in os.listdir(mod_dir)
                        if os.path.isfile(os.path.join(mod_dir, f))
                        and (mod_png_pattern.match(f) or target_png_pattern.match(f) or f.lower() in current_atlas_names)
                    ]
                    disk_by_name = {
                        os.path.basename(path).lower(): path for path in mod_pngs
                    }

                # Atlas-declared dimensions are integrity hints. Preserve resolution
                # changes when aspect ratio is unchanged or POT-rescaled, but reject
                # missing-page shape changes.
                for page_name, page in atlas_pages_ordered:
                    declared_size = _declared_page_size(page)
                    if declared_size is None:
                        continue
                    png_path = disk_by_name[page_name]
                    try:
                        with open_image_rgba_or_repair(png_path) as image:
                            image_size = image.size
                    except Exception as e:
                        raise RepackFailure(
                            f"RGBA replacement failed for '{os.path.basename(png_path)}': {e}") from e
                    measured_sizes[page_name] = image_size
                    width, height = declared_size
                    image_width, image_height = image_size
                    if not _is_compatible_atlas_page_size(declared_size, image_size):
                        raise RepackFailure(
                            f"Mod 图集与贴图尺寸不匹配：'{os.path.basename(atlas_path)}' 声明 "
                            f"'{page_name}' 为 {width}x{height}，但实际贴图为 "
                            f"{image_width}x{image_height}，强行装入会导致人物贴图花屏；"
                            "请重新完整解压原 Mod 压缩包")

        # ---- mod 文件分类 ----
        report("Phase 1: Categorizing mod files...")
        text_items = []      # (mod路径, 目标名, is_json)
        astc_items = []      # (mod路径, 目标名)
        rgba_items = []      # (mod路径, 目标名)
        dir_modfiles = file_index.get('dir_modfiles') or {}
        dir_special_modifies = file_index.get('dir_special_modifies') or {}
        mod_root = os.path.abspath(working_dir)
        sprite_inputs = {}

        def _modfiles_for_path(filepath):
            cur = os.path.abspath(os.path.dirname(filepath))
            while True:
                if cur in dir_modfiles:
                    return dir_modfiles[cur]
                if cur == mod_root:
                    return ()
                parent = os.path.dirname(cur)
                if not parent or parent == cur:
                    return ()
                cur = parent

        def _special_targets_for_png(filepath, leaf_lower):
            cur = os.path.abspath(os.path.dirname(filepath))
            while True:
                rules = dir_special_modifies.get(cur)
                if rules:
                    targets = []
                    for mf_stem, orig_sprite, asset_leaf in rules:
                        if asset_leaf == leaf_lower:
                            if orig_sprite == 'bg':
                                if mf_stem in bundle_sprite_names:
                                    # 故事/外传/角色卡带合集包（LocalPackTitle*）中，68 个章节背景图
                                    # 在 SpriteAtlas 内直接按 .modfile 词干（如 pack5_title1、pack1003_title1）
                                    # 独立命名；映射到词干后单装与多章节合批重打包均能精准命中且互不冲突。
                                    targets.append(mf_stem)
                                elif mf_stem.endswith('_atlas_eventpackgui'):
                                    targets.append('bg')
                                    targets.append('bg_eventpack')
                                elif mf_stem and mf_stem != 'bg' and 'bg' not in bundle_sprite_names:
                                    targets.append(mf_stem)
                                else:
                                    targets.append('bg')
                            else:
                                targets.append(orig_sprite)
                    if targets:
                        return tuple(dict.fromkeys(targets))
                if cur == mod_root:
                    return ()
                parent = os.path.dirname(cur)
                if not parent or parent == cur:
                    return ()
                cur = parent

        def _resolve_texture_target(raw_stem, filepath):
            target = _find_texture_target(asset_map, raw_stem)
            if target:
                return target
            mapped = SPECIAL_ILLUST_ADDRESS_TO_ASSET.get(raw_stem)
            if mapped:
                target = _find_texture_target(asset_map, mapped)
                if target:
                    return target
            stripped = re.sub(r'(?:\s+new|cutscene|cut|loop)$', '', raw_stem).strip()
            if stripped != raw_stem:
                target = _find_texture_target(asset_map, stripped)
                if target:
                    return target
            for mf_stem in _modfiles_for_path(filepath):
                target = _find_texture_target(asset_map, mf_stem)
                if target:
                    return target
                mapped = SPECIAL_ILLUST_ADDRESS_TO_ASSET.get(mf_stem)
                if mapped:
                    target = _find_texture_target(asset_map, mapped)
                    if target:
                        return target
            return None

        texture_inputs = {}
        for mod_filepath in file_index['all_files']:
            filename = os.path.basename(mod_filepath)
            lowered = filename.lower()
            if lowered.endswith('.json'):
                for target in asset_name_candidates(lowered):
                    if target.endswith(('.skel', '.skel.bytes')) and _asset_objects(asset_map, target, "TextAsset"):
                        text_items.append((mod_filepath, target, True))
                        break
            elif lowered.endswith('.png'):
                raw_stem = os.path.splitext(filename)[0].lower()
                target = _resolve_texture_target(raw_stem, mod_filepath)
                if target:
                    exact = target in (raw_stem, lowered)
                    if exact or target not in texture_inputs:
                        texture_inputs[target] = (mod_filepath, target)
                else:
                    special_targets = _special_targets_for_png(mod_filepath, lowered)
                    if special_targets:
                        for target_sprite in special_targets:
                            sprite_inputs[target_sprite] = mod_filepath
                    else:
                        stems = _modfiles_for_path(mod_filepath)
                        explicit = [stem for stem in stems if raw_stem in _sprite_names(stem)]
                        for stem in explicit or (stems if len(stems) == 1 else ()):
                            existing = sprite_inputs.get(stem)
                            if existing is None or explicit:
                                sprite_inputs[stem] = mod_filepath
            else:
                for target in asset_name_candidates(lowered):
                    if _asset_objects(asset_map, target, "TextAsset"):
                        text_items.append((mod_filepath, target, False))
                        break

        (astc_items if use_astc else rgba_items).extend(texture_inputs.values())
        edited_textures = {id(obj) for target in texture_inputs
                           for obj in _asset_objects(asset_map, target, 'Texture2D')}
        report(f"  - JSON animations: {sum(1 for i in text_items if i[2])}")
        report(f"  - ASTC textures: {len(astc_items)}")
        report(f"  - RGBA32 textures: {len(rgba_items)}")
        report(f"  - Text assets: {sum(1 for i in text_items if not i[2])}")

        # ---- 文本类替换（串行，快）----
        report("Phase 2: Processing JSON and TextAsset files...")
        _, edited = _replace_text_assets(text_items, asset_map, report, edited)

        # ---- ASTC 纹理（并行压缩，完成即写回）----
        if astc_items:
            edited = _process_astc_textures(astc_items, asset_map, report, edited)

        # ---- RGBA32 纹理（无需压缩，串行）----
        for mod_filepath, target in rgba_items:
            filename = os.path.basename(mod_filepath)
            try:
                report(f"(RGBA) Processing: {filename}")
                with open_image_rgba_or_repair(mod_filepath) as img:
                    for obj in _asset_objects(asset_map, target, "Texture2D"):
                        _write_rgba_texture(obj, img)
                        edited = True
            except Exception as e:
                raise RepackFailure(f"RGBA replacement failed for '{filename}': {e}") from e

        del asset_map

        # ---- SpriteAtlas 子图替换兜底（针对卡带/活动大厅壁纸 .modfile + textures/*.png）----
        if sprite_inputs:
            sprite_replacements = [(png, (stem,)) for stem, png in sprite_inputs.items()]
            edited = _replace_sprite_atlas_entries(
                env, sprite_replacements, use_astc, report, edited_textures) or edited

        if not edited:
            msg = "No modifications were made. Check if your mod files match any assets in the bundle."
            report(msg)
            return False, msg

        report("Saving modified game file...")
        output_path = os.path.abspath(output_path)
        os.makedirs(os.path.dirname(output_path), exist_ok=True)
        ensure_python_tempdir(os.path.dirname(output_path))
        enable_fast_lz4_packer()
        # 先写 .part 临时文件并自校验，通过后才 os.replace 原子覆盖到最终路径：
        # 直接覆盖写中途被杀会留半个 __data，游戏加载即闪退。
        part_path = None
        try:
            try:
                with tempfile.NamedTemporaryFile(mode="wb", dir=os.path.dirname(output_path),
                                                 prefix=".repack-", suffix=".part", delete=False) as f:
                    part_path = f.name
                    env.file.save(f, packer="lz4")
            except Exception as e:
                return False, f"Error saving bundle: {e}"
            valid, reason = _validate_unityfs_header(part_path)
            if not valid:
                report(f"  Saved bundle failed integrity check, discarded: {reason}")
                return False, f"Bundle validation failed after save: {reason}"
            try:
                os.replace(part_path, output_path)
            except OSError as e:
                return False, f"Error replacing bundle: {e}"
        finally:
            if part_path is not None:
                _try_remove(part_path)
        report("Saved successfully!")
        return True, "Repack completed successfully."

    except _CallbackCancelled:
        return False, "转换已取消"
    except RepackFailure as e:
        report(str(e))
        return False, str(e)
    except Exception:
        import traceback
        error_message = traceback.format_exc()
        report(f"Error processing bundle: {error_message}")
        return False, error_message
    finally:
        _close_repack_env(env)


def _close_repack_env(env):
    """显式关闭 UnityPy 大包溢出临时文件，避免残留 fd 或 ResourceWarning。"""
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
