package net.sf.jaer.hardwareinterface.usb;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.sf.jaer.hardwareinterface.usb.WindowsDriverlessUsb.UnboundUsbDevice;
import nrv.usb.NRVHardwareInterface;

/** Parser and dialog text for a camera Windows sees but libusb does not. */
public class WindowsDriverlessUsbTest {

    private static final String FX20_LINE
            = "EZ-USB FX20\tUSB\\VID_04B4&PID_00F0\\D10-B-V1-00001";

    @Test
    public void parseTabSeparatedInstanceId() {
        List<UnboundUsbDevice> devices = WindowsDriverlessUsb.parseLines(FX20_LINE + "\r\n");
        assertEquals(1, devices.size());
        UnboundUsbDevice d = devices.get(0);
        assertEquals("EZ-USB FX20", d.windowsName);
        assertEquals(0x04B4, d.vid & 0xffff);
        assertEquals(0x00F0, d.pid & 0xffff);
        assertEquals("D10-B-V1-00001", d.serial);
    }

    @Test
    public void decodeUtf16LePipeOutput() {
        byte[] utf16 = FX20_LINE.getBytes(StandardCharsets.UTF_16LE);
        assertEquals(FX20_LINE, WindowsDriverlessUsb.decodeOutput(utf16).trim());
        byte[] withBom = new byte[utf16.length + 2];
        withBom[0] = (byte) 0xFF;
        withBom[1] = (byte) 0xFE;
        System.arraycopy(utf16, 0, withBom, 2, utf16.length);
        List<UnboundUsbDevice> devices = WindowsDriverlessUsb.parseLines(
                WindowsDriverlessUsb.decodeOutput(withBom));
        assertEquals("D10-B-V1-00001", devices.get(0).serial);
    }

    @Test
    public void registryFilterKeepsNrvFx20() {
        UsbHardwareRegistry.instance().register(
                NRVHardwareInterface.VID, NRVHardwareInterface.PID_FX20, NRVHardwareInterface.class);
        UnboundUsbDevice fx20 = WindowsDriverlessUsb.parseLines(FX20_LINE).get(0);
        UnboundUsbDevice mouse = WindowsDriverlessUsb.parseLines(
                "Unknown USB\tUSB\\VID_046D&PID_C52B\\1").get(0);
        List<UnboundUsbDevice> known = WindowsDriverlessUsb.supportedOnly(List.of(mouse, fx20));
        assertEquals(1, known.size());
        assertEquals(0x00F0, known.get(0).pid & 0xffff);
    }

    @Test
    public void dialogNamesDelta10AndZadig() {
        UnboundUsbDevice fx20 = WindowsDriverlessUsb.parseLines(FX20_LINE).get(0);
        String html = WinUsbDriverHelp.driverlessHtml(List.of(fx20));
        assertTrue(html.contains("NRV DELTA10 (EZ-USB FX20)"));
        assertTrue(html.contains("04b4:00f0"));
        assertTrue(html.contains("D10-B-V1-00001"));
        assertTrue(html.contains(WinUsbDriverHelp.ZADIG_URL));
        assertTrue(html.contains("WinUSB"));
    }

    @Test
    public void windowsQueryExitsCleanlyAndParsesFx20WhenPresent() {
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return;
        }
        List<UnboundUsbDevice> devices = WindowsDriverlessUsb.query();
        assertEquals(0, WindowsDriverlessUsb.lastQueryExit());
        for (UnboundUsbDevice d : devices) {
            if ((d.vid & 0xffff) == 0x04B4 && (d.pid & 0xffff) == 0x00F0) {
                assertEquals("EZ-USB FX20", d.windowsName);
                assertTrue(d.serial.startsWith("D10"));
            }
        }
    }
}
