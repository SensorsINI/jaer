"""Read jAER DNN shared-memory event windows, histogram frames, and APS frames."""

from __future__ import annotations

import json
import mmap
import socket
import struct
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path

import numpy as np

HEADER_BYTES = 64
EVENT_BYTES = 16
DTYPE_U8 = 1
DTYPE_EVENT = 2
DTYPE_U16 = 3
MAGIC = b"JAER"

EVENT_DTYPE = np.dtype(
    [
        ("t", "<i8"),
        ("x", "<u2"),
        ("y", "<u2"),
        ("p", "u1"),
        ("_pad", "V3"),
    ]
)
EVENT_OUT = np.dtype(
    [
        ("t", "<i8"),
        ("x", "<u2"),
        ("y", "<u2"),
        ("p", "u1"),
    ]
)


@dataclass(frozen=True)
class EventFrame:
    """One event-count histogram.

    ``image`` is uint8, shape ``(height, width)``.
    ``timestamp_start_us`` is the first event in the window.
    ``timestamp_end_us`` is the last event. Both are microseconds.
    ``seq`` is the mmap publication number.
    """

    image: np.ndarray
    timestamp_start_us: int
    timestamp_end_us: int
    seq: int = 0


@dataclass(frozen=True)
class EventWindow:
    """One EventPackets publication.

    ``events`` is a structured array with fields ``t``, ``x``, ``y``, ``p``.
    EventPackets default ``flipY`` exports ``y=0`` at the top.
    ``timestamp_start_us`` is the first event. ``timestamp_end_us`` is the last.
    jAER stores those times as the low 32 bits of the microsecond clock.
    ``width`` and ``height`` are the chip size. ``seq`` is the mmap publication number.
    """

    events: np.ndarray
    timestamp_start_us: int
    timestamp_end_us: int
    width: int
    height: int
    seq: int = 0
    source_id: int = 0  # Recording generation; zero from older publishers.


@dataclass(frozen=True)
class ApsFrame:
    """One DAVIS grayscale frame.

    ``pixels`` is uint16 as captured, shape ``(height, width)``.
    ``image`` is uint8, same shape, scaled from this frame's own min and max.
    ``timestamp_us`` is the frame end in microseconds.
    ``seq`` is the mmap publication number.
    jAER stores ``y=0`` on the bottom row.
    """

    pixels: np.ndarray
    timestamp_us: int
    image: np.ndarray
    seq: int = 0
    source_id: int = 0


def default_mmap_path(mode: str) -> Path:
    """Default path jAER uses for this output mode."""
    if mode in ("EventPackets", "EventWindows"):
        name = "jaer_dvs_events.mmap"
    elif mode == "ApsFrames":
        name = "jaer_aps_frames.mmap"
    else:
        name = "jaer_dvs_frames.mmap"
    if __import__("os").name == "nt":
        return Path(tempfile.gettempdir()) / "jaer" / name
    return Path("/tmp/jaer") / name


def default_tcp_port(mode: str) -> int:
    if mode in ("EventPackets", "EventWindows"):
        return 14101
    if mode == "ApsFrames":
        return 14102
    return 14100


def scale_to_uint8(pixels: np.ndarray) -> np.ndarray:
    """Scale one frame's uint16 range to uint8. A flat frame is all zeros."""
    values = np.asarray(pixels)
    if values.size == 0:
        return np.zeros(values.shape, dtype=np.uint8)
    lo = int(values.min())
    hi = int(values.max())
    if hi <= lo:
        return np.zeros(values.shape, dtype=np.uint8)
    scaled = (values.astype(np.int32) - lo) * 255 // (hi - lo)
    return scaled.astype(np.uint8)


def decode_slot(slot: bytes) -> np.ndarray:
    """Decode one mmap slot (header plus payload) into events or a uint8 frame."""
    if len(slot) < HEADER_BYTES or slot[:4] != MAGIC:
        raise ValueError("not a jAER shared-memory slot")
    dtype = struct.unpack_from("<H", slot, 26)[0]
    if dtype == DTYPE_EVENT:
        count = struct.unpack_from("<I", slot, 20)[0]
        raw = slot[HEADER_BYTES : HEADER_BYTES + count * EVENT_BYTES]
        if len(raw) < count * EVENT_BYTES:
            raise ValueError("event slot truncated")
        parsed = np.frombuffer(raw, dtype=EVENT_DTYPE, count=count)
        out = np.empty(count, dtype=EVENT_OUT)
        out["t"] = parsed["t"]
        out["x"] = parsed["x"]
        out["y"] = parsed["y"]
        out["p"] = parsed["p"]
        return out
    if dtype == DTYPE_U8:
        width = struct.unpack_from("<I", slot, 12)[0]
        height = struct.unpack_from("<I", slot, 16)[0]
        raw = slot[HEADER_BYTES : HEADER_BYTES + width * height]
        if len(raw) < width * height:
            raise ValueError("frame slot truncated")
        return np.frombuffer(raw, dtype=np.uint8).reshape((height, width)).copy()
    if dtype == DTYPE_U16:
        width = struct.unpack_from("<I", slot, 12)[0]
        height = struct.unpack_from("<I", slot, 16)[0]
        nbytes = width * height * 2
        raw = slot[HEADER_BYTES : HEADER_BYTES + nbytes]
        if len(raw) < nbytes:
            raise ValueError("aps slot truncated")
        return np.frombuffer(raw, dtype="<u2").reshape((height, width)).copy()
    raise ValueError(f"unknown mmap dtype {dtype}")


def read_mmap(path: str | Path, buffer_index: int | None = None, retries: int = 5) -> np.ndarray:
    """Read the newest slot, or ``buffer_index`` when the TCP note names one."""
    file_path = Path(path)
    with file_path.open("rb") as handle:
        mapped = mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ)
        try:
            last_error: Exception | None = None
            for _ in range(retries):
                try:
                    return decode_slot(_read_once(mapped, buffer_index))
                except ValueError as exc:
                    last_error = exc
                    time.sleep(0.01)
            raise ValueError("torn or empty jAER mmap") from last_error
        finally:
            mapped.close()


def _slot_layout(mapped: mmap.mmap) -> tuple[int, int]:
    """Return ``(slot_size, num_buffers)`` from the file size and slot-0 header."""
    size = mapped.size()
    if size < HEADER_BYTES:
        raise ValueError("mmap is shorter than a header")
    if mapped[:4] != MAGIC:
        if size % 2 != 0 or size < HEADER_BYTES * 2:
            raise ValueError("mmap is not a shared-memory file")
        return size // 2, 2
    dtype = struct.unpack_from("<H", mapped, 26)[0]
    width = struct.unpack_from("<I", mapped, 12)[0]
    height = struct.unpack_from("<I", mapped, 16)[0]
    if dtype == DTYPE_U8:
        slot_size = HEADER_BYTES + width * height
    elif dtype == DTYPE_U16:
        slot_size = HEADER_BYTES + width * height * 2
    elif dtype == DTYPE_EVENT:
        max_events = struct.unpack_from("<I", mapped, 36)[0]
        slot_size = HEADER_BYTES + max_events * EVENT_BYTES
    else:
        raise ValueError(f"unknown mmap dtype {dtype}")
    if slot_size <= 0 or size % slot_size != 0:
        if size % 2 == 0:
            return size // 2, 2
        raise ValueError("mmap size does not match the slot header")
    return slot_size, size // slot_size


def _read_once(mapped: mmap.mmap, buffer_index: int | None) -> bytes:
    slot_size, num_buffers = _slot_layout(mapped)
    if buffer_index is None:
        best_seq = -1
        buffer_index = 0
        for index in range(num_buffers):
            seq = struct.unpack_from("<I", mapped, index * slot_size + 8)[0]
            if seq >= best_seq:
                best_seq = seq
                buffer_index = index
    if buffer_index < 0 or buffer_index >= num_buffers:
        raise ValueError(f"buffer_index must be 0..{num_buffers - 1}")
    base = buffer_index * slot_size
    seq_a = struct.unpack_from("<I", mapped, base + 8)[0]
    blob = bytes(mapped[base : base + slot_size])
    seq_b = struct.unpack_from("<I", mapped, base + 8)[0]
    if seq_a != seq_b or blob[:4] != MAGIC:
        raise ValueError("slot changed while it was read")
    return blob


def _file_source_id(blob: bytes) -> int:
    return struct.unpack_from("<Q", blob, 48)[0] if struct.unpack_from("<H", blob, 6)[0] & 1 else 0


def _oldest_unread(mapped: mmap.mmap, last: tuple[int, int] | None) -> tuple[bytes, int] | None:
    """Oldest published slot newer than ``last``. Newest slot when ``last`` is None.

    A publisher that starts its sequence over (every remaining seq is smaller
    than ``last``) counts as new, and the oldest of those slots is returned.
    """
    slot_size, num_buffers = _slot_layout(mapped)
    valid: list[tuple[int, bytes]] = []
    for index in range(num_buffers):
        base = index * slot_size
        seq_a = struct.unpack_from("<I", mapped, base + 8)[0]
        blob = bytes(mapped[base : base + slot_size])
        seq_b = struct.unpack_from("<I", mapped, base + 8)[0]
        if seq_a != seq_b or blob[:4] != MAGIC or seq_a == 0:
            continue
        valid.append((seq_a, blob))
    if not valid:
        return None
    source = max(_file_source_id(blob) for _, blob in valid)
    if source:
        valid = [(seq, blob) for seq, blob in valid if _file_source_id(blob) == source]
    if last is None:
        seq, blob = max(valid, key=lambda item: item[0])
        return blob, seq
    last_source, last_seq = last
    if source and source < last_source:
        return None
    if source != last_source:
        last_seq = 0
    newer = [(seq, blob) for seq, blob in valid if seq > last_seq]
    if newer:
        seq, blob = min(newer, key=lambda item: item[0])
        return blob, seq
    if max(seq for seq, _blob in valid) < last_seq:
        seq, blob = min(valid, key=lambda item: item[0])
        return blob, seq
    return None


def wait_frame_ready(host: str, port: int, timeout: float) -> dict | None:
    """Read HELLO then one FRAME_READY. None when the TCP port is closed."""
    try:
        sock = socket.create_connection((host, port), timeout)
    except OSError:
        return None
    sock.settimeout(timeout)
    try:
        buf = b""
        lines: list[str] = []
        while len(lines) < 2:
            chunk = sock.recv(4096)
            if not chunk:
                break
            buf += chunk
            while b"\n" in buf:
                line, buf = buf.split(b"\n", 1)
                text = line.decode("utf-8").strip()
                if text:
                    lines.append(text)
        if len(lines) < 2:
            return None
        return json.loads(lines[1])
    except (OSError, json.JSONDecodeError, TimeoutError):
        return None
    finally:
        sock.close()


def read_next(
    path: str | Path,
    tcp_port: int,
    timeout: float = 2.0,
    host: str = "127.0.0.1",
) -> np.ndarray:
    """Next published window or frame. Polls ``seq`` when TCP is down."""
    note = wait_frame_ready(host, tcp_port, min(timeout, 0.3))
    if note is not None:
        index = note.get("buffer_index")
        return read_mmap(path, None if index is None else int(index))
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        try:
            return read_mmap(path)
        except (OSError, ValueError):
            time.sleep(0.02)
    raise TimeoutError(
        f"no shared-memory frame from {path} within {timeout} s "
        "(enable File → Remote → DNN shared memory, or sharedmemory on)"
    )


def read_event_frame_mmap(
    path: str | Path, buffer_index: int | None = None, retries: int = 5
) -> tuple[np.ndarray, int, int]:
    """Uint8 event-count image plus the window start and end, in microseconds."""
    file_path = Path(path)
    with file_path.open("rb") as handle:
        mapped = mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ)
        try:
            last_error: Exception | None = None
            for _ in range(retries):
                try:
                    blob = _read_once(mapped, buffer_index)
                    image = decode_slot(blob)
                    if image.dtype != np.uint8:
                        raise ValueError("not an event-count uint8 slot")
                    timestamp_end_us = struct.unpack_from("<Q", blob, 28)[0]
                    timestamp_start_us = struct.unpack_from("<Q", blob, 36)[0]
                    return image, int(timestamp_start_us), int(timestamp_end_us)
                except ValueError as exc:
                    last_error = exc
                    time.sleep(0.01)
            raise ValueError("torn or empty jAER mmap") from last_error
        finally:
            mapped.close()


# Sequence number last returned for each mmap path. The same slot is not returned again.
_delivered_seq: dict[str, tuple[int, int]] = {}


def forget_delivered(*paths: str | Path | None) -> None:
    """Drop the last returned sequence for these mmap paths."""
    for path in paths:
        if path:
            _delivered_seq.pop(str(Path(path).resolve()), None)


def _read_next_blob(path: Path, last: tuple[int, int] | None) -> tuple[bytes, int] | None:
    """Next unread slot, or None when the file is missing or mid-write."""
    try:
        with path.open("rb") as handle:
            mapped = mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ)
            try:
                return _oldest_unread(mapped, last)
            finally:
                mapped.close()
    except (OSError, ValueError):
        return None


def _wait_for_new_blob(
    path: str | Path,
    tcp_port: int,
    timeout: float,
    host: str,
    what: str,
    first: str = "newest",
) -> tuple[bytes, int, str]:
    """Oldest unread slot for this path.

    Returns ``(blob, seq, path key)``. The caller records ``seq`` after a
    successful decode. The first call returns the newest slot already in the
    file, unless ``first`` is ``"oldest"``. Later calls return the oldest slot
    whose ``seq`` is still greater than the last one handed back, so a burst
    of DVS frames is not skipped. A publisher restart (every remaining seq is
    smaller) counts as new. Raises TimeoutError when no such slot appears
    within ``timeout`` seconds.
    """
    file_path = Path(path)
    key = str(file_path.resolve())
    last = _delivered_seq.get(key)
    if last is None and first == "oldest":
        last = (0, 0)
    deadline = time.monotonic() + max(0.0, timeout)
    while True:
        found = _read_next_blob(file_path, last)
        if found is not None:
            blob, seq = found
            return blob, seq, key
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        # Poll the mmap. A new TCP wait on every slice reconnects, and with no
        # recording jAER never broadcasts, so those closed sockets stay listed.
        time.sleep(min(remaining, 0.01))
    raise TimeoutError(
        f"no new {what} from {path} within {timeout} s "
        "(a frame already returned is not returned again)"
    )


def read_next_event_frame(
    path: str | Path,
    tcp_port: int,
    timeout: float = 0.3,
    host: str = "127.0.0.1",
    first: str = "newest",
) -> EventFrame:
    """Next event-count histogram that this process has not already returned.

    ``timeout`` is seconds to wait for a new slot. The default is 0.3. The same
    mmap slot is not returned again. Raises TimeoutError when nothing new arrives.
    ``first`` is ``"newest"`` or ``"oldest"`` and applies only to the first call.
    """
    blob, seq, key = _wait_for_new_blob(
        path, tcp_port, timeout, host, "event frame", first=first,
    )
    image = decode_slot(blob)
    if image.dtype != np.uint8:
        raise ValueError("not an event-count uint8 slot")
    _delivered_seq[key] = (_file_source_id(blob), seq)
    timestamp_end_us = struct.unpack_from("<Q", blob, 28)[0]
    timestamp_start_us = struct.unpack_from("<Q", blob, 36)[0]
    return EventFrame(
        image=image,
        timestamp_start_us=int(timestamp_start_us),
        timestamp_end_us=int(timestamp_end_us),
        seq=int(seq),
    )


def read_next_events(
    path: str | Path,
    tcp_port: int,
    timeout: float = 0.3,
    host: str = "127.0.0.1",
    first: str = "newest",
) -> EventWindow:
    """Next EventPackets slot that this process has not already returned.

    ``timeout`` is seconds to wait for a new slot. The default is 0.3. The same
    mmap slot is not returned again. Raises TimeoutError when nothing new arrives.
    ``first`` is ``"newest"`` or ``"oldest"`` and applies only to the first call.
    """
    blob, seq, key = _wait_for_new_blob(
        path, tcp_port, timeout, host, "event window", first=first,
    )
    events = decode_slot(blob)
    if events.dtype.names is None or "t" not in events.dtype.names:
        raise ValueError("not an EventPackets slot")
    source_id = _file_source_id(blob)
    _delivered_seq[key] = (source_id, seq)
    width = struct.unpack_from("<I", blob, 12)[0]
    height = struct.unpack_from("<I", blob, 16)[0]
    timestamp_end_us = struct.unpack_from("<Q", blob, 28)[0]
    if len(events):
        timestamp_start_us = int(events["t"][0])
        if timestamp_end_us == 0:
            timestamp_end_us = int(events["t"][-1])
    else:
        timestamp_start_us = int(timestamp_end_us)
    return EventWindow(
        events=events,
        timestamp_start_us=int(timestamp_start_us),
        timestamp_end_us=int(timestamp_end_us),
        width=int(width),
        height=int(height),
        seq=int(seq),
        source_id=source_id,
    )


def read_aps_mmap(
    path: str | Path, buffer_index: int | None = None, retries: int = 5
) -> tuple[np.ndarray, int]:
    """Uint16 APS image and its header timestamp, in microseconds."""
    file_path = Path(path)
    with file_path.open("rb") as handle:
        mapped = mmap.mmap(handle.fileno(), 0, access=mmap.ACCESS_READ)
        try:
            last_error: Exception | None = None
            for _ in range(retries):
                try:
                    blob = _read_once(mapped, buffer_index)
                    pixels = decode_slot(blob)
                    if pixels.dtype != np.dtype("<u2"):
                        raise ValueError("not an APS uint16 slot")
                    timestamp_us = struct.unpack_from("<Q", blob, 28)[0]
                    return pixels, int(timestamp_us)
                except ValueError as exc:
                    last_error = exc
                    time.sleep(0.01)
            raise ValueError("torn or empty jAER mmap") from last_error
        finally:
            mapped.close()


def read_next_aps(
    path: str | Path,
    tcp_port: int,
    timeout: float = 0.3,
    host: str = "127.0.0.1",
    first: str = "newest",
) -> ApsFrame:
    """Next DAVIS grayscale frame that this process has not already returned.

    ``timeout`` is seconds to wait for a new slot. The default is 0.3. The same
    mmap slot is not returned again. Raises TimeoutError when nothing new arrives.
    ``first`` is ``"newest"`` or ``"oldest"`` and applies only to the first call.
    """
    blob, seq, key = _wait_for_new_blob(
        path, tcp_port, timeout, host, "APS frame", first=first,
    )
    pixels = decode_slot(blob)
    if pixels.dtype != np.dtype("<u2"):
        raise ValueError("not an APS uint16 slot")
    source_id = _file_source_id(blob)
    _delivered_seq[key] = (source_id, seq)
    timestamp_us = struct.unpack_from("<Q", blob, 28)[0]
    return ApsFrame(
        pixels=pixels,
        timestamp_us=int(timestamp_us),
        image=scale_to_uint8(pixels),
        seq=int(seq),
        source_id=source_id,
    )
