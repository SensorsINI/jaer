package net.sf.jaer.util;

import java.io.File;
import java.io.IOException;
import java.util.logging.FileHandler;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

/** Create the session directory before opening JUL's rotating file handler. */
public final class JaerTmpdirLogBootstrap extends Handler {
    private final FileHandler files;

    public JaerTmpdirLogBootstrap() throws IOException {
        File directory = JaerTmpdir.get();
        if (directory.equals(new File(JaerTmpdir.systemTmp(), JaerTmpdir.DIR_NAME))) {
            files = new FileHandler();
        } else {
            // %t/jaer can be owned by another login on a shared desktop.
            String pattern = directory.getAbsolutePath().replace("%", "%%") + "/jAER-%g.log";
            files = new FileHandler(pattern, 5 * 1024 * 1024, 5, false);
        }
    }

    @Override
    public void publish(LogRecord record) {
        files.publish(record);
    }

    @Override
    public void flush() {
        files.flush();
    }

    @Override
    public void close() {
        files.close();
    }
}
