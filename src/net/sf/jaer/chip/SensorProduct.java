package net.sf.jaer.chip;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Product identity for a concrete {@link AEChip}. The Sensor menu shows
 * {@code manufacturer:model}. The annotation is read from the class itself,
 * not from a superclass, so the menu can label a chip without constructing it.
 * <p>
 * Leave this off composite viewers ({@code FlyEye}, {@code DVS128StereoPair},
 * {@code FlyBox2Cam}) and playback-only chips ({@code DVS640}). Those menu
 * items use the simple class name.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SensorProduct {

    /** Company or lab that made the sensor, for example {@code iniVation}. */
    String manufacturer();

    /** Product model, for example {@code DAVIS346 red}. */
    String model();
}
