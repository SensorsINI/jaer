package net.sf.jaer.eventio;

import java.io.IOException;

/**
 * An in-flight playback read stopped because the playhead moved (slider, jog).
 * The file channel stays open. This is not end-of-file and not a disk failure.
 */
public class PlaybackSeekAbandoned extends IOException {

    public PlaybackSeekAbandoned() {
        super("playback read abandoned for seek");
    }
}
