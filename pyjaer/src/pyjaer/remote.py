"""UDP client for jAER RemoteControl, plus launch, quit, and discovery."""

from __future__ import annotations

import atexit
import json
import os
import shutil
import socket
import subprocess
import sys
import threading
import time
import weakref
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

from pyjaer.shared_memory import (
    ApsFrame,
    EventFrame,
    EventWindow,
    default_mmap_path,
    forget_delivered,
    read_next,
    read_next_aps,
    read_next_event_frame,
    read_next_events,
)

_PROBE_INTERVAL_S = 1.0
_PROBE_TIMEOUT_S = 0.4
_REDISCOVER_TIMEOUT_S = 0.3

_SHARED_MEMORY_MODES = {
    "eventpackets": "EventPackets",
    "eventwindows": "EventPackets",
    "eventframes": "EventFrames",
    "eventcountframes": "EventFrames",
}

_ACCUMULATION_MODES = {
    "constant-duration": "constant-duration",
    "countduration": "constant-duration",
    "cd": "constant-duration",
    "constant-count": "constant-count",
    "constantcount": "constant-count",
    "cc": "constant-count",
    "area-event-count": "area-event-count",
    "areaeventcount": "area-event-count",
    "aec": "area-event-count",
}


def _same_dvs_state(current: dict, applied: dict) -> bool:
    if bool(current.get("enabled")) != bool(applied.get("enabled")):
        return False
    try:
        return canonical_shared_memory_mode(str(current.get("mode", ""))) == canonical_shared_memory_mode(
            str(applied.get("mode", ""))
        )
    except ValueError:
        return str(current.get("mode", "")) == str(applied.get("mode", ""))


def _close_remote(ref: weakref.ReferenceType) -> None:
    remote = ref()
    if remote is not None:
        remote.close()


def canonical_shared_memory_mode(mode: str) -> str:
    """Map EventPackets / EventFrames and the former names to the current spelling."""
    if not isinstance(mode, str):
        raise ValueError("mode must be EventPackets or EventFrames")
    canonical = _SHARED_MEMORY_MODES.get(mode.strip().lower())
    if canonical is None:
        raise ValueError("mode must be EventPackets or EventFrames")
    return canonical


def _memory_mode_is(info: dict | None, canonical: str) -> bool:
    if not info:
        return False
    try:
        return canonical_shared_memory_mode(str(info.get("mode", ""))) == canonical
    except ValueError:
        return False


def normalize_accumulation_mode(mode: str) -> str:
    """Map CD / CC / AEC and the long names to the remote-command spelling."""
    key = mode.strip().lower().replace("_", "-")
    compact = key.replace("-", "")
    canonical = _ACCUMULATION_MODES.get(key) or _ACCUMULATION_MODES.get(compact)
    if canonical is None:
        raise ValueError(
            "mode must be constant-duration (CD), constant-count (CC), or area-event-count (AEC)"
        )
    return canonical


DISCOVERY_PORT = 8994
DISCOVERY_PROBE = b"jaer-discover"
VIEWER_PORT_DEFAULT = 8997
CHIP_PORT_DEFAULT = 8995
MAX_COMMAND_BYTES = 8196
# install4j applicationId in install4j/jaer.install4j. The launcher is "jaer", not the installer.
_INSTALL4J_APP_ID = "9973-7238-2132-7351"
_MIN_JAER_VERSION = (3, 8, 3)
_DISCOVERY_CLASS = "net/sf/jaer/util/RemoteControlDiscovery.class"
_MISSING_LAUNCHER = (
    "Installed jAER launcher not found. pyjaer starts that launcher "
    "(jaer.exe, jaer, or jaer.app), not ant and not the installer. "
    "It is often not on PATH. Install jAER, or set JAER_HOME to the launcher "
    "or the folder that contains it "
    "(C:\\Program Files\\jAER, /opt/jAER, ~/jAER, or /Applications/jAER)."
)

_TIMEOUT_HINT = (
    "Timed out waiting for jAER. Remote control is off unless this process was "
    "started with -Djaer.remoteControl=true, or you enable it under "
    "View → Preferences and restart jAER."
)


class JaerTimeout(TimeoutError):
    """The control socket did not answer in time."""


class CommandError(RuntimeError):
    """jAER rejected a command or the reply was not the expected JSON."""


@dataclass
class CommandSpec:
    name: str
    usage: str
    description: str


class RemotePort:
    """One jAER UDP command socket."""

    def __init__(self, host: str, port: int, timeout: float = 2.0) -> None:
        self.host = host
        self.port = int(port)
        self.timeout = timeout
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        _ignore_udp_reset(self._sock)
        self._sock.bind(("", 0))
        self._lock = threading.Lock()

    def close(self) -> None:
        self._sock.close()

    def send(self, line: str) -> str:
        """Send one command and return the text reply with the ``> `` prompt removed."""
        return _strip_prompt(self._roundtrip(line))

    def command(self, line: str):
        """Send ``json <line>`` and return the ``value``, or raise :class:`CommandError`."""
        payload = line if line == "json" or line.startswith("json ") or line.startswith("json\t") else "json " + line
        text = self._roundtrip(payload)
        try:
            message = json.loads(text)
        except json.JSONDecodeError as exc:
            raise CommandError(text) from exc
        if not isinstance(message, dict) or not message.get("ok"):
            error = message.get("error") if isinstance(message, dict) else text
            raise CommandError(str(error))
        return message.get("value")

    def commands(self) -> list[CommandSpec]:
        """Live command list from ``json help``."""
        value = self.command("help")
        specs: list[CommandSpec] = []
        for item in value or []:
            specs.append(
                CommandSpec(
                    name=str(item.get("name", "")),
                    usage=str(item.get("usage", "")),
                    description=str(item.get("description", "")),
                )
            )
        return specs

    def _roundtrip(self, line: str) -> str:
        data = line.encode("utf-8")
        if len(data) > MAX_COMMAND_BYTES:
            raise CommandError(f"command is {len(data)} bytes; jAER accepts at most {MAX_COMMAND_BYTES}")
        with self._lock:
            self._sock.settimeout(self.timeout)
            self._sock.sendto(data, (self.host, self.port))
            try:
                packet, _addr = self._sock.recvfrom(65535)
            except (TimeoutError, ConnectionResetError) as exc:
                raise JaerTimeout(_TIMEOUT_HINT) from exc
        return packet.decode("utf-8", errors="replace")


class Viewer(RemotePort):
    def start_recording(self, path: str) -> str:
        return self.command("startrecording " + path)

    def stop_recording(self) -> str:
        return self.command("stoprecording")

    def open_file(self, path: str) -> str:
        return self.command("openfile " + path)

    def pause(self) -> str:
        return self.command("pause")

    def play(self) -> str:
        return self.command("play")

    def rewind(self) -> str:
        return self.command("rewind")

    def single_step(self) -> str:
        """Advance one accumulation slice, then pause."""
        return self.command("singlestep")

    def set_accumulation_mode(self, mode: str) -> str:
        """Set CD / CC / AEC. ``mode`` is case-insensitive; CD, CC, and AEC are accepted."""
        return self.command("setaccumulationmode " + normalize_accumulation_mode(mode))

    def set_accumulation_duration(self, seconds: float) -> str:
        """Set the CountDuration slice length in seconds."""
        if not (seconds > 0):
            raise ValueError("seconds must be positive")
        return self.command(f"setaccumulationduration {seconds}")

    def set_accumulation_count(self, event_count: int) -> str:
        """Set ConstantCount packet size, or AreaEventCount events per area."""
        count = int(event_count)
        if count < 1:
            raise ValueError("event_count must be at least 1")
        return self.command(f"setaccumulationcount {count}")

    def zero_timestamps(self) -> str:
        return self.command("zerotimestamps")

    def toggle_synchronized_recording(self) -> str:
        return self.command("togglesyncrecording")

    def load_nrv_settings(self, path: str) -> str:
        return self.command("loadnrvsettings " + path)

    def set_nrv_reg(self, addr: int, value: int) -> str:
        return self.command(f"setnrvreg {addr} {value}")

    def quit(self) -> str:
        """Send the viewer command ``quit``. jAER then takes the normal File → Exit path."""
        return self.command("quit")

    def shared_memory_status(self) -> dict:
        value = self.command("sharedmemory status")
        if not isinstance(value, dict):
            raise CommandError(f"unexpected sharedmemory reply: {value!r}")
        return value

    def enable_shared_memory(self, mode: str = "EventPackets", session: bool = False) -> dict:
        mode = canonical_shared_memory_mode(mode)
        line = "sharedmemory on " + mode
        if session:
            line += " session"
        value = self.command(line)
        if not isinstance(value, dict):
            raise CommandError(f"unexpected sharedmemory reply: {value!r}")
        return value

    def set_event_window(self, method: str, value: int | None = None) -> dict:
        """Close EventPackets after a time interval or an event count.

        ``method`` is ``TimeIntervalUs`` or ``EventCount``. ``value`` is
        microseconds or events. Omit ``value`` to keep the saved number.
        """
        if method not in ("EventCount", "TimeIntervalUs"):
            raise ValueError("method must be EventCount or TimeIntervalUs")
        line = "sharedmemory window " + method
        if value is not None:
            count = int(value)
            if count < 1:
                raise ValueError("value must be at least 1")
            line += f" {count}"
        reply = self.command(line)
        if not isinstance(reply, dict):
            raise CommandError(f"unexpected sharedmemory reply: {reply!r}")
        return reply

    def disable_shared_memory(self, session: bool = False) -> dict:
        line = "sharedmemory off session" if session else "sharedmemory off"
        value = self.command(line)
        if not isinstance(value, dict):
            raise CommandError(f"unexpected sharedmemory reply: {value!r}")
        return value

    def enable_aps_frames(self, session: bool = False) -> dict:
        line = "sharedmemory aps on session" if session else "sharedmemory aps on"
        value = self.command(line)
        if not isinstance(value, dict) or not value.get("aps"):
            raise CommandError(f"unexpected sharedmemory reply: {value!r}")
        return value

    def disable_aps_frames(self, session: bool = False) -> dict:
        line = "sharedmemory aps off session" if session else "sharedmemory aps off"
        value = self.command(line)
        if not isinstance(value, dict):
            raise CommandError(f"unexpected sharedmemory reply: {value!r}")
        return value


class ChipPort(RemotePort):
    """Chip socket. Bias names come from :meth:`commands`."""


@dataclass
class JaerRemote:
    """One jAER process: its viewer socket and optional chip socket."""

    host: str
    process_id: str = ""
    viewer_port: int = VIEWER_PORT_DEFAULT
    chip_port: int | None = CHIP_PORT_DEFAULT
    chip_class: str | None = None
    timeout: float = 2.0
    _process: subprocess.Popen | None = field(default=None, repr=False)
    _viewer: Viewer | None = field(default=None, repr=False)
    _chip: ChipPort | None = field(default=None, repr=False)
    _memory: dict | None = field(default=None, repr=False)
    _aps: dict | None = field(default=None, repr=False)
    _mmap_snapshot: dict | None = field(default=None, repr=False)
    _mmap_applied: dict | None = field(default=None, repr=False)
    _touched_dvs: bool = field(default=False, repr=False)
    _touched_aps: bool = field(default=False, repr=False)
    _session_ok: bool | None = field(default=None, repr=False)
    _last_probe: float = field(default=0.0, repr=False)
    _gone: bool = field(default=False, repr=False)
    _discovery_port: int = field(default=DISCOVERY_PORT, repr=False)

    def __post_init__(self) -> None:
        atexit.register(_close_remote, weakref.ref(self))

    def __enter__(self) -> JaerRemote:
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        self.close()

    @property
    def started_here(self) -> bool:
        """True when :func:`launch` started this process."""
        return self._process is not None

    @property
    def viewer(self) -> Viewer:
        if self._viewer is None:
            self._viewer = Viewer(self.host, self.viewer_port, self.timeout)
        return self._viewer

    @property
    def chip(self) -> ChipPort | None:
        if self.chip_port is None:
            return None
        if self._chip is None:
            self._chip = ChipPort(self.host, self.chip_port, self.timeout)
        return self._chip

    def enable_shared_memory(self, mode: str = "EventPackets") -> dict:
        session = self._session_shared_memory()
        self._snapshot_shared_memory()
        info = self.viewer.enable_shared_memory(mode, session=session)
        self._memory = info
        self._note_shared_memory(info, dvs=True)
        return info

    def disable_shared_memory(self) -> dict:
        session = self._session_shared_memory()
        self._snapshot_shared_memory()
        info = self.viewer.disable_shared_memory(session=session)
        self._memory = None
        self._aps = None
        self._note_shared_memory(info, dvs=True, aps=True)
        return info

    def events(self, timeout: float = 2.0):
        """Next EventPackets array with fields ``t``, ``x``, ``y``, ``p``.

        A timeout probes the viewer socket. If that process is gone, this
        session attaches to a new local jAER and enables mmap again.
        """
        try:
            return self._events_once(timeout)
        except TimeoutError:
            if not self._reconnect_if_gone():
                raise
            return self._events_once(timeout)

    def _events_once(self, timeout: float):
        info = self._memory
        if not _memory_mode_is(info, "EventPackets"):
            info = self.enable_shared_memory("EventPackets")
        return read_next(info["mmap"], int(info["tcp"]), timeout)

    def event_window(self, timeout: float = 0.3, first: str = "newest") -> EventWindow:
        """Next EventPackets packet this process has not already returned.

        ``timeout`` is seconds to wait for a slot this process has not already
        returned. The default is 0.3. Raises TimeoutError when nothing new
        arrives. The previous slot is not returned again. ``first`` is
        ``"newest"`` or ``"oldest"`` and applies only to the first call.

        ``events`` is the raw ``(t, x, y, p)`` packet. EventPackets is
        double-buffered, so a slow reader can miss a slot. ``events()`` still
        returns the array alone and does not track ``seq``.

        A timeout probes the viewer socket. If that process is gone, this
        session attaches to a new local jAER and enables mmap again.
        """
        try:
            return self._event_window_once(timeout, first)
        except TimeoutError:
            if self._reconnect_if_gone():
                return self._event_window_once(timeout, "newest")
            # Chip switch or a GUI mode change can replace the mmap and TCP port
            # while this process still holds the first sharedmemory reply.
            if timeout <= 0 or self._gone:
                raise
            info = self.enable_shared_memory("EventPackets")
            return read_next_events(info["mmap"], int(info["tcp"]), timeout, first=first)

    def _event_window_once(self, timeout: float, first: str) -> EventWindow:
        info = self._memory
        if not _memory_mode_is(info, "EventPackets"):
            info = self.enable_shared_memory("EventPackets")
        return read_next_events(info["mmap"], int(info["tcp"]), timeout, first=first)

    def event_frame(self, timeout: float = 0.3, first: str = "newest") -> EventFrame:
        """Next EventFrames histogram.

        ``timeout`` is seconds to wait for a slot this process has not already
        returned. The default is 0.3. Raises TimeoutError when nothing new
        arrives. The previous slot is not returned again. ``first`` is
        ``"newest"`` or ``"oldest"`` and applies only to the first call.

        ``image`` is uint8, shape ``(height, width)``. This is an event-count
        histogram, not the DAVIS camera picture. ``timestamp_start_us`` and
        ``timestamp_end_us`` are the first and last event times in that window.
        ``seq`` is the mmap publication number.

        A timeout probes the viewer socket. If that process is gone, this
        session attaches to a new local jAER and enables mmap again.
        """
        try:
            return self._event_frame_once(timeout, first)
        except TimeoutError:
            if not self._reconnect_if_gone():
                raise
            return self._event_frame_once(timeout, "newest")

    def _event_frame_once(self, timeout: float, first: str) -> EventFrame:
        info = self._memory
        if not _memory_mode_is(info, "EventFrames"):
            info = self.enable_shared_memory("EventFrames")
        return read_next_event_frame(info["mmap"], int(info["tcp"]), timeout, first=first)

    def enable_aps_frames(self) -> dict:
        session = self._session_shared_memory()
        self._snapshot_shared_memory()
        info = self.viewer.enable_aps_frames(session=session)
        self._aps = info
        self._note_shared_memory(info, dvs=True, aps=True)
        return info

    def disable_aps_frames(self) -> dict:
        session = self._session_shared_memory()
        self._snapshot_shared_memory()
        info = self.viewer.disable_aps_frames(session=session)
        self._aps = None
        self._note_shared_memory(info, aps=True)
        return info

    def aps_frame(self, timeout: float = 0.3, first: str = "newest") -> ApsFrame:
        """Next DAVIS grayscale frame.

        ``timeout`` is seconds to wait for a slot this process has not already
        returned. The default is 0.3. Raises TimeoutError when nothing new
        arrives. The previous slot is not returned again. ``first`` is
        ``"newest"`` or ``"oldest"`` and applies only to the first call.

        ``pixels`` is uint16, shape ``(height, width)``, as captured
        (jAER ``y=0`` is the bottom row). ``image`` is uint8, same shape,
        scaled from this frame's own min and max. ``timestamp_us`` is the
        frame end in microseconds. ``seq`` is the mmap publication number.
        The first call enables APS publishing and leaves ``events()`` /
        ``event_frame()`` on their own channels.

        A timeout probes the viewer socket. If that process is gone, this
        session attaches to a new local jAER and enables mmap again.
        """
        try:
            return self._aps_frame_once(timeout, first)
        except TimeoutError:
            if self._reconnect_if_gone():
                return self._aps_frame_once(timeout, "newest")
            if timeout <= 0 or self._gone:
                raise
            info = self.enable_aps_frames()
            return read_next_aps(info["mmap"], int(info["tcp"]), timeout, first=first)

    def _aps_frame_once(self, timeout: float, first: str) -> ApsFrame:
        info = self._aps
        if not info or not info.get("aps"):
            info = self.enable_aps_frames()
        return read_next_aps(info["mmap"], int(info["tcp"]), timeout, first=first)

    def close(self) -> None:
        """Restore mmap state this session changed, then close the control sockets.

        Does not quit jAER. A window that already had DNN output on keeps it.
        A publisher this session turned on goes back off, unless the GUI changed
        it or another TCP client is still connected.
        """
        self._restore_shared_memory()
        if self._viewer is not None:
            try:
                self._viewer.close()
            except OSError:
                pass
            self._viewer = None
        if self._chip is not None:
            try:
                self._chip.close()
            except OSError:
                pass
            self._chip = None

    def quit(self, timeout: float = 8.0) -> None:
        """Ask jAER to exit. If this object started the process, wait and then terminate it."""
        if not self.started_here:
            self._restore_shared_memory()
        try:
            self.viewer.quit()
        except (JaerTimeout, CommandError, OSError):
            pass
        proc = self._process
        self.close()
        if proc is None:
            return
        try:
            proc.wait(timeout)
        except subprocess.TimeoutExpired:
            proc.terminate()
            try:
                proc.wait(3)
            except subprocess.TimeoutExpired:
                proc.kill()

    def _session_shared_memory(self) -> bool:
        if self._session_ok is not None:
            return self._session_ok
        try:
            self.viewer.shared_memory_status()
            self._session_ok = True
        except (CommandError, JaerTimeout, OSError):
            self._session_ok = False
        return self._session_ok

    def _snapshot_shared_memory(self) -> None:
        if self._mmap_snapshot is not None or not self._session_shared_memory():
            return
        try:
            self._mmap_snapshot = self.viewer.shared_memory_status()
        except (CommandError, JaerTimeout, OSError):
            self._mmap_snapshot = None
            self._session_ok = False

    def _note_shared_memory(self, info: dict, dvs: bool = False, aps: bool = False) -> None:
        if not self._session_ok:
            return
        self._mmap_applied = {
            "enabled": bool(info.get("enabled")),
            "mode": info.get("mode"),
            "aps": bool(info.get("aps")),
        }
        if dvs:
            self._touched_dvs = True
        if aps:
            self._touched_aps = True

    def _restore_shared_memory(self) -> None:
        snap = self._mmap_snapshot
        applied = self._mmap_applied
        if self._gone or not self._session_ok or not snap or not applied:
            return
        try:
            current = self.viewer.shared_memory_status()
        except (JaerTimeout, CommandError, OSError):
            return
        dvs_ours = self._touched_dvs and _same_dvs_state(current, applied)
        aps_ours = self._touched_aps and bool(current.get("aps")) == bool(applied.get("aps"))
        try:
            if dvs_ours:
                if snap.get("enabled"):
                    want_mode = canonical_shared_memory_mode(str(snap.get("mode") or "EventFrames"))
                    if (not current.get("enabled")) or not _memory_mode_is(current, want_mode):
                        self.viewer.enable_shared_memory(want_mode, session=True)
                        current = self.viewer.shared_memory_status()
                elif int(current.get("clients") or 0) == 0:
                    self.viewer.disable_shared_memory(session=True)
                    current = self.viewer.shared_memory_status()
            if snap.get("enabled") or not dvs_ours:
                want_aps = bool(snap.get("aps")) and bool(snap.get("enabled"))
                if (aps_ours or dvs_ours) and bool(current.get("aps")) != want_aps:
                    if want_aps:
                        self.viewer.enable_aps_frames(session=True)
                    elif int(current.get("apsClients") or 0) == 0:
                        self.viewer.disable_aps_frames(session=True)
        except (JaerTimeout, CommandError, OSError, ValueError):
            return
        self._memory = None
        self._aps = None
        self._mmap_snapshot = None
        self._mmap_applied = None
        self._touched_dvs = False
        self._touched_aps = False

    def _reconnect_if_gone(self) -> bool:
        """True when this object now points at a new local jAER.

        About once a second, ask the current viewer for ``sharedmemory status``.
        A paused jAER still answers. A dead process times out. Then look for a
        local viewer. A new process id replaces this session. The old mmap
        snapshot is dropped, because it belonged to the process that exited.
        """
        now = time.monotonic()
        if now - self._last_probe < _PROBE_INTERVAL_S:
            return False
        self._last_probe = now
        if self._status_answers():
            self._gone = False
            return False
        self._gone = True
        found = self._local_replacement()
        if found is None or (found.process_id and found.process_id == self.process_id):
            return False
        self._adopt(found)
        return True

    def _status_answers(self) -> bool:
        viewer = self.viewer
        previous = viewer.timeout
        viewer.timeout = _PROBE_TIMEOUT_S
        try:
            viewer.shared_memory_status()
            return True
        except JaerTimeout:
            return False
        except (CommandError, OSError):
            return True
        finally:
            viewer.timeout = previous

    def _local_replacement(self) -> JaerRemote | None:
        found = [
            item
            for item in discover(_REDISCOVER_TIMEOUT_S, port=self._discovery_port)
            if _is_local(item.host) and item.viewer_port
        ]
        return found[0] if found else None

    def _adopt(self, found: JaerRemote) -> None:
        old_mmap = None if self._memory is None else self._memory.get("mmap")
        old_aps = None if self._aps is None else self._aps.get("mmap")
        forget_delivered(old_mmap, old_aps)
        if self._viewer is not None:
            try:
                self._viewer.close()
            except OSError:
                pass
            self._viewer = None
        if self._chip is not None:
            try:
                self._chip.close()
            except OSError:
                pass
            self._chip = None
        self.host = found.host
        self.process_id = found.process_id
        self.viewer_port = found.viewer_port
        self.chip_port = found.chip_port
        self.chip_class = found.chip_class
        self._process = None
        self._memory = None
        self._aps = None
        self._mmap_snapshot = None
        self._mmap_applied = None
        self._touched_dvs = False
        self._touched_aps = False
        self._session_ok = None
        self._gone = False


def discover(timeout: float = 0.6, port: int = DISCOVERY_PORT) -> list[JaerRemote]:
    """Find jAER control ports on this machine and the local LAN.

    Sends ``jaer-discover`` to ``127.0.0.1`` and to the broadcast address.
    """
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    _ignore_udp_reset(sock)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    try:
        sock.bind(("", 0))
        for addr in (("127.0.0.1", port), ("255.255.255.255", port)):
            try:
                sock.sendto(DISCOVERY_PROBE, addr)
            except OSError:
                continue
        by_id: dict[str, tuple[str, dict]] = {}
        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                break
            sock.settimeout(remaining)
            try:
                packet, addr = sock.recvfrom(65535)
            except TimeoutError:
                break
            except ConnectionResetError:
                # Windows reports ICMP port-unreachable when nothing is listening.
                continue
            parsed = parse_discovery(packet.decode("utf-8", errors="replace"))
            if parsed is None:
                continue
            host = addr[0]
            previous = by_id.get(parsed["id"])
            if previous is None or _prefer_host(host, previous[0]):
                by_id[parsed["id"]] = (host, parsed)
    finally:
        sock.close()
    found: list[JaerRemote] = []
    for host, parsed in by_id.values():
        viewers = parsed["viewers"]
        chip = parsed["chip"]
        found.append(
            JaerRemote(
                host=host,
                process_id=parsed["id"],
                viewer_port=viewers[0] if viewers else VIEWER_PORT_DEFAULT,
                chip_port=None if chip is None else chip[0],
                chip_class=None if chip is None else chip[1],
            )
        )
    return found


def parse_discovery(text: str) -> dict | None:
    """Parse one discovery reply. None when the text is not a reply."""
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    if not lines or not lines[0].startswith("jaer "):
        return None
    header = lines[0].split()
    if len(header) < 3 or header[1] != "1":
        return None
    viewers: list[int] = []
    chip: tuple[int, str] | None = None
    for line in lines[1:]:
        parts = line.split()
        if len(parts) >= 2 and parts[0] == "viewer":
            viewers.append(int(parts[1]))
        elif len(parts) >= 2 and parts[0] == "chip":
            chip = (int(parts[1]), parts[2] if len(parts) > 2 else "")
    return {"id": header[2], "viewers": viewers, "chip": chip}


def _local_viewers(timeout: float) -> list[JaerRemote]:
    return [item for item in discover(timeout) if _is_local(item.host) and item.viewer_port]


def attach(timeout: float = 0.6) -> JaerRemote:
    """Attach to a jAER that is already running on this machine.

    Does not start a process. The open window has to be answering discovery
    (remote control on when that window started). Raises :class:`JaerTimeout`
    when nothing local answers.
    """
    found = _local_viewers(timeout)
    if not found:
        raise JaerTimeout(
            "No jAER on this machine answered discovery. "
            "Remote control has to be on when that window starts. "
            "A preference change applies the next time the window starts. "
            + _TIMEOUT_HINT
        )
    return found[0]


def launch(executable: str | None = None, timeout: float = 60.0) -> JaerRemote:
    """Start jAER if it is not already running locally, and wait until discovery answers.

    An already-running local viewer is returned as-is. That session did not
    start the process, so :meth:`JaerRemote.quit` only sends ``quit`` when you
    call it; ``started_here`` is false.

    ``executable`` is the installed launcher (``jaer.exe``, ``jaer``, or ``jaer.app``),
    not the installer. Otherwise the search is ``JAER_HOME``, then the install4j
    folder, then ``jaer`` on ``PATH`` only when that file sits next to ``dist/jAER.jar``.
    The launcher is often not on ``PATH``. The process is started with
    ``-Djaer.remoteControl=true``. Missing or too-old installs raise before a process starts.
    """
    already = _local_viewers(0.6)
    if already:
        return already[0]
    proc = _spawn(executable)
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if proc.poll() is not None:
            found = _local_viewers(1.0)
            if found:
                return found[0]
            raise CommandError(
                f"jAER exited with code {proc.returncode} before remote control answered. "
                "An open jAER window did not answer discovery. The installed launcher "
                "is single-instance and will not turn remote control on in that window. "
                "Turn on UDP remote control, then start that window again."
            )
        found = _local_viewers(0.6)
        if found:
            found[0]._process = proc
            return found[0]
    proc.terminate()
    raise JaerTimeout(_TIMEOUT_HINT)


def _spawn(executable: str | None) -> subprocess.Popen:
    launcher = resolve_launcher(executable)
    _require_jaer_build(launcher)
    return subprocess.Popen([str(launcher), "-Djaer.remoteControl=true"])


def resolve_launcher(executable: str | None = None) -> Path:
    """Installed jAER launcher. Raises ``FileNotFoundError`` when it is absent."""
    if executable:
        return _launcher_from_user_path(Path(executable))
    home = os.environ.get("JAER_HOME")
    if home:
        return _launcher_from_user_path(Path(home))
    for root in _default_install_roots():
        found = _launcher_in(root)
        if found is not None:
            return found
    on_path = _path_launcher()
    if on_path is not None:
        return on_path
    raise FileNotFoundError(_MISSING_LAUNCHER)


def _launcher_from_user_path(path: Path) -> Path:
    if not path.exists():
        raise FileNotFoundError(f"jAER launcher not found: {path}")
    if path.is_file():
        if _looks_like_installer(path):
            raise CommandError(
                f"{path} is an installer, not the jAER launcher. "
                "Pass jaer.exe, jaer, or the folder that contains the launcher."
            )
        return path
    found = _launcher_in(path)
    if found is None:
        raise FileNotFoundError(
            f"No jaer launcher in {path}. Expected jaer.exe, jaer, or jaer.app."
        )
    return found


def _launcher_in(root: Path) -> Path | None:
    if not root.is_dir():
        return None
    if root.suffix == ".app":
        mac = root / "Contents" / "MacOS" / "jaer"
        if mac.is_file():
            return mac
    for name in ("jaer.exe", "jaer"):
        candidate = root / name
        if candidate.is_file() and not _looks_like_installer(candidate):
            return candidate
    mac = root / "jaer.app" / "Contents" / "MacOS" / "jaer"
    if mac.is_file():
        return mac
    return None


def _looks_like_installer(path: Path) -> bool:
    name = path.name.lower()
    if "uninstall" in name:
        return True
    return name.startswith(("jaer_windows", "jaer_unix", "jaer_macos", "jaer_linux"))


def _default_install_roots() -> list[Path]:
    roots: list[Path] = []
    if sys.platform == "win32":
        roots.extend(_windows_registry_dirs())
        for env in ("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA"):
            base = os.environ.get(env)
            if base:
                roots.append(Path(base) / "jAER")
    elif sys.platform == "darwin":
        roots.extend(
            [
                Path("/Applications/jAER"),
                Path.home() / "Applications" / "jAER",
                Path("/Applications/jAER.app"),
                Path.home() / "jAER",
            ]
        )
    else:
        roots.extend(
            [
                Path("/opt/jAER"),
                Path.home() / "jAER",
                Path("/usr/local/jAER"),
            ]
        )
    return roots


def _windows_registry_dirs() -> list[Path]:
    try:
        import winreg
    except ImportError:
        return []
    found: list[Path] = []
    value = "instdir" + _INSTALL4J_APP_ID
    subkeys = (
        r"SOFTWARE\ej-technologies\install4j\installations",
        r"SOFTWARE\WOW6432Node\ej-technologies\install4j\installations",
    )
    for hive in (winreg.HKEY_LOCAL_MACHINE, winreg.HKEY_CURRENT_USER):
        for sub in subkeys:
            try:
                with winreg.OpenKey(hive, sub) as key:
                    raw, _typ = winreg.QueryValueEx(key, value)
            except OSError:
                continue
            if raw:
                found.append(Path(str(raw)))
    return found


def _path_launcher() -> Path | None:
    """A ``jaer`` on PATH only when it belongs to an install that has ``dist/jAER.jar``."""
    for name in ("jaer", "jaer.exe"):
        found = shutil.which(name)
        if not found:
            continue
        path = Path(found)
        if _looks_like_installer(path):
            continue
        if _jar_for_launcher(path) is not None:
            return path
    return None


def _jar_for_launcher(launcher: Path) -> Path | None:
    cur = launcher.parent
    if cur.name == "MacOS":
        cur = cur.parent.parent
    for _ in range(5):
        for rel in (
            "dist/jAER.jar",
            "jaer/dist/jAER.jar",
            "Contents/Resources/app/dist/jAER.jar",
        ):
            candidate = cur / rel
            if candidate.is_file():
                return candidate
        if cur.parent == cur:
            break
        cur = cur.parent
    return None


def _require_jaer_build(launcher: Path) -> None:
    """Abort when the installed jar is missing, older than 3.8.3, or has no discovery class."""
    jar = _jar_for_launcher(launcher)
    if jar is None:
        raise CommandError(
            f"No dist/jAER.jar next to the jAER launcher {launcher}. "
            "pyjaer starts that installed launcher, not ant and not the installer."
        )
    with zipfile.ZipFile(jar) as archive:
        try:
            raw = archive.read("BUILDVERSION.txt").decode("utf-8", errors="replace")
        except KeyError:
            raw = ""
        try:
            archive.getinfo(_DISCOVERY_CLASS)
            has_discovery = True
        except KeyError:
            has_discovery = False
    version = raw.splitlines()[0].strip() if raw.strip() else ""
    parsed = _parse_version(version)
    if parsed is None or parsed < _MIN_JAER_VERSION or not has_discovery:
        shown = version or "unknown"
        raise CommandError(
            f"Installed jAER {shown} at {launcher} cannot be used by pyjaer ({jar}). "
            "Need version 3.8.3 or newer and remote-control discovery in that jar. "
            "A stock 3.8.3 installer does not have that code yet. Close jAER and, "
            "from this checkout, run ant replace-installed-jar. That copies "
            "dist/jAER.jar onto the install. It does not run the installer."
        )


def _parse_version(text: str) -> tuple[int, ...] | None:
    parts: list[int] = []
    for piece in text.split("."):
        digits = ""
        for ch in piece:
            if ch.isdigit():
                digits += ch
            else:
                break
        if not digits:
            break
        parts.append(int(digits))
    return tuple(parts) if parts else None


def _ignore_udp_reset(sock: socket.socket) -> None:
    """Stop Windows from turning a closed UDP port into ConnectionResetError.

    A probe to 8994 with jAER not running makes ``recvfrom`` raise WinError 10054.
    ``SIO_UDP_CONNRESET`` tells Winsock to ignore that ICMP message so the call
    waits out its timeout instead.
    """
    flag = getattr(socket, "SIO_UDP_CONNRESET", None)
    if flag is None:
        return
    try:
        sock.ioctl(flag, False)
    except OSError:
        pass


def _local_addrs() -> set[str]:
    addrs = {"127.0.0.1", "::1", "localhost"}
    try:
        infos = socket.getaddrinfo(socket.gethostname(), None)
    except OSError:
        infos = []
    for info in infos:
        addrs.add(info[4][0])
    try:
        probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            probe.connect(("8.8.8.8", 80))
            addrs.add(probe.getsockname()[0])
        finally:
            probe.close()
    except OSError:
        pass
    return addrs


def _is_local(host: str) -> bool:
    return host in _local_addrs()


def _prefer_host(candidate: str, current: str) -> bool:
    """Prefer a loopback address when the same process answers twice."""
    return candidate.startswith("127.") and not current.startswith("127.")


def _strip_prompt(text: str) -> str:
    if text.endswith("\n> "):
        return text[: -3]
    if text.endswith("> "):
        return text[: -2]
    return text


# Re-exported so callers can build a path without importing shared_memory.
__all__ = [
    "CHIP_PORT_DEFAULT",
    "CommandError",
    "CommandSpec",
    "JaerRemote",
    "JaerTimeout",
    "VIEWER_PORT_DEFAULT",
    "Viewer",
    "attach",
    "discover",
    "launch",
    "default_mmap_path",
]
