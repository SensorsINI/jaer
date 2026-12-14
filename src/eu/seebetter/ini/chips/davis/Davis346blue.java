package eu.seebetter.ini.chips.davis;

import java.awt.Point;

import eu.seebetter.ini.chips.DavisChip;
import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.chip.SensorProduct;
import net.sf.jaer.graphics.DavisRenderer;
import net.sf.jaer.hardwareinterface.HardwareInterface;

/**
 * Early Sensors Group DAVIS346 prototype in the blue case (typically USB 2.0 FX2).
 * Production cameras are {@link Davis346red} and {@link Davis346redColor}; they
 * inherit the same {@link DavisTowerBaseConfig} / {@link DavisUserControlPanel}.
 * APS readout on this prototype is inverted relative to the red-case cameras.
 * Recordings from the early-development class name {@code Davis346mini} play as this chip.
 */
@Description("DAVIS346 346x260 pixel APS-DVS events+frames+IMU hybrid visions sensor (HVS) with DAVIS USB 2.0 interface (blue case); early prototype used by Sensors Group")
@DevelopmentStatus(DevelopmentStatus.Status.Stable)
@SensorProduct(manufacturer = "SensorsINI", model = "DAVIS346 blue")
public class Davis346blue extends Davis346BaseCamera {
	public Davis346blue() {
		setName("Davis346blue");
		setDefaultPreferencesFileForFamily("Davis346");

		davisRenderer = new DavisRenderer(this);
		davisRenderer.setMaxADC(DavisChip.MAX_ADC);
		setRenderer(davisRenderer);

		// Inverted with respect to production red-case 346 cameras.
		setApsFirstPixelReadOut(new Point(getSizeX() - 1, 0));
		setApsLastPixelReadOut(new Point(0, getSizeY() - 1));
	}

	public Davis346blue(final HardwareInterface hardwareInterface) {
		this();
		setHardwareInterface(hardwareInterface);
	}
}
