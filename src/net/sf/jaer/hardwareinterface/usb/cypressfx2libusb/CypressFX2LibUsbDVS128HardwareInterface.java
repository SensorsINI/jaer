/*
 * CypressFX2Biasgen.java
 *
 * Created on December 1, 2005, 2:00 PM
 *
 * To change this template, choose Tools | Options and locate the template under
 * the Source Creation and Management node. Right-click the template and choose
 * Open. You can then make changes to the template in the Source Editor.
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx2libusb;

import net.sf.jaer.hardwareinterface.usb.cypressfx2.CypressFX2DVS128HardwareInterfaceInterface;
import java.nio.ByteBuffer;
import java.util.prefs.Preferences;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.hardwareinterface.DeviceTimestampDrift;

import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PacketBundlePool;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.UsbPolarityBundleBuilder;
import net.sf.jaer.hardwareinterface.usb.cypressfx2.HasLEDControl;
import net.sf.jaer.hardwareinterface.usb.cypressfx2.HasResettablePixelArray;
import net.sf.jaer.hardwareinterface.usb.cypressfx2.HasSyncEventOutput;

import org.usb4java.Device;

/**
 * The LibUsb hardware interface for the DVS128 (second Tmpdiff128 board, with
 * CPLD) retina boards. Optionally demuxes polarity (+ sync specials) into a
 * typed {@link PacketBundle} on the USB thread.
 *
 * @author tobi/rapha
 * @see LibUsbHardwareInterfaceFactory
 */
public class CypressFX2LibUsbDVS128HardwareInterface extends CypressFX2Biasgen implements CypressFX2DVS128HardwareInterfaceInterface {

    protected static Preferences prefs = JaerConstants.PREFS_ROOT_HARDWARE;
    /** Pref kill-switch for USB→PacketBundle polarity demux. */
    public static final String PREF_USB_TYPED_DEMUX = "CypressFX2DVS128.usbTypedDemux";
    /**
     * Host bulk-IN size. A continuous DVS128 stream fills a large FIFO before
     * the firmware sends a short packet, so the view updates once per buffer.
     */
    public static final int DEFAULT_FIFO_BYTES = 4096;
    /** Queued bulk-IN buffers. 8 × 4096 is 32 KB, enough to cover a short pause. */
    public static final int DEFAULT_NUM_BUFFERS = 8;
    /** Events kept for one display frame. */
    public static final int DEFAULT_RENDER_EVENTS = 100_000;
    public static final String PREF_FIFO_BYTES = "CypressFX2DVS128.AEReader.fifoSize";
    public static final String PREF_NUM_BUFFERS = "CypressFX2DVS128.AEReader.numBuffers";
    public static final String PREF_RENDER_EVENTS = "CypressFX2DVS128.aeBufferSize";
    private boolean syncEventEnabled = true; // firmware rev 11+ needs master; do not load a shared pref (FlyEye slave mode used to persist false for every DVS128)

    /**
     * Vendor request for setting LED
     */
    public final byte VENDOR_REQUEST_LED = (byte) 0xCD;
    private LEDState ledState = LEDState.UNKNOWN; // efferent copy, since we can't read it

    private final PacketBundlePool packetBundlePool = new PacketBundlePool();
    private PacketBundle lastPacketBundle = new PacketBundle();
    private volatile boolean usbTypedDemuxActive = prefs.getBoolean(PREF_USB_TYPED_DEMUX, true);
    private final UsbPolarityBundleBuilder polarityBuilder = new UsbPolarityBundleBuilder();

    /**
     * Creates a new instance of CypressFX2Biasgen
     */
    protected CypressFX2LibUsbDVS128HardwareInterface(final Device device) {
        super(device);
        CypressFX2.log.fine("DVS128 libusb USB typed demux=" + usbTypedDemuxActive + " (pref " + PREF_USB_TYPED_DEMUX + ")");
        CypressFX2.log.info(String.format(
                "DVS128 USB buffers fifo=%d bytes × %d, render events=%,d",
                aeReaderFifoBytes(), aeReaderBufferCount(), getAEBufferSize()));
    }

    @Override
    protected String fifoSizePreferenceKey() {
        return PREF_FIFO_BYTES;
    }

    @Override
    protected String numBuffersPreferenceKey() {
        return PREF_NUM_BUFFERS;
    }

    @Override
    protected String aeBufferSizePreferenceKey() {
        return PREF_RENDER_EVENTS;
    }

    @Override
    protected int defaultFifoSizeBytes() {
        return DEFAULT_FIFO_BYTES;
    }

    @Override
    protected int defaultNumBuffers() {
        return DEFAULT_NUM_BUFFERS;
    }

    @Override
    protected int defaultAeBufferSize() {
        return DEFAULT_RENDER_EVENTS;
    }

    @Override
    public AEPacketRaw acquireAvailableEventsFromDriver() throws HardwareInterfaceException {
        if (!isOpen()) {
            open();
        }
        if (!inEndpointEnabled) {
            setEventAcquisitionEnabled(true);
        }
        final AEPacketRaw lastEventsAcquired;
        synchronized (aePacketRawPool) {
            aePacketRawPool.swap();
            packetBundlePool.swap();
            lastEventsAcquired = aePacketRawPool.readBuffer();
            lastPacketBundle = packetBundlePool.readBuffer();
            eventCounter = 0;
        }
        this.lastEventsAcquired = lastEventsAcquired;
        computeEstimatedEventRate(lastEventsAcquired);
        if (lastEventsAcquired.getNumEvents() != 0) {
            support.firePropertyChange(CypressFX2.PROPERTY_CHANGE_NEW_EVENTS, null, lastEventsAcquired);
        }
        return lastEventsAcquired;
    }

    @Override
    public PacketBundle acquireAvailablePacketBundle() throws HardwareInterfaceException {
        if (!usbTypedDemuxActive) {
            return null;
        }
        acquireAvailableEventsFromDriver();
        return lastPacketBundle;
    }

    /**
     * Overrides open() to also set sync event mode.
     */
    @Override
    public synchronized void open() throws HardwareInterfaceException {
        super.open();
        setSyncEventEnabled(syncEventEnabled);
    }

    /**
     * Starts reader buffer pool thread and enables in endpoints for AEs. This
     * method is overridden to construct our own reader with its translateEvents
     * method
     */
    @Override
    public void setAEBufferSize(final int size) {
        super.setAEBufferSize(size);
        polarityBuilder.ensureCapacity(getAEBufferSize());
    }

    @Override
    public void startAEReader() throws HardwareInterfaceException { // raphael: changed from private to protected,
        // because i need to access this method
        setAeReader(new RetinaAEReader(this));
        allocateAEBuffers();
        // EventPacket starts at 64k and doubles on the USB callback. A busy
        // scene that fills the render buffer allocates the rest there and
        // stalls the URB resubmit. Size both slots before acquisition.
        polarityBuilder.ensureCapacity(getAEBufferSize());
        getAeReader().startThread();
        HardwareInterfaceException.clearException();
    }

    /**
     * After a host timestamp reset, in-flight USB URBs still contain wrap codes
     * from the previous wrapAdd. Applying those after wrapAdd is zeroed makes
     * timestamps jump by 16 ms forever. Drop wrap and polarity until this
     * deadline (or the firmware reset event, whichever is later).
     */
    private static final long DROP_USB_AFTER_TIMESTAMP_RESET_NS = 100_000_000L;
    private volatile long dropUsbEventsUntilNanos;
    private volatile boolean awaitHardwareResetEvent;

    @Override
    synchronized public void resetTimestamps() {
        CypressFX2.log
                .info(this
                        + ".resetTimestamps(): zeroing timestamps by sending vendor request to hardware which should return timestamp-reset event and reset wrap counter");

        try {
            this.sendVendorRequest(VENDOR_REQUEST_RESET_TIMESTAMPS);
        } catch (final HardwareInterfaceException e) {
            CypressFX2.log.warning(e.toString());
        }
        lastTimestampTmp = 0;
        awaitHardwareResetEvent = true;
        dropUsbEventsUntilNanos = System.nanoTime() + DROP_USB_AFTER_TIMESTAMP_RESET_NS;
        flushPoolsOnTimestampReset();
    }

    private boolean droppingUsbEventsAfterTimestampReset() {
        long now = System.nanoTime();
        if (awaitHardwareResetEvent && now > dropUsbEventsUntilNanos + DROP_USB_AFTER_TIMESTAMP_RESET_NS) {
            // Firmware reset event never arrived; do not drop forever.
            awaitHardwareResetEvent = false;
        }
        return awaitHardwareResetEvent || now < dropUsbEventsUntilNanos;
    }

    @Override
    protected void flushPoolsOnTimestampReset() {
        synchronized (aePacketRawPool) {
            final AEReader reader = getAeReader();
            if (reader != null) {
                reader.wrapAdd = 0;
            }
            lastTimestampTmp = 0;
            final int dropped = eventCounter
                    + aePacketRawPool.readBuffer().getNumEvents()
                    + aePacketRawPool.writeBuffer().getNumEvents();
            aePacketRawPool.reset();
            packetBundlePool.reset();
            eventCounter = 0;
            polarityBuilder.rewindCurrentSlot();
            if (dropped > 0) {
                CypressFX2.log.info(this + ": flushed " + dropped
                        + " pre-reset events from capture pools");
            }
        }
    }

    @Override
    protected void discardPreResetCapturedEvents() {
        final int dropped = eventCounter;
        eventCounter = 0;
        final AEPacketRaw write = aePacketRawPool.writeBuffer();
        write.clear();
        write.lastCaptureIndex = 0;
        write.lastCaptureLength = 0;
        write.overrunOccuredFlag = false;
        packetBundlePool.writeBuffer().clear();
        polarityBuilder.rewindCurrentSlot();
        if (dropped > 0) {
            CypressFX2.log.info(this + ": dropping " + dropped
                    + " pre-reset events from current USB write buffer");
        }
    }

    @Override
    public void setSyncEventEnabled(final boolean yes) {
            CypressFX2.log.info(this + " setSyncEventEnabled=" + yes);

        try {
            this.sendVendorRequest(VENDOR_REQUEST_SET_SYNC_ENABLED, yes ? (byte) 1 : (byte) 0, (byte) 0);
            syncEventEnabled = yes;
        } catch (final HardwareInterfaceException e) {
            CypressFX2.log.warning(e.toString());
        }
    }

    @Override
    public boolean isSyncEventEnabled() {
        return syncEventEnabled;
    }

    /** Per this USB device only (not across FlyEye left/right). */
    int lastTimestampTmp = 0;

    /**
     * Returns 1
     *
     * @return 1
     */
    @Override
    public int getNumLEDs() {
        return 1;
    }

    /**
     * Sets the LED state. Throws no exception, just prints warning on hardware
     * exceptions.
     *
     * @param led only 0 in this case
     * @param state the new state
     */
    @Override
    public void setLEDState(final int led, final LEDState state) {
        if (led != 0) {
            throw new RuntimeException(led + " is not valid LED number; only 1 LED");
        }
        // log.info("setting LED="+led+" to state="+state);

        short cmd = 0;
        switch (state) {
            case OFF:
                cmd = 0;
                break;
            case ON:
                cmd = 1;
                break;
            case FLASHING:
                cmd = 2;
                break;
            default:
                cmd = 0;
                break;
        }
        try {
            this.sendVendorRequest(VENDOR_REQUEST_LED, cmd, (byte) 0);
            ledState = state;
        } catch (final HardwareInterfaceException e) {
            CypressFX2.log
                    .warning(e.toString()
                            + ": LED control request ignored. Probably your DVS128 firmware version is too old; LED control was added at revision 12. See \\devices\\firmware\\CypressFX2\\firmware_FX2LP_DVS128\\CHANGELOG.txt");
        }

    }

    /**
     * Returns the last set LED state
     *
     * @param led ignored
     * @return the last set state, or UNKNOWN if never set from host.
     */
    @Override
    public LEDState getLEDState(final int led) {
        return ledState;
    }

    /**
     * This reader understands the format of raw USB data and translates to the
     * AEPacketRaw
     */
    public class RetinaAEReader extends CypressFX2.AEReader {

        private final DeviceTimestampDrift.Correction timestampDrift =
                new DeviceTimestampDrift.Correction(DeviceTimestampDrift.Model.DVS128);
        private int printedSyncEventWarningCount = 0; // only print this many sync events
        private int resetTimestampWarningCount = 0;
        private final int RESET_TIMESTAMPS_INITIAL_PRINTING_LIMIT = 10;
        private final int RESET_TIMESTAMPS_WARNING_INTERVAL = 100000;

        /**
         * Constructs a new reader for the interface.
         *
         * @param cypress The CypressFX2 interface.
         * @throws HardwareInterfaceException on any hardware error.
         */
        public RetinaAEReader(final CypressFX2 cypress) throws HardwareInterfaceException {
            super(cypress);
        }

        /**
         * Does the translation, timestamp unwrapping and reset. Prints a
         * message when a SYNC event is detected.
         *
         * @param b the raw buffer
         */
        @Override
        protected void translateEvents(final ByteBuffer b) {
            synchronized (aePacketRawPool) {
                final AEPacketRaw buffer = aePacketRawPool.writeBuffer();
                if (usbTypedDemuxActive) {
                    acquisitionCycle.markTyped(chip, packetBundlePool.writeBuffer(), true);
                    polarityBuilder.attach(packetBundlePool.writeBuffer());
                }
                int shortts;

                int bytesSent = b.limit();

                if ((bytesSent % 4) != 0) {
                    CypressFX2.log.warning("CypressFX2.AEReader.translateEvents(): warning: " + bytesSent
                            + " bytes sent, which is not multiple of 4");
                    bytesSent = (bytesSent / 4) * 4; // truncate off any extra part-event
                }

                final int[] addresses = buffer.getAddresses();
                final int[] timestamps = buffer.getTimestamps();

                // write the start of the packet
                buffer.lastCaptureIndex = eventCounter;

                for (int i = 0; i < bytesSent; i += 4) {
                    // if(eventCounter>aeBufferSize-1){
                    // buffer.overrunOccuredFlag=true;
                    // // log.warning("overrun");
                    // return; // return, output event buffer is full and we cannot add any more events to it.
                    // //no more events will be translated until the existing events have been consumed by
                    // acquireAvailableEventsFromDriver
                    // }

                    if ((b.get(i + 3) & 0x80) == 0x80) { // timestamp bit 15 is one -> wrap
                        if (droppingUsbEventsAfterTimestampReset()) {
                            continue;
                        }
                        wrapAdd += 0x4000L; // uses only 14 bit timestamps
                    } else if ((b.get(i + 3) & 0x40) == 0x40) { // timestamp bit 14 is one -> wrapAdd reset
                        // this firmware version uses reset events to reset timestamps
                        resetTimestamps();
                        lastTimestampTmp = 0; // Also reset this one to avoid spurious warnings.
                        awaitHardwareResetEvent = false;
                        dropUsbEventsUntilNanos = System.nanoTime() + DROP_USB_AFTER_TIMESTAMP_RESET_NS;
                        noteHardwareResetEvent();
                        discardPreResetCapturedEvents();
                        if ((resetTimestampWarningCount < RESET_TIMESTAMPS_INITIAL_PRINTING_LIMIT)
                                || ((resetTimestampWarningCount % RESET_TIMESTAMPS_WARNING_INTERVAL) == 0)) {
                            CypressFX2.log.info(this + ".translateEvents got reset event from hardware, timestamp "
                                    + (0xffff & ((b.get(i + 2) & 0xff) | ((b.get(i + 3) & 0x3f) << 8))));
                        }
                        if (resetTimestampWarningCount == RESET_TIMESTAMPS_INITIAL_PRINTING_LIMIT) {
                            CypressFX2.log
                                    .warning("will only print reset timestamps message every "
                                            + RESET_TIMESTAMPS_WARNING_INTERVAL
                                            + " times now\nCould it be that you are trying to inject sync events using the DVS128 IN pin?\nIf so, select the \"Enable sync events output\" option in the DVS128 menu");
                        }
                        resetTimestampWarningCount++;
                    } else if ((eventCounter > (aeBufferSize - 1)) || (buffer.overrunOccuredFlag)) { // just do nothing,
                        // throw away events
                        buffer.overrunOccuredFlag = true;
                    } else if (droppingUsbEventsAfterTimestampReset()) {
                        continue;
                    } else {
                        // address is LSB MSB
                        addresses[eventCounter] = (b.get(i) & 0xFF) | ((b.get(i + 1) & 0xFF) << 8);

                        // same for timestamp, LSB MSB
                        shortts = ((b.get(i + 2) & 0xff) | ((b.get(i + 3) & 0xff) << 8)); // this is 15 bit value
                        // of timestamp in
                        // TICK_US tick

                        final int deviceTs = TICK_US * (shortts + wrapAdd); // *TICK_US; //add in the wrap offset
                        // and convert to 1us tick
                        timestamps[eventCounter] = timestampDrift.toHostUs(deviceTs);

                        if (deviceTs < lastTimestampTmp) {
                            // dt = this − last: negative means this USB stream went backwards.
                            CypressFX2.log.info(String.format(
                                    "%s nonmonotonic timestamp: lastTimestamp=%,d, timestamp=%,d, dt=%,d",
                                    CypressFX2LibUsbDVS128HardwareInterface.this,
                                    lastTimestampTmp,
                                    deviceTs,
                                    deviceTs - lastTimestampTmp));
                        }
                        lastTimestampTmp = deviceTs;
                        // this is USB2AERmini2 or StereoRetina board which have 1us timestamp tick
                        final int addr = addresses[eventCounter];
                        final int ts = timestamps[eventCounter];
                        final boolean sync = (addr & CypressFX2LibUsbDVS128HardwareInterface.SYNC_EVENT_BITMASK) != 0;
                        if (sync) {
                            if (printedSyncEventWarningCount < 10) {
                                if (printedSyncEventWarningCount < 10) {
                                    CypressFX2.log.info("sync event at timestamp=" + ts);
                                } else {
                                    CypressFX2.log.warning("disabling further printing of sync events");
                                }
                                printedSyncEventWarningCount++;
                            }
                        }
                        if (usbTypedDemuxActive) {
                            if (sync || (addr & BasicEvent.SPECIAL_EVENT_BIT_MASK) != 0) {
                                polarityBuilder.addSpecial(addr, ts);
                            } else {
                                // Match DVS128.Extractor: x flipped, type = (1-addr)&1
                                // Native width is always 128; stereo/FlyEye wrap must not use panoramic sizeX.
                                final int sxm = 127;
                                final int x = sxm - ((addr & 0xfe) >>> 1);
                                final int y = (addr & 0x7f00) >>> 8;
                                final boolean on = ((1 - addr) & 1) != 0;
                                polarityBuilder.addPolarity(x, y, on, ts, addr);
                            }
                        }
                        eventCounter++;
                        buffer.setNumEvents(eventCounter);
                    }
                } // end for

                // write capture size
                buffer.lastCaptureLength = eventCounter - buffer.lastCaptureIndex;
                buffer.systemModificationTimeNs = System.nanoTime();
                if (usbTypedDemuxActive) {
                    polarityBuilder.flushAll();
                    packetBundlePool.writeBuffer().setRawPacket(buffer);
                }

                // if (NumberOfWrapEvents!=0) {
                // System.out.println("Number of wrap events received: "+ NumberOfWrapEvents);
                // }
                // System.out.println("wrapAdd : "+ wrapAdd);
            } // sync on aePacketRawPool

        }
    }

    /**
     * set the pixel array reset
     *
     * @param value true to reset the pixels, false to let them run normally
     */
    @Override
    synchronized public void setArrayReset(final boolean value) {
        arrayResetEnabled = value;
        // send vendor request for device to reset array
        if (deviceHandle == null) {
            throw new RuntimeException("device must be opened before sending this vendor request");
        }

        try {
            sendVendorRequest(VENDOR_REQUEST_SET_ARRAY_RESET, (short) ((value) ? (1) : (0)), (short) 0);
        } catch (final HardwareInterfaceException e) {
            System.err.println("CypressFX2.resetPixelArray: couldn't send vendor request to reset array");
        }
    }

    @Override
    public boolean isArrayReset() {
        return arrayResetEnabled;
    }
}
