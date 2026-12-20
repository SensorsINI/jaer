/*
 * AEChip.java
 *
 * In the AEViewer UI this class is selected from the Sensor menu (formerly labeled AEChip).
 *
 * Created on October 5, 2005, 11:33 AM
 */
package net.sf.jaer.chip;

import com.github.swrirobotics.bags.reader.exceptions.BagReaderException;
import eu.seebetter.ini.chips.davis.HotPixelFilter;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import javax.swing.ProgressMonitor;

import net.sf.jaer.Description;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.eventio.AEDZInputStream;
import net.sf.jaer.eventio.AEFileInputStream;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.AEFileOutputStream;
import net.sf.jaer.eventio.RecordingConfigurationSnapshot;
import net.sf.jaer.eventio.TextFileInputStream;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.eventio.ros.RosbagFileInputStream;
import net.sf.jaer.eventio.dsec.DsecHdf5AEInputStream;
import net.sf.jaer.eventio.ddd.DddHdf5;
import prophesee.eventio.MetavisionDatFileInputStream;
import prophesee.eventio.MetavisionRawFileInputStream;
import net.sf.jaer.eventprocessing.EventFilter;
import net.sf.jaer.eventprocessing.FilterChain;
import net.sf.jaer.util.StartupProfiler;
import net.sf.jaer.eventprocessing.FilterFrame;
import net.sf.jaer.eventprocessing.filter.BackgroundActivityFilter;
import net.sf.jaer.eventprocessing.filter.CellStatsProber;
import net.sf.jaer.eventprocessing.filter.Info;
import net.sf.jaer.eventprocessing.filter.RefractoryFilter;
import net.sf.jaer.eventprocessing.filter.Steadicam;
import net.sf.jaer.eventprocessing.filter.RotateFilter;
import net.sf.jaer.eventprocessing.filter.SpatioTemporalCorrelationFilter;
import net.sf.jaer.eventprocessing.filter.XYTypeFilter;
import net.sf.jaer.graphics.AEChipRenderer;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.ChipCanvas;
import net.sf.jaer.graphics.ChipRendererDisplayMethod;
import net.sf.jaer.graphics.DisplayMethod;
import net.sf.jaer.graphics.SpaceTimeEventDisplayMethod;
import net.sf.jaer.graphics.SpaceTimeRollingEventDisplayMethod;
import net.sf.jaer.util.avioutput.JaerAviWriter;
import net.sf.jaer.util.avioutput.DNNOutputViaSharedMemory;
import net.sf.jaer.eventio.ros2.ROSOutput;
import net.sf.jaer.eventio.opencv.OpenCVOutput;
import org.apache.commons.io.FilenameUtils;

/**
 * Describes a generic address-event chip, and includes fields for associated
 * classes like its renderer, its rendering paint surface, file input and output
 * event streams, and the event filters that can operate on its output. A
 * subclass can add it's own default EventFilters so that users need not
 * customize the FilterChain.
 * <p>
 * In the AEViewer UI this class is selected from the <b>Sensor</b> menu
 * (formerly labeled AEChip). The Java type name remains {@code AEChip}.
 * Menu text is {@link #sensorMenuLabel(Class)}: {@code manufacturer:model}
 * when the concrete class declares {@link SensorProduct}, otherwise the
 * simple class name.
 * <p>
 * The {@link #onRegistration()} and {@link #onDeregistration() } allows
 * arbitrary actions after the chip is constructed and registered in the
 * AEViewer.
 *
 * @author tobi
 */
@Description("Address-Event Chip")
public class AEChip extends Chip2D {

    /**
     * The current event extractor.
     */
    protected EventExtractor2D eventExtractor = null;
    protected AEChipRenderer renderer = null;
    protected AEFileInputStreamInterface aeInputStream = null;
    protected AEFileOutputStream aeOutputStream = null;
    protected FilterChain filterChain = null;
    protected AEViewer aeViewer = null;
    private boolean subSamplingEnabled = getPrefs().getBoolean("AEChip.subSamplingEnabled", false);
    private Class<? extends BasicEvent> eventClass = BasicEvent.class;
    /**
     * Full scale value for rendering events; chips can override to provide
     * finer or coarser scale
     */
    private int fullScaleForEventAccumulationRendering = 32;

    /**
     * List of default EventFilter2D filters
     */
    protected ArrayList<Class> defaultEventFilters = new ArrayList<Class>();
    /**
     * The number of bits on an AE bus used for the raw device address.
     * rawAddressNumBits/16 should set the number of bytes used to read and log
     * captured data. E.g. 16 bits reads and writes <code>short</code>, and 32
     * bits reads and writes <code>int</code>. At present all chips write and
     * read the same address data width, int (32 bits) as of data file format
     * 2.0. Old data files will still be read correctly.
     */
    private int rawAddressNumBits = 16;

    /**
     * Maker of this sensor. Empty until {@link SensorProduct} on the concrete
     * class sets it. Empty means the Sensor menu shows the simple class name.
     */
    private String manufacturer = "";

    /**
     * Product model. Defaults to the simple class name.
     * {@link SensorProduct#model()} replaces that for a real camera or cochlea.
     */
    private String model = getClass().getSimpleName();

    /**
     * @return list of default filter classes
     * @return list of Class default filter classes for this AEChip
     */
    public ArrayList<Class> getDefaultEventFilterClasses() {
        return defaultEventFilters;
    }

    /**
     * return list of default filter class names (strings)
     *
     * @return list of String fully qualified class names
     */
    public ArrayList<String> getDefaultEventFilterClassNames() {
        ArrayList<String> list = new ArrayList<String>();
        for (Class c : defaultEventFilters) {
            list.add(c.getName());
        }
        return list;
    }

    /**
     * Adds a filter that is available by default
     *
     * @param f the event filter to add
     */
    public void addDefaultEventFilter(Class<? extends EventFilter> f) {
        if (!EventFilter.class.isAssignableFrom(f)) {
            log.warning("In trying to addDefaultEventFilter, " + f + " is not an EventFilter, ignoring");
            return;
        }
        defaultEventFilters.add(f);
    }

    /**
     * Removes a filter that is available by default, for example to reorder
     * list to put a desired filter at the end of the default filter chain
     *
     * @param f the EventFilter to remove
     */
    public void removeDefaultEventFilter(Class<? extends EventFilter> f) {
        if (defaultEventFilters == null) {
            log.warning("null defaultEventFilters, doing nothing");
            return;
        }
        if (defaultEventFilters.remove(f)) {
            log.info("removed " + f + " from defaultEventFilters");
        }
    }

    /**
     * Creates a new instance of AEChip
     */
    public AEChip() {
        applyDeclaredProductIdentity();
        StartupProfiler.mark("AEChip ctor start");
//        setName("unnamed AEChip");
        setRenderer(new AEChipRenderer(this));
        StartupProfiler.mark("AEChip after renderer");

        // add canvas before filters so that filters have a canvas to add annotator to
        setCanvas(new ChipCanvas(this)); // note that we need to do this again even though Chip2D did it, because the AEChipRenderer here shadows the Chip2D renderer and the renderer will be returned null, preventing installation of mouse listeners
        StartupProfiler.mark("AEChip after ChipCanvas");
        // instancing there display methods does NOT add them to the menu automatically

        getCanvas().addDisplayMethod(new ChipRendererDisplayMethod(getCanvas()));
//        getCanvas().addDisplayMethod(new SpaceTimeEventDisplayMethod(getCanvas()));
        getCanvas().addDisplayMethod(new SpaceTimeRollingEventDisplayMethod(getCanvas()));
//        getCanvas().addDisplayMethod(new Histogram3dDisplayMethod(getCanvas())); // preesntly broken - tobi

        // set default display method using the registered menu instance, not a duplicate
        // from getPreferredDisplayMethod() (otherwise "3" cycle needs an extra press)
        DisplayMethod preferred = getPreferredDisplayMethod();
        DisplayMethod fromList = null;
        for (DisplayMethod dm : getCanvas().getDisplayMethods()) {
            if (dm.getClass().equals(preferred.getClass())) {
                fromList = dm;
                break;
            }
        }
        if (fromList != null) {
            getCanvas().setDisplayMethod(fromList);
        } else {
            preferred.setChipCanvas(getCanvas());
            getCanvas().setDisplayMethod(preferred);
        }

        // add default filters
        addDefaultEventFilter(XYTypeFilter.class);
        addDefaultEventFilter(RotateFilter.class);
//        addDefaultEventFilter(RepetitiousFilter.class);
        addDefaultEventFilter(SpatioTemporalCorrelationFilter.class);
//        addDefaultEventFilter(SubSampler.class);
        addDefaultEventFilter(RefractoryFilter.class);
        addDefaultEventFilter(HotPixelFilter.class);
        // IMU gyros: DAVIS and DVXplorer only (not Prophesee / NRV)
        if (Steadicam.chipHasImu(this)) {
            addDefaultEventFilter(Steadicam.class);
        }
        addDefaultEventFilter(Info.class);
        addDefaultEventFilter(CellStatsProber.class);
        addDefaultEventFilter(JaerAviWriter.class);
        addDefaultEventFilter(DNNOutputViaSharedMemory.class);
        addDefaultEventFilter(ROSOutput.class);
        addDefaultEventFilter(OpenCVOutput.class);
        StartupProfiler.mark("AEChip after addDefaultEventFilter list");

        filterChain = new FilterChain(this);
        filterChain.contructPreferredFilters();
        StartupProfiler.mark("AEChip after contructPreferredFilters");
        ROSOutput.ensurePresent(this);
        DNNOutputViaSharedMemory.ensurePresent(this);
        OpenCVOutput.ensurePresent(this);
        // File preview and Save As share this process with the live viewer.
        // Restoring the saved enabled state would bind the live DNN / ROS /
        // OpenCV ports and leave playback with Address already in use.
        if (!isPreviewHeadless()) {
            ROSOutput ros = ROSOutput.find(this);
            if (ros != null) {
                ros.setPreferredEnabledState();
            }
            DNNOutputViaSharedMemory dnn = DNNOutputViaSharedMemory.find(this);
            if (dnn != null) {
                dnn.setPreferredEnabledState();
            }
            OpenCVOutput opencv = OpenCVOutput.find(this);
            if (opencv != null) {
                opencv.setPreferredEnabledState();
            }
        }
        Steadicam.ensurePresent(this);
        StartupProfiler.mark("AEChip ctor end");
    }

    /**
     * Copy {@link SensorProduct} from the concrete class into
     * {@link #manufacturer} and {@link #model}. Superclass annotations are
     * ignored so a pair built on {@code DVS128} does not become that camera.
     */
    private void applyDeclaredProductIdentity() {
        String[] id = declaredProductIdentity(getClass());
        if (id == null) {
            return;
        }
        manufacturer = id[0];
        model = id[1];
    }

    /**
     * {@code manufacturer} and {@code model} from {@link SensorProduct} on
     * {@code chipClass} only. Null when the menu should use the simple class name.
     */
    private static String[] declaredProductIdentity(Class<?> chipClass) {
        if (chipClass == null) {
            return null;
        }
        SensorProduct product = chipClass.getDeclaredAnnotation(SensorProduct.class);
        if (product == null) {
            return null;
        }
        String manufacturer = product.manufacturer() == null ? "" : product.manufacturer().trim();
        String model = product.model() == null ? "" : product.model().trim();
        if (manufacturer.isEmpty() || model.isEmpty()) {
            return null;
        }
        return new String[]{manufacturer, model};
    }

    /**
     * Sensor menu text for {@code chipClass}. {@code manufacturer:model} when
     * that class declares {@link SensorProduct}; otherwise the simple class name.
     */
    public static String sensorMenuLabel(Class<?> chipClass) {
        if (chipClass == null) {
            return "";
        }
        String[] id = declaredProductIdentity(chipClass);
        if (id == null) {
            return chipClass.getSimpleName();
        }
        return id[0] + ":" + id[1];
    }

    /** Same label as {@link #sensorMenuLabel(Class)} for this instance. */
    public String getSensorMenuLabel() {
        if (manufacturer == null || manufacturer.isBlank()) {
            return getClass().getSimpleName();
        }
        String shownModel = model == null || model.isBlank()
                ? getClass().getSimpleName() : model.trim();
        return manufacturer.trim() + ":" + shownModel;
    }

    public String getManufacturer() {
        return manufacturer;
    }

    public void setManufacturer(String manufacturer) {
        this.manufacturer = manufacturer == null ? "" : manufacturer.trim();
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        if (model == null || model.isBlank()) {
            this.model = getClass().getSimpleName();
        } else {
            this.model = model.trim();
        }
    }

    /**
     * Closes the RemoteControl if there is one.
     */
    @Override
    public void cleanup() {
        super.cleanup();
        if (getRemoteControl() != null) {
            getRemoteControl().close();
        }
        if (getFilterChain() != null) {
            for (EventFilter f : getFilterChain()) {
                try {
                    f.cleanup();
                } catch (Exception e) {
                    log.warning(String.format("cleanup %s: caught %s", f, e.toString()));
                }
            }
        }
    }

    /**
     * Gets the current extractor of the chip.
     *
     * @return the extractor
     */
    public EventExtractor2D getEventExtractor() {
        return eventExtractor;
    }

    /**
     * Sets the EventExtractor2D and notifies Observers with the new extractor.
     * The previousEventExtractor is set to the prior value unless the prior
     * value is null; then it is set to the supplied eventExtractor. This way,
     * the previousEventExtractor is never set to a null.
     *
     * @param eventExtractor the extractor; notifies Observers.
     * @see #previousEventExtractor
     */
    public void setEventExtractor(EventExtractor2D eventExtractor) {
        this.eventExtractor = eventExtractor;
        setChanged();
        notifyObservers(eventExtractor);
    }

    public int getNumCellTypes() {
        return numCellTypes;
    }

    /**
     * Sets the number of cell types from each x,y location that this AEChip
     * has. Observers are called with the string "numCellTypes".
     *
     * @param numCellTypes the number of types, e.g. 2 for the temporal contrast
     * retina with on/off types
     */
    public void setNumCellTypes(int numCellTypes) {
        int oldsize = this.sizeX * this.sizeY * this.numCellTypes;
        this.numCellTypes = numCellTypes;
        setChanged();
        notifyObservers(EVENT_NUM_CELL_TYPES);
        int newsize = sizeX * sizeY * numCellTypes;
        if (newsize > 0) {
            getSupport().firePropertyChange(EVENT_SIZE_SET, oldsize, newsize);
        }
    }

    @Override
    public String toString() {
        if (getClass() == null) {
            return null;
        }
        Class eventClass = getEventClass();
        String eventClassString = eventClass != null ? eventClass.getSimpleName() : null;
        return getClass().getSimpleName() + " sizeX=" + sizeX + " sizeY=" + sizeY + " eventClass=" + eventClassString;
    }

    /**
     * Returns the renderer. Note that this field shadows the Chip2D renderer.
     *
     * @return
     */
    @Override
    public AEChipRenderer getRenderer() {
        return renderer;
    }

    /**
     * sets the class that renders the event histograms and notifies Observers
     * with the new Renderer.
     *
     * @param renderer the AEChipRenderer. Note this field shadows the Chip2D
     * renderer.
     */
    public void setRenderer(AEChipRenderer renderer) {
        this.renderer = renderer;
        setChanged();
        notifyObservers(renderer);
    }

    /**
     * The AEFileInputStream currently being fed to the AEChip. Note this field
     * must be set by someone.
     *
     * @return the stream
     */
    public AEFileInputStreamInterface getAeInputStream() {
        return aeInputStream;
    }

    /**
     * Sets the file input stream and notifies Observers with the new
     * AEFileInputStream.
     *
     * @param aeInputStream
     */
    public void setAeInputStream(AEFileInputStreamInterface aeInputStream) {
        this.aeInputStream = aeInputStream;
        setChanged();
        notifyObservers(aeInputStream);
    }

    public AEFileOutputStream getAeOutputStream() {
        return aeOutputStream;
    }

    /**
     * Sets the file output stream and notifies Observers with the new
     * AEFileOutputStream.
     *
     * @param aeOutputStream
     */
    public void setAeOutputStream(AEFileOutputStream aeOutputStream) {
        this.aeOutputStream = aeOutputStream;
        setChanged();
        notifyObservers(aeOutputStream);
    }

    public AEViewer getAeViewer() {
        return aeViewer;
    }

    /**
     * Sets the AEViewer that will display this chip. Notifies Observers of this
     * chip with the aeViewer instance. Subclasses can override this method to
     * do things such as adding menu items to AEViewer.
     *
     * @param aeViewer the viewer
     */
    public void setAeViewer(AEViewer aeViewer) {
        this.aeViewer = aeViewer;
        setChanged();
        notifyObservers(aeViewer);
        if (aeViewer != null && getCanvas() != null && getCanvas().getDisplayMethod() != null) {
            getCanvas().getDisplayMethod().onAeViewerAssigned();
        }
    }

    public FilterFrame getFilterFrame() {
        return filterFrame;
    }

    /**
     * Sets the FilterFrame and notifies Observers with the new FilterFrame.
     *
     * @param filterFrame
     */
    public void setFilterFrame(FilterFrame filterFrame) {
        this.filterFrame = filterFrame;
        setChanged();
        notifyObservers(filterFrame);
    }

    public boolean isSubSamplingEnabled() {
        return subSamplingEnabled;
    }

    /**
     * Enables subsampling of the events in event extraction, rendering, etc.
     * Observers are notified with the string "subSamplingEnabled".
     *
     * @param subSamplingEnabled true to enable sub sampling
     */
    public void setSubSamplingEnabled(boolean subSamplingEnabled) {
        this.subSamplingEnabled = subSamplingEnabled;
        if (renderer != null) {
            renderer.setSubsamplingEnabled(subSamplingEnabled);
        }
        if (eventExtractor != null) {
            eventExtractor.setSubsamplingEnabled(subSamplingEnabled);
        }
        getPrefs().putBoolean("AEChip.subSamplingEnabled", subSamplingEnabled);
        setChanged();
        notifyObservers("subsamplingEnabled");
    }

    /**
     * This chain of filters for this AEChip
     *
     * @return the chain
     */
    public FilterChain getFilterChain() {
        return filterChain;
    }

    public void setFilterChain(FilterChain filterChain) {
        this.filterChain = filterChain;
    }

    /**
     * A chip has this intrinsic class of output events.
     *
     * @return Class of event type that extends BasicEvent
     */
    public Class<? extends BasicEvent> getEventClass() {
        return eventClass;
    }

    /**
     * The AEChip produces this type of event.
     *
     * @param eventClass the class of event, extending BasicEvent
     */
    public void setEventClass(Class<? extends BasicEvent> eventClass) {
        this.eventClass = eventClass;
        setChanged();
        notifyObservers("eventClass");
    }

    /**
     * The number of bits on an AE bus used for the raw device address.
     * rawAddressNumBits/16 should set the number of bytes used to read and log
     * captured data. E.g. 16 bits reads and writes <code>short</code>, and 32
     * bits reads and writes <code>int</code>. At present all chips write and
     * read the same address data width, int (32 bits) as of data file format
     * 2.0. Old data files will still be read correctly.
     */
    public int getRawAddressNumBits() {
        return rawAddressNumBits;
    }

    /**
     * The number of bits on an AE bus used for the raw device address.
     * rawAddressNumBits/16 should set the number of bytes used to read and log
     * captured data. E.g. 16 bits reads and writes <code>short</code>, and 32
     * bits reads and writes <code>int</code>. At present all chips write and
     * read the same address data width, int (32 bits) as of data file format
     * 2.0. Old data files will still be read correctly.
     */
    public void setRawAddressNumBits(int rawAddressNumBits) {
        this.rawAddressNumBits = rawAddressNumBits;
    }

    /**
     * This method (empty by default) called on registration of AEChip in
     * AEViewer at end of setAeChipClass, after other initialization routines.
     * Can be used for instance to register new help menu items or chip
     * controls.
     *
     */
    public void onRegistration() {
        log.fine("registering " + this);
    }

    /**
     * This method (empty by default) called on de-registration of AEChip in
     * AEViewer, just before making a the new AEChip.
     *
     */
    public void onDeregistration() {
        log.info("unregistering " + this);
    }

    /**
     * Constructs a new AEFileInputStream or RosbagFileInputStream given a File.
     * By default this just constructs a new AEFileInputStream, but it can be
     * overridden by subclasses of AEChip to construct their own specialized
     * readers that are implement the same interface.
     *
     * @param file the file to open.
     * @param progressMonitor pass this in to monitor progress of long-running
     * file opening, to allow canceling it
     * @return the stream
     * @throws IOException on any IO exception
     * @throws java.lang.InterruptedException if the operation is interrupted by
     * user using the ProgressMonitor cancel button
     */
    public AEFileInputStreamInterface constuctFileInputStream(File file, ProgressMonitor progressMonitor) throws IOException, InterruptedException {
        AEFileInputStreamInterface stream = openFileInputStream(file, progressMonitor, true, null);
        aeInputStream = stream;
        return stream;
    }

    /**
     * Open {@code file} on this chip without replacing {@link #aeInputStream}.
     * Used by File → Save As so the scan has its own handle while playback can
     * continue or another recording can be opened.
     *
     * @param aedat4EventStreamId AEDAT-4 EVTS stream to read; {@code null} selects the first
     */
    public AEFileInputStreamInterface openDetachedFileInputStream(File file, Integer aedat4EventStreamId)
            throws IOException, InterruptedException {
        return openDetachedFileInputStream(file, aedat4EventStreamId, null);
    }

    /**
     * @param progressMonitor optional; Save As forwards index notes onto its
     *                        status line. Playback passes {@code null} here and
     *                        uses {@link #constuctFileInputStream} instead.
     */
    public AEFileInputStreamInterface openDetachedFileInputStream(File file, Integer aedat4EventStreamId,
            ProgressMonitor progressMonitor) throws IOException, InterruptedException {
        return openFileInputStream(file, progressMonitor, false, aedat4EventStreamId);
    }

    private AEFileInputStreamInterface openFileInputStream(File file, ProgressMonitor progressMonitor,
            boolean consumePendingAedat4StreamId, Integer aedat4EventStreamId)
            throws IOException, InterruptedException {
        // usually called from EDT for playback; Save As calls off-EDT with a detached chip
        if (FilenameUtils.isExtension(file.getName(), TextFileInputStream.FILE_EXTENSION_TXT)
                || FilenameUtils.isExtension(file.getName(), TextFileInputStream.FILE_EXTENSION_CSV)) {
            try {
                log.info(String.format("Opening file %s as a text CSV file", file));
                return new TextFileInputStream(file, this, progressMonitor);
            } catch (IOException ex) {
                log.warning(ex.toString());
                throw new IOException("Could not open " + file + ": got " + ex.toString(), ex);
            }
        }
        if (FilenameUtils.isExtension(file.getName(), RosbagFileInputStream.DATA_FILE_EXTENSION)) {
            try {
                return new RosbagFileInputStream(file, this, progressMonitor);
            } catch (BagReaderException ex) {
                log.warning(ex.toString());
                throw new IOException("Could not open " + file + ": got " + ex.toString(), ex);
            }
        }
        if (FilenameUtils.isExtension(file.getName(), AEDataFile.DATA_FILE_EXTENSION_AEDAT4.substring(1))) {
            Integer eventStreamId = aedat4EventStreamId;
            if (eventStreamId == null && consumePendingAedat4StreamId && aeViewer != null) {
                eventStreamId = aeViewer.consumePendingAedat4EventStreamId();
            }
            return new Aedat4FileInputStream(file, this, progressMonitor, eventStreamId);
        }
        if (FilenameUtils.isExtension(file.getName(), AEDataFile.DATA_FILE_EXTENSION_AEDZ.substring(1))) {
            log.info(String.format("Opening file %s as AEDZ compressed AEDAT-2", file));
            return new AEDZInputStream(file);
        }
        if (FilenameUtils.isExtension(file.getName(), MetavisionRawFileInputStream.DATA_FILE_EXTENSION)) {
            log.info(String.format("Opening file %s as Metavision RAW EVT3", file));
            return new MetavisionRawFileInputStream(file, this, progressMonitor);
        }
        if (DsecHdf5AEInputStream.isHdf5Extension(file)
                && DsecHdf5AEInputStream.isCookedEventsFile(file)) {
            String kind = DsecHdf5AEInputStream.isEventPlanarEventsFile(file)
                    ? "Event Planar HDF5 events" : "DSEC HDF5 events";
            log.info(String.format("Opening file %s as %s", file, kind));
            return new DsecHdf5AEInputStream(file, this, progressMonitor);
        }
        if (DddHdf5.isHdf5Extension(file) && DddHdf5.isDddRecording(file)) {
            throw new FileNotFoundException("file " + file
                    + " is a DDD17/DDD20 cAER+OpenXC HDF5 recording; open it in the File dialog to convert events and frames to AEDAT-4");
        }
        if (FilenameUtils.isExtension(file.getName(), AEDataFile.OLD_DATA_FILE_EXTENSION.substring(1))
                && MetavisionDatFileInputStream.isMetavisionDatFile(file)) {
            log.info(String.format("Opening file %s as Metavision DAT", file));
            return new MetavisionDatFileInputStream(file, this, progressMonitor);
        }
        if (FilenameUtils.isExtension(file.getName(), AEDataFile.DATA_FILE_EXTENSION.substring(1))
                || FilenameUtils.isExtension(file.getName(), AEDataFile.DATA_FILE_EXTENSION_AEDAT2.substring(1))
                || FilenameUtils.isExtension(file.getName(), AEDataFile.OLD_DATA_FILE_EXTENSION.substring(1))) {
            return new AEFileInputStream(file, this);
        }
        throw new FileNotFoundException("file " + file + " file type is not known; .dat (legacy jAER or Metavision), .aedat, .aedat2, .aedat4, .aedz, .raw, .h5/.hdf5 (DSEC, Event Planar, or DDD17/DDD20), or .bag files are currently supported");
    }

    /**
     * This method writes additional header lines to a newly created
     * AEFileOutputStream that logs data from this AEChip. The default
     * implementation writes the AEChip class name and the particular AEChip
     * hardware settings.
     * <p>
     * The hardware preferences are written from an immutable
     * {@link RecordingConfigurationSnapshot} captured once at the start of the
     * header write (see {@link #getOrCaptureRecordingSnapshot()}). Values are
     * escaped so a preference value can never inject a fake header line or a
     * second element, and later mutation of the live preferences is not
     * reflected in the recorded header.
     *
     * @param os the AEFileOutputStream that is being written to
     * @see AEFileOutputStream#writeHeaderLine(java.lang.String)
     * @throws IOException
     */
    public void writeAdditionalAEFileOutputStreamHeader(AEFileOutputStream os) throws IOException, BackingStoreException {
        log.info("writing preferences for " + this.toString());
        long start = System.currentTimeMillis();
        os.writeHeaderLine(" AEChip: " + this.getClass().getName());
        os.writeHeaderLine("Start of Preferences for this AEChip (search for \"End of Preferences\" to find end of this block)"); // write header to AE data file for prefs
        // write only the hardware preferences for this particular device, which is mixed with all other devices in same package in Java Preferences.
        // The snapshot freezes, sorts and escapes the captured values once; the
        // live mutable preference node is never reread here.
        getOrCaptureRecordingSnapshot().writeLegacyEntries(os);
        // code below was extremely slow, e.g. 2.5 seconds to write the header
//        ByteArrayOutputStream bos = new ByteArrayOutputStream(500000);  // bos to hold preferences XML as byte array, tobi sized prefs as 186kB of text and about 2200 lines for set of preferences at INI
//        getPrefs().exportNode(bos);
//        log.info("done exporting to byte array stream after " + (System.currentTimeMillis()-start)+ " ms");
////        bos.flush(); // should not need to flush
//
//        // make a reader to read the prefs text line by line
//        BufferedReader reader = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bos.toByteArray())));
//        ByteArrayOutputStream bos2 = new ByteArrayOutputStream(500000); // make a byte stream to hold lines prepended by comment char
//        DataOutputStream dos = new DataOutputStream(bos2); // wrap in DOS to write comment chars and line endings
//
//        String line = null;
//        while ((line = reader.readLine()) != null) { // get a line of prefs from prefs in memory
//            dos.writeByte(AEDataFile.COMMENT_CHAR); // '#' // prepend comment
//            dos.writeBytes(line);
//            dos.writeByte(AEDataFile.EOL[0]); // '\r' 
//            dos.writeByte(AEDataFile.EOL[1]); // '\n'
//        }
//        os.write(bos2.toByteArray()); // write out entire reformatted prefs header
        os.writeHeaderLine("End of Preferences for this AEChip"); // write end of prefs header
//        os.flush();  // shouldn't need to flush here
        log.fine("done writing preferences after " + (System.currentTimeMillis() - start) + " ms");

    }

    /**
     * Optional pre-captured configuration snapshot owned by the recording owner
     * (e.g. AEViewer) and set here per recording start. The default legacy path
     * never sets this, so it always captures fresh; owners set/clear it
     * explicitly to control snapshot lifetime and reuse across several output
     * formats. Stored as volatile for visibility between the owner thread that
     * captures at recording start and the thread that writes the header.
     */
    private volatile RecordingConfigurationSnapshot recordingConfigurationSnapshot;

    /**
     * Provide a pre-captured configuration snapshot so this chip embeds the same
     * frozen object in upcoming recording output without recapturing or rereading
     * mutable preferences. Pass {@code null} to clear. The snapshot stays set
     * (until cleared) so a recording owner can reuse one capture across several
     * output formats; the recording owner is responsible for clearing it after a
     * recording session so a later session does not silently reuse a stale
     * snapshot.
     *
     * @param snapshot the snapshot to use for the next header, or {@code null} to
     * clear and fall back to on-demand capture
     */
    public void setRecordingConfigurationSnapshot(RecordingConfigurationSnapshot snapshot) {
        this.recordingConfigurationSnapshot = snapshot;
    }

    /**
     * @return the snapshot currently set for the next header, or {@code null} if
     * none was provided (default path captures on demand)
     */
    public RecordingConfigurationSnapshot getRecordingConfigurationSnapshot() {
        return recordingConfigurationSnapshot;
    }

    /**
     * The snapshot this chip embeds in the next recording header: the one set by
     * the recording owner if any, otherwise a fresh capture. A fresh capture
     * flushes live bias once (via {@link #getBiasgen()}) before copying the
     * sorted, escaped entries and is returned without being stored, so the default
     * path never caches and each recording reflects the state at its start.
     *
     * @return the snapshot to write, never {@code null}
     */
    public RecordingConfigurationSnapshot getOrCaptureRecordingSnapshot() {
        RecordingConfigurationSnapshot s = recordingConfigurationSnapshot;
        if (s == null) {
            s = RecordingConfigurationSnapshot.captureFromChip(this);
        }
        return s;
    }

    /**
     * Default implementation of a method to translate the bit locations of data
     * from jAER3.0 source like cAER to jAER internal address format, as
     * specified in http://inilabs.com/support/software/fileformat/ .
     *
     * @param address the address from cAER 3.0 format sources.
     * @return the transformed address. The default implementation returns the
     * same address.
     */
    public int translateJaer3AddressToJaerAddress(int address) {
        return address;
    }

    /**
     * @return the fullScaleForEventAccumulationRendering
     */
    public int getFullScaleForEventAccumulationRendering() {
        return fullScaleForEventAccumulationRendering;
    }

    /**
     * @param fullScaleForEventAccumulationRendering the
     * fullScaleForEventAccumulationRendering to set
     */
    public void setFullScaleForEventAccumulationRendering(int fullScaleForEventAccumulationRendering) {
        this.fullScaleForEventAccumulationRendering = fullScaleForEventAccumulationRendering;
    }
}
