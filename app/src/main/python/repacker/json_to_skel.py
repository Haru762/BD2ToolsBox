# ---------------------------------------------------------------------------
# 来源与许可
#
# 本文件的 .json → .skel 转换逻辑源自 ReDustX
#   https://github.com/Jelosus2/ReDustX
#   Copyright (c) 2025 Jelosus2
#   许可：MIT（全文见本仓库 licenses/ReDustX-LICENSE.txt）
#
# MIT 允许并入 GPLv3 项目，条件是保留上述版权声明与许可全文 —— 所以这段注释
# 和 licenses/ 下那份全文都不能删。整个项目按 GPLv3 分发（见根目录 LICENSE），
# 但本文件源自 ReDustX 的那部分同时仍受 MIT 覆盖。
# ---------------------------------------------------------------------------


import hashlib
import io
import json
import os
import struct
import tempfile

from utils.spine_binary import PHYSICS_KEYS, SLOT_COMPONENTS, SPINE_VERSION, _Cursor


INHERIT = ('normal', 'onlytranslation', 'norotationorreflection', 'noscale', 'noscaleorreflection')
BLEND = ('normal', 'additive', 'multiply', 'screen')
ATTACHMENTS = ('region', 'boundingbox', 'mesh', 'linkedmesh', 'path', 'point', 'clipping')
SEQUENCE = ('hold', 'once', 'loop', 'pingpong', 'oncereverse', 'loopreverse', 'pingpongreverse')
SLOT_KEYS = ('attachment', 'rgba', 'rgb', 'rgba2', 'rgb2', 'alpha')
BONE_KEYS = ('rotate', 'translate', 'translatex', 'translatey', 'scale', 'scalex', 'scaley',
             'shear', 'shearx', 'sheary', 'inherit')
PATH_KEYS = ('position', 'spacing', 'mix')
BONE_TRANSFORMS = ('rotation', 'x', 'y', 'scaleX', 'scaleY', 'shearX', 'shearY', 'length')
REGION_TRANSFORMS = ('x', 'y', 'scaleX', 'scaleY', 'width', 'height')
TRANSFORM_OFFSETS = ('rotation', 'x', 'y', 'scaleX', 'scaleY', 'shearY')
TRANSFORM_MIXES = ('mixRotate', 'mixX', 'mixY', 'mixScaleX', 'mixScaleY', 'mixShearY')
PATH_MODES = (('fixed', 'percent'), ('length', 'fixed', 'percent', 'proportional'),
              ('tangent', 'chain', 'chainscale'))
CONSTRAINTS = ('ik', 'transform', 'path', 'physics')
PHYSICS_OFFSETS = ('x', 'y', 'rotate', 'scaleX', 'shearX')
PHYSICS_GLOBALS = ('inertia', 'strength', 'damping', 'mass', 'wind', 'gravity', 'mix')


def json_spine_version(data):
    meta = data.get('skeleton') if isinstance(data, dict) else None
    version = meta.get('spine') if isinstance(meta, dict) else None
    return version if isinstance(version, str) else None


def json_to_skel(json_file, output_file, target_version=None, bake_skin=None):
    """Convert a Spine 4.1/4.2 export; default to its declared binary version."""
    with open(json_file, 'r', encoding='utf-8-sig') as f:
        data = json.load(f)
    if bake_skin:
        bake_skin_into_default(data, bake_skin)
    write_skeleton_data_to_binary(data, output_file, target_version)


def _output_version(skeleton_data, target_version):
    source = json_spine_version(skeleton_data)
    version = source if target_version is None else target_version
    if not source or not SPINE_VERSION.fullmatch(source):
        raise ValueError(f"Cannot convert this file, unsupported Spine version: {source!r}")
    if not isinstance(version, str) or not SPINE_VERSION.fullmatch(version):
        raise ValueError(f"Cannot convert to unsupported Spine version: {version!r}")
    return version


def skel_to_dict(raw: bytes) -> dict:
    """Decode the runtime data of a Spine 4.1/4.2 skeleton for the binary writer."""
    reader = _Reader(raw)
    try:
        data = reader.skeleton()
    except (IndexError, KeyError) as e:
        raise ValueError(f"Invalid .skel index at byte {reader.pos}") from e
    if reader.pos != len(raw):
        raise ValueError(f"Unexpected data after .skel animations at byte {reader.pos}")
    return data


def skel_referenced_regions(raw: bytes) -> set:
    """Fast-parse only up to skins (skipping animations) and return referenced atlas region names."""
    reader = _Reader(raw)
    try:
        data = reader.skeleton(read_animations=False)
    except (IndexError, KeyError) as e:
        raise ValueError(f"Invalid .skel index at byte {reader.pos}") from e
    refs = set()
    for skin in data.get('skins') or ():
        for atts in (skin.get('attachments') or {}).values():
            for att_name, att in atts.items():
                if not isinstance(att, dict):
                    continue
                kind = att.get('type', 'region')
                if kind in ('region', 'mesh') and not att.get('sequence'):
                    ref = att.get('path') or att_name
                    if isinstance(ref, str) and ref:
                        refs.add(ref)
    return refs


def transcode_skel_bytes(raw: bytes, target_version: str, bake_skin=None) -> bytes:
    """Re-encode a binary skeleton in the requested Spine version (optionally baking a named skin into default)."""
    data = skel_to_dict(raw)
    if bake_skin:
        bake_skin_into_default(data, bake_skin)
    version = _output_version(data, target_version)
    with io.BytesIO() as output:
        _Writer(output, data, version).skeleton()
        return output.getvalue()


def bake_skin_into_default(data: dict, skin_name: str) -> bool:
    """Merge a named Spine skin's attachments, timelines, and skin-gated bones/constraints into 'default'."""
    import copy
    if not skin_name or skin_name == 'default' or not isinstance(data, dict):
        return False
    skins = data.get('skins')
    if not isinstance(skins, list):
        return False
    chosen = next((s for s in skins if isinstance(s, dict) and s.get('name') == skin_name), None)
    if chosen is None:
        return False

    default_skin = next((s for s in skins if isinstance(s, dict) and s.get('name') == 'default'), None)
    if default_skin is None:
        default_skin = {'name': 'default', 'attachments': {}}
        skins.insert(0, default_skin)
    raw_default_atts = default_skin.get('attachments')
    if not isinstance(raw_default_atts, dict):
        raw_default_atts = {}
        default_skin['attachments'] = raw_default_atts
    for slot_name, slot_atts in (chosen.get('attachments') or {}).items():
        if isinstance(slot_atts, dict):
            slot_bucket = raw_default_atts.get(slot_name)
            if not isinstance(slot_bucket, dict):
                slot_bucket = {}
                raw_default_atts[slot_name] = slot_bucket
            slot_bucket.update(copy.deepcopy(slot_atts))

    # Activate any skin-required bones / constraints referenced by the baked skin
    skin_bones = set(chosen.get('bones') or ())
    if skin_bones:
        for bone in (data.get('bones') or ()):
            if isinstance(bone, dict) and bone.get('name') in skin_bones and bone.get('skin'):
                bone['skin'] = False
    for kind in CONSTRAINTS:
        skin_c = set(chosen.get(kind) or ())
        if skin_c:
            for item in (data.get(kind) or ()):
                if isinstance(item, dict) and item.get('name') in skin_c and item.get('skin'):
                    item['skin'] = False

    # Copy attachment deform/sequence timelines from chosen skin to 'default'
    animations = data.get('animations')
    if isinstance(animations, dict):
        for anim in animations.values():
            if not isinstance(anim, dict):
                continue
            att_tl = anim.get('attachments')
            if isinstance(att_tl, dict) and skin_name in att_tl:
                src_slots = att_tl.get(skin_name) or {}
                dst_slots = att_tl.setdefault('default', {})
                for slot_name, slot_entries in src_slots.items():
                    if isinstance(slot_entries, dict):
                        dst_slots.setdefault(slot_name, {}).update(copy.deepcopy(slot_entries))
    return True


def transcode_skel(skel_file, output_file, target_version):
    """Transcode a binary skeleton file without publishing a partial output."""
    with open(skel_file, 'rb') as f:
        data = skel_to_dict(f.read())
    write_skeleton_data_to_binary(data, output_file, target_version)


def write_skeleton_data_to_binary(skeleton_data, output_file, target_version=None):
    version = _output_version(skeleton_data, target_version)
    part = None
    try:
        with tempfile.NamedTemporaryFile(mode='wb', dir=os.path.dirname(os.path.abspath(output_file)),
                                         suffix='.skel.part', delete=False) as f:
            part = f.name
            _Writer(f, skeleton_data, version).skeleton()
        os.replace(part, output_file)
        part = None
    finally:
        if part is not None:
            os.remove(part)


def _index(entries):
    return {entry['name']: i for i, entry in enumerate(entries)}


def _mixes(entry):
    return (entry.get('mixRotate', 1), entry.get('mixX', 1),
            entry.get('mixY', entry.get('mixX', 1)), entry.get('mixScaleX', 1),
            entry.get('mixScaleY', entry.get('mixScaleX', 1)), entry.get('mixShearY', 1))


def _path_mixes(entry):
    return _mixes(entry)[:3]


def _enum(values, name):
    return values.index(name.lower())


def _color(value, size=4):
    if value is None:
        return b'\xff' * size
    if len(value) == size * 2:
        return bytes.fromhex(value)
    raise ValueError(f"Invalid Spine color {value!r}")


def _inherit(entry):
    return _enum(INHERIT, entry.get('inherit', entry.get('transform', 'normal')))


def _curve(frame, components):
    curve = frame.get('curve')
    if curve in (None, 'linear'):
        return 0, ()
    if curve == 'stepped':
        return 1, ()
    if not isinstance(curve, list) or len(curve) != 4 * components:
        raise ValueError(f"Expected {4 * components} Spine bezier coordinates")
    return 2, curve


class _Writer:
    def __init__(self, file, data, version):
        self.write = file.write
        self.data = data
        self.version = version
        self.is_42 = version.startswith('4.2')
        self.bones = data.get('bones', [])
        self.slots = data.get('slots', [])
        self.constraints = {kind: data.get(kind) or [] for kind in CONSTRAINTS}
        self.constraints_idx = {kind: _index(values) for kind, values in self.constraints.items()}
        self.bone_idx, self.slot_idx = _index(self.bones), _index(self.slots)
        skins = data.get('skins') or []
        self.default = next((s for s in skins if s['name'] == 'default' and s.get('attachments')), None)
        self.other_skins = [s for s in skins if s['name'] != 'default']
        self.skins = ([self.default] if self.default else []) + self.other_skins
        self.skin_idx = _index(self.skins)
        self.events = data.get('events') or {}
        self.event_idx = {name: i for i, name in enumerate(self.events)}
        self.animations = data.get('animations') or {}
        self.strings = {}

    def byte(self, value):
        self.write(bytes((value,)))

    def var(self, value, signed=False):
        if signed:
            if not -(1 << 31) <= value < (1 << 31):
                raise ValueError(f"Spine int out of range: {value}")
            value = (value << 1) ^ (value >> 31)
        elif not 0 <= value <= 0xFFFFFFFF:
            raise ValueError(f"Spine varint out of range: {value}")
        while value >= 128:
            self.byte((value & 127) | 128)
            value >>= 7
        self.byte(value)

    def float(self, *values):
        if values:
            self.write(struct.pack(f'>{len(values)}f', *values))

    def string(self, value):
        if value is None:
            self.var(0)
        else:
            encoded = value.encode('utf-8')
            self.var(len(encoded) + 1)
            self.write(encoded)

    def ref(self, value):
        self.var(self.strings[value] if value else 0)

    def add_refs(self, entries):
        for name in entries:
            if name and name not in self.strings:
                self.strings[name] = len(self.strings) + 1

    def indices(self, names, index):
        self.var(len(names))
        for name in names:
            self.var(index[name])

    def skeleton(self):
        meta = self.data['skeleton']
        raw_hash = meta.get('_raw_hash')
        if not isinstance(raw_hash, bytes) or len(raw_hash) != 8:
            raw_hash = hashlib.sha256((meta.get('hash') or '').encode('utf-8')).digest()[:8]
        self.write(raw_hash)
        self.string(self.version)
        self.float(*(meta.get(key, 0) for key in ('x', 'y', 'width', 'height')))
        if self.is_42:
            self.float(meta.get('referenceScale', 100))
        self.byte(0)  # omit optional editor-only data

        if not self.is_42:
            self.add_refs(self.skin_idx)
            self.add_refs(self.events)
        for skin in self.skins:
            for slot in skin.get('attachments', {}).values():
                for name, item in slot.items():
                    self.add_refs((name, item.get('name'), item.get('path'), item.get('parent')))
                    if not self.is_42:
                        self.add_refs((item.get('skin'),))
        self.add_refs(slot.get('attachment') for slot in self.slots)
        for anim in self.animations.values():
            for slot in anim.get('slots', {}).values():
                self.add_refs(frame.get('name') for frame in slot.get('attachment', ()))
        self.var(len(self.strings))
        for name in self.strings:
            self.string(name)

        self.var(len(self.bones))
        for i, bone in enumerate(self.bones):
            self.string(bone['name'])
            if i:
                parent = self.bone_idx[bone['parent']]
                if parent >= i:
                    raise ValueError(f"Invalid parent for {bone['name']}")
                self.var(parent)
            self.float(bone.get('rotation', 0), bone.get('x', 0), bone.get('y', 0),
                       bone.get('scaleX', 1), bone.get('scaleY', 1), bone.get('shearX', 0),
                       bone.get('shearY', 0), bone.get('length', 0))
            # All inherit enum values fit in one byte (also a single varint in 4.1).
            self.byte(_inherit(bone))
            self.byte(bool(bone.get('skin')))

        self.var(len(self.slots))
        for slot in self.slots:
            self.string(slot['name'])
            self.var(self.bone_idx[slot['bone']])
            self.write(_color(slot.get('color')))
            dark = slot.get('dark')
            self.write(b'\x00' + _color(dark, 3) if dark else b'\xff' * 4)
            self.ref(slot.get('attachment'))
            self.var(_enum(BLEND, slot.get('blend', 'normal')))

        self.write_constraints()
        self.skin_slots(self.default or {})
        self.var(len(self.other_skins))
        for skin in self.other_skins:
            (self.string if self.is_42 else self.ref)(skin['name'])
            self.indices(skin.get('bones') or [], self.bone_idx)
            for kind in CONSTRAINTS[:4 if self.is_42 else 3]:
                self.indices(skin.get(kind) or [], self.constraints_idx[kind])
            self.skin_slots(skin)

        self.var(len(self.events))
        for name, event in self.events.items():
            (self.string if self.is_42 else self.ref)(name)
            self.var(event.get('int', 0), signed=True)
            self.float(event.get('float', 0))
            self.string(event.get('string', ''))
            audio = event.get('audio') or None
            self.string(audio)
            if audio:
                self.float(event.get('volume', 1), event.get('balance', 0))

        self.var(len(self.animations))
        for name, anim in self.animations.items():
            self.string(name)
            self.animation(anim)

    def write_constraints(self):
        if not self.is_42 and self.constraints['physics']:
            raise ValueError("Physics constraints require a Spine 4.2 target")
        for kind in CONSTRAINTS[:4 if self.is_42 else 3]:
            items = self.constraints[kind]
            self.var(len(items))
            for item in items:
                self.string(item['name'])
                self.var(item.get('order', 0))
                skin = bool(item.get('skin'))
                if not self.is_42 or kind == 'path':
                    self.byte(skin)
                if kind != 'physics':
                    self.indices(item.get('bones', []), self.bone_idx)
                    self.var((self.slot_idx if kind == 'path' else self.bone_idx)[item['target']])
                if kind == 'ik':
                    self.ik_constraint(item, skin)
                elif kind == 'transform':
                    self.transform_constraint(item, skin)
                elif kind == 'path':
                    self.path_constraint(item)
                else:
                    self.physics_constraint(item, skin)

    def ik_constraint(self, item, skin):
        mix, softness = item.get('mix', 1), item.get('softness', 0)
        bend = item.get('bendPositive', True)
        compress, stretch, uniform = (bool(item.get(key)) for key in ('compress', 'stretch', 'uniform'))
        if self.is_42:
            flags = skin | (bool(bend) << 1) | (compress << 2) | (stretch << 3) | (uniform << 4)
            self.byte(flags | (32 if mix else 0) | (64 if mix not in (0, 1) else 0)
                      | (128 if softness else 0))
            if mix not in (0, 1):
                self.float(mix)
            if softness:
                self.float(softness)
        else:
            self.float(mix, softness)
            self.write(bytes((1 if bend else 255, compress, stretch, uniform)))

    def transform_constraint(self, item, skin):
        local, relative = bool(item.get('local')), bool(item.get('relative'))
        offsets = tuple(item.get(key, 0) for key in TRANSFORM_OFFSETS)
        mixes = _mixes(item)
        if self.is_42:
            self.optional_floats(skin | (local << 1) | (relative << 2), 3, offsets[:5])
            self.optional_floats(0, 0, offsets[5:] + mixes)
        else:
            self.write(bytes((local, relative)))
            self.float(*offsets, *mixes)

    def optional_floats(self, flags, start, values):
        for i, value in enumerate(values, start):
            if value:
                flags |= 1 << i
        self.byte(flags)
        self.float(*(value for value in values if value))

    def path_constraint(self, item):
        position = _enum(PATH_MODES[0], item.get('positionMode', 'percent'))
        spacing = _enum(PATH_MODES[1], item.get('spacingMode', 'length'))
        rotate = _enum(PATH_MODES[2], item.get('rotateMode', 'tangent'))
        rotation = item.get('rotation', 0)
        if self.is_42:
            self.byte(position | (spacing << 1) | (rotate << 3) | (128 if rotation else 0))
            if rotation:
                self.float(rotation)
        else:
            self.write(bytes((position, spacing, rotate)))
            self.float(rotation)
        self.float(item.get('position', 0), item.get('spacing', 0), *_path_mixes(item))

    def physics_constraint(self, item, skin):
        self.var(self.bone_idx[item['bone']])
        controls = tuple(item.get(key, 0) for key in PHYSICS_OFFSETS)
        limit, mass = item.get('limit', 5000), item.get('mass', 1)
        has_limit, has_mass = limit != 5000, mass != 1
        flags = skin | (64 if has_limit else 0) | (128 if has_mass else 0)
        self.optional_floats(flags, 1, controls)
        if has_limit:
            self.float(limit)
        fps = int(item.get('fps', 60))
        if not 1 <= fps <= 255 or mass <= 0:
            raise ValueError("Invalid Spine physics fps or mass")
        self.byte(fps)
        self.float(item.get('inertia', 1), item.get('strength', 100), item.get('damping', 1))
        if has_mass:
            self.float(1 / mass)
        self.float(item.get('wind', 0), item.get('gravity', 0))
        flags = sum(1 << i for i, key in enumerate(PHYSICS_GLOBALS)
                    if item.get(key + 'Global'))
        mix = item.get('mix', 1)
        self.byte(flags | (128 if mix != 1 else 0))
        if mix != 1:
            self.float(mix)

    def skin_slots(self, skin):
        slots = skin.get('attachments') or {}
        self.var(len(slots))
        for name, attachments in slots.items():
            self.var(self.slot_idx[name])
            self.var(len(attachments))
            for name, item in attachments.items():
                self.ref(name)
                self.attachment(item)

    def attachment(self, item):
        kind = _enum(ATTACHMENTS, item.get('type', 'region'))
        name, path, color = item.get('name'), item.get('path'), item.get('color')
        seq = item.get('sequence')
        rotation = item.get('rotation', 0)
        coords = (item.get('x', 0), item.get('y', 0))
        size = (item.get('width', 32), item.get('height', 32))
        inherit = bool(item.get('timelines', True))
        vertices = item.get('vertices') or []
        uvs = item.get('uvs') or []
        count = len(uvs) // 2 if kind == 2 else item.get('vertexCount', 0)
        weighted = (count > 0 and len(vertices) != 2 * count) if kind == 2 \
            else len(vertices) != 2 * count
        triangles = item.get('triangles', []) if kind == 2 else []
        hull = item.get('hull', 0) if kind == 2 else 0
        if kind == 2:
            if len(uvs) % 2:
                raise ValueError("Invalid Spine mesh UVs")
            if len(triangles) % 3:
                raise ValueError("Invalid Spine mesh triangles")
            if any(not isinstance(value, int) or isinstance(value, bool)
                   or value < 0 or value >= count for value in triangles):
                raise ValueError("Invalid Spine mesh triangle index")
            if self.is_42:
                tri_count = len(triangles) // 3
                eff_hull = 2 * count - 2 - tri_count
                if eff_hull < 0:
                    pad = (-eff_hull + 1) // 2
                    uvs = list(uvs) + [0.0, 0.0] * pad
                    vertices = list(vertices) + (
                        [1, 0, 0.0, 0.0, 1.0] * pad if weighted
                        else [0.0, 0.0] * pad
                    )
                    count += pad
                    eff_hull = 2 * count - 2 - tri_count

        if self.is_42:
            flags = kind | (8 if name else 0)
            if kind in (0, 2, 3):
                flags |= (16 if path else 0) | (32 if color else 0) | (64 if seq is not None else 0)
                flags |= 128 if (rotation if kind == 0 else weighted if kind == 2 else inherit) else 0
            elif kind == 4:
                flags |= (16 if item.get('closed') else 0) | (32 if item.get('constantSpeed', True) else 0)
                flags |= 64 if weighted else 0
            elif kind in (1, 6) and weighted:
                flags |= 16
            self.byte(flags)
            if name:
                self.ref(name)
            if kind in (0, 2, 3):
                if path:
                    self.ref(path)
                if color:
                    self.write(_color(color))
                if seq is not None:
                    self.sequence(seq)
        else:
            self.ref(name)
            self.byte(kind)

        if kind == 0:
            if not self.is_42:
                self.ref(path)
            if not self.is_42 or rotation:
                self.float(rotation)
            self.float(*coords, item.get('scaleX', 1), item.get('scaleY', 1), *size)
            if not self.is_42:
                self.write(_color(color))
        elif kind == 2:
            if self.is_42:
                self.var(eff_hull)
                self.var(count)
                self.vertices(vertices, count, weighted)
                self.float(*uvs)
                for value in triangles:
                    self.var(value)
            else:
                self.ref(path)
                self.write(_color(color))
                self.var(count)
                self.float(*uvs)
                self.var(len(triangles))
                self.write(struct.pack(f'>{len(triangles)}H', *triangles))
                self.byte(weighted)
                self.vertices(vertices, count, weighted)
                self.var(hull)
        elif kind == 3:
            if self.is_42:
                self.var(self.skin_idx[item.get('skin') or 'default'])
                self.ref(item['parent'])
            else:
                self.ref(path)
                self.write(_color(color))
                self.ref(item.get('skin'))
                self.ref(item['parent'])
                self.byte(inherit)
        elif kind == 5:
            self.float(rotation, *coords)
        else:
            if kind == 4 and not self.is_42:
                self.write(bytes((bool(item.get('closed')), bool(item.get('constantSpeed', True)))))
            if kind == 6:
                self.var(self.slot_idx[item['end']] if item.get('end') else 0)
            self.var(count)
            if not self.is_42:
                self.byte(weighted)
            self.vertices(vertices, count, weighted)
            if kind == 4:
                lengths = item.get('lengths') or [0] * (count // 3)
                if len(lengths) != count // 3:
                    raise ValueError("Invalid Spine path lengths")
                self.float(*lengths)
        if not self.is_42 and kind in (0, 2, 3):
            self.byte(seq is not None)
            if seq is not None:
                self.sequence(seq)

    def sequence(self, sequence):
        self.var(sequence['count'])
        for key, default in (('start', 1), ('digits', 0), ('setup', 0)):
            self.var(sequence.get(key, default))

    def vertices(self, vertices, count, weighted):
        if not weighted:
            self.float(*vertices)
            return
        pos = 0
        for _ in range(count):
            bones = int(vertices[pos])
            self.var(bones)
            pos += 1
            for _ in range(bones):
                self.var(int(vertices[pos]))
                self.float(*vertices[pos + 1:pos + 4])
                pos += 4
        if pos != len(vertices):
            raise ValueError("Invalid Spine vertex weights")

    def animation(self, anim):
        slots = self.groups(anim.get('slots'))
        bones = self.groups(anim.get('bones'))
        ik = [(name, frames) for name, frames in anim.get('ik', {}).items() if frames]
        transform = [(name, frames) for name, frames in anim.get('transform', {}).items() if frames]
        paths = self.groups(anim.get('path') or anim.get('paths'))
        physics = self.groups(anim.get('physics'))
        attachments = self.attachment_groups(anim.get('attachments') or {})
        draw = anim.get('drawOrder') or anim.get('draworder') or []
        events = anim.get('events') or []
        if physics and not self.is_42:
            raise ValueError("Physics timelines require a Spine 4.2 target")
        total = sum(len(t) for groups in (slots, bones, paths, physics) for _, t in groups)
        total += sum(len(items) for slot_groups in attachments.values() for items in slot_groups.values())
        self.var(total + len(ik) + len(transform) + bool(draw) + bool(events))

        self.timeline_group(slots, self.slot_idx, self.slot_timeline)
        self.timeline_group(bones, self.bone_idx, self.bone_timeline)
        self.var(len(ik))
        for name, frames in ik:
            self.var(self.constraints_idx['ik'][name])
            self.var(len(frames))
            self.ik_timeline(frames)
        self.var(len(transform))
        for name, frames in transform:
            self.var(self.constraints_idx['transform'][name])
            self.var(len(frames))
            self.curved_frames(frames, 6, _mixes)
        self.timeline_group(paths, self.constraints_idx['path'], self.path_timeline)
        if self.is_42:
            indices = {name: i + 1 for name, i in self.constraints_idx['physics'].items()}
            indices[''] = 0  # timeline of all physics constraints
            self.timeline_group(physics, indices, self.physics_timeline)
        self.write_attachment_groups(attachments)

        self.var(len(draw))
        for frame in draw:
            self.float(frame.get('time', 0))
            offsets = frame.get('offsets') or []
            self.var(len(offsets))
            for offset in sorted(offsets, key=lambda x: self.slot_idx[x['slot']]):
                self.var(self.slot_idx[offset['slot']])
                self.var(int(offset.get('offset', 0)) & 0xFFFFFFFF)
        self.var(len(events))
        for frame in events:
            name = frame['name']
            defaults = self.events[name]
            self.float(frame.get('time', 0))
            self.var(self.event_idx[name])
            self.var(frame.get('int', defaults.get('int', 0)), signed=True)
            self.float(frame.get('float', defaults.get('float', 0)))
            if not self.is_42:
                self.byte(frame.get('string') is not None)
            if self.is_42 or frame.get('string') is not None:
                self.string(frame.get('string'))
            if defaults.get('audio'):
                self.float(frame.get('volume', 1), frame.get('balance', 0))

    @staticmethod
    def groups(data):
        groups = []
        for name, timelines in (data or {}).items():
            populated = [(kind.lower(), frames) for kind, frames in timelines.items() if frames]
            if populated:
                groups.append((name, populated))
        return groups

    def timeline_group(self, groups, index, write):
        self.var(len(groups))
        for name, timelines in groups:
            self.var(index[name])
            self.var(len(timelines))
            for kind, frames in timelines:
                write(kind, frames)

    def curved_frames(self, frames, components, values, byte_values=False):
        curves = [_curve(frame, components) for frame in frames[:-1]]
        self.var(sum(len(values) // 4 for _, values in curves))
        for i, frame in enumerate(frames):
            self.float(frame.get('time', 0))
            data = values(frame)
            if byte_values:
                self.write(data)
            else:
                self.float(*data)
            if i:
                curve, points = curves[i - 1]
                self.byte(curve)
                self.float(*points)

    def slot_timeline(self, kind, frames):
        index = SLOT_KEYS.index(kind)
        self.byte(index)
        self.var(len(frames))
        if kind == 'attachment':
            for frame in frames:
                self.float(frame.get('time', 0))
                self.ref(frame.get('name'))
        else:
            size = SLOT_COMPONENTS[index]

            def values(frame):
                if kind == 'alpha':
                    return bytes((int(max(0, min(1, frame.get('value', 0))) * 255 + 0.5),))
                if size > 4:
                    return _color(frame.get('light'), size - 3) + _color(frame.get('dark'), 3)
                return _color(frame.get('color'), size)

            self.curved_frames(frames, size, values, byte_values=True)

    def bone_timeline(self, kind, frames):
        index = BONE_KEYS.index(kind)
        self.byte(index)
        self.var(len(frames))
        if kind == 'inherit':
            if not self.is_42:
                raise ValueError("Inherit timelines require a Spine 4.2 target")
            for frame in frames:
                self.float(frame.get('time', 0))
                self.byte(_inherit(frame))
            return
        default = 1 if kind.startswith('scale') else 0
        keys = ('x', 'y') if kind in ('translate', 'scale', 'shear') else ('value',)
        self.curved_frames(frames, len(keys), lambda f: tuple(f.get(k, default) for k in keys))

    def ik_timeline(self, frames):
        curves = [_curve(frame, 2) for frame in frames[:-1]]
        self.var(sum(len(points) // 4 for _, points in curves))
        for i, frame in enumerate(frames):
            time, mix, softness = frame.get('time', 0), frame.get('mix', 1), frame.get('softness', 0)
            bend = frame.get('bendPositive', True)
            compress, stretch = bool(frame.get('compress')), bool(frame.get('stretch'))
            curve, values = curves[i - 1] if i else (0, ())
            if self.is_42:
                flags = ((1 if mix else 0) | (2 if mix not in (0, 1) else 0) | (4 if softness else 0)
                         | (8 if bend else 0) | (16 if compress else 0) | (32 if stretch else 0))
                self.byte(flags | (curve << 6))
                self.float(time)
                if mix not in (0, 1):
                    self.float(mix)
                if softness:
                    self.float(softness)
                self.float(*values)
            else:
                self.float(time, mix, softness)
                if i:
                    self.byte(curve)
                    self.float(*values)
                self.write(bytes((1 if bend else 255, compress, stretch)))

    def path_timeline(self, kind, frames):
        self.byte(PATH_KEYS.index(kind))
        self.var(len(frames))
        if kind == 'mix':
            self.curved_frames(frames, 3, _path_mixes)
        else:
            self.curved_frames(frames, 1, lambda f: (f.get('value', 0),))

    def physics_timeline(self, kind, frames):
        self.byte(PHYSICS_KEYS[kind])
        self.var(len(frames))
        if kind == 'reset':
            for frame in frames:
                self.float(frame.get('time', 0))
        else:
            self.curved_frames(frames, 1, lambda f: (f.get('value', 0),))

    @staticmethod
    def attachment_groups(attachments):
        groups = {}
        for skin, slots in attachments.items():
            for slot, items in slots.items():
                for name, timelines in items.items():
                    for kind, frames in timelines.items():
                        if frames:
                            groups.setdefault(skin, {}).setdefault(slot, []).append((name, kind, frames))
        return groups

    def write_attachment_groups(self, groups):
        self.var(len(groups))
        for skin, slots in groups.items():
            self.var(self.skin_idx[skin])
            self.var(len(slots))
            for slot, items in slots.items():
                self.var(self.slot_idx[slot])
                self.var(len(items))
                for name, kind, frames in items:
                    self.ref(name)
                    self.byte(('deform', 'sequence').index(kind))
                    self.var(len(frames))
                    if kind == 'sequence':
                        delay = 0
                        for frame in frames:
                            delay = frame.get('delay', delay)
                            self.float(frame.get('time', 0))
                            packed = (_enum(SEQUENCE, frame.get('mode', 'hold'))
                                      | (int(frame.get('index', 0)) << 4))
                            self.write(struct.pack('>i', packed))
                            self.float(delay)
                    else:
                        curves = [_curve(frame, 1) for frame in frames[:-1]]
                        self.var(sum(len(values) // 4 for _, values in curves))
                        self.float(frames[0].get('time', 0))
                        for i, frame in enumerate(frames):
                            vertices = frame.get('vertices') or []
                            self.var(len(vertices))
                            if vertices:
                                self.var(frame.get('offset', 0))
                                self.float(*vertices)
                            if i < len(curves):
                                self.float(frames[i + 1].get('time', 0))
                                self.byte(curves[i][0])
                                self.float(*curves[i][1])


class _Reader(_Cursor):
    """Mirror _Writer, resolving binary indices to names and omitting editor-only fields."""

    def take(self, size):
        self.skip(size)
        return self.raw[self.pos - size:self.pos]

    def unpack(self, fmt):
        size = struct.calcsize(fmt)
        self.skip(size)
        return struct.unpack_from(fmt, self.raw, self.pos - size)

    def floats(self, count):
        return self.unpack(f'>{count}f')

    def float(self):
        return self.floats(1)[0]

    def ref(self):
        return self.strings[self.varint()]

    def text(self):
        return self.string(decode=True)

    def signed_varint(self):
        value = self.varint()
        return (value >> 1) ^ -(value & 1)

    def indexed_name(self, entries):
        return entries[self.varint()]['name']

    def names(self, entries):
        return [self.indexed_name(entries) for _ in range(self.varint())]

    def skeleton(self, read_animations=True):
        version = self.version()
        self.is_42 = version.startswith('4.2')
        meta = {'spine': version, '_raw_hash': self.raw[:8]}
        meta.update(zip(('x', 'y', 'width', 'height'), self.floats(4)))
        meta['referenceScale'] = self.float() if self.is_42 else 100
        self.nonessential = bool(self.byte())
        if self.nonessential:
            self.skip(4)  # fps
            self.string()  # images path
            self.string()  # audio path

        self.strings = [None] + [self.text() for _ in range(self.varint())]
        self.bones = []
        for _ in range(self.varint()):
            bone = {'name': self.text()}
            if self.bones:
                bone['parent'] = self.indexed_name(self.bones)
            bone.update(zip(BONE_TRANSFORMS, self.floats(8)))
            bone['inherit'] = INHERIT[self.byte() if self.is_42 else self.varint()]
            bone['skin'] = bool(self.byte())
            if self.nonessential:
                self.skip(4)
                if self.is_42:
                    self.string()  # icon
                    self.skip(1)  # visible
            self.bones.append(bone)

        self.slots = []
        for _ in range(self.varint()):
            slot = {'name': self.text(), 'bone': self.indexed_name(self.bones),
                    'color': self.take(4).hex()}
            dark = self.take(4)
            slot['dark'] = None if dark == b'\xff' * 4 else dark[1:].hex()
            slot['attachment'] = self.ref()
            slot['blend'] = BLEND[self.varint()]
            if self.is_42 and self.nonessential:
                self.skip(1)  # visible
            self.slots.append(slot)

        kinds = CONSTRAINTS if self.is_42 else CONSTRAINTS[:-1]
        self.constraints = {kind: [] for kind in CONSTRAINTS}
        for kind in kinds:
            self.constraints[kind] = [self.constraint(kind) for _ in range(self.varint())]

        self.linked_meshes = []
        default = self.skin_slots()
        self.skins = [{'name': 'default', 'attachments': default}] if default else []
        for _ in range(self.varint()):
            skin = {'name': self.text() if self.is_42 else self.ref()}
            if self.is_42 and self.nonessential:
                self.skip(4)  # skin color
            skin['bones'] = self.names(self.bones)
            for kind in kinds:
                skin[kind] = self.names(self.constraints[kind])
            if not self.is_42:
                skin['physics'] = []
            skin['attachments'] = self.skin_slots()
            self.skins.append(skin)
        # A linked mesh can refer to a skin that appears later in the table.
        for item, index in self.linked_meshes:
            item['skin'] = self.skins[index]['name']

        if not read_animations:
            return {'skeleton': meta, 'bones': self.bones, 'slots': self.slots, **self.constraints,
                    'skins': self.skins, 'events': {}, 'animations': {}}

        self.events = {}
        for _ in range(self.varint()):
            name = self.text() if self.is_42 else self.ref()
            event = {'int': self.signed_varint(), 'float': self.float(), 'string': self.text(),
                     'audio': self.text()}
            if event['audio']:
                event['volume'], event['balance'] = self.floats(2)
            self.events[name] = event
        self.event_names = list(self.events)

        animations = {}
        for _ in range(self.varint()):
            name = self.text()
            if not name or name in animations:
                raise ValueError(f"Missing or duplicate .skel animation name: {name!r}")
            animations[name] = self.animation()
        return {'skeleton': meta, 'bones': self.bones, 'slots': self.slots, **self.constraints,
                'skins': self.skins, 'events': self.events, 'animations': animations}

    def constraint(self, kind):
        item = {'name': self.text(), 'order': self.varint()}
        if not self.is_42 or kind == 'path':
            item['skin'] = bool(self.byte())
        if kind != 'physics':
            item['bones'] = self.names(self.bones)
            item['target'] = self.indexed_name(self.slots if kind == 'path' else self.bones)
        if kind == 'ik':
            if self.is_42:
                flags = self.byte()
                item['skin'] = bool(flags & 1)
                item['mix'] = self.ik_mix(flags >> 5)
                item['softness'] = self.float() if flags & 128 else 0
                for i, key in enumerate(('bendPositive', 'compress', 'stretch', 'uniform'), 1):
                    item[key] = bool(flags & (1 << i))
            else:
                item['mix'], item['softness'] = self.floats(2)
                item['bendPositive'] = self.byte() == 1
                for key in ('compress', 'stretch', 'uniform'):
                    item[key] = bool(self.byte())
        elif kind == 'transform':
            if self.is_42:
                flags = self.byte()
                item.update(skin=bool(flags & 1), local=bool(flags & 2), relative=bool(flags & 4))
                item.update(self.optional_floats(flags, 3, TRANSFORM_OFFSETS[:5]))
                item.update(self.optional_floats(self.byte(), 0, TRANSFORM_OFFSETS[5:] + TRANSFORM_MIXES))
            else:
                item.update(local=bool(self.byte()), relative=bool(self.byte()))
                item.update(zip(TRANSFORM_OFFSETS + TRANSFORM_MIXES, self.floats(12)))
        elif kind == 'path':
            if self.is_42:
                flags = self.byte()
                modes = (flags & 1, (flags >> 1) & 3, (flags >> 3) & 3)
                item['rotation'] = self.float() if flags & 128 else 0
            else:
                modes = (self.varint(), self.varint(), self.varint())
                item['rotation'] = self.float()
            for key, choices, mode in zip(('positionMode', 'spacingMode', 'rotateMode'), PATH_MODES, modes):
                item[key] = choices[mode]
            item.update(zip(('position', 'spacing') + TRANSFORM_MIXES[:3], self.floats(5)))
        else:
            self.physics_constraint(item)
        return item

    def optional_floats(self, flags, start, keys):
        return {key: self.float() if flags & (1 << i) else 0 for i, key in enumerate(keys, start)}

    def physics_constraint(self, item):
        item['bone'] = self.indexed_name(self.bones)
        flags = self.byte()
        item['skin'] = bool(flags & 1)
        item.update(self.optional_floats(flags, 1, PHYSICS_OFFSETS))
        item['limit'] = self.float() if flags & 64 else 5000
        item['fps'] = self.byte()
        item['inertia'], item['strength'], item['damping'] = self.floats(3)
        mass_inverse = self.float() if flags & 128 else 1
        item['mass'] = 1 / mass_inverse if mass_inverse else float('inf')
        item['wind'], item['gravity'] = self.floats(2)
        flags = self.byte()
        item['mix'] = self.float() if flags & 128 else 1
        for i, key in enumerate(PHYSICS_GLOBALS):
            item[key + 'Global'] = bool(flags & (1 << i))

    def skin_slots(self):
        slots = {}
        for _ in range(self.varint()):
            slot = self.indexed_name(self.slots)
            slots[slot] = {self.ref(): self.attachment() for _ in range(self.varint())}
        return slots

    def attachment(self):
        if self.is_42:
            flags = self.byte()
            kind = ATTACHMENTS[flags & 7]
            name = self.ref() if flags & 8 else None
        else:
            name = self.ref()
            kind = ATTACHMENTS[self.byte()]
            flags = 0
        item = {'type': kind, 'name': name}
        textured = kind in ('region', 'mesh', 'linkedmesh')
        if textured:
            item['path'] = self.ref() if not self.is_42 or flags & 16 else None
            if kind != 'region' or self.is_42:
                item['color'] = self.take(4).hex() if not self.is_42 or flags & 32 else 'ffffffff'
            if self.is_42:
                item['sequence'] = self.sequence() if flags & 64 else None

        if kind == 'region':
            item['rotation'] = self.float() if not self.is_42 or flags & 128 else 0
            item.update(zip(REGION_TRANSFORMS, self.floats(6)))
            if not self.is_42:
                item['color'] = self.take(4).hex()
        elif kind == 'mesh':
            self.mesh(item, flags)
        elif kind == 'linkedmesh':
            if self.is_42:
                self.linked_meshes.append((item, self.varint()))
            else:
                item['skin'] = self.ref() or 'default'
            item['parent'] = self.ref()
            item['timelines'] = bool(flags & 128 if self.is_42 else self.byte())
        elif kind == 'point':
            item.update(zip(('rotation', 'x', 'y'), self.floats(3)))
        else:
            if kind == 'path':
                item['closed'] = bool(flags & 16 if self.is_42 else self.byte())
                item['constantSpeed'] = bool(flags & 32 if self.is_42 else self.byte())
            elif kind == 'clipping':
                item['end'] = self.indexed_name(self.slots)
            count = item['vertexCount'] = self.varint()
            weighted_flag = 64 if kind == 'path' else 16
            item['vertices'] = self.vertices(count, flags & weighted_flag if self.is_42 else self.byte())
            if kind == 'path':
                item['lengths'] = list(self.floats(count // 3))

        if textured and not self.is_42:
            item['sequence'] = self.sequence() if self.byte() else None
        if self.nonessential:
            if kind == 'mesh':
                if self.is_42:
                    self.refs(self.varint())  # edges
                else:
                    self.skip(2 * self.varint())
            if kind in ('mesh', 'linkedmesh'):
                self.skip(8)  # width, height
            elif not textured:
                self.skip(4)  # color
        return item

    def mesh(self, item, flags):
        if self.is_42:
            hull = item['hull'] = self.varint()
            count = self.varint()
            item['vertices'] = self.vertices(count, flags & 128)
            item['uvs'] = list(self.floats(count * 2))
            triangles = (2 * count - hull - 2) * 3
            if triangles < 0:
                raise ValueError("Invalid .skel mesh hull")
            item['triangles'] = [self.varint() for _ in range(triangles)]
        else:
            count = self.varint()
            item['uvs'] = list(self.floats(count * 2))
            item['triangles'] = list(self.unpack(f'>{self.varint()}H'))
            item['vertices'] = self.vertices(count, self.byte())
            item['hull'] = self.varint()

    def sequence(self):
        return {key: self.varint() for key in ('count', 'start', 'digits', 'setup')}

    def vertices(self, count, weighted):
        if not weighted:
            return list(self.floats(count * 2))
        vertices = []
        for _ in range(count):
            bones = self.varint()
            vertices.append(bones)
            for _ in range(bones):
                vertices.append(self.varint())
                vertices.extend(self.floats(3))
        return vertices

    def animation(self):
        self.varint()  # timeline count hint
        anim = {
            'slots': self.timeline_groups(self.slots, SLOT_KEYS, self.slot_timeline),
            'bones': self.timeline_groups(self.bones, BONE_KEYS, self.bone_timeline),
            'ik': self.constraint_timelines('ik', self.ik_timeline),
            'transform': self.constraint_timelines(
                'transform', lambda n: self.float_frames(n, TRANSFORM_MIXES)),
            'path': self.timeline_groups(self.constraints['path'], PATH_KEYS, self.path_timeline),
        }
        if self.is_42:
            # Index zero applies a timeline to every physics constraint.
            owners = [{'name': ''}] + self.constraints['physics']
            keys = {i: kind for kind, i in PHYSICS_KEYS.items()}
            anim['physics'] = self.timeline_groups(owners, keys, self.physics_timeline)
        else:
            anim['physics'] = {}
        anim['attachments'] = self.attachment_timelines()
        anim['drawOrder'] = [self.draw_order_frame() for _ in range(self.varint())]
        anim['events'] = [self.event_frame() for _ in range(self.varint())]
        return anim

    def timeline_groups(self, owners, keys, read_frames):
        groups = {}
        for _ in range(self.varint()):
            name = self.indexed_name(owners)
            timelines = {}
            for _ in range(self.varint()):
                kind = keys[self.byte()]
                timelines[kind] = read_frames(kind, self.varint())
            groups[name] = timelines
        return groups

    def constraint_timelines(self, kind, read_frames):
        owners = self.constraints[kind]
        return {self.indexed_name(owners): read_frames(self.varint()) for _ in range(self.varint())}

    def curve(self, frame, kind, components):
        if kind == 1:
            frame['curve'] = 'stepped'
        elif kind == 2:
            frame['curve'] = list(self.floats(4 * components))
        elif kind != 0:
            raise ValueError(f"Unknown .skel curve type {kind}")

    def curved_frames(self, count, components, read_values):
        self.varint()  # bezier count
        if not count:
            raise ValueError("Empty .skel curve timeline")
        frames = []
        for _ in range(count):
            frame = {'time': self.float(), **read_values()}
            if frames:
                self.curve(frames[-1], self.byte(), components)
            frames.append(frame)
        return frames

    def float_frames(self, count, keys):
        return self.curved_frames(count, len(keys), lambda: dict(zip(keys, self.floats(len(keys)))))

    def slot_timeline(self, kind, count):
        if kind == 'attachment':
            return [{'time': self.float(), 'name': self.ref()} for _ in range(count)]
        size = SLOT_COMPONENTS[SLOT_KEYS.index(kind)]

        def values():
            if kind == 'alpha':
                return {'value': self.byte() / 255}
            if size > 4:
                return {'light': self.take(size - 3).hex(), 'dark': self.take(3).hex()}
            return {'color': self.take(size).hex()}

        return self.curved_frames(count, size, values)

    def bone_timeline(self, kind, count):
        if kind == 'inherit':
            if not self.is_42:
                raise ValueError("Inherit timelines require a Spine 4.2 source")
            return [{'time': self.float(), 'inherit': INHERIT[self.byte()]} for _ in range(count)]
        return self.float_frames(count, ('x', 'y') if kind in ('translate', 'scale', 'shear') else ('value',))

    def ik_mix(self, flags):
        return (self.float() if flags & 2 else 1) if flags & 1 else 0

    def ik_timeline(self, count):
        self.varint()  # bezier count
        frames = []
        for _ in range(count):
            if self.is_42:
                flags = self.byte()
                frame = {'time': self.float(), 'mix': self.ik_mix(flags),
                         'softness': self.float() if flags & 4 else 0,
                         'bendPositive': bool(flags & 8), 'compress': bool(flags & 16),
                         'stretch': bool(flags & 32)}
                if frames:
                    self.curve(frames[-1], flags >> 6, 2)
            else:
                time, mix, softness = self.floats(3)
                if frames:
                    self.curve(frames[-1], self.byte(), 2)
                frame = {'time': time, 'mix': mix, 'softness': softness,
                         'bendPositive': self.byte() == 1, 'compress': bool(self.byte()),
                         'stretch': bool(self.byte())}
            frames.append(frame)
        return frames

    def path_timeline(self, kind, count):
        return self.float_frames(count, TRANSFORM_MIXES[:3] if kind == 'mix' else ('value',))

    def physics_timeline(self, kind, count):
        if kind == 'reset':
            return [{'time': self.float()} for _ in range(count)]
        return self.float_frames(count, ('value',))

    def attachment_timelines(self):
        groups = {}
        for _ in range(self.varint()):
            skin = self.indexed_name(self.skins)
            slots = groups.setdefault(skin, {})
            for _ in range(self.varint()):
                slot = self.indexed_name(self.slots)
                items = slots.setdefault(slot, {})
                for _ in range(self.varint()):
                    name = self.ref()
                    kind, count = self.byte(), self.varint()
                    if kind == 0:
                        key, frames = 'deform', self.deform_timeline(count)
                    elif kind == 1:
                        key, frames = 'sequence', self.sequence_timeline(count)
                    else:
                        raise ValueError(f"Unknown .skel attachment timeline {kind}")
                    items.setdefault(name, {})[key] = frames
        return groups

    def deform_timeline(self, count):
        if not count:
            raise ValueError("Empty .skel deform timeline")
        self.varint()  # bezier count
        time = self.float()
        frames = []
        for i in range(count):
            frame = {'time': time}
            size = self.varint()
            if size:
                frame['offset'] = self.varint()
                frame['vertices'] = list(self.floats(size))
            if i + 1 < count:
                time = self.float()
                self.curve(frame, self.byte(), 1)
            frames.append(frame)
        return frames

    def sequence_timeline(self, count):
        frames = []
        for _ in range(count):
            time, packed, delay = self.unpack('>fif')
            frames.append({'time': time, 'mode': SEQUENCE[packed & 15], 'index': packed >> 4, 'delay': delay})
        return frames

    def draw_order_frame(self):
        time = self.float()
        offsets = []
        for _ in range(self.varint()):
            slot = self.indexed_name(self.slots)
            value = self.varint()
            offsets.append({'slot': slot, 'offset': value - 0x100000000 if value >= 0x80000000 else value})
        return {'time': time, 'offsets': offsets}

    def event_frame(self):
        time = self.float()
        name = self.event_names[self.varint()]
        frame = {'time': time, 'name': name, 'int': self.signed_varint(), 'float': self.float(),
                 'string': self.text() if self.is_42 or self.byte() else None}
        if self.events[name]['audio']:
            frame['volume'], frame['balance'] = self.floats(2)
        return frame
