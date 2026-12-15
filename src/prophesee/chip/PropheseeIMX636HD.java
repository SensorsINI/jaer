package prophesee.chip;

import java.io.Serializable;

import net.sf.jaer.Description;
import net.sf.jaer.Help;
import net.sf.jaer.chip.SensorProduct;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.UsbDevice;
import net.sf.jaer.UsbDevices;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.chip.RetinaExtractor;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.TypedEvent;
import net.sf.jaer.graphics.ChipRendererDisplayMethod;
import net.sf.jaer.graphics.ChipRendererDisplayMethodRGBA;
import net.sf.jaer.graphics.DisplayMethod;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.util.VendorPrefsMigration;
import prophesee.usb.PropheseeHardwareInterface;
import prophesee.usb.evt3.Evt3Parser;
import ch.unizh.ini.jaer.chip.EventOnlyChipDisplay;
import ch.unizh.ini.jaer.chip.retina.AETemporalConstastRetina;

/**
 * One AEChip for the cameras that share the EVK4 protocol and register map:
 * Prophesee EVK4 HD and Century Arks SilkyEvCam HD (Sony IMX636), and
 * SilkyEvCam HD Lite (Sony IMX646).
 * <p>
 * HD Lite matches HD in resolution, register map, and core specs. It differs
 * in device latency and in the allowable bias ranges. A bias outside the
 * IMX646 range has little or no effect, so this class reuses the IMX636
 * settings. (Century Arks, nakago-centuryarks.)
 *
 * @see https://www.prophesee.ai/
 */
@Description("1280x720, 5um, EVT3. EVK4 HD and SilkyEvCam HD are Sony IMX636. SilkyEvCam HD Lite is Sony IMX646 and uses these same settings.")
@Help("""
<html>
One AEChip, <code>PropheseeIMX636HD</code>, covers every matching camera:
Prophesee EVK4 HD (<code>04b4:00f5</code>, Sony IMX636),
SilkyEvCam HD (<code>31f7:0003</code>, Sony IMX636),
and SilkyEvCam HD Lite (<code>31f7:0004</code>, Sony IMX646).
SilkyEvCam VGA (<code>31f7:0002</code>) is a different sensor and is not this chip.
<p>
SilkyEvCam HD Lite shares the HD resolution (1280×720), register map, and core specs.
It differs in device latency and in the allowable bias ranges.
A bias value outside the IMX646 range does not cause a problem; it has little or no effect.
jAER reuses the IMX636 bias settings for HD Lite.
</html>
""")
@DevelopmentStatus(DevelopmentStatus.Status.Stable)
@UsbDevices({
    @UsbDevice(vid = PropheseeHardwareInterface.VID, pid = PropheseeHardwareInterface.PID_EVK4_HD),
    @UsbDevice(vid = PropheseeHardwareInterface.VID_CENTURYARKS, pid = PropheseeHardwareInterface.PID_SILKYEVCAM_HD),
    @UsbDevice(vid = PropheseeHardwareInterface.VID_CENTURYARKS, pid = PropheseeHardwareInterface.PID_SILKYEVCAM_HD_LITE)
})
@SensorProduct(manufacturer = "Prophesee/SilkyCam", model = "EVK4 HD")
public class PropheseeIMX636HD extends AETemporalConstastRetina implements Serializable {

    @Override
    public String prefsNodeNameOriginal() {
        final String legacy = VendorPrefsMigration.legacyChipPrefsPackage(
                VendorPrefsMigration.LEGACY_PROPHESEE_CHIP_PACKAGE);
        return legacy != null ? legacy : super.prefsNodeNameOriginal();
    }

    public PropheseeIMX636HD() {
        setName("PropheseeIMX636HD");
        setDefaultPreferencesFileForFamily("PropheseeIMX636HD");
        setSizeX(Evt3Parser.WIDTH);
        setSizeY(Evt3Parser.HEIGHT);
        setPixelWidthUm(5);
        setPixelHeightUm(5);
        setNumCellTypes(2);
        setEventExtractor(new Extractor(this));
        setBiasgen(new PropheseeConfig(this));
        getRenderer().ensurePixmapReadyForDisplay();

        EventOnlyChipDisplay.apply(this);
    }

    @Override
    public void onRegistration() {
        super.onRegistration();
        EventOnlyChipDisplay.apply(this);
    }

    @Override
    public DisplayMethod getPreferredDisplayMethod() {
        EventOnlyChipDisplay.clearRgbaPreference(this);
        return super.getPreferredDisplayMethod();
    }

    @Override
    public void setPreferredDisplayMethod(Class<? extends DisplayMethod> clazz) {
        if (clazz == null || ChipRendererDisplayMethodRGBA.class.isAssignableFrom(clazz)) {
            EventOnlyChipDisplay.clearRgbaPreference(this);
            return;
        }
        super.setPreferredDisplayMethod(clazz);
    }

    public PropheseeIMX636HD(HardwareInterface hardwareInterface) {
        this();
        setHardwareInterface(hardwareInterface);
    }

    public class Extractor extends RetinaExtractor {

        private static final int XMASK = 0x7FF;
        private static final int YMASK = 0x7FF << 11;
        private static final int TYPEMASK = 1 << 22;

        public Extractor(AEChip chip) {
            super(chip);
            setXmask(XMASK);
            setXshift((byte) 0);
            setYmask(YMASK);
            setYshift((byte) 11);
            setTypemask(TYPEMASK);
            setTypeshift((byte) 22);
            setFlipx(false);
            setFlipy(true);
            setFliptype(false);
        }

        @Override
        public int reconstructRawAddressFromEvent(TypedEvent e) {
            return reconstructDefaultRawAddressFromEvent(e);
        }

        @Override
        synchronized public EventPacket extractPacket(AEPacketRaw in) {
            return super.extractPacket(in);
        }
    }
}
