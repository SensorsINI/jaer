package eu.seebetter.ini.chips.davis;

import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.UsbDevice;
import net.sf.jaer.UsbDevices;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.CypressFX3;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10HardwareInterface;

/**
 * SciDVS sensor on the SciDVS-FX10 camera board (Infineon EZ-USB FX10 + XC7S50
 * FPGA running the SciDVS logic; VID 0x152A, PID 0x8415, or 0x841E with the
 * pre-release firmware).
 *
 * <p>
 * The board's FPGA produces the same libcaer stream as the FX3/ECP3 SciDVS
 * board (carried in 32-bit wide-link words that
 * {@link net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10HardwareInterface}
 * converts back), and the hardware interface emits the same raw addresses as
 * {@link net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSHardwareInterface}.
 * This class is therefore {@link SciDVS} unchanged (geometry, bias set, APS
 * first/last read-out pixel), with its own name so that the FX10 board keeps
 * separate preferences.
 * </p>
 */
@Description("SciDVS 126x112 DVS sensor on the SciDVS-FX10 board (FX10 + FPGA)")
@DevelopmentStatus(DevelopmentStatus.Status.Experimental)
@UsbDevices({
    @UsbDevice(vid = CypressFX3.VID, pid = SciDVSFX10HardwareInterface.PID_FX10),
    @UsbDevice(vid = CypressFX3.VID, pid = SciDVSFX10HardwareInterface.PID_FX10_PRERELEASE)
})
public class SciDVSFX10 extends SciDVS {

	public SciDVSFX10() {
		super();
		setName("SciDVSFX10");
	}

	public SciDVSFX10(final HardwareInterface hardwareInterface) {
		this();
		setHardwareInterface(hardwareInterface);
	}
}
