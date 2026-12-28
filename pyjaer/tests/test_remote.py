"""pyjaer against a fake UDP peer and a fake mmap file. Does not start jAER."""

from __future__ import annotations

import json
import socket
import struct
import tempfile
import threading
import unittest
import zipfile
from pathlib import Path

import numpy as np

from pyjaer.remote import (
    CommandError,
    JaerRemote,
    JaerTimeout,
    _require_jaer_build,
    normalize_accumulation_mode,
    parse_discovery,
    resolve_launcher,
)
from pyjaer.shared_memory import (
    decode_slot,
    read_aps_mmap,
    read_event_frame_mmap,
    read_mmap,
    read_next_aps,
    read_next_event_frame,
    read_next_events,
    scale_to_uint8,
)


def _serve(sock: socket.socket, replies: dict[str, bytes], stop: threading.Event) -> None:
    sock.settimeout(0.2)
    while not stop.is_set():
        try:
            packet, addr = sock.recvfrom(8196)
        except TimeoutError:
            continue
        except OSError:
            break
        text = packet.decode("utf-8")
        reply = replies.get(text)
        if reply is None:
            reply = json.dumps({"ok": False, "error": "unknown"}).encode("utf-8")
        if reply == b"":
            continue
        sock.sendto(reply, addr)


class RemoteTests(unittest.TestCase):
    def test_parse_discovery(self) -> None:
        text = "jaer 1 abc\nviewer 8997\nviewer 8998\nchip 8995 Davis346B\n"
        parsed = parse_discovery(text)
        self.assertIsNotNone(parsed)
        assert parsed is not None
        self.assertEqual(parsed["id"], "abc")
        self.assertEqual(parsed["viewers"], [8997, 8998])
        self.assertEqual(parsed["chip"], (8995, "Davis346B"))
        self.assertIsNone(parse_discovery("hello"))

    def test_discover_and_commands(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        help_body = {
            "ok": True,
            "value": [
                {
                    "name": "startrecording",
                    "usage": "startrecording <filename>",
                    "description": "starts recording ae data to a file",
                }
            ],
        }
        replies = {
            "jaer-discover": b"jaer 1 pid1\nviewer %d\nchip 8995 Davis346B\n" % port,
            "json help": json.dumps(help_body).encode("utf-8"),
            "json startrecording clip.aedat4": json.dumps(
                {"ok": True, "value": "starting recording to clip.aedat4"}
            ).encode("utf-8"),
            "json startrecording": json.dumps({"ok": False, "error": "not enough arguments"}).encode("utf-8"),
        }
        stop = threading.Event()
        thread = threading.Thread(target=_serve, args=(sock, replies, stop), daemon=True)
        thread.start()
        try:
            from pyjaer.remote import discover

            found = discover(timeout=0.8, port=port)
            self.assertTrue(any(item.process_id == "pid1" for item in found))
            remote = JaerRemote(host="127.0.0.1", viewer_port=port, chip_port=None, timeout=1.0)
            specs = remote.viewer.commands()
            self.assertEqual(specs[0].name, "startrecording")
            self.assertIn("clip.aedat4", remote.viewer.start_recording("clip.aedat4"))
            with self.assertRaises(CommandError):
                remote.viewer.command("startrecording")
            remote.viewer.close()
            replies["json quit"] = json.dumps({"ok": True, "value": "exiting"}).encode("utf-8")
            remote = JaerRemote(host="127.0.0.1", viewer_port=port, chip_port=None, timeout=1.0)
            self.assertEqual(remote.viewer.quit(), "exiting")
            remote.viewer.close()
        finally:
            stop.set()
            sock.close()

    def test_accumulation_mode_synonyms(self) -> None:
        self.assertEqual(normalize_accumulation_mode("CD"), "constant-duration")
        self.assertEqual(normalize_accumulation_mode("constant-duration"), "constant-duration")
        self.assertEqual(normalize_accumulation_mode("cc"), "constant-count")
        self.assertEqual(normalize_accumulation_mode("Constant-Count"), "constant-count")
        self.assertEqual(normalize_accumulation_mode("AEC"), "area-event-count")
        self.assertEqual(normalize_accumulation_mode("area_event_count"), "area-event-count")
        with self.assertRaises(ValueError):
            normalize_accumulation_mode("realtime")

    def test_single_step_and_accumulation_commands(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        replies = {
            "json singlestep": json.dumps({"ok": True, "value": "Single stepped"}).encode("utf-8"),
            "json setaccumulationmode constant-duration": json.dumps(
                {"ok": True, "value": "accumulation mode constant-duration"}
            ).encode("utf-8"),
            "json setaccumulationmode constant-count": json.dumps(
                {"ok": True, "value": "accumulation mode constant-count"}
            ).encode("utf-8"),
            "json setaccumulationduration 0.02": json.dumps(
                {"ok": True, "value": "accumulation duration 0.02 s"}
            ).encode("utf-8"),
            "json setaccumulationcount 30000": json.dumps(
                {"ok": True, "value": "accumulation count 30000 events"}
            ).encode("utf-8"),
        }
        stop = threading.Event()
        thread = threading.Thread(target=_serve, args=(sock, replies, stop), daemon=True)
        thread.start()
        try:
            remote = JaerRemote(host="127.0.0.1", viewer_port=port, chip_port=None, timeout=1.0)
            self.assertEqual(remote.viewer.single_step(), "Single stepped")
            self.assertIn("constant-duration", remote.viewer.set_accumulation_mode("CD"))
            self.assertIn("constant-count", remote.viewer.set_accumulation_mode("constant-count"))
            self.assertIn("0.02", remote.viewer.set_accumulation_duration(0.02))
            self.assertIn("30000", remote.viewer.set_accumulation_count(30000))
            remote.viewer.close()
        finally:
            stop.set()
            sock.close()

    def test_timeout(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
        stop = threading.Event()
        thread = threading.Thread(target=_serve, args=(sock, {"json pause": b""}, stop), daemon=True)
        thread.start()
        try:
            remote = JaerRemote(host="127.0.0.1", viewer_port=port, chip_port=None, timeout=0.2)
            with self.assertRaises(JaerTimeout):
                remote.viewer.pause()
            remote.close()
        finally:
            stop.set()
            sock.close()

    def test_shared_memory_close_restores_initial_off(self) -> None:
        peer = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        remote = JaerRemote(host="127.0.0.1", viewer_port=peer.port, chip_port=None, timeout=1.0)
        try:
            remote.enable_shared_memory("EventPackets")
            self.assertTrue(peer.enabled)
            self.assertEqual(peer.mode, "EventPackets")
            self.assertIn("json sharedmemory on EventPackets session", peer.commands)
            remote.close()
            self.assertFalse(peer.enabled)
            self.assertIn("json sharedmemory off session", peer.commands)
        finally:
            peer.close()

    def test_shared_memory_close_restores_previous_mode(self) -> None:
        peer = _SharedMemoryPeer(enabled=True, mode="EventFrames", aps=False)
        remote = JaerRemote(host="127.0.0.1", viewer_port=peer.port, chip_port=None, timeout=1.0)
        try:
            remote.enable_shared_memory("EventPackets")
            remote.close()
            self.assertTrue(peer.enabled)
            self.assertEqual(peer.mode, "EventFrames")
            self.assertIn("json sharedmemory on EventFrames session", peer.commands)
            self.assertNotIn("json sharedmemory off session", peer.commands)
        finally:
            peer.close()

    def test_shared_memory_close_leaves_gui_change(self) -> None:
        peer = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        remote = JaerRemote(host="127.0.0.1", viewer_port=peer.port, chip_port=None, timeout=1.0)
        try:
            remote.enable_shared_memory("EventPackets")
            peer.mode = "EventFrames"
            remote.close()
            self.assertTrue(peer.enabled)
            self.assertEqual(peer.mode, "EventFrames")
            self.assertNotIn("json sharedmemory off session", peer.commands)
        finally:
            peer.close()

    def test_shared_memory_close_leaves_other_tcp_client(self) -> None:
        peer = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        remote = JaerRemote(host="127.0.0.1", viewer_port=peer.port, chip_port=None, timeout=1.0)
        try:
            remote.enable_shared_memory("EventPackets")
            peer.clients = 1
            remote.close()
            self.assertTrue(peer.enabled)
            self.assertNotIn("json sharedmemory off session", peer.commands)
        finally:
            peer.close()

    def test_pause_does_not_rediscover(self) -> None:
        first = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        second = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        discovery = _DiscoveryPeer("pid-b", second.port)
        remote = JaerRemote(
            host="127.0.0.1",
            process_id="pid-a",
            viewer_port=first.port,
            chip_port=None,
            timeout=1.0,
        )
        remote._discovery_port = discovery.port
        try:
            remote.enable_shared_memory("EventFrames")
            remote._last_probe = 0.0
            with self.assertRaises(TimeoutError):
                remote.event_frame(timeout=0.05)
            self.assertEqual(remote.process_id, "pid-a")
            self.assertEqual(remote.viewer_port, first.port)
            self.assertFalse(second.enabled)
        finally:
            remote.close()
            discovery.close()
            first.close()
            second.close()

    def test_dead_viewer_adopts_new_process(self) -> None:
        first = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        second = _SharedMemoryPeer(enabled=False, mode="EventFrames", aps=False)
        discovery = _DiscoveryPeer("pid-b", second.port)
        remote = JaerRemote(
            host="127.0.0.1",
            process_id="pid-a",
            viewer_port=first.port,
            chip_port=None,
            timeout=1.0,
        )
        remote._discovery_port = discovery.port
        try:
            remote.enable_shared_memory("EventFrames")
            self.assertTrue(first.enabled)
            first.close()
            remote._last_probe = 0.0
            with self.assertRaises(TimeoutError):
                remote.event_frame(timeout=0.05)
            self.assertEqual(remote.process_id, "pid-b")
            self.assertEqual(remote.viewer_port, second.port)
            self.assertTrue(second.enabled)
            self.assertEqual(second.mode, "EventFrames")
            self.assertIn("json sharedmemory on EventFrames session", second.commands)
            self.assertIsNotNone(remote._mmap_snapshot)
            self.assertFalse(remote._mmap_snapshot.get("enabled"))
            remote.close()
            self.assertFalse(second.enabled)
            self.assertIn("json sharedmemory off session", second.commands)
        finally:
            discovery.close()
            second.close()


class _DiscoveryPeer:
    """UDP discovery reply with one process id and viewer port."""

    def __init__(self, process_id: str, viewer_port: int) -> None:
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.bind(("127.0.0.1", 0))
        self.port = self.sock.getsockname()[1]
        self.stop = threading.Event()
        reply = f"jaer 1 {process_id}\nviewer {viewer_port}\n".encode("utf-8")
        self.thread = threading.Thread(target=_serve, args=(self.sock, {"jaer-discover": reply}, self.stop), daemon=True)
        self.thread.start()

    def close(self) -> None:
        self.stop.set()
        self.sock.close()


class _SharedMemoryPeer:
    """UDP peer that tracks DNN mmap enable, mode, and APS for restore tests."""

    def __init__(self, enabled: bool, mode: str, aps: bool) -> None:
        self.enabled = enabled
        self.mode = mode
        self.aps = aps
        self.clients = 0
        self.aps_clients = 0
        self.commands: list[str] = []
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.bind(("127.0.0.1", 0))
        self.port = self.sock.getsockname()[1]
        self.stop = threading.Event()
        self.thread = threading.Thread(target=self._serve, daemon=True)
        self.thread.start()

    def close(self) -> None:
        self.stop.set()
        self.sock.close()

    def _status(self) -> dict:
        mmap = "events.mmap" if self.mode == "EventPackets" else "frames.mmap"
        tcp = 14101 if self.mode == "EventPackets" else 14100
        return {
            "enabled": self.enabled,
            "mode": self.mode,
            "aps": self.aps,
            "mmap": mmap,
            "tcp": tcp,
            "apsMmap": "aps.mmap",
            "apsTcp": 14102,
            "clients": self.clients,
            "apsClients": self.aps_clients,
        }

    def _serve(self) -> None:
        self.sock.settimeout(0.2)
        while not self.stop.is_set():
            try:
                packet, addr = self.sock.recvfrom(8196)
            except TimeoutError:
                continue
            except OSError:
                break
            text = packet.decode("utf-8")
            self.commands.append(text)
            reply = self._reply(text)
            self.sock.sendto(reply, addr)

    def _reply(self, text: str) -> bytes:
        if text in ("json sharedmemory", "json sharedmemory status"):
            return json.dumps({"ok": True, "value": self._status()}).encode("utf-8")
        if text == "json sharedmemory on EventPackets session":
            self.enabled = True
            self.mode = "EventPackets"
            return json.dumps({"ok": True, "value": self._status()}).encode("utf-8")
        if text == "json sharedmemory on EventFrames session":
            self.enabled = True
            self.mode = "EventFrames"
            return json.dumps({"ok": True, "value": self._status()}).encode("utf-8")
        if text == "json sharedmemory off session":
            self.enabled = False
            self.aps = False
            return json.dumps({"ok": True, "value": self._status()}).encode("utf-8")
        if text == "json sharedmemory aps on session":
            self.enabled = True
            self.aps = True
            value = self._status()
            value["mmap"] = "aps.mmap"
            value["tcp"] = 14102
            return json.dumps({"ok": True, "value": value}).encode("utf-8")
        if text == "json sharedmemory aps off session":
            self.aps = False
            value = self._status()
            value["mmap"] = "aps.mmap"
            value["tcp"] = 14102
            return json.dumps({"ok": True, "value": value}).encode("utf-8")
        return json.dumps({"ok": False, "error": "unknown"}).encode("utf-8")


def _event_file(directory: Path) -> Path:
    header = bytearray(64)
    header[0:4] = b"JAER"
    struct.pack_into("<I", header, 12, 346)
    struct.pack_into("<I", header, 16, 260)
    struct.pack_into("<I", header, 20, 1)
    struct.pack_into("<H", header, 24, 16)
    struct.pack_into("<H", header, 26, 2)
    struct.pack_into("<I", header, 36, 1)
    struct.pack_into("<I", header, 8, 4)
    event = struct.pack("<qHHB3x", 10, 3, 5, 1)
    slot = bytes(header) + event
    path = directory / "events.mmap"
    path.write_bytes(slot + slot)
    return path


def _aps_file(directory: Path) -> Path:
    header = bytearray(64)
    header[0:4] = b"JAER"
    struct.pack_into("<I", header, 12, 2)
    struct.pack_into("<I", header, 16, 2)
    struct.pack_into("<I", header, 20, 2)
    struct.pack_into("<H", header, 24, 1)
    struct.pack_into("<H", header, 26, 3)
    struct.pack_into("<Q", header, 28, 123456789)
    struct.pack_into("<I", header, 8, 7)
    payload = struct.pack("<4H", 0, 10, 100, 1023)
    slot = bytes(header) + payload
    path = directory / "aps.mmap"
    path.write_bytes(slot + slot)
    return path


def _frame_file(directory: Path) -> Path:
    header = bytearray(64)
    header[0:4] = b"JAER"
    struct.pack_into("<I", header, 12, 2)
    struct.pack_into("<I", header, 16, 2)
    struct.pack_into("<I", header, 20, 2)
    struct.pack_into("<H", header, 24, 1)
    struct.pack_into("<H", header, 26, 1)
    struct.pack_into("<Q", header, 28, 2000)
    struct.pack_into("<Q", header, 36, 1000)
    struct.pack_into("<I", header, 8, 9)
    slot = bytes(header) + bytes([9, 8, 7, 6])
    path = directory / "frames.mmap"
    path.write_bytes(slot + slot)
    return path


def _write_jar(path: Path, version: str, discovery: bool) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as archive:
        archive.writestr("BUILDVERSION.txt", version + "\n")
        if discovery:
            archive.writestr("net/sf/jaer/util/RemoteControlDiscovery.class", b"x")


class LauncherTests(unittest.TestCase):
    def test_missing_folder_and_installer_name(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(FileNotFoundError):
                resolve_launcher(str(root / "jaer.exe"))
            installer = root / "jAER_windows-x64_3_8_4.exe"
            installer.write_bytes(b"")
            with self.assertRaises(CommandError):
                resolve_launcher(str(installer))

    def test_version_gate(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            launcher = root / "jaer.exe"
            launcher.write_bytes(b"")
            jar = root / "dist" / "jAER.jar"
            _write_jar(jar, "3.8.2", discovery=True)
            with self.assertRaises(CommandError):
                _require_jaer_build(launcher)
            _write_jar(jar, "3.8.3", discovery=False)
            with self.assertRaises(CommandError):
                _require_jaer_build(launcher)
            _write_jar(jar, "3.8.3", discovery=True)
            _require_jaer_build(launcher)
            self.assertEqual(resolve_launcher(str(root)), launcher)


class MmapTests(unittest.TestCase):
    def test_event_window_and_frame(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            events = read_mmap(_event_file(folder), buffer_index=0)
            self.assertEqual(events.dtype.names, ("t", "x", "y", "p"))
            self.assertEqual(int(events["t"][0]), 10)
            self.assertEqual(int(events["x"][0]), 3)
            self.assertEqual(int(events["y"][0]), 5)
            self.assertEqual(int(events["p"][0]), 1)
            frame = read_mmap(_frame_file(folder), buffer_index=0)
            self.assertEqual(frame.shape, (2, 2))
            self.assertEqual(frame.dtype, np.uint8)
            self.assertEqual(int(frame[0, 0]), 9)
            image, start_us, end_us = read_event_frame_mmap(_frame_file(folder), buffer_index=0)
            self.assertEqual(int(image[0, 0]), 9)
            self.assertEqual(start_us, 1000)
            self.assertEqual(end_us, 2000)
            one = decode_slot(Path(_event_file(folder)).read_bytes()[: 64 + 16])
            self.assertEqual(int(one["t"][0]), 10)
            pixels, timestamp_us = read_aps_mmap(_aps_file(folder), buffer_index=0)
            self.assertEqual(pixels.shape, (2, 2))
            self.assertEqual(pixels.dtype, np.dtype("<u2"))
            self.assertEqual(int(pixels[0, 0]), 0)
            self.assertEqual(int(pixels[0, 1]), 10)
            self.assertEqual(int(pixels[1, 0]), 100)
            self.assertEqual(int(pixels[1, 1]), 1023)
            self.assertEqual(timestamp_us, 123456789)
            window = read_next_events(_event_file(folder), tcp_port=9, timeout=0.0)
            self.assertEqual(int(window.events["t"][0]), 10)
            self.assertEqual(int(window.events["x"][0]), 3)
            self.assertEqual(window.width, 346)
            self.assertEqual(window.height, 260)
            self.assertEqual(window.seq, 4)
            with self.assertRaises(TimeoutError):
                read_next_events(_event_file(folder), tcp_port=9, timeout=0.05)
            image = scale_to_uint8(pixels)
            self.assertEqual(image.dtype, np.uint8)
            self.assertEqual(image.shape, (2, 2))
            self.assertEqual(int(image[0, 0]), 0)
            self.assertEqual(int(image[1, 1]), 255)
            self.assertTrue(np.all(scale_to_uint8(np.array([[7, 7]], dtype=np.uint16)) == 0))

    def test_frame_reads_do_not_repeat_a_slot(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            aps = _aps_file(folder)
            first = read_next_aps(aps, tcp_port=9, timeout=0.0)
            self.assertEqual(int(first.pixels[0, 1]), 10)
            with self.assertRaises(TimeoutError):
                read_next_aps(aps, tcp_port=9, timeout=0.05)
            newer = aps.read_bytes()
            newer = bytearray(newer)
            struct.pack_into("<I", newer, 8, 8)
            struct.pack_into("<I", newer, len(newer) // 2 + 8, 8)
            aps.write_bytes(newer)
            again = read_next_aps(aps, tcp_port=9, timeout=0.0)
            self.assertEqual(again.timestamp_us, 123456789)

            frames = _frame_file(folder)
            event = read_next_event_frame(frames, tcp_port=9, timeout=0.0)
            self.assertEqual(event.timestamp_end_us, 2000)
            with self.assertRaises(TimeoutError):
                read_next_event_frame(frames, tcp_port=9, timeout=0.05)

    def test_event_frame_reads_each_ring_slot(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ring.mmap"
            path.write_bytes(_u8_ring([(1, 11)]))
            first = read_next_event_frame(path, tcp_port=9, timeout=0.0)
            self.assertEqual(int(first.image[0, 0]), 11)
            self.assertEqual(first.seq, 1)
            path.write_bytes(_u8_ring([(1, 11), (2, 22), (3, 33), (4, 44)]))
            frames = [
                read_next_event_frame(path, tcp_port=9, timeout=0.0)
                for _ in range(3)
            ]
            self.assertEqual([int(frame.image[0, 0]) for frame in frames], [22, 33, 44])
            self.assertEqual([frame.seq for frame in frames], [2, 3, 4])
            with self.assertRaises(TimeoutError):
                read_next_event_frame(path, tcp_port=9, timeout=0.05)

    def test_event_frame_first_oldest_reads_the_ring(self) -> None:
        from pyjaer import shared_memory

        shared_memory._delivered_seq.clear()
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "ring.mmap"
            path.write_bytes(_u8_ring([(1, 11), (2, 22), (3, 33)]))
            got = [
                read_next_event_frame(path, tcp_port=9, timeout=0.0, first="oldest").seq
                for _ in range(3)
            ]
            self.assertEqual(got, [1, 2, 3])
            with self.assertRaises(TimeoutError):
                read_next_event_frame(path, tcp_port=9, timeout=0.0, first="oldest")

    def test_file_source_change_is_unread_even_with_reused_sequence(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            for path, read in ((_aps_file(folder), read_next_aps), (_event_file(folder), read_next_events)):
                original = path.read_bytes()
                size = len(original) // 2
                old = bytearray(original[:size])
                new = bytearray(old)
                struct.pack_into("<H", old, 6, 1)
                struct.pack_into("<Q", old, 48, 101)
                struct.pack_into("<H", new, 6, 1)
                struct.pack_into("<Q", new, 48, 102)
                path.write_bytes(old + old)
                first = read(path, tcp_port=9, timeout=0.0, first="oldest")
                path.write_bytes(old + new)
                second = read(path, tcp_port=9, timeout=0.0, first="oldest")
                self.assertEqual((first.source_id, second.source_id), (101, 102))
                self.assertEqual(first.seq, second.seq)
                with self.assertRaises(TimeoutError):
                    read(path, tcp_port=9, timeout=0.0, first="oldest")


def _u8_ring(published: list[tuple[int, int]], num_slots: int = 4) -> bytes:
    """U8 mmap with ``num_slots`` slots. Each item is ``(seq, pixel)``."""
    width = 2
    height = 2
    slot_size = 64 + width * height
    slots = [bytearray(slot_size) for _ in range(num_slots)]
    for slot in slots:
        slot[0:4] = b"JAER"
        struct.pack_into("<I", slot, 12, width)
        struct.pack_into("<I", slot, 16, height)
        struct.pack_into("<H", slot, 24, 1)
        struct.pack_into("<H", slot, 26, 1)
    for seq, pixel in published:
        slot = slots[seq % num_slots]
        struct.pack_into("<I", slot, 8, seq)
        struct.pack_into("<Q", slot, 28, seq * 10)
        struct.pack_into("<Q", slot, 36, seq)
        slot[64] = pixel
    return b"".join(bytes(slot) for slot in slots)


if __name__ == "__main__":
    unittest.main()
