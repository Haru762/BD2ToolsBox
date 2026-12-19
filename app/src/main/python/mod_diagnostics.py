"""免带 Mod 原包排障探针（纯元数据，不导出任何像素或敏感正文，Python 3.8 兼容）。

在重打包失败、解包失败或批量扫描未识别时，采集双侧结构指纹：
  1. 文件树与魔数头（识破伪装后缀压缩包、加密头、0 字节损坏文件、JSON/Binary Spine 混写）；
  2. .atlas 页声明规格（页名、size、format、pma、region 数）与 .png 真实像素尺寸/色彩位深对照；
  3. .skel / .json 的精确 Spine 版本、Skin/动画摘要，以及二进制解析报错偏移附近的十六进制切片；
  4. 目标官方原版 UnityFS Bundle 内部的 Texture2D / TextAsset / SpriteAtlas 对象规格对照表。
"""
import json
import os
import re
import tempfile
import threading
import time
from PIL import Image

from utils.atlas_operations import parse_atlas_file, page_pma
from utils.spine_binary import _Cursor

_BYTE_OFFSET_RE = re.compile(r"at byte (\d+)", re.IGNORECASE)
_MAX_FILES_LISTED = 80
_MAX_OBJECTS_LISTED = 80
_TEMPDIR_LOCK = threading.Lock()
_FAST_LZ4_LOCK = threading.Lock()
_FAST_LZ4_INSTALLED = False


def enable_fast_lz4_packer():
    """将 UnityPy 默认的 LZ4HC-9 块压缩切换为标准快速 LZ4。

    UnityFS 的 LZ4 / LZ4HC 解压端使用同一套 LZ4 block 格式，标准模式与
    LZ4HC-9 在游戏客户端加载表现完全一致，但大包重打包压缩耗时可降低约 3 倍。
    """
    global _FAST_LZ4_INSTALLED
    if _FAST_LZ4_INSTALLED:
        return True
    with _FAST_LZ4_LOCK:
        if _FAST_LZ4_INSTALLED:
            return True
        try:
            import lz4.block
            from UnityPy.enums import CompressionFlags
            from UnityPy.helpers import CompressionHelper

            def _fast_compress_lz4(data):
                return lz4.block.compress(data, mode="default", store_size=False)

            _fast_compress_lz4._bd2_fast_lz4 = True
            CompressionHelper.compress_lz4 = _fast_compress_lz4
            CompressionHelper.COMPRESSION_MAP[CompressionFlags.LZ4] = _fast_compress_lz4
            CompressionHelper.COMPRESSION_MAP[CompressionFlags.LZ4HC] = _fast_compress_lz4
            _FAST_LZ4_INSTALLED = True
            return True
        except Exception:
            return False


def ensure_python_tempdir(fallback_dir=None):
    """确保 Python tempfile 使用的临时目录在磁盘上真实存在且可写。

    Android / ROM 后台缓存清理或用户手动清缓存会删除 Chaquopy 启动时创建的
    `<cacheDir>/chaquopy/tmp` 空目录；已保活进程内的 `tempfile.tempdir` 仍缓存
    旧路径且不会自动重建，导致 UnityPy 读写溢出/压缩临时文件时持续抛出
    FileNotFoundError。每次进入 UnityPy 读写或 tempfile 调用前先自愈目录。
    """
    with _TEMPDIR_LOCK:
        candidates = []
        cached = tempfile.tempdir
        if cached:
            candidates.append(cached)
        env_tmp = os.environ.get("TMPDIR") or os.environ.get("TEMP") or os.environ.get("TMP")
        if env_tmp and env_tmp not in candidates:
            candidates.append(env_tmp)
        if fallback_dir:
            try:
                fb = os.path.join(os.path.abspath(fallback_dir), ".bd2_tmp")
                if fb not in candidates:
                    candidates.append(fb)
            except Exception:
                pass

        for cand in candidates:
            try:
                os.makedirs(cand, exist_ok=True)
                if os.path.isdir(cand) and os.access(cand, os.W_OK | os.X_OK):
                    tempfile.tempdir = cand
                    return cand
            except OSError:
                continue

        tempfile.tempdir = None
        resolved = tempfile.gettempdir()
        os.makedirs(resolved, exist_ok=True)
        return resolved


def classify_magic_bytes(head):
    """根据前 16 字节识别真实文件容器类型（无需信任文件扩展名）。"""
    if not head:
        return "EMPTY(0B)"
    if head.startswith(b"UnityFS"):
        return "UnityFS"
    if head.startswith(b"\x89PNG\r\n\x1a\n"):
        return "PNG"
    if head.startswith(b"\xff\xd8\xff"):
        return "JPEG"
    if head.startswith(b"RIFF") and len(head) >= 12 and head[8:12] == b"WEBP":
        return "WEBP"
    if head.startswith(b"PK\x03\x04"):
        # ZIP general purpose bit flag at offset 6..7; bit 0 = encrypted
        if len(head) >= 8 and (head[6] & 0x01):
            return "ZIP(encrypted-entry)"
        return "ZIP"
    if head.startswith(b"PK\x05\x06"):
        return "ZIP(empty)"
    if head.startswith(b"Rar!\x1a\x07\x01\x00"):
        return "RAR5"
    if head.startswith(b"Rar!\x1a\x07\x00"):
        return "RAR4"
    if head.startswith(b"7z\xbc\xaf\x27\x1c"):
        return "7Z"
    stripped = head.lstrip()
    if stripped.startswith(b"{") or stripped.startswith(b"["):
        return "JSON/TEXT"
    try:
        ver = _probe_binary_spine_version_head(head)
        if ver:
            return "SPINE_BIN(%s)" % ver
    except Exception:
        pass
    if all(32 <= b < 127 or b in (9, 10, 13) for b in head):
        return "ASCII_TEXT"
    return "BIN(0x%s)" % head[:6].hex()


def _probe_binary_spine_version_head(raw):
    if len(raw) < 12:
        return None
    cur = _Cursor(raw)
    cur.skip(8)
    ver = cur.string(decode=True)
    if ver and re.match(r"^\d+\.\d+(?:\.\d+)?", ver):
        return ver
    return None


def probe_spine_skeleton_file(path):
    """只读探测 .skel / .json 骨骼版本、格式、skins 与动画数量。"""
    try:
        size = os.path.getsize(path)
        if size == 0:
            return "size=0B EMPTY"
        with open(path, "rb") as fh:
            head = fh.read(64)
        stripped = head.lstrip()
        if stripped.startswith(b"{"):
            if size > 32 * 1024 * 1024:
                return "format=json size=%dB (skipped full parse >32MB)" % size
            with open(path, "rb") as fh:
                data = json.loads(fh.read().decode("utf-8", errors="replace"))
            skel_meta = data.get("skeleton") if isinstance(data, dict) else None
            spine_ver = skel_meta.get("spine", "?") if isinstance(skel_meta, dict) else "?"
            skins_raw = data.get("skins") if isinstance(data, dict) else None
            if isinstance(skins_raw, list):
                skin_names = [s.get("name", "?") for s in skins_raw if isinstance(s, dict)]
            elif isinstance(skins_raw, dict):
                skin_names = list(skins_raw.keys())
            else:
                skin_names = []
            anims = data.get("animations") if isinstance(data, dict) else None
            anim_names = list(anims.keys()) if isinstance(anims, dict) else []
            slots = data.get("slots") if isinstance(data, dict) else []
            return (
                "format=json spine=%s size=%dB slots=%d skins=%s(%d) anims=%s(%d)"
                % (
                    spine_ver,
                    size,
                    len(slots) if isinstance(slots, list) else -1,
                    skin_names[:8],
                    len(skin_names),
                    anim_names[:8],
                    len(anim_names),
                )
            )
        ver = _probe_binary_spine_version_head(head)
        if ver:
            return "format=binary spine=%s size=%dB headHex=%s" % (ver, size, head[:20].hex())
        return "format=unknown-binary size=%dB magic=%s headHex=%s" % (
            size,
            classify_magic_bytes(head[:16]),
            head[:20].hex(),
        )
    except Exception as exc:
        return "probe_error=%s: %s" % (type(exc).__name__, exc)


def probe_atlas_file(path):
    """提取 .atlas 每一页声明的文件名、宽高、pma 标志与 region 数量。"""
    try:
        size = os.path.getsize(path)
        pages, err = parse_atlas_file(path)
        if err:
            return "size=%dB parse_err=%s" % (size, err)
        if not pages:
            return "size=%dB pages=0 (empty atlas)" % size
        summaries = []
        for idx, (page_name, page) in enumerate(pages.items()):
            headers = page.get("headers") or {}
            declared_size = headers.get("size", "").partition(":")[2].strip() or "?"
            fmt = headers.get("format", "").partition(":")[2].strip() or "?"
            pma = page_pma(page)
            sprites_text = page.get("sprites") or ""
            region_names = [
                ln.strip()
                for ln in sprites_text.splitlines()
                if ln.strip() and ":" not in ln
            ]
            summaries.append(
                "page#%d[%s size=%s fmt=%s pma=%s regions=%d sample=%s]"
                % (idx, page_name, declared_size, fmt, pma, len(region_names), region_names[:4])
            )
        return "size=%dB pageCount=%d %s" % (size, len(pages), "; ".join(summaries))
    except Exception as exc:
        return "atlas_probe_error=%s: %s" % (type(exc).__name__, exc)


def probe_image_file(path):
    """只读 PNG/图像文件头（不解码整张像素），检测真实尺寸、色彩空间与位深。"""
    try:
        size = os.path.getsize(path)
        with open(path, "rb") as fh:
            head = fh.read(32)
        magic = classify_magic_bytes(head[:16])
        bit_depth_note = ""
        if head.startswith(b"\x89PNG\r\n\x1a\n") and len(head) >= 26 and head[12:16] == b"IHDR":
            bit_depth = head[24]
            color_type = head[25]
            bit_depth_note = " pngBitDepth=%d pngColorType=%d" % (bit_depth, color_type)
        with Image.open(path) as img:
            w, h = img.size
            mode = img.mode
            fmt = img.format
        pot_note = "4x-aligned" if (w % 4 == 0 and h % 4 == 0) else "NON_4X_ALIGNED"
        return "size=%dB magic=%s fmt=%s %dx%d mode=%s%s (%s)" % (
            size,
            magic,
            fmt,
            w,
            h,
            mode,
            bit_depth_note,
            pot_note,
        )
    except Exception as exc:
        return "image_probe_error=%s: %s" % (type(exc).__name__, exc)


def hex_slice_around(path, offset, radius=24):
    """当二进制骨骼在指定字节偏移报错时，截取前后字节的十六进制切片供离线诊断。"""
    try:
        total = os.path.getsize(path)
        start = max(0, int(offset) - radius)
        length = min(total - start, radius * 2 + 16)
        if length <= 0:
            return "file_size=%dB (offset %s out of range)" % (total, offset)
        with open(path, "rb") as fh:
            fh.seek(start)
            chunk = fh.read(length)
        return "file=%s total=%dB slice[%d..%d]=%s" % (
            os.path.basename(path),
            total,
            start,
            start + len(chunk),
            chunk.hex(),
        )
    except Exception as exc:
        return "hex_slice_error=%s" % exc


def inspect_mod_folder_anatomy(mod_dir, error_text=""):
    """生成解压后 Mod 目录的纯文本结构解剖清单。"""
    lines = ["--- [Mod Anatomy] ---"]
    if not mod_dir or not os.path.isdir(mod_dir):
        lines.append("mod_dir missing or not a directory: %r" % (mod_dir,))
        return "\n".join(lines)

    all_files = []
    for root, dirs, files in os.walk(mod_dir):
        dirs.sort()
        for f in sorted(files):
            full = os.path.join(root, f)
            rel = os.path.relpath(full, mod_dir).replace("\\", "/")
            all_files.append((rel, full))

    lines.append("fileCount=%d" % len(all_files))
    byte_match = _BYTE_OFFSET_RE.search(error_text or "")
    err_offset = int(byte_match.group(1)) if byte_match else None

    for idx, (rel, full) in enumerate(all_files[:_MAX_FILES_LISTED]):
        lower = rel.lower()
        try:
            with open(full, "rb") as fh:
                head = fh.read(16)
            fsize = os.path.getsize(full)
        except Exception as exc:
            lines.append("  [%d] %s -> stat_error=%s" % (idx, rel, exc))
            continue

        magic = classify_magic_bytes(head)
        if lower.endswith(".atlas") or lower.endswith(".atlas.txt"):
            detail = probe_atlas_file(full)
            lines.append("  [%d] %s (%s) | %s" % (idx, rel, magic, detail))
        elif lower.endswith(".png") or lower.endswith(".webp") or lower.endswith(".jpg"):
            detail = probe_image_file(full)
            lines.append("  [%d] %s | %s" % (idx, rel, detail))
        elif lower.endswith(".skel") or lower.endswith(".skel.bytes") or lower.endswith(".json"):
            detail = probe_spine_skeleton_file(full)
            lines.append("  [%d] %s (%s) | %s" % (idx, rel, magic, detail))
            if err_offset is not None and (lower.endswith(".skel") or lower.endswith(".bytes")):
                lines.append("       hexContext: %s" % hex_slice_around(full, err_offset))
        elif lower.endswith(".modfile"):
            try:
                with open(full, "rb") as fh:
                    snippet = fh.read(512).decode("utf-8", errors="replace").splitlines()[:8]
                lines.append("  [%d] %s (%dB .modfile) lines=%r" % (idx, rel, fsize, snippet))
            except Exception as exc:
                lines.append("  [%d] %s (.modfile read err: %s)" % (idx, rel, exc))
        else:
            lines.append("  [%d] %s (%dB, magic=%s)" % (idx, rel, fsize, magic))

    if len(all_files) > _MAX_FILES_LISTED:
        lines.append("  ... (%d more files omitted)" % (len(all_files) - _MAX_FILES_LISTED))
    return "\n".join(lines)


_UNITY_TEX_FORMATS = {
    1: "Alpha8",
    3: "RGB24",
    4: "RGBA32",
    5: "ARGB32",
    7: "RGB565",
    10: "DXT1",
    12: "DXT5",
    13: "RGBA4444",
    48: "ASTC_RGB_4x4",
    50: "ASTC_RGB_6x6",
    54: "ASTC_RGBA_4x4",
    56: "ASTC_RGBA_6x6",
    62: "ETC2_RGBA8",
}


def inspect_unity_bundle_anatomy(bundle_path):
    """生成目标原版 UnityFS Bundle 的内部资产清单（不导出像素，仅列对象名与规格）。"""
    lines = ["--- [Base Bundle Anatomy] ---"]
    if not bundle_path or not os.path.isfile(bundle_path):
        lines.append("bundle missing: %r" % (bundle_path,))
        return "\n".join(lines)

    try:
        fsize = os.path.getsize(bundle_path)
        with open(bundle_path, "rb") as fh:
            head = fh.read(48)
        lines.append(
            "bundleFile=%s size=%dB magic=%s headHex=%s"
            % (os.path.basename(bundle_path), fsize, classify_magic_bytes(head[:16]), head[:24].hex())
        )
        ensure_python_tempdir()
        import UnityPy
        env = UnityPy.load(bundle_path)
        objs = list(env.objects)
        lines.append("objectCount=%d" % len(objs))
        shown = 0
        for obj in objs:
            tname = obj.type.name
            if tname not in ("Texture2D", "TextAsset", "SpriteAtlas", "Sprite", "AssetBundle"):
                continue
            if tname == "Sprite" and shown > 30:
                continue
            try:
                data = obj.read()
                name = getattr(data, "m_Name", "<unnamed>")
                if tname == "Texture2D":
                    w = getattr(data, "m_Width", -1)
                    h = getattr(data, "m_Height", -1)
                    tf = int(getattr(data, "m_TextureFormat", -1))
                    tf_name = _UNITY_TEX_FORMATS.get(tf, "FMT_%d" % tf)
                    raw_bytes = len(getattr(data, "image_data", b"") or b"")
                    lines.append(
                        "  [Texture2D] name=%r %dx%d fmt=%s(%d) rawBytes=%d"
                        % (name, w, h, tf_name, tf, raw_bytes)
                    )
                elif tname == "TextAsset":
                    script = getattr(data, "m_Script", b"")
                    raw = script.encode("utf-8", "surrogateescape") if isinstance(script, str) else bytes(script or b"")
                    ver = _probe_binary_spine_version_head(raw[:64])
                    extra = " spine=%s" % ver if ver else ""
                    lines.append("  [TextAsset] name=%r bytes=%d%s" % (name, len(raw), extra))
                elif tname == "SpriteAtlas":
                    packed = getattr(data, "m_PackedSprites", []) or []
                    lines.append("  [SpriteAtlas] name=%r packedSprites=%d" % (name, len(packed)))
                elif tname == "AssetBundle":
                    container = getattr(data, "m_Container", None)
                    csize = len(container) if container is not None else 0
                    lines.append("  [AssetBundle] name=%r containerEntries=%d" % (name, csize))
                shown += 1
                if shown >= _MAX_OBJECTS_LISTED:
                    lines.append("  ... (object listing truncated at %d)" % _MAX_OBJECTS_LISTED)
                    break
            except Exception as inner_exc:
                lines.append("  [%s] path_id=%s read_err=%s" % (tname, obj.path_id, inner_exc))
        del env
    except Exception as exc:
        lines.append("bundle_inspect_error=%s: %s" % (type(exc).__name__, exc))
    return "\n".join(lines)


def build_repack_failure_report(original_bundle_path, modded_assets_folder, use_astc, error_message):
    """重打包失败时一次性拼出完整双侧结构解剖诊断块（无需玩家上传 Mod 原包）。"""
    t0 = time.time()
    parts = [
        "=== [BD2 Repack Diagnostic Anatomy | use_astc=%s] ===" % bool(use_astc),
        "reason: %s" % (error_message or "<empty>").strip(),
        inspect_mod_folder_anatomy(modded_assets_folder, error_text=error_message or ""),
        inspect_unity_bundle_anatomy(original_bundle_path),
        "=== [End Repack Anatomy (probed in %dms)] ===" % int((time.time() - t0) * 1000),
    ]
    return "\n".join(parts)
