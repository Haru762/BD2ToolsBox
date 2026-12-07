"""Decode mod images without letting damaged PNG metadata block repacking."""
import io
import os
import struct
import zlib

from PIL import Image


_PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"


def _scan_png_chunks(source, cleaned=None):
    """Validate critical CRCs, optionally copying chunks and dropping bad metadata."""
    seen = set()
    dropped = False
    while b"IEND" not in seen:
        header = source.read(8)
        if len(header) != 8:
            raise OSError("Truncated PNG chunk header")
        length, kind = struct.unpack(">I4s", header)
        ancillary = kind[:1].islower()
        if cleaned is not None:
            start = cleaned.tell()
            cleaned.write(header)
        checksum = None
        if cleaned is None and ancillary:
            source.seek(length, os.SEEK_CUR)
        else:
            checksum = zlib.crc32(kind)
            while length:
                block = source.read(min(length, 65536))
                if not block:
                    raise OSError(f"Truncated PNG chunk {kind!r}")
                length -= len(block)
                checksum = zlib.crc32(block, checksum)
                if cleaned is not None:
                    cleaned.write(block)
        crc = source.read(4)
        if len(crc) != 4:
            raise OSError(f"Truncated PNG checksum for {kind!r}")
        if checksum is not None and checksum != int.from_bytes(crc, "big"):
            if cleaned is None or not ancillary or kind == b"tRNS":
                raise OSError(f"Invalid PNG checksum for {kind!r}")
            cleaned.seek(start)
            cleaned.truncate()
            dropped = True
        elif cleaned is not None:
            cleaned.write(crc)
        seen.add(kind)
    if not {b"IHDR", b"IDAT"} <= seen:
        raise OSError("Missing required PNG chunks")
    return dropped


def open_image_rgba_or_repair(filepath):
    """Return a decoded RGBA image, retrying PNGs with only invalid metadata removed."""
    with open(filepath, "rb") as source:
        try:
            with Image.open(source) as image:
                image.load()
        except (OSError, SyntaxError) as error:
            source.seek(0)
            if source.read(len(_PNG_SIGNATURE)) == _PNG_SIGNATURE:
                with io.BytesIO() as cleaned:
                    cleaned.write(_PNG_SIGNATURE)
                    if _scan_png_chunks(source, cleaned):
                        cleaned.seek(0)
                        try:
                            with Image.open(cleaned) as image:
                                return image.convert("RGBA")
                        except SyntaxError as retry_error:
                            raise OSError(str(retry_error)) from retry_error
            if isinstance(error, SyntaxError):
                raise OSError(str(error)) from error
            raise
        if image.format == "PNG":
            # Pillow's decoder skips IDAT CRCs.
            source.seek(len(_PNG_SIGNATURE))
            _scan_png_chunks(source)
        return image.convert("RGBA")
