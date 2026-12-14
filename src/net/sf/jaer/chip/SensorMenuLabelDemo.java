package net.sf.jaer.chip;

import ch.unizh.ini.jaer.chip.flybox.FlyBox2Cam;
import ch.unizh.ini.jaer.chip.flyeye.FlyEye;
import ch.unizh.ini.jaer.chip.retina.DVS128;
import ch.unizh.ini.jaer.chip.retina.DVS640;
import ch.unizh.ini.jaer.chip.retina.DVXplorerMicro;
import ch.unizh.ini.jaer.chip.stereopsis.DVS128StereoPair;
import eu.seebetter.ini.chips.davis.DAVIS240C;
import eu.seebetter.ini.chips.davis.Davis346blue;
import eu.seebetter.ini.chips.davis.Davis346red;
import nrv.chip.NRVS5KRC1S;
import prophesee.chip.PropheseeIMX636HD;

/**
 * Checks Sensor menu labels without opening a viewer.
 * Product chips show manufacturer:model. Composites and playback-only chips
 * show the simple class name, even when they extend a named camera.
 */
public final class SensorMenuLabelDemo {

    private SensorMenuLabelDemo() {
    }

    public static void main(String[] args) {
        expect(Davis346red.class, "iniVation:DAVIS346 red");
        expect(Davis346blue.class, "SensorsINI:DAVIS346 blue");
        expect(DAVIS240C.class, "iniVation:DAVIS240C");
        expect(DVS128.class, "inilabs:DVS128");
        expect(DVXplorerMicro.class, "iniVation:DVXplorer Micro");
        expect(PropheseeIMX636HD.class, "Prophesee/SilkyCam:EVK4 HD");
        expect(NRVS5KRC1S.class, "NRV:DELTA01/DELTA10");
        expect(FlyEye.class, "FlyEye");
        expect(FlyBox2Cam.class, "FlyBox2Cam");
        expect(DVS128StereoPair.class, "DVS128StereoPair");
        expect(DVS640.class, "DVS640");
        System.out.println("SensorMenuLabelDemo ok");
    }

    private static void expect(Class<? extends AEChip> chipClass, String label) {
        String got = AEChip.sensorMenuLabel(chipClass);
        if (!label.equals(got)) {
            throw new AssertionError(chipClass.getSimpleName() + " label " + got + " != " + label);
        }
    }
}
