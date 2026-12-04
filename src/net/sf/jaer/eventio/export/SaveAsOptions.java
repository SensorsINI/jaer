package net.sf.jaer.eventio.export;

import java.io.File;

import net.sf.jaer.chip.AEChip;
import net.sf.jaer.util.OutputFilename;
import net.sf.jaer.util.textio.DavisTextEventFormatter;

/**
 * Options for File → Save As offline export.
 */
public final class SaveAsOptions {

    public enum Format {
        AEDAT4("AEDAT-4", "aedat4"),
        AEDZ("AEDAT-Z", "aedz"),
        CSV("CSV / text", "csv"),
        DSEC_H5("DSEC HDF5", "h5");

        public final String label;
        public final String extension;

        Format(String label, String extension) {
            this.label = label;
            this.extension = extension;
        }

        /**
         * Suffixes this format may write (no leading dot), longest first so
         * glued names like {@code filehdf5} match {@code hdf5} before {@code h5}.
         */
        public String[] acceptedExtensions() {
            switch (this) {
                case CSV:
                    return new String[]{"csv", "txt"};
                case AEDZ:
                    return new String[]{"aedz"};
                case DSEC_H5:
                    return new String[]{"hdf5", "h5"};
                case AEDAT4:
                default:
                    return new String[]{extension};
            }
        }

        public boolean acceptsExtension(String ext) {
            if (ext == null || ext.isEmpty()) {
                return false;
            }
            String e = ext.charAt(0) == '.' ? ext.substring(1) : ext;
            for (String a : acceptedExtensions()) {
                if (a.equalsIgnoreCase(e)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * Force {@code file} to a suffix this format writes. Adds a missing
     * extension, inserts a forgotten dot ({@code 1aedat4} → {@code 1.aedat4}),
     * and replaces any other suffix (including valid jAER types that are not
     * this format, e.g. {@code .aedat} when writing AEDAT-4).
     */
    public static File ensureFormatExtension(File file, Format format) {
        if (format == null) {
            format = Format.AEDAT4;
        }
        if (file == null) {
            return new File("jAER-export." + format.extension);
        }
        String name = file.getName();
        if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "jAER-export." + format.extension;
            File parent = file.getParentFile();
            return parent != null ? new File(parent, name) : new File(name);
        }
        String fixed = ensureFormatExtensionName(name, format);
        if (fixed.equals(name)) {
            return file;
        }
        File parent = file.getParentFile();
        return parent != null ? new File(parent, fixed) : new File(fixed);
    }

    static String ensureFormatExtensionName(String name, Format format) {
        if (format == null) {
            format = Format.AEDAT4;
        }
        return OutputFilename.ensureExtensionName(name, format.extension, format.acceptedExtensions());
    }

    public File outputFile;
    /**
     * Recording to scan. Captured when Save starts so playback can close or
     * switch files without affecting the export.
     */
    public File sourceFile;
    public long sourceFileBytes = -1;
    public String sourceFileInfo = "";
    public long rangeStart;
    public long rangeEnd = Long.MAX_VALUE;
    public Integer aedat4EventStreamId;
    public Class<? extends AEChip> chipClass;
    /**
     * Every EVTS camera in a jAER muxed AEDAT-4 ({@code 0,3,6,…}), or null to
     * export only {@link #aedat4EventStreamId}. AEDAT-4 Save As writes all of
     * them; a camera with an open viewer is filtered by that viewer's chain.
     */
    public java.util.ArrayList<CameraStream> cameraStreams;

    /**
     * One camera in a muxed AEDAT-4. Filled on the EDT when Save starts.
     */
    public static final class CameraStream {
        public int eventStreamId;
        /** infoNode {@code source}, kept on the exported stream. */
        public String source = "";
        public Class<? extends AEChip> chipClass;
        /** Run this camera's enabled filters. False copies its packets as stored. */
        public boolean filterThisStream;
        public boolean filterChainGloballyEnabled = true;
        public java.util.ArrayList<String> enabledFilterClassNames = new java.util.ArrayList<>();
    }
    public boolean filterChainGloballyEnabled = true;
    /**
     * Fully-qualified class names of filters that were enabled on the playback
     * chip when Save started. The export chip is a new instance; it must copy
     * these flags (see {@link EventFilter#setFilterEnabledForProcessing}).
     */
    public java.util.ArrayList<String> enabledFilterClassNames = new java.util.ArrayList<>();
    public Format format = Format.AEDAT4;
    public boolean useInOutMarkers = true;
    public boolean applyEventFilters = true;
    /** DV {@link net.sf.jaer.eventio.aedat4.dv.CompressionType} for AEDAT-4. */
    public int aedat4Compression = net.sf.jaer.eventio.aedat4.dv.CompressionType.LZ4;
    /** When true, EVTS payloads are LBEV time bins instead of DV FlatBuffers. */
    public boolean lossyTimeBins;
    /** Right-shift bits when {@link #lossyTimeBins} is set. Ignored otherwise. */
    public int lossyTimeShift = net.sf.jaer.eventio.aedat4.Aedat4LossyTimeBins.SHIFT_DEFAULT;
    /**
     * When true with {@link #lossyTimeBins}, one record holds On and Off counts
     * for a pixel. Event order inside the bin is not kept. AEDAT-4 only.
     */
    public boolean lossyCollapsePolarities;
    public DavisTextEventFormatter csvFormatter = DavisTextEventFormatter.rpg();
    /** HVS sidecar APS frames as compressed PNG. */
    public boolean writeFrames = false;
    /** HVS sidecar IMU CSV. */
    public boolean writeImu = false;
    public int sensorWidth;
    public int sensorHeight;

    public String basename() {
        if (outputFile == null) {
            return "export";
        }
        String name = outputFile.getName();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name;
    }

    public File parentDir() {
        File p = outputFile != null ? outputFile.getParentFile() : null;
        return p != null ? p : new File(".");
    }

    public File framesDir() {
        return new File(parentDir(), basename() + "-frames");
    }

    public File imuFile() {
        return new File(parentDir(), basename() + "-imu.csv");
    }
}
