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
    """

    image: np.ndarray
    timestamp_start_us: int
    timestamp_end_us: int


@dataclass(frozen=True)
class ApsFrame:
    """One DAVIS grayscale frame.

    ``pixels`` is uint16 as captured, shape ``(height, width)``.
    ``image`` is uint8, same shape, scaled from this frame's own min and max.
    ``timestamp_us`` is the frame end in microseconds.
    jAER stores ``y=0`` on the bottom row.
    """

    pixels: np.ndarray
    timestamp_us: int
    image: np.ndarray


def default_mmap_path(mode: str) -> Path:
    """Default path jAER uses for this output mode."""
    if mode == "EventWindows":
        name = "jaer_dvs_events.mmap"
    elif mode == "ApsFrames":
        name = "jaer_aps_frames.mmap"
    else:
        name = "jaer_dvs_frames.mmap"
    if __import__("os").name == "nt":
        return Path(tempfile.gettempdir()) / "jaer" / name
    return Path("/tmp/jaer") / name


def default_tcp_port(mode: str) -> int:
    if mode == "EventWindows":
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


def _read_once(mapped: mmap.mmap, buffer_index: int | None) -> bytes:
    size = mapped.size()
    if size < HEADER_BYTES * 2 or size % 2 != 0:
        raise ValueError("mmap is not a double buffer")
    slot_size = size // 2
    if buffer_index is None:
        seq0 = struct.unpack_from("<I", mapped, 8)[0]
        seq1 = struct.unpack_from("<I", mapped, slot_size + 8)[0]
        buffer_index = 0 if seq0 >= seq1 else 1
    if buffer_index not in (0, 1):
        raise ValueError("buffer_index must be 0 or 1")
    base = buffer_index * slot_size
    seq_a = struct.unpack_from("<I", mapped, base + 8)[0]
    blob = bytes(mapped[base : base + slot_size])
    seq_b = struct.unpack_from("<I", mapped, base + 8)[0]
    if seq_a != seq_b or blob[:4] != MAGIC:
        raise ValueError("slot changed while it was read")
    return blob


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


def read_next_event_frame(
    path: str | Path,
    tcp_port: int,
    timeout: float = 2.0,
    host: str = "127.0.0.1",
) -> EventFrame:
    """Next event-count histogram. Polls ``seq`` when TCP is down."""
    note = wait_frame_ready(host, tcp_port, min(timeout, 0.3))
    image: np.ndarray
    timestamp_start_us: int
    timestamp_end_us: int
    if note is not None:
        index = note.get("buffer_index")
        image, timestamp_start_us, timestamp_end_us = read_event_frame_mmap(
            path, None if index is None else int(index)
        )
    else:
        deadline = time.monotonic() + timeout
        image = None  # type: ignore[assignment]
        timestamp_start_us = 0
        timestamp_end_us = 0
        while time.monotonic() < deadline:
            try:
                image, timestamp_start_us, timestamp_end_us = read_event_frame_mmap(path)
                break
            except (OSError, ValueError):
                time.sleep(0.02)
        else:
            raise TimeoutError(
                f"no shared-memory frame from {path} within {timeout} s "
                "(enable File → Remote → DNN shared memory, or sharedmemory on)"
            )
    return EventFrame(
        image=image,
        timestamp_start_us=timestamp_start_us,
        timestamp_end_us=timestamp_end_us,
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
    timeout: float = 2.0,
    host: str = "127.0.0.1",
) -> ApsFrame:
    """Next DAVIS grayscale frame. Polls ``seq`` when TCP is down."""
    note = wait_frame_ready(host, tcp_port, min(timeout, 0.3))
    pixels: np.ndarray
    timestamp_us: int
    if note is not None:
        index = note.get("buffer_index")
        pixels, timestamp_us = read_aps_mmap(path, None if index is None else int(index))
    else:
        deadline = time.monotonic() + timeout
        pixels = None  # type: ignore[assignment]
        timestamp_us = 0
        while time.monotonic() < deadline:
            try:
                pixels, timestamp_us = read_aps_mmap(path)
                break
            except (OSError, ValueError):
                time.sleep(0.02)
        else:
            raise TimeoutError(
                f"no APS frame from {path} within {timeout} s "
                "(enable File → Remote → DNN shared memory, or sharedmemory aps on)"
            )
    return ApsFrame(pixels=pixels, timestamp_us=timestamp_us, image=scale_to_uint8(pixels))
