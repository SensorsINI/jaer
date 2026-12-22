"""Sequential AEDAT-4 reader for DV packets, IMU samples, and jAER LBEV event bins."""

from __future__ import annotations

import re
import struct
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator, Literal

import numpy as np

from pyjaer.shared_memory import EVENT_OUT, scale_to_uint8

VERSION_LINE = b"#!AER-DAT4.0\r\n"
LZ4_MAGIC = b"\x04\x22\x4d\x18"
ZSTD_MAGIC = b"\x28\xb5\x2f\xfd"

COMPRESSION_NONE = 0
COMPRESSION_LZ4 = 1
COMPRESSION_LZ4_HIGH = 2
COMPRESSION_ZSTD = 3
COMPRESSION_ZSTD_HIGH = 4
COMPRESSION_NAMES = {
    COMPRESSION_NONE: "NONE",
    COMPRESSION_LZ4: "LZ4",
    COMPRESSION_LZ4_HIGH: "LZ4_HIGH",
    COMPRESSION_ZSTD: "ZSTD",
    COMPRESSION_ZSTD_HIGH: "ZSTD_HIGH",
}

FRAME_FORMATS = {
    0: ("OPENCV_8U_C1", np.uint8, 1, False),
    2: ("OPENCV_16U_C1", np.dtype("<u2"), 1, False),
    16: ("OPENCV_8U_C3", np.uint8, 3, True),
    18: ("OPENCV_16U_C3", np.dtype("<u2"), 3, True),
    24: ("OPENCV_8U_C4", np.uint8, 4, True),
    26: ("OPENCV_16U_C4", np.dtype("<u2"), 4, True),
}

IMU_OUT = np.dtype(
    [
        ("t", "<i8"),
        ("temperature", "<f4"),
        ("accel_x", "<f4"),
        ("accel_y", "<f4"),
        ("accel_z", "<f4"),
        ("gyro_x", "<f4"),
        ("gyro_y", "<f4"),
        ("gyro_z", "<f4"),
        ("mag_x", "<f4"),
        ("mag_y", "<f4"),
        ("mag_z", "<f4"),
    ]
)

_ATTR = re.compile(
    r'<attr\s+key\s*=\s*"([^"]+)"\s+type\s*=\s*"[^"]*"\s*>\s*([^<]*?)\s*</attr>',
    re.IGNORECASE,
)
_STREAM = re.compile(r'<node\s+name\s*=\s*"(\d+)"[^>]*>', re.IGNORECASE)
_LOSSY_NODE = re.compile(
    r'<node\s+name\s*=\s*"jAERLossyTimeBins"[^>]*>(.*?)</node>',
    re.IGNORECASE | re.DOTALL,
)
_DV_FAMILY = re.compile(r"(?i)DVX.*|DAVIS.*|DVS.*")

Coordinates = Literal["jaer", "file"]


class Aedat4Error(ValueError):
    """The file is not a readable AEDAT-4 recording."""


@dataclass(frozen=True)
class StreamInfo:
    """One numbered stream from the AEDAT-4 infoNode."""

    stream_id: int
    kind: str
    type_identifier: str
    source: str | None
    size_x: int | None
    size_y: int | None
    original_module_name: str | None
    dv_opencv_coordinates: bool


@dataclass(frozen=True)
class RecordingFrame:
    """One recorded frame.

    ``pixels`` is the captured array, shape ``(height, width)`` or
    ``(height, width, channels)``. DAVIS APS is uint16. Color DV frames are
    RGB. With ``coordinates="jaer"``, ``y=0`` is the bottom row, matching
    ``aps_frame()``. ``image`` is uint8 scaled from this frame's own min and
    max. ``timestamp_us`` is the frame end in microseconds.
    """

    pixels: np.ndarray
    image: np.ndarray
    timestamp_us: int
    timestamp_start_us: int
    exposure_us: int
    format: str


@dataclass(frozen=True)
class Packet:
    """One decoded AEDAT-4 packet."""

    stream_id: int
    kind: str
    events: np.ndarray | None = None
    frame: RecordingFrame | None = None
    imu: np.ndarray | None = None


def _u16(buf: memoryview, pos: int) -> int:
    return struct.unpack_from("<H", buf, pos)[0]


def _i32(buf: memoryview, pos: int) -> int:
    return struct.unpack_from("<i", buf, pos)[0]


def _u32(buf: memoryview, pos: int) -> int:
    return struct.unpack_from("<I", buf, pos)[0]


def _i64(buf: memoryview, pos: int) -> int:
    return struct.unpack_from("<q", buf, pos)[0]


def _f32(buf: memoryview, pos: int) -> float:
    return struct.unpack_from("<f", buf, pos)[0]


class _Table:
    def __init__(self, buf: memoryview, pos: int) -> None:
        if pos < 0 or pos + 4 > len(buf):
            raise Aedat4Error("FlatBuffers table is truncated")
        self.buf = buf
        self.pos = pos
        vtable = pos - _i32(buf, pos)
        if vtable < 0 or vtable + 4 > len(buf):
            raise Aedat4Error("FlatBuffers vtable is truncated")
        self.vtable = vtable
        self.vsize = _u16(buf, vtable)

    def _field(self, index: int) -> int:
        slot = 4 + index * 2
        if slot + 2 > self.vsize:
            return 0
        offset = _u16(self.buf, self.vtable + slot)
        return 0 if offset == 0 else self.pos + offset

    def get_int8(self, index: int, default: int = 0) -> int:
        field = self._field(index)
        return default if field == 0 else self.buf[field]

    def get_int16(self, index: int, default: int = 0) -> int:
        field = self._field(index)
        return default if field == 0 else struct.unpack_from("<h", self.buf, field)[0]

    def get_int32(self, index: int, default: int = 0) -> int:
        field = self._field(index)
        return default if field == 0 else _i32(self.buf, field)

    def get_int64(self, index: int, default: int = 0) -> int:
        field = self._field(index)
        return default if field == 0 else _i64(self.buf, field)

    def get_float32(self, index: int, default: float = 0.0) -> float:
        field = self._field(index)
        return default if field == 0 else _f32(self.buf, field)

    def get_string(self, index: int) -> str | None:
        field = self._field(index)
        if field == 0:
            return None
        start = field + _u32(self.buf, field)
        length = _u32(self.buf, start)
        return bytes(self.buf[start + 4 : start + 4 + length]).decode("utf-8")

    def vector_bytes(self, index: int, elem_size: int = 1) -> memoryview:
        field = self._field(index)
        if field == 0:
            return memoryview(b"")
        start = field + _u32(self.buf, field)
        length = _u32(self.buf, start)
        data = start + 4
        nbytes = length * elem_size
        return self.buf[data : data + nbytes]

    def vector_tables(self, index: int) -> list[_Table]:
        field = self._field(index)
        if field == 0:
            return []
        start = field + _u32(self.buf, field)
        length = _u32(self.buf, start)
        tables = []
        data = start + 4
        for i in range(length):
            elem = data + i * 4
            tables.append(_Table(self.buf, elem + _u32(self.buf, elem)))
        return tables


def _size_prefixed_root(payload: bytes) -> tuple[bytes, _Table]:
    if len(payload) < 8:
        raise Aedat4Error("FlatBuffers payload is truncated")
    size = struct.unpack_from("<I", payload, 0)[0]
    body = payload[4 : 4 + size] if 0 < size <= len(payload) - 4 else payload[4:]
    if len(body) < 8:
        raise Aedat4Error("FlatBuffers body is truncated")
    ident = body[4:8]
    root = struct.unpack_from("<I", body, 0)[0]
    return ident, _Table(memoryview(body), root)


def _payload_identifier(payload: bytes) -> bytes:
    if payload[:4] == b"LBEV":
        return b"LBEV"
    if payload[:4] == b"FTAB":
        return b"FTAB"
    if len(payload) >= 12:
        return payload[8:12]
    return b""


def _require_lz4():
    try:
        import lz4.frame
    except ImportError as exc:
        raise ImportError(
            "AEDAT-4 LZ4 packets need the reader extra: uv pip install pyjaer[reader]"
        ) from exc
    return lz4.frame


def _require_zstd():
    try:
        import zstandard
    except ImportError as exc:
        raise ImportError(
            "AEDAT-4 ZSTD packets need the reader extra: uv pip install pyjaer[reader]"
        ) from exc
    return zstandard


def decompress_payload(payload: bytes, compression: int) -> bytes:
    """Decompress one AEDAT-4 packet. Magic bytes win over the header codec."""
    if not payload:
        return payload
    if payload[:4] == LZ4_MAGIC:
        return _require_lz4().decompress(payload)
    if payload[:4] == ZSTD_MAGIC:
        zstd = _require_zstd()
        decoder = zstd.ZstdDecompressor()
        try:
            return decoder.decompress(payload)
        except zstd.ZstdError:
            size = max(len(payload) * 8, 1 << 20)
            while True:
                try:
                    return decoder.decompress(payload, max_output_size=size)
                except zstd.ZstdError:
                    if size > 1 << 30:
                        raise
                    size *= 2
    if compression in (COMPRESSION_LZ4, COMPRESSION_LZ4_HIGH):
        return _require_lz4().decompress(payload)
    if compression in (COMPRESSION_ZSTD, COMPRESSION_ZSTD_HIGH):
        zstd = _require_zstd()
        decoder = zstd.ZstdDecompressor()
        try:
            return decoder.decompress(payload)
        except zstd.ZstdError:
            return decoder.decompress(payload, max_output_size=max(len(payload) * 8, 1 << 20))
    return payload


def _attr(xml: str, key: str) -> str | None:
    for match in _ATTR.finditer(xml):
        if match.group(1).lower() == key.lower():
            return match.group(2).strip()
    return None


def _parse_int(value: str | None) -> int | None:
    if value is None or value == "":
        return None
    try:
        return int(value)
    except ValueError:
        return None


def _dv_opencv_coordinates(source: str | None, original_module_name: str | None) -> bool:
    if original_module_name is not None and original_module_name.lower() == "jaer":
        return False
    if not source:
        return False
    us = source.find("_")
    if us <= 0:
        return False
    family = source[:us]
    if family != family.upper() and _DV_FAMILY.fullmatch(family) is None:
        return False
    return True


def parse_streams(info_node: str | None) -> list[StreamInfo]:
    """Parse numbered infoNode streams. Extra jAER nodes are ignored."""
    if not info_node:
        return []
    starts = [(match.start(), int(match.group(1))) for match in _STREAM.finditer(info_node)]
    streams = []
    for i, (start, stream_id) in enumerate(starts):
        end = starts[i + 1][0] if i + 1 < len(starts) else len(info_node)
        body = info_node[start:end]
        type_identifier = _attr(body, "typeIdentifier") or ""
        kind = {
            "EVTS": "events",
            "FRME": "frame",
            "IMUS": "imu",
        }.get(type_identifier.upper(), type_identifier.lower() or "other")
        source = _attr(body, "source")
        module = _attr(body, "originalModuleName")
        streams.append(
            StreamInfo(
                stream_id=stream_id,
                kind=kind,
                type_identifier=type_identifier,
                source=source,
                size_x=_parse_int(_attr(body, "sizeX")),
                size_y=_parse_int(_attr(body, "sizeY")),
                original_module_name=module,
                dv_opencv_coordinates=_dv_opencv_coordinates(source, module),
            )
        )
    return streams


def parse_lossy_shift(info_node: str | None) -> int:
    if not info_node:
        return -1
    node = _LOSSY_NODE.search(info_node)
    if node is None:
        return -1
    value = _attr(node.group(1), "timeShiftBits")
    parsed = _parse_int(value)
    return 10 if parsed is None else parsed


def expand_lbev(payload: bytes) -> np.ndarray:
    """Expand one LBEV payload into polarity events."""
    if len(payload) < 10 or payload[:4] != b"LBEV":
        raise Aedat4Error("EVTS payload is not LBEV")
    version, n_bins = struct.unpack_from("<HI", payload, 4)
    if version not in (1, 2):
        raise Aedat4Error(f"unsupported LBEV version {version}")
    pairs = version == 2
    record_bytes = 6 if pairs else 7
    pos = 10
    chunks: list[np.ndarray] = []
    for bin_index in range(n_bins):
        if pos + 12 > len(payload):
            raise Aedat4Error(f"truncated LBEV bin {bin_index}")
        timestamp, n_recs = struct.unpack_from("<QI", payload, pos)
        pos += 12
        need = n_recs * record_bytes
        if n_recs < 0 or pos + need > len(payload):
            raise Aedat4Error(f"truncated LBEV records in bin {bin_index}")
        if n_recs == 0:
            continue
        raw = payload[pos : pos + need]
        pos += need
        if pairs:
            rows = np.frombuffer(raw, dtype=np.dtype([("x", "<u2"), ("y", "<u2"), ("on", "u1"), ("off", "u1")]))
            on_n = int(rows["on"].sum())
            off_n = int(rows["off"].sum())
            events = np.empty(on_n + off_n, dtype=EVENT_OUT)
            cursor = 0
            for row in rows:
                on = int(row["on"])
                off = int(row["off"])
                if on == 0 and off == 0:
                    raise Aedat4Error("LBEV pair counts are 0")
                if on:
                    events[cursor : cursor + on] = (timestamp, row["x"], row["y"], 1)
                    cursor += on
                if off:
                    events[cursor : cursor + off] = (timestamp, row["x"], row["y"], 0)
                    cursor += off
            chunks.append(events)
            continue
        rows = np.frombuffer(
            raw,
            dtype=np.dtype([("x", "<u2"), ("y", "<u2"), ("p", "u1"), ("count", "<u2")]),
        )
        counts = rows["count"].astype(np.int64)
        if np.any(counts == 0):
            raise Aedat4Error("LBEV record count is 0")
        total = int(counts.sum())
        events = np.empty(total, dtype=EVENT_OUT)
        cursor = 0
        for row, count in zip(rows, counts):
            n = int(count)
            events[cursor : cursor + n] = (
                timestamp,
                row["x"],
                row["y"],
                0 if int(row["p"]) == 0 else 1,
            )
            cursor += n
        chunks.append(events)
    if not chunks:
        return np.empty(0, dtype=EVENT_OUT)
    return np.concatenate(chunks)


def decode_events(payload: bytes) -> np.ndarray:
    ident, table = _size_prefixed_root(payload)
    if ident != b"EVTS":
        raise Aedat4Error(f"expected EVTS, got {ident!r}")
    raw = table.vector_bytes(0, 16)
    if len(raw) % 16:
        raise Aedat4Error("EVTS vector length is not a multiple of 16")
    count = len(raw) // 16
    packed = np.frombuffer(raw, dtype=np.dtype([("t", "<i8"), ("x", "<u2"), ("y", "<u2"), ("p", "u1"), ("_pad", "V3")]), count=count)
    events = np.empty(count, dtype=EVENT_OUT)
    events["t"] = packed["t"]
    events["x"] = packed["x"]
    events["y"] = packed["y"]
    events["p"] = np.where(packed["p"] == 0, 0, 1)
    return events


def _frame_layout(fmt: int, width: int, height: int, nbytes: int) -> tuple[str, np.dtype, int, bool]:
    if fmt in FRAME_FORMATS:
        return FRAME_FORMATS[fmt]
    pixels = max(0, width) * max(0, height)
    if pixels and nbytes == pixels * 3:
        return ("OPENCV_8U_C3", np.dtype("u1"), 3, True)
    if pixels and nbytes == pixels * 6:
        return ("OPENCV_16U_C3", np.dtype("<u2"), 3, True)
    if pixels and nbytes >= pixels * 2:
        return ("OPENCV_16U_C1", np.dtype("<u2"), 1, False)
    return ("OPENCV_8U_C1", np.dtype("u1"), 1, False)


def decode_frame(payload: bytes, *, flip_y: bool) -> RecordingFrame:
    ident, table = _size_prefixed_root(payload)
    if ident != b"FRME":
        raise Aedat4Error(f"expected FRME, got {ident!r}")
    timestamp = table.get_int64(0)
    start = table.get_int64(1, timestamp)
    end = table.get_int64(2, timestamp)
    exposure = int(table.get_int64(11))
    fmt = table.get_int8(5, 0)
    width = table.get_int16(6) & 0xFFFF
    height = table.get_int16(7) & 0xFFFF
    raw = table.vector_bytes(10)
    name, dtype, channels, bgr = _frame_layout(fmt, width, height, len(raw))
    itemsize = np.dtype(dtype).itemsize
    expected = width * height * channels * itemsize
    if width <= 0 or height <= 0 or len(raw) < expected:
        raise Aedat4Error(f"FRME pixels truncated: {width}x{height} {name} nbytes={len(raw)}")
    pixels = np.frombuffer(raw[:expected], dtype=dtype)
    if channels == 1:
        pixels = pixels.reshape(height, width)
    else:
        pixels = pixels.reshape(height, width, channels)
        if bgr:
            pixels = pixels[..., ::-1].copy()
        else:
            pixels = pixels.copy()
    if channels == 1:
        pixels = pixels.copy()
    if flip_y:
        pixels = np.flip(pixels, axis=0).copy()
    if pixels.dtype == np.uint8:
        image = pixels if channels == 1 else pixels.copy()
    else:
        image_src = pixels if channels == 1 else pixels.max(axis=2)
        image = scale_to_uint8(image_src)
    timestamp_us = int(end or timestamp)
    return RecordingFrame(
        pixels=pixels,
        image=image,
        timestamp_us=timestamp_us,
        timestamp_start_us=int(start or timestamp_us),
        exposure_us=max(0, exposure),
        format=name,
    )


def decode_imu(payload: bytes) -> np.ndarray:
    ident, table = _size_prefixed_root(payload)
    if ident != b"IMUS":
        raise Aedat4Error(f"expected IMUS, got {ident!r}")
    samples = table.vector_tables(0)
    out = np.empty(len(samples), dtype=IMU_OUT)
    for i, sample in enumerate(samples):
        out[i] = (
            sample.get_int64(0),
            sample.get_float32(1),
            sample.get_float32(2),
            sample.get_float32(3),
            sample.get_float32(4),
            sample.get_float32(5),
            sample.get_float32(6),
            sample.get_float32(7),
            sample.get_float32(8),
            sample.get_float32(9),
            sample.get_float32(10),
        )
    return out


def _flip_events_y(events: np.ndarray, height: int | None) -> np.ndarray:
    if height is None or height <= 1 or len(events) == 0:
        return events
    flipped = events.copy()
    flipped["y"] = (height - 1) - flipped["y"]
    return flipped


class Aedat4File:
    """Open AEDAT-4 recording. Iterate packets, or collect events and frames."""

    def __init__(self, path: str | Path, *, coordinates: Coordinates = "jaer") -> None:
        if coordinates not in ("jaer", "file"):
            raise ValueError('coordinates must be "jaer" or "file"')
        self.path = Path(path)
        self.coordinates = coordinates
        self._handle = self.path.open("rb")
        try:
            self._read_header()
        except Exception:
            self._handle.close()
            raise

    def _read_header(self) -> None:
        version = self._handle.read(len(VERSION_LINE))
        if version != VERSION_LINE:
            raise Aedat4Error(f"{self.path} is not an AEDAT-4 file")
        size_bytes = self._handle.read(4)
        if len(size_bytes) != 4:
            raise Aedat4Error("AEDAT-4 header is truncated")
        header_size = struct.unpack("<I", size_bytes)[0]
        header = self._handle.read(header_size)
        if len(header) != header_size:
            raise Aedat4Error("AEDAT-4 IOHeader is truncated")
        ident, table = _size_prefixed_root(size_bytes + header)
        if ident != b"IOHE":
            raise Aedat4Error(f"expected IOHE, got {ident!r}")
        compression = table.get_int32(0, COMPRESSION_NONE)
        if compression < COMPRESSION_NONE or compression > COMPRESSION_ZSTD_HIGH:
            compression = COMPRESSION_LZ4
        self.compression = compression
        self.compression_name = COMPRESSION_NAMES.get(compression, f"UNKNOWN({compression})")
        self.data_table_position = table.get_int64(1, -1)
        self.info_node = table.get_string(2)
        self.streams = {stream.stream_id: stream for stream in parse_streams(self.info_node)}
        self.lossy_shift = parse_lossy_shift(self.info_node)
        event_stream = next((s for s in self.streams.values() if s.kind == "events"), None)
        frame_stream = next((s for s in self.streams.values() if s.kind == "frame"), None)
        chosen = event_stream or frame_stream
        self.size_x = None if chosen is None else chosen.size_x
        self.size_y = None if chosen is None else chosen.size_y
        self._data_start = self._handle.tell()
        self._file_size = self.path.stat().st_size

    def close(self) -> None:
        self._handle.close()

    def __enter__(self) -> Aedat4File:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()

    def _flip_y_for(self, stream_id: int) -> bool:
        if self.coordinates != "jaer":
            return False
        stream = self.streams.get(stream_id)
        return bool(stream and stream.dv_opencv_coordinates)

    def packets(self) -> Iterator[Packet]:
        """Yield decoded packets in file order."""
        handle = self._handle
        handle.seek(self._data_start)
        end = self._file_size
        if 0 < self.data_table_position < self._file_size:
            end = self.data_table_position
        while handle.tell() + 8 <= end:
            header = handle.read(8)
            if len(header) < 8:
                break
            stream_id, nbytes = struct.unpack("<ii", header)
            if nbytes < 0 or handle.tell() + nbytes > self._file_size:
                raise Aedat4Error(f"truncated packet stream {stream_id} size {nbytes}")
            payload = handle.read(nbytes)
            raw = decompress_payload(payload, self.compression)
            ident = _payload_identifier(raw)
            if ident == b"FTAB":
                break
            stream = self.streams.get(stream_id)
            kind = stream.kind if stream is not None else {
                b"EVTS": "events",
                b"LBEV": "events",
                b"FRME": "frame",
                b"IMUS": "imu",
            }.get(ident, "other")
            if ident == b"LBEV" or (kind == "events" and raw[:4] == b"LBEV"):
                events = expand_lbev(raw)
                if self._flip_y_for(stream_id):
                    events = _flip_events_y(events, self.size_y)
                yield Packet(stream_id, "events", events=events)
            elif ident == b"EVTS" or kind == "events":
                events = decode_events(raw)
                if self._flip_y_for(stream_id):
                    height = self.size_y
                    if height is None and len(events):
                        height = int(events["y"].max()) + 1
                    events = _flip_events_y(events, height)
                yield Packet(stream_id, "events", events=events)
            elif ident == b"FRME" or kind == "frame":
                frame = decode_frame(raw, flip_y=self._flip_y_for(stream_id))
                yield Packet(stream_id, "frame", frame=frame)
            elif ident == b"IMUS" or kind == "imu":
                yield Packet(stream_id, "imu", imu=decode_imu(raw))
            else:
                yield Packet(stream_id, "other")

    def events(self) -> np.ndarray:
        """All polarity events, concatenated in file order."""
        chunks = [packet.events for packet in self.packets() if packet.events is not None]
        if not chunks:
            return np.empty(0, dtype=EVENT_OUT)
        return np.concatenate(chunks)

    def frames(self) -> list[RecordingFrame]:
        """All frames, in file order."""
        return [packet.frame for packet in self.packets() if packet.frame is not None]

    def imu(self) -> np.ndarray:
        """All IMU samples, concatenated in file order."""
        chunks = [packet.imu for packet in self.packets() if packet.imu is not None]
        if not chunks:
            return np.empty(0, dtype=IMU_OUT)
        return np.concatenate(chunks)


def open_aedat4(path: str | Path, *, coordinates: Coordinates = "jaer") -> Aedat4File:
    """Open an AEDAT-4 recording. Use as a context manager."""
    return Aedat4File(path, coordinates=coordinates)


def read_events(path: str | Path, *, coordinates: Coordinates = "jaer") -> np.ndarray:
    """Read every polarity event from an AEDAT-4 file."""
    with open_aedat4(path, coordinates=coordinates) as recording:
        return recording.events()


def read_frames(path: str | Path, *, coordinates: Coordinates = "jaer") -> list[RecordingFrame]:
    """Read every frame from an AEDAT-4 file."""
    with open_aedat4(path, coordinates=coordinates) as recording:
        return recording.frames()


def read_imu(path: str | Path) -> np.ndarray:
    """Read every IMU sample from an AEDAT-4 file."""
    with open_aedat4(path) as recording:
        return recording.imu()
