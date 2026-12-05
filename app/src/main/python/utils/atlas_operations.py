"""Spine atlas page headers and lossless region text."""
from typing import Dict, Optional, Tuple

DEFAULT_FILTER_LINE = ' filter: Linear, Linear'


def atlas_page_indices(lines):
    """Page names are separated by blank lines, not by a .png suffix."""
    new_page = True
    for i, line in enumerate(lines):
        stripped = line.strip().lstrip('\ufeff')
        if not stripped:
            new_page = True
        elif new_page and (':' not in stripped or stripped.lower().endswith('.png')):
            yield i
            new_page = False


def parse_atlas_file(atlas_path: str) -> Tuple[Optional[Dict], Optional[str]]:
    try:
        with open(atlas_path, 'r', encoding='utf-8-sig') as f:
            lines = f.read().splitlines()
        starts = list(atlas_page_indices(lines))
        pages = {}
        for start, end in zip(starts, starts[1:] + [len(lines)]):
            name = lines[start].strip()
            headers = {}
            region = start + 1
            while region < end:
                line = lines[region]
                key, sep, _ = line.strip().partition(':')
                if not sep:
                    break
                headers[key] = line
                region += 1
            while end > region and not lines[end - 1].strip():
                end -= 1
            page = {'headers': headers, 'sprites': '\n'.join(lines[region:end]),
                    'filter_line': headers.get('filter', DEFAULT_FILTER_LINE)}
            if 'size' in headers:
                page['size_line'] = headers['size']
            if name in pages:
                raise ValueError(f"Duplicate atlas page: {name}")
            pages[name] = page
        return pages, None
    except (OSError, ValueError) as e:
        return None, f"Error reading atlas {atlas_path}: {e}"


def page_pma(page):
    return page['headers'].get('pma', '').partition(':')[2].strip().lower() == 'true'


def page_header_lines(page, size=None):
    headers = dict(page['headers'])
    if size is not None:
        headers['size'] = ' size: {},{}'.format(*size)
    elif 'size' not in headers:
        headers['size'] = ' size: 0,0'
    headers.setdefault('filter', DEFAULT_FILTER_LINE)
    return [headers.pop('size'), *headers.values()]


def _shift_bounds(sprites, dx, dy=0):
    """Shift both modern bounds and legacy xy; keep region sizes intact."""
    moved = []
    for line in sprites.splitlines():
        key, sep, values = line.lstrip().partition(':')
        count = {'bounds': 4, 'xy': 2}.get(key)
        if sep and count:
            try:
                coords = [int(value) for value in values.split(',')]
                if len(coords) == count:
                    coords[0] += dx
                    coords[1] += dy
                    indent = line[:len(line) - len(line.lstrip())]
                    line = f"{indent}{key}: {','.join(map(str, coords))}"
            except ValueError:
                pass
        moved.append(line)
    return '\n'.join(moved)
