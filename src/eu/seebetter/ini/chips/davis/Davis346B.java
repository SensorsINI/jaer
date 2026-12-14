package eu.seebetter.ini.chips.davis;

import java.awt.Point;

import eu.seebetter.ini.chips.DavisChip;
import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.chip.SensorProduct;
import net.sf.jaer.graphics.DavisRenderer;
import net.sf.jaer.hardwareinterface.HardwareInterface;

/**
 * Experimental INI motherboard DAVIS346 used during early development.
 * Prefer {@link Davis346red} for the common iniVation red-case camera.
 */
@Deprecated
@Description("DAVIS346 experimental INI motherboard (deprecated; use Davis346red)")
@DevelopmentStatus(DevelopmentStatus.Status.Experimental)
@SensorProduct(manufacturer = "SensorsINI", model = "DAVIS346B")
public class Davis346B extends Davis346BaseCamera {
	public Davis346B() {
		setName("Davis346B");
		setDefaultPreferencesFile(null);

		davisRenderer = new DavisRenderer(this);
		davisRenderer.setMaxADC(DavisChip.MAX_ADC);
		setRenderer(davisRenderer);

		setApsFirstPixelReadOut(new Point(0, getSizeY() - 1));
		setApsLastPixelReadOut(new Point(getSizeX() - 1, 0));
	}

	public Davis346B(final HardwareInterface hardwareInterface) {
		this();
		setHardwareInterface(hardwareInterface);
	}
}
