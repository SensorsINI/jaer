package net.sf.jaer.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

public class NvidiaDriverMismatchTest {

    private static final String PROC = "NVRM version: NVIDIA UNIX x86_64 Kernel Module  580.178.04  Tue Jul  7 12:38:21 UTC 2026\n";

    @Test
    public void kernelModuleLineYieldsTriple() {
        assertEquals("580.178.04", NvidiaDriverMismatch.kernelVersion(PROC));
        assertNull(NvidiaDriverMismatch.kernelVersion(""));
        assertNull(NvidiaDriverMismatch.kernelVersion("no module here"));
    }

    @Test
    public void libraryFileNameYieldsTriple() {
        assertEquals("580.196.07", NvidiaDriverMismatch.libraryVersion("libGLX_nvidia.so.580.196.07"));
        assertEquals("580.196.07", NvidiaDriverMismatch.libraryVersion("libnvidia-ml.so.580.196.07"));
        assertNull(NvidiaDriverMismatch.libraryVersion("libGLX_nvidia.so.0"));
        assertNull(NvidiaDriverMismatch.libraryVersion("libnvidia-ml.so.1"));
    }

    @Test
    public void differentTriplesAreAMismatch() {
        NvidiaDriverMismatch.Mismatch m = NvidiaDriverMismatch.mismatch("580.178.04", "580.196.07");
        assertEquals("580.178.04", m.kernel);
        assertEquals("580.196.07", m.userspace);
    }

    @Test
    public void sameTripleIsNotAMismatch() {
        assertNull(NvidiaDriverMismatch.mismatch("580.196.07", "580.196.07"));
        assertTrue(NvidiaDriverMismatch.sameVersion("580.196.04", "580.196.4"));
        assertNull(NvidiaDriverMismatch.mismatch(null, "580.196.07"));
        assertNull(NvidiaDriverMismatch.mismatch("580.178.04", null));
    }

    @Test
    public void symlinkChainResolvesVersionedSoname() throws Exception {
        Path dir = Files.createTempDirectory("nvidia-mismatch");
        Path real = dir.resolve("libGLX_nvidia.so.580.196.07");
        Files.writeString(real, "");
        Path soname = dir.resolve("libGLX_nvidia.so.0");
        Files.createSymbolicLink(soname, real.getFileName());
        try {
            assertEquals("580.196.07", NvidiaDriverMismatch.versionOfLibrary(soname));
            assertNull(NvidiaDriverMismatch.versionOfLibrary(dir.resolve("missing.so.0")));
        } finally {
            Files.deleteIfExists(soname);
            Files.deleteIfExists(real);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    public void liveDetectAgreesWithProcAndLibrary() {
        NvidiaDriverMismatch.Mismatch m = NvidiaDriverMismatch.detect();
        if (m != null) {
            assertFalse(NvidiaDriverMismatch.sameVersion(m.kernel, m.userspace));
        }
    }
}
