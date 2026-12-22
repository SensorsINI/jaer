"""AEDAT-4 reader tests. Synthetic packets, plus sample files when present."""

from __future__ import annotations

import struct
import tempfile
import unittest
from pathlib import Path

import numpy as np

from pyjaer.reader import IMU_OUT, expand_lbev, open_aedat4, read_events, read_frames, read_imu
from pyjaer.reader.aedat4 import VERSION_LINE, decode_events, decode_frame, decode_imu
from pyjaer.shared_memory import EVENT_OUT

_JAER = Path(__file__).resolve().parents[2]
_SAMPLE = _JAER / "jaerSampleData" / "DAVIS240C 2016  Tobi juggling.aedat4"
_STEADICAM = _JAER / "jaerSampleData" / "Davis346blue 2026 Steadicam test 6mm lens.aedat4"
_STCF = (
    _JAER
    / "tmp"
    / "jaer test data"
    / "fmpose3d-test-data"
    / "Davis346red-tennis_back_corner_tobi_2018-07-10-12-24-50-export-STCF.aedat4"
)


class _Builder:
    """Tiny FlatBuffers writer for the tables this reader decodes."""

    def __init__(self) -> None:
        self.buf = bytearray()

    def _align(self, size: int) -> None:
        pad = (size - (len(self.buf) % size)) % size
        self.buf.extend(b"\x00" * pad)

    def finish_size_prefixed(self, root: int, ident: bytes) -> bytes:
        self.patch_offsets()
        header = struct.pack("<I", root + 8) + ident
        body = header + bytes(self.buf)
        return struct.pack("<I", len(body)) + body

    def create_string(self, text: str) -> int:
        data = text.encode("utf-8")
        self._align(4)
        start = len(self.buf)
        self.buf.extend(struct.pack("<I", len(data)))
        self.buf.extend(data)
        self.buf.append(0)
        return start

    def create_bytes_vector(self, data: bytes) -> int:
        self._align(4)
        start = len(self.buf)
        self.buf.extend(struct.pack("<I", len(data)))
        self.buf.extend(data)
        return start

    def create_event_vector(self, events: np.ndarray) -> int:
        self._align(8)
        start = len(self.buf)
        self.buf.extend(struct.pack("<I", len(events)))
        for event in events:
            self.buf.extend(
                struct.pack(
                    "<qHHBxxx",
                    int(event["t"]),
                    int(event["x"]),
                    int(event["y"]),
                    int(event["p"]),
                )
            )
        return start

    def create_table(self, fields: dict[int, tuple[str, object]]) -> int:
        nfields = max(fields) + 1 if fields else 0
        scalars: dict[int, tuple[str, object, int]] = {}
        offsets: dict[int, int] = {}
        for index, (kind, value) in fields.items():
            if kind == "offset":
                offsets[index] = int(value)
            elif kind == "i8":
                scalars[index] = (kind, value, 1)
            elif kind == "i16":
                scalars[index] = (kind, value, 2)
            elif kind == "i32":
                scalars[index] = (kind, value, 4)
            elif kind == "i64":
                scalars[index] = (kind, value, 8)
            elif kind == "f32":
                scalars[index] = (kind, value, 4)
            else:
                raise ValueError(kind)
        self._align(8)
        table = len(self.buf)
        self.buf.extend(b"\x00\x00\x00\x00")
        field_pos: dict[int, int] = {}
        for index in sorted(scalars, key=lambda i: scalars[i][2], reverse=True):
            kind, value, size = scalars[index]
            self._align(size)
            field_pos[index] = len(self.buf)
            if kind == "i8":
                self.buf.append(int(value) & 0xFF)
            elif kind == "i16":
                self.buf.extend(struct.pack("<h", int(value)))
            elif kind == "i32":
                self.buf.extend(struct.pack("<i", int(value)))
            elif kind == "i64":
                self.buf.extend(struct.pack("<q", int(value)))
            elif kind == "f32":
                self.buf.extend(struct.pack("<f", float(value)))
        offset_slots: dict[int, int] = {}
        for index in sorted(offsets):
            self._align(4)
            offset_slots[index] = len(self.buf)
            self.buf.extend(struct.pack("<I", 0))
            field_pos[index] = offset_slots[index]
        vtable_bytes = 4 + nfields * 2
        self._align(2)
        vtable = len(self.buf)
        self.buf.extend(struct.pack("<HH", vtable_bytes, 4 + sum(size for _, _, size in scalars.values()) + 4 * len(offsets)))
        for index in range(nfields):
            if index in field_pos:
                self.buf.extend(struct.pack("<H", field_pos[index] - table))
            else:
                self.buf.extend(b"\x00\x00")
        table_size = vtable - table
        struct.pack_into("<i", self.buf, table, table - vtable)
        struct.pack_into("<H", self.buf, vtable + 2, table_size)
        pending = getattr(self, "_pending_offsets", [])
        for index, target in offsets.items():
            pending.append((offset_slots[index], target))
        self._pending_offsets = pending
        return table

    def reserve_offset_vector(self, count: int) -> tuple[int, list[int]]:
        self._align(4)
        start = len(self.buf)
        self.buf.extend(struct.pack("<I", count))
        slots = []
        for _ in range(count):
            slots.append(len(self.buf))
            self.buf.extend(struct.pack("<I", 0))
        return start, slots

    def patch_offsets(self) -> None:
        for pos, target in getattr(self, "_pending_offsets", []):
            struct.pack_into("<I", self.buf, pos, target - pos)
        self._pending_offsets = []


def _info_node(*, jaer: bool, size_x: int, size_y: int, lossy: bool) -> str:
    module = "jAER" if jaer else "DV"
    source = "Davis346red" if jaer else "DAVIS346_0000"
    xml = (
        '<?xml version="1.0"?><dv version="2"><node name="outInfo">'
        f'<node name="0"><attr key="typeIdentifier" type="string">EVTS</attr>'
        f'<attr key="source" type="string">{source}</attr>'
        f'<attr key="sizeX" type="int">{size_x}</attr>'
        f'<attr key="sizeY" type="int">{size_y}</attr>'
        f'<attr key="originalModuleName" type="string">{module}</attr></node>'
        f'<node name="1"><attr key="typeIdentifier" type="string">FRME</attr>'
        f'<attr key="source" type="string">{source}</attr>'
        f'<attr key="sizeX" type="int">{size_x}</attr>'
        f'<attr key="sizeY" type="int">{size_y}</attr>'
        f'<attr key="originalModuleName" type="string">{module}</attr></node>'
        f'<node name="2"><attr key="typeIdentifier" type="string">IMUS</attr>'
        f'<attr key="source" type="string">{source}</attr>'
        f'<attr key="originalModuleName" type="string">{module}</attr></node>'
        "</node>"
    )
    if lossy:
        xml += (
            '<node name="jAERLossyTimeBins">'
            '<attr key="timeShiftBits" type="int">10</attr></node>'
        )
    xml += "</dv>"
    return xml


def _header_packet(info: str, compression: int = 0) -> bytes:
    builder = _Builder()
    root = builder.create_table(
        {
            0: ("i32", compression),
            1: ("i64", -1),
            2: ("offset", 0),
        }
    )
    info_off = builder.create_string(info)
    builder._pending_offsets = [(builder._pending_offsets[0][0], info_off)]
    return builder.finish_size_prefixed(root, b"IOHE")


def _events_packet(events: np.ndarray) -> bytes:
    builder = _Builder()
    root = builder.create_table({0: ("offset", 0)})
    vec = builder.create_event_vector(events)
    builder._pending_offsets = [(builder._pending_offsets[0][0], vec)]
    return builder.finish_size_prefixed(root, b"EVTS")


def _frame_packet(pixels: np.ndarray, timestamp: int) -> bytes:
    builder = _Builder()
    height, width = pixels.shape
    root = builder.create_table(
        {
            0: ("i64", timestamp),
            1: ("i64", timestamp - 10),
            2: ("i64", timestamp),
            5: ("i8", 2),
            6: ("i16", width),
            7: ("i16", height),
            10: ("offset", 0),
            11: ("i64", 1000),
        }
    )
    raw = np.asarray(pixels, dtype="<u2").tobytes()
    vec = builder.create_bytes_vector(raw)
    builder._pending_offsets = [(builder._pending_offsets[0][0], vec)]
    return builder.finish_size_prefixed(root, b"FRME")


def _imu_packet(samples: np.ndarray) -> bytes:
    builder = _Builder()
    root = builder.create_table({0: ("offset", 0)})
    root_slot = builder._pending_offsets[-1][0]
    vec, slots = builder.reserve_offset_vector(len(samples))
    builder._pending_offsets[-1] = (root_slot, vec)
    for sample, slot in zip(samples, slots):
        table = builder.create_table(
            {
                0: ("i64", int(sample["t"])),
                1: ("f32", float(sample["temperature"])),
                2: ("f32", float(sample["accel_x"])),
                3: ("f32", float(sample["accel_y"])),
                4: ("f32", float(sample["accel_z"])),
                5: ("f32", float(sample["gyro_x"])),
                6: ("f32", float(sample["gyro_y"])),
                7: ("f32", float(sample["gyro_z"])),
                8: ("f32", float(sample["mag_x"])),
                9: ("f32", float(sample["mag_y"])),
                10: ("f32", float(sample["mag_z"])),
            }
        )
        builder._pending_offsets.append((slot, table))
    return builder.finish_size_prefixed(root, b"IMUS")


def _write_aedat4(path: Path, packets: list[tuple[int, bytes]], info: str) -> None:
    with path.open("wb") as handle:
        handle.write(VERSION_LINE)
        header = _header_packet(info)
        handle.write(header)
        for stream_id, payload in packets:
            handle.write(struct.pack("<ii", stream_id, len(payload)))
            handle.write(payload)


def _lbev_v1(records: list[tuple[int, int, int, int, int]]) -> bytes:
    bins: dict[int, list[tuple[int, int, int, int]]] = {}
    for t, x, y, p, count in records:
        bins.setdefault(t, []).append((x, y, p, count))
    out = bytearray(b"LBEV")
    out.extend(struct.pack("<HI", 1, len(bins)))
    for timestamp, rows in bins.items():
        out.extend(struct.pack("<QI", timestamp, len(rows)))
        for x, y, p, count in rows:
            out.extend(struct.pack("<HHBH", x, y, p, count))
    return bytes(out)


class LbevTests(unittest.TestCase):
    def test_expand_v1_repeats_counts(self) -> None:
        payload = _lbev_v1([(1000, 3, 4, 1, 2), (1000, 5, 6, 0, 1)])
        events = expand_lbev(payload)
        self.assertEqual(len(events), 3)
        self.assertEqual(list(events["x"]), [3, 3, 5])
        self.assertEqual(list(events["p"]), [1, 1, 0])
        self.assertTrue(np.all(events["t"] == 1000))

    def test_expand_v2_emits_on_then_off(self) -> None:
        payload = bytearray(b"LBEV")
        payload.extend(struct.pack("<HI", 2, 1))
        payload.extend(struct.pack("<QI", 2000, 1))
        payload.extend(struct.pack("<HHBB", 7, 8, 2, 1))
        events = expand_lbev(bytes(payload))
        self.assertEqual(len(events), 3)
        self.assertEqual(list(events["p"]), [1, 1, 0])
        self.assertEqual(list(events["x"]), [7, 7, 7])


class SyntheticFileTests(unittest.TestCase):
    def test_reads_events_and_aps_frame(self) -> None:
        events = np.array([(10, 1, 2, 1), (11, 3, 0, 0)], dtype=EVENT_OUT)
        pixels = np.arange(12, dtype=np.uint16).reshape(3, 4)
        info = _info_node(jaer=True, size_x=4, size_y=3, lossy=False)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "clip.aedat4"
            _write_aedat4(
                path,
                [(0, _events_packet(events)), (1, _frame_packet(pixels, 50))],
                info,
            )
            with open_aedat4(path) as recording:
                self.assertEqual(recording.size_x, 4)
                self.assertEqual(recording.size_y, 3)
                self.assertFalse(recording.streams[0].dv_opencv_coordinates)
                got = recording.events()
                frames = recording.frames()
            np.testing.assert_array_equal(got["t"], events["t"])
            np.testing.assert_array_equal(got["y"], events["y"])
            self.assertEqual(len(frames), 1)
            np.testing.assert_array_equal(frames[0].pixels, pixels)
            self.assertEqual(frames[0].timestamp_us, 50)
            self.assertEqual(frames[0].pixels.dtype, np.uint16)

    def test_reads_lbev_event_packet(self) -> None:
        info = _info_node(jaer=True, size_x=346, size_y=260, lossy=True)
        payload = _lbev_v1([(5000, 9, 10, 1, 3)])
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "lossy.aedat4"
            _write_aedat4(path, [(0, payload)], info)
            events = read_events(path)
            self.assertEqual(len(events), 3)
            self.assertEqual(int(events["x"][0]), 9)
            with open_aedat4(path) as recording:
                self.assertEqual(recording.lossy_shift, 10)

    def test_dv_file_flips_y_into_jaer_coordinates(self) -> None:
        events = np.array([(10, 1, 0, 1)], dtype=EVENT_OUT)
        pixels = np.array([[1, 2], [3, 4], [5, 6]], dtype=np.uint16)
        info = _info_node(jaer=False, size_x=2, size_y=3, lossy=False)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "dv.aedat4"
            _write_aedat4(
                path,
                [(0, _events_packet(events)), (1, _frame_packet(pixels, 9))],
                info,
            )
            jaer_events = read_events(path, coordinates="jaer")
            file_events = read_events(path, coordinates="file")
            frames = read_frames(path, coordinates="jaer")
            self.assertEqual(int(file_events["y"][0]), 0)
            self.assertEqual(int(jaer_events["y"][0]), 2)
            np.testing.assert_array_equal(frames[0].pixels, np.flipud(pixels))

    def test_reads_imu_samples(self) -> None:
        samples = np.array(
            [
                (1000, 28.5, 0.1, -0.9, 0.0, 1.5, -2.0, 0.25, 0.0, 0.0, 0.0),
                (2000, 28.6, 0.2, -0.8, 0.1, 1.6, -2.1, 0.35, 0.0, 0.0, 0.0),
            ],
            dtype=IMU_OUT,
        )
        info = _info_node(jaer=True, size_x=346, size_y=260, lossy=False)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "imu.aedat4"
            _write_aedat4(path, [(2, _imu_packet(samples))], info)
            got = read_imu(path)
            with open_aedat4(path) as recording:
                packets = list(recording.packets())
                collected = recording.imu()
        np.testing.assert_array_equal(got, samples)
        np.testing.assert_array_equal(collected, samples)
        self.assertEqual(len(packets), 1)
        self.assertEqual(packets[0].kind, "imu")
        np.testing.assert_array_equal(packets[0].imu, samples)


class DecoderSmokeTests(unittest.TestCase):
    def test_decode_helpers_roundtrip_synthetic_packets(self) -> None:
        events = np.array([(42, 8, 9, 1)], dtype=EVENT_OUT)
        decoded = decode_events(_events_packet(events))
        self.assertEqual(int(decoded["t"][0]), 42)
        pixels = np.array([[10, 20], [30, 40]], dtype=np.uint16)
        frame = decode_frame(_frame_packet(pixels, 7), flip_y=False)
        np.testing.assert_array_equal(frame.pixels, pixels)
        samples = np.array(
            [(42, 30.0, 0.0, -1.0, 0.0, 0.5, 0.0, -0.5, 0.0, 0.0, 0.0)],
            dtype=IMU_OUT,
        )
        decoded_imu = decode_imu(_imu_packet(samples))
        np.testing.assert_array_equal(decoded_imu, samples)


@unittest.skipUnless(_SAMPLE.is_file(), "sample DAVIS recording is missing")
class SampleFileTests(unittest.TestCase):
    def test_davis240c_juggling_has_aps_and_events(self) -> None:
        with open_aedat4(_SAMPLE) as recording:
            self.assertEqual(recording.size_x, 240)
            self.assertEqual(recording.size_y, 180)
            n_events = 0
            n_frames = 0
            first = None
            for packet in recording.packets():
                if packet.events is not None:
                    n_events += len(packet.events)
                if packet.frame is not None:
                    n_frames += 1
                    if first is None:
                        first = packet.frame
                if n_frames >= 2 and n_events > 0:
                    break
        self.assertGreater(n_events, 0)
        self.assertIsNotNone(first)
        self.assertEqual(first.pixels.shape, (180, 240))
        self.assertEqual(first.pixels.dtype, np.uint16)


@unittest.skipUnless(_STEADICAM.is_file(), "Steadicam recording is missing")
class SteadicamImuTests(unittest.TestCase):
    def test_steadicam_recording_has_imu(self) -> None:
        imu = read_imu(_STEADICAM)
        self.assertGreater(len(imu), 0)
        self.assertEqual(imu.dtype, IMU_OUT)
        self.assertGreater(int(imu["t"][0]), 0)
        self.assertTrue(np.isfinite(imu["accel_y"][0]))
        self.assertTrue(np.isfinite(imu["gyro_x"][0]))


@unittest.skipUnless(_STCF.is_file(), "back-corner STCF recording is missing")
class LbevRecordingTests(unittest.TestCase):
    def test_back_corner_stcf_matches_jaer_counts(self) -> None:
        n_events = 0
        n_frames = 0
        first_t = last_t = None
        with open_aedat4(_STCF) as recording:
            self.assertEqual(recording.lossy_shift, 10)
            self.assertEqual(recording.compression_name, "LZ4")
            for packet in recording.packets():
                if packet.events is not None and len(packet.events):
                    n_events += len(packet.events)
                    if first_t is None:
                        first_t = int(packet.events["t"][0])
                    last_t = int(packet.events["t"][-1])
                if packet.frame is not None:
                    n_frames += 1
                    self.assertEqual(packet.frame.pixels.shape, (260, 346))
        self.assertEqual(n_events, 525523)
        self.assertEqual(n_frames, 2420)
        self.assertIsNotNone(first_t)
        self.assertAlmostEqual((last_t - first_t) / 1e6, 50.021376, places=5)


if __name__ == "__main__":
    unittest.main()
