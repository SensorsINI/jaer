/*
 * AEInputStreamInterface.java
 *
 * Created on February 3, 2006, 4:39 AM
 *
 * To change this template, choose Tools | Template Manager
 * and open the template in the editor.
 */
package net.sf.jaer.eventio;

import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.io.File;
import java.io.IOException;
import java.time.ZoneId;

import net.sf.jaer.aemonitor.AEPacketRaw;

/**
 * The capabilities of the AEFileInputStream. Used in players that use these
 * input streams. This interface can rewind, go forwards as well as backwards,
 * etc, as when reading from a file.
 *
 * @author tobi
 */
public interface AEFileInputStreamInterface extends InputDataFileInterface {

    /**
     * Reads a raw event packet of n events
     *
     * @param n the number of events to read
     * @throws IOException if there is a problem, e.g. end of file
     */
    AEPacketRaw readPacketByNumber(int n) throws IOException;

    /**
     * returns an AEPacketRaw at least dt long up to the max size of the buffer
     * or until end-of-file. Events are read as long as the timestamp until (and
     * including) the event whose timestamp is greater (for dt>0) than
     * startTimestamp+dt, where startTimestamp is the last timestamp from the
     * previous call.
     *
     * @param dt the timestamp different in units of the timestamp (usually us)
     * @return the packet, always at least one event even if there is no event
     * in the interval dt.
     * @throws IOException if there is any problem
     */
    AEPacketRaw readPacketByTime(int dt) throws IOException;

//    /** Reads a packet up to and including {@code time} as its timestamp
//     *@param time in timestamp units
//     *@param forwards true to read forwards, false to read backwards
//     */
//    public AEPacketRaw readPacketToTime(int time, boolean forwards) throws IOException;
    /**
     * Checking for wrapped time exceptions can be disabled for reasons of speed
     * or corrupted data files.
     *
     * @return true if exceptions are checked (default)
     */
    public boolean isNonMonotonicTimeExceptionsChecked();

    /**
     * Sets whether the input stream is checked for timestamp nonmonotonicity.
     *
     * @param yes true to check (default).
     */
    public void setNonMonotonicTimeExceptionsChecked(boolean yes); // TODO should be a general property of any AE input stream, not just files. e.g. network too.

    /**
     * When the file is opened, the filename is parsed to try to extract the
     * date and time the file was created from the filename.
     *
     * @return the time logging was started in ms since 1970
     */
    public long getAbsoluteStartingTimeMs();

    /**
     * Returns the time zone ZoneID of this file
     */
    public ZoneId getZoneId();

    /**
     * @return the duration of the file in us.
     * <p>
     * Assumes data file is timestamped in us. This method fails to provide a
     * sensible value if the timestamp wraps. Values that do not fit in a signed
     * 32-bit microsecond count (~35.8 min) are saturated; use
     * {@link #getDurationUsLong()} for the full span.
     */
    int getDurationUs();

    /**
     * Duration in microseconds. AEDAT-4 packet times are 64-bit, so a recording
     * longer than 2<sup>31</sup> µs (~35.8 min) does not fit in {@link #getDurationUs()}.
     */
    default long getDurationUsLong() {
        return getDurationUs();
    }

    /**
     * returns the first timestamp in the stream
     *
     * @return the timestamp
     */
    int getFirstTimestamp();

    /**
     * AEFileInputStream has PropertyChangeSupport. This support fires events on
     * certain events such as "rewind".
     */
    PropertyChangeSupport getSupport();

    /**
     * Adds a listener for property changes
     *
     * @param listener the listener
     */
    public void addPropertyChangeListener(PropertyChangeListener listener);

    /**
     * Removes a listener
     *
     * @param listener the listener
     */
    public void removePropertyChangeListener(PropertyChangeListener listener);

    /**
     * Returns the File that is being read, or null if the instance is
     * constructed from a FileInputStream
     */
    File getFile();

    /**
     * returns the last timestamp in the stream
     *
     * @return last timestamp in file
     */
    int getLastTimestamp();

    /**
     * @return returns the most recent timestamp
     */
    int getMostRecentTimestamp();

    public void setFile(File file);

    /**
     * * Returns the bitmask that is OR'ed with raw addresses; if result is
     * nonzero then a new timestamp offset is memorized and subtracted from
     *
     * @return the timestampResetBitmask
     */
    int getTimestampResetBitmask();

    /**
     * Sets the bitmask that is OR'ed with raw addresses; if result is nonzero
     * then a new timestamp offset is memorized and subtracted from all
     * subsequent timestamps.
     *
     * @param timestampResetBitmask the timestampResetBitmask to set
     */
    public void setTimestampResetBitmask(int timestampResetBitmask);

    /**
     * Closes the stream
     */
    public void close() throws IOException;

    /**
     * @return the present value of the startTimestamp for reading data
     */
    public int getCurrentStartTimestamp();

    /**
     * @param currentStartTimestamp the present value of the startTimestamp for
     * reading data
     */
    public void setCurrentStartTimestamp(int currentStartTimestamp);

    /**
     * Seek to the event (or packet) nearest {@code timestampUs} without a linear
     * scan of the file. Default maps the time linearly onto {@link #size()}
     * using first/last timestamps. AEDAT-4 overrides this with a packet-table
     * binary search (no decompress).
     */
    default void setPositionFromTimestamp(int timestampUs) {
        int first = getFirstTimestamp();
        int last = getLastTimestamp();
        long dur = (last & 0xffffffffL) - (first & 0xffffffffL);
        if (dur <= 0) {
            setCurrentStartTimestamp(timestampUs);
            return;
        }
        double frac = ((timestampUs & 0xffffffffL) - (first & 0xffffffffL)) / (double) dur;
        if (frac < 0) {
            frac = 0;
        } else if (frac > 1) {
            frac = 1;
        }
        setFractionalPosition((float) frac);
    }

    /**
     * True when the AEPlayer slider should map 0–1 to recording time rather than
     * event count. Default false (AEDAT-2 and other formats).
     */
    default boolean usesTimeMappedSlider() {
        return false;
    }

    /**
     * Fractional playback-slider position. Default is {@link #getFractionalPosition()}
     * (event count). Indexed AEDAT-4 uses elapsed time.
     */
    default float getPlaybackSliderFraction() {
        return getFractionalPosition();
    }

    /**
     * Seek from a playback-slider fraction. Default is {@link #setFractionalPosition(float)}.
     */
    default void setPlaybackSliderFraction(float frac) {
        setFractionalPosition(frac);
    }

    /**
     * Map an event-index mark onto the playback slider.
     */
    default int eventPositionToSliderValue(long eventPos, int sliderMax) {
        long n = size();
        if (n <= 0 || sliderMax <= 0) {
            return 0;
        }
        return Math.round((float) eventPos / n * sliderMax);
    }

    /**
     * Log-relative event rate vs time, bins in 0–1, or {@code null} if unavailable.
     * Packet-table estimate; not a decompressed rate trace.
     */
    default float[] getLogRelativeEventRateByTime() {
        return null;
    }

    /**
     * Seek time for a coarse sparkline rise, using the packet table when this
     * stream has one. {@code coarseLandingUs} is the start of the bin before
     * {@code riseBin}. The default keeps that bin edge.
     */
    default long refineActivityLanding(int riseBin, float threshold, long coarseLandingUs) {
        return refineActivityLanding(riseBin, threshold, coarseLandingUs, 100_000L);
    }

    /**
     * Same as {@link #refineActivityLanding(int, float, long)} with the lead
     * subtracted from a packet onset. {@code leadUs} is 100 ms for ConstantCount
     * and AreaEventCount, and about 10 CountDuration slices otherwise.
     */
    default long refineActivityLanding(int riseBin, float threshold, long coarseLandingUs, long leadUs) {
        return coarseLandingUs;
    }

    /**
     * Night flag for each bin of {@link #getLogRelativeEventRateByTime()}, in the
     * recording time zone. Null when that sparkline is absent or the file is
     * 12 hours or shorter. Daytime is local 06:00–18:00.
     */
    default boolean[] getEventRateBinNight() {
        return null;
    }

    /**
     * Approx timestamp at the current read position, unwrapped µs from file time base.
     * Values past ~71.6 min (2<sup>32</sup> µs) do not fit in {@link #getMostRecentTimestamp()}.
     */
    default long getPositionTimestampUs() {
        return getMostRecentTimestamp() & 0xffffffffL;
    }

    /**
     * First timestamp in unwrapped µs. Default is the unsigned 32-bit
     * {@link #getFirstTimestamp()}; AEDAT-4 returns the full packet-table time.
     */
    default long getFirstTimestampUs() {
        return getFirstTimestamp() & 0xffffffffL;
    }

    /**
     * Last timestamp in unwrapped µs. Default is the unsigned 32-bit
     * {@link #getLastTimestamp()}; AEDAT-4 returns the full packet-table end.
     * A recording longer than ~71.6 min does not fit in the int timestamp.
     */
    default long getLastTimestampUs() {
        return getLastTimestamp() & 0xffffffffL;
    }

    /**
     * Seek using unwrapped µs. Default narrows to {@link #setPositionFromTimestamp(int)}.
     */
    default void setPositionFromTimestampUs(long timestampUs) {
        setPositionFromTimestamp((int) timestampUs);
    }

    /**
     * Ask an in-flight {@code readPacketByTime} to return so a seek can take
     * the stream. Does not {@link Thread#interrupt() interrupt} the reader, so
     * the file channel stays open. Default is a no-op.
     */
    default void abandonCurrentRead() {
    }

    /** Adds or removes a marker at current position() of AEFileInputStream.
     * 
     * @return true if marker added, false if one is removed.
     */
    public boolean toggleMarker();

    /**
     * Adds or removes a marker at {@code eventPos} without moving the playhead.
     * Default toggles at the current position (formats that only support that).
     */
    default boolean toggleMarkerAt(long eventPos) {
        return toggleMarker();
    }

    /**
     * Unwrapped µs at {@code eventIndex} without moving the cursor.
     * {@code -1} when this format cannot answer without a seek.
     */
    default long timestampUsAt(long eventIndex) {
        return -1L;
    }

    /**
     * Set IN at the event nearest {@code timestampUs} without moving the cursor.
     * Default seeks, marks, and restores the cursor.
     */
    default long markInAtTimestampUs(long timestampUs) {
        long saved = position();
        try {
            setPositionFromTimestampUs(timestampUs);
            return setMarkIn();
        } finally {
            position(saved);
        }
    }

    /** Set OUT at the event nearest {@code timestampUs} without moving the cursor. */
    default long markOutAtTimestampUs(long timestampUs) {
        long saved = position();
        try {
            setPositionFromTimestampUs(timestampUs);
            return setMarkOut();
        } finally {
            position(saved);
        }
    }

    /**
     * Add a playback marker at the event nearest {@code timestampUs} and remember
     * it as an automatic flight marker. An existing marker at that event is left
     * alone, including a manual one. Does not change IN or OUT.
     *
     * @return the event index, or {@code -1} when no marker was added
     */
    default long addFlightMarkerAtTimestampUs(long timestampUs) {
        return -1L;
    }

    /**
     * Same as {@link #addFlightMarkerAtTimestampUs(long)}, and also leave existing
     * markers in place when one is already within {@code nearbyWindowUs} of the
     * event nearest {@code timestampUs}.
     *
     * @param nearbyWindowUs microseconds. Zero checks only the exact event
     * @return the event index, or {@code -1} when no marker was added
     */
    default long addFlightMarkerAtTimestampUs(long timestampUs, long nearbyWindowUs) {
        return addFlightMarkerAtTimestampUs(timestampUs);
    }

    /**
     * Remove the playback marker at {@code eventPos}. IN and OUT stay.
     *
     * @return true when a marker was removed
     */
    default boolean removeMarkerAt(long eventPos) {
        return false;
    }

    /**
     * Remove automatic flight markers. Manual markers and IN/OUT stay.
     *
     * @return how many markers were removed
     */
    default int clearFlightMarkers() {
        return 0;
    }

    /**
     * Remove jump markers (manual and automatic). IN and OUT stay.
     *
     * @return how many markers were removed
     */
    default int clearJumpMarkers() {
        return 0;
    }

    /** Add or remove a marker at the event nearest {@code timestampUs} without moving the cursor. */
    default boolean toggleMarkerAtTimestampUs(long timestampUs) {
        long saved = position();
        try {
            setPositionFromTimestampUs(timestampUs);
            return toggleMarker();
        } finally {
            position(saved);
        }
    }

    public boolean jumpToNextMarker();

    public boolean jumpToPrevMarker();

    /**
     * Human-readable summary of this recording (counts, duration, size, etc.).
     * Empty when the format does not provide one (base default).
     *
     * @return description of the file, or {@code ""} if not available
     */
    default String getFileInfo() {
        return "";
    }

    /**
     * Loads cached IN/OUT/other marks for this file from
     * {@link net.sf.jaer.util.JaerTmpdir#markers()} (if any) and applies them to
     * the stream and player slider. Default: no-op.
     */
    default void marksInitialize() {
    }

}
