"""Offsets in Spine 4.1/4.2 skeletons. Walk records without decoding meshes or curves."""
import re


SPINE_VERSION = re.compile(r"^4\.[12](?:\.\d+)?(?:[-+][\w.-]+)?$")
SLOT_COMPONENTS = (0, 4, 3, 7, 6, 1)
BONE_COMPONENTS = (1, 2, 1, 1, 2, 1, 1, 2, 1, 1)
PATH_COMPONENTS = (1, 1, 3)
PHYSICS_KEYS = {
    "inertia": 0, "strength": 1, "damping": 2, "mass": 4,
    "wind": 5, "gravity": 6, "mix": 7, "reset": 8,
}


class _Cursor:
    def __init__(self, raw):
        self.raw = raw
        self.pos = 0

    def skip(self, size):
        if size < 0 or self.pos + size > len(self.raw):
            raise ValueError(f"Invalid or truncated .skel at byte {self.pos}")
        self.pos += size

    def byte(self):
        self.skip(1)
        return self.raw[self.pos - 1]

    def varint(self):
        value = 0
        for shift in range(0, 35, 7):
            b = self.byte()
            value |= (b & 127) << shift
            if b < 128:
                if value <= 0xFFFFFFFF:
                    return value
                break
        raise ValueError("Invalid varint in .skel")

    def string(self, decode=False):
        length = self.varint()
        if length:
            start = self.pos
            self.skip(length - 1)
            return self.raw[start:self.pos].decode("utf-8") if decode else length > 1
        return None

    def refs(self, count):
        for _ in range(count):
            self.varint()

    def version(self):
        self.skip(8)
        version = self.string(decode=True)
        if not version or not SPINE_VERSION.fullmatch(version):
            raise ValueError(f"Unsupported Spine version: {version!r}")
        return version


def spine_binary_version(raw):
    """Read only the header, including Unity's surrogate-escaped TextAssets."""
    if isinstance(raw, str):
        raw = raw.encode('utf-8', 'surrogateescape')
    return _Cursor(raw or b'').version()


class _SkeletonLayout(_Cursor):
    def __init__(self, raw):
        super().__init__(raw)
        self.is_42 = self.version().startswith("4.2")
        self.skip(20 if self.is_42 else 16)
        self.nonessential = self.byte() != 0
        if self.nonessential:
            self.skip(4)
            self.string()
            self.string()
        for _ in range(self.varint()):
            self.string()
        for bone in range(self.varint()):
            self.string()
            if bone:
                self.varint()
            self.skip(32)
            if self.is_42:
                self.byte()
            else:
                self.varint()
            self.skip(1 + 4 * self.nonessential)
            if self.is_42 and self.nonessential:
                self.string()
                self.skip(1)
        for _ in range(self.varint()):
            self.string()
            self.varint()
            self.skip(8)
            self.refs(2)
            if self.is_42 and self.nonessential:
                self.skip(1)

    def constraints(self):
        for kind in ("ik", "transform", "path"):
            for _ in range(self.varint()):
                self.string()
                self.varint()  # order
                if not self.is_42 or kind == "path":
                    self.skip(1)  # skin required
                self.refs(self.varint())
                self.varint()  # target
                if not self.is_42:
                    if kind == "path":
                        self.refs(3)  # position, spacing, rotate modes
                    self.skip({"ik": 12, "transform": 50, "path": 24}[kind])
                elif kind == "ik":
                    flags = self.byte()
                    self.skip(4 * (int(flags & 96 == 96) + bool(flags & 128)))
                elif kind == "transform":
                    self.skip(4 * bin(self.byte() & 0xF8).count("1"))
                    self.skip(4 * bin(self.byte() & 0x7F).count("1"))
                else:
                    self.skip(20 + 4 * bool(self.byte() & 128))
        if self.is_42:
            for _ in range(self.varint()):
                self.string()
                self.refs(2)  # order, bone
                self.skip(4 * bin(self.byte() & 0xFE).count("1") + 21)
                self.skip(4 * bool(self.byte() & 128))  # global flags and mix

    def vertices(self, count, weighted):
        if not weighted:
            self.skip(8 * count)
        else:
            for _ in range(count):
                for _ in range(self.varint()):
                    self.varint()
                    self.skip(12)

    def attachment(self):
        if self.is_42:
            flags = self.byte()
            kind = flags & 7
            if flags & 8:
                self.varint()  # name override
            if kind in (0, 2, 3):
                if flags & 16:
                    self.varint()  # path
                if flags & 32:
                    self.skip(4)  # color
                if flags & 64:
                    self.refs(4)  # sequence
            if kind == 0:
                self.skip(24 + 4 * bool(flags & 128))
            elif kind == 2:
                hull, count = self.varint(), self.varint()
                self.vertices(count, flags & 128)
                self.skip(8 * count)  # UVs
                triangles = (2 * count - hull - 2) * 3
                if triangles < 0:
                    raise ValueError("Invalid .skel mesh hull")
                self.refs(triangles)
                if self.nonessential:
                    self.refs(self.varint())  # edges
                    self.skip(8)
            elif kind == 3:
                self.refs(2)  # skin index, parent
                self.skip(8 * self.nonessential)
            else:
                self.vertex_attachment(kind, flags)
        else:
            self.varint()  # optional name override
            kind = self.byte()
            if kind == 0:
                self.varint()
                self.skip(32)
            elif kind == 2:
                self.varint()
                self.skip(4)
                count = self.varint()
                self.skip(8 * count)
                self.skip(2 * self.varint())  # triangles
                self.vertices(count, self.byte())
                self.varint()  # hull
            elif kind == 3:
                self.varint()
                self.skip(4)
                self.refs(2)
                self.skip(1)
            else:
                self.vertex_attachment(kind, 0)
                return
            if self.byte():
                self.refs(4)
            if self.nonessential and kind in (2, 3):
                if kind == 2:
                    self.skip(2 * self.varint())
                self.skip(8)

    def vertex_attachment(self, kind, flags):
        if kind == 5:
            self.skip(12)
        elif kind in (1, 4, 6):
            if kind == 4 and not self.is_42:
                self.skip(2)  # closed, constant speed
            if kind == 6:
                self.varint()  # clip end slot
            count = self.varint()
            weighted = flags & (64 if kind == 4 else 16) if self.is_42 else self.byte()
            self.vertices(count, weighted)
            if kind == 4:
                self.skip(4 * (count // 3))
        else:
            raise ValueError(f"Unknown .skel attachment type {kind}")
        self.skip(4 * self.nonessential)

    def skin_slots(self):
        for _ in range(self.varint()):
            self.varint()  # slot
            for _ in range(self.varint()):
                self.varint()  # attachment name
                self.attachment()

    def animations(self):
        self.constraints()
        self.skin_slots()  # default skin, with only slot attachments
        for _ in range(self.varint()):
            if self.is_42:
                self.string()
                self.skip(4 * self.nonessential)
            else:
                self.varint()  # skin name ref
            for _ in range(5 if self.is_42 else 4):
                self.refs(self.varint())  # bones and each constraint kind
            self.skin_slots()
        self.event_audio = []
        for _ in range(self.varint()):
            if self.is_42:
                self.string()
            else:
                self.varint()
            self.varint()  # zigzag event integer
            self.skip(4)
            self.string()  # default string
            has_audio = bool(self.string())
            self.event_audio.append(has_audio)
            if has_audio:
                self.skip(8)
        return self.pos

    def curve(self, components):
        curve = self.byte()
        if curve == 2:
            self.skip(16 * components)
        elif curve not in (0, 1):
            raise ValueError(f"Unknown .skel curve type {curve}")

    def continuous_frames(self, frames, components, component_size=4):
        self.varint()  # bezier count
        if not frames:
            raise ValueError("Empty .skel curve timeline")
        for frame in range(frames):
            self.skip(4 + components * component_size)
            if frame:
                self.curve(components)

    def grouped_timelines(self):
        for _ in range(self.varint()):
            self.varint()  # owner index
            for _ in range(self.varint()):
                yield self.byte(), self.varint()

    def animation(self):
        self.varint()  # total number of timelines
        for kind, frames in self.grouped_timelines():  # slots
            if kind == 0:
                for _ in range(frames):
                    self.skip(4)
                    self.varint()
            else:
                self.continuous_frames(frames, SLOT_COMPONENTS[kind], 1)
        for kind, frames in self.grouped_timelines():  # bones
            if self.is_42 and kind == 10:
                self.skip(5 * frames)
            else:
                self.continuous_frames(frames, BONE_COMPONENTS[kind])
        for _ in range(self.varint()):  # IK
            self.varint()
            frames = self.varint()
            self.varint()  # bezier count
            for frame in range(frames):
                if self.is_42:
                    flags = self.byte()
                    self.skip(4 * (1 + int(flags & 3 == 3) + bool(flags & 4)))
                    if frame and flags & 128:
                        self.skip(32)
                else:
                    self.skip(12)
                    if frame:
                        self.curve(2)
                    self.skip(3)
        for _ in range(self.varint()):  # transform
            self.varint()
            self.continuous_frames(self.varint(), 6)
        for kind, frames in self.grouped_timelines():  # path
            self.continuous_frames(frames, PATH_COMPONENTS[kind])
        if self.is_42:
            for kind, frames in self.grouped_timelines():  # physics
                if kind == PHYSICS_KEYS["reset"]:
                    self.skip(4 * frames)
                elif kind in PHYSICS_KEYS.values():
                    self.continuous_frames(frames, 1)
                else:
                    raise ValueError(f"Unknown .skel physics timeline {kind}")
        self.attachment_timelines()
        for _ in range(self.varint()):  # draw order
            self.skip(4)
            self.refs(self.varint() * 2)
        for _ in range(self.varint()):  # events
            self.skip(4)
            event_id = self.varint()
            self.varint()
            self.skip(4)
            if self.is_42 or self.byte():
                self.string()
            if self.event_audio[event_id]:
                self.skip(8)

    def attachment_timelines(self):
        for _ in range(self.varint()):
            self.varint()  # skin
            for _ in range(self.varint()):
                self.varint()  # slot
                for _ in range(self.varint()):
                    self.varint()  # attachment
                    kind, frames = self.byte(), self.varint()
                    if kind == 0:  # deform
                        self.varint()  # bezier count
                        self.skip(4)  # first frame time
                        for frame in range(frames):
                            count = self.varint()
                            if count:
                                self.varint()  # starting vertex
                                self.skip(4 * count)
                            if frame + 1 < frames:
                                self.skip(4)
                                self.curve(1)
                    elif kind == 1:  # sequence
                        self.skip(12 * frames)
                    else:
                        raise ValueError(f"Unknown .skel attachment timeline {kind}")


def find_skel_after_slots_offset(raw):
    return _SkeletonLayout(raw).pos


def find_skel_animations_offset(raw):
    """Offset of the animation table's count field."""
    return _SkeletonLayout(raw).animations()


def animation_record_spans(raw):
    """Return (name, name_start, name_end, animation_end) for each animation."""
    layout = _SkeletonLayout(raw)
    layout.animations()
    spans = []
    try:
        for _ in range(layout.varint()):
            start = layout.pos
            name = layout.string(decode=True)
            if not name:
                raise ValueError("Missing .skel animation name")
            name_end = layout.pos
            layout.animation()
            spans.append((name, start, name_end, layout.pos))
    except IndexError as e:
        raise ValueError("Invalid .skel animation timeline or event index") from e
    if layout.pos != len(raw):
        raise ValueError(f"Unexpected data after .skel animations at byte {layout.pos}")
    return spans


def animation_name_spans(raw):
    """Return (name, start, end) for each length-prefixed animation name."""
    return [(name, start, end) for name, start, end, _ in animation_record_spans(raw)]
