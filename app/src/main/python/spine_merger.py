"""图集合并自救工具。

装进游戏后贴图错乱（多半是 mod 的贴图页数和原版对不上）时用的修复流程：
把 mod 目录里的贴图两两横向拼成一张，同时重写 .atlas——第二张图的精灵
bounds 整体右移。原文件全部搬进 .old 子目录备份，可随时还原。

atlas 的解析复用 utils.atlas_operations（与 repacker 共用同一个解析器，
不再各养一份）。
"""
import os
import re
import shutil

from PIL import Image

from utils.atlas_operations import _shift_bounds, page_header_lines, page_pma, parse_atlas_file
from utils.image_operations import open_image_rgba_or_repair

# 返回给上层的结论字符串（界面直接展示，保持原文）
NO_ATLAS = "SKIPPING: No .atlas file found."
NO_OPERATIONS = "SKIPPING: No image operations to perform."
ATLAS_UNPARSABLE = "FAILED: Could not parse atlas file."


def _sorted_page_images(mod_dir, prefix, report, atlas_names=None):
    """列出这组贴图的所有 png，按「主图在前、_N 按编号」排序。

    排不进任何一类的（前缀碰巧相同的杂图）沉底。
    """
    prefix_lower = prefix.lower()
    names = [name for name in os.listdir(mod_dir)
             if name.lower().endswith('.png') and os.path.isfile(os.path.join(mod_dir, name))
             and (name.lower() in atlas_names if atlas_names is not None
                  else name.lower().startswith(prefix_lower))]

    def order(name):
        if name.lower() == f"{prefix_lower}.png":
            return (0, 0, name)
        m = re.search(r'_(\d+)\.png$', name, re.IGNORECASE)
        return (1, int(m.group(1)) if m else float('inf'), name)

    names.sort(key=order)
    report(f"  Found and sorted {len(names)} image files: {names}")
    return names


def _atlas_png_name(name):
    basename = os.path.basename(name.replace('\\', '/')).lower()
    return basename if basename.endswith('.png') else basename + '.png'


def _plan(pages, prefix):
    """排好序的贴图两两配对，产出 [(源文件名列表, 输出文件名), ...]。

    第 1 组输出 <prefix>.png，第 2 组 <prefix>_2.png，依此类推；
    凑不齐对的那组只含一张，走复制而不是拼接。
    """
    plan = []
    i = 0
    group = 1
    while i < len(pages):
        output = f"{prefix}.png" if group == 1 else f"{prefix}_{group}.png"
        if i + 1 < len(pages):
            plan.append(([pages[i], pages[i + 1]], output))
            i += 2
        else:
            plan.append(([pages[i]], output))
            i += 1
        group += 1
    return plan


def run(mod_dir_path, progress_callback=print):
    """就地处理一个 mod 目录，返回给用户看的结论字符串。"""
    report = progress_callback if progress_callback else print
    report(f"\n--- Processing Mod Directory: {mod_dir_path} ---")

    atlas_candidates = sorted(
        name for name in os.listdir(mod_dir_path)
        if name.lower().endswith(('.atlas', '.atlas.txt'))
        and os.path.isfile(os.path.join(mod_dir_path, name))
    )
    if not atlas_candidates:
        return NO_ATLAS
    atlas_name = atlas_candidates[0]
    atlas_path = os.path.join(mod_dir_path, atlas_name)
    prefix = atlas_name[:atlas_name.lower().rindex('.atlas')]

    atlas_db, err = parse_atlas_file(atlas_path)
    if not atlas_db:
        report(f"  FATAL: {err or 'empty atlas'}")
        return ATLAS_UNPARSABLE
    by_basename = {}
    for name, value in atlas_db.items():
        page_name = _atlas_png_name(name)
        if page_name in by_basename:
            report(f"  FATAL: Duplicate atlas page basename: {page_name}")
            return ATLAS_UNPARSABLE
        by_basename[page_name] = value
    pages = _sorted_page_images(mod_dir_path, prefix, report, atlas_names=by_basename)
    if not pages:
        report("  FATAL: Atlas pages do not match the PNG files.")
        return ATLAS_UNPARSABLE
    if len(pages) != len(atlas_db) or len(by_basename) != len(atlas_db) \
            or {name.lower() for name in pages} != by_basename.keys():
        report("  FATAL: Atlas pages do not match the PNG files.")
        return ATLAS_UNPARSABLE
    plan = _plan(pages, prefix)
    if any(len({page_pma(by_basename[name.lower()]) for name in sources}) > 1
           for sources, _ in plan):
        return "FAILED: Cannot merge premultiplied and straight-alpha atlas pages."

    # 原件（atlas + 全部贴图）搬进 .old 备份
    old_dir = os.path.join(mod_dir_path, ".old")
    os.makedirs(old_dir, exist_ok=True)
    shutil.move(atlas_path, os.path.join(old_dir, os.path.basename(atlas_path)))
    for name in pages:
        shutil.move(os.path.join(mod_dir_path, name), os.path.join(old_dir, name))
    report(f"  Created backup directory: {old_dir}")
    report(f"  Moved original atlas and {len(pages)} PNG files to .old directory.")
    report("  Generated the following operations:")
    for sources, output in plan:
        report(f"    - {'merge' if len(sources) == 2 else 'copy'}: {sources} -> {output}")

    blocks = []
    for sources, output in plan:
        out_path = os.path.join(mod_dir_path, output)
        if len(sources) == 1:
            # 单张：原样复制；atlas 小节照搬（页大小沿用原值）
            shutil.copy(os.path.join(old_dir, sources[0]), out_path)
            page = by_basename[sources[0].lower()]
            blocks.append('\n'.join([output, *page_header_lines(page), page['sprites']]))
            continue

        first, second = sources
        with open_image_rgba_or_repair(os.path.join(old_dir, first)) as img1, \
                open_image_rgba_or_repair(os.path.join(old_dir, second)) as img2:
            w1, h1 = img1.size
            w2, h2 = img2.size
            size = w1 + w2, max(h1, h2)
            with Image.new('RGBA', size) as merged:
                merged.paste(img1, (0, 0))
                merged.paste(img2, (w1, 0))
                merged.save(out_path)

        p1, p2 = by_basename[first.lower()], by_basename[second.lower()]
        sprites = [s for s in (p1['sprites'], _shift_bounds(p2['sprites'], w1)) if s]
        blocks.append('\n'.join([output, *page_header_lines(p1, size), *sprites]))

    report(f"  Writing final atlas file to: {atlas_path}")
    with open(atlas_path, 'w', encoding='utf-8') as f:
        f.write('\n\n'.join(blocks))

    return f"Successfully merged files in {mod_dir_path}"
