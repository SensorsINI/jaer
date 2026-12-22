"""Read jAER and DV recordings from disk.

``open_aedat4`` walks an ``.aedat4`` file, including jAER LBEV lossy event
bins that DV readers reject. Live camera reads stay on ``JaerRemote``.
"""

from pyjaer.reader.aedat4 import (
    Aedat4Error,
    Aedat4File,
    IMU_OUT,
    Packet,
    RecordingFrame,
    StreamInfo,
    expand_lbev,
    open_aedat4,
    read_events,
    read_frames,
    read_imu,
)

__all__ = [
    "Aedat4Error",
    "Aedat4File",
    "IMU_OUT",
    "Packet",
    "RecordingFrame",
    "StreamInfo",
    "expand_lbev",
    "open_aedat4",
    "read_events",
    "read_frames",
    "read_imu",
]
