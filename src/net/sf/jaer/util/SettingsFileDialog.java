package net.sf.jaer.util;

import java.awt.Component;
import java.awt.event.ActionListener;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.logging.Logger;
import java.util.prefs.Preferences;
import javax.swing.JFileChooser;
import javax.swing.JMenu;
import javax.swing.JOptionPane;
import net.sf.jaer.JaerConstants;

/** Shared chooser behavior for hardware, filter chains and individual filters. */
public final class SettingsFileDialog {
    private SettingsFileDialog() {}

    /** Never import another machine's chooser history from a chip or filter XML. */
    public static Preferences history(Preferences chip, JaerUserFiles.Settings settings) {
        return JaerConstants.PREFS_ROOT.node("recentSettings").node(settings.name()).node(chip.name());
    }

    public static RecentFiles recentFiles(Preferences chip, JMenu menu, ActionListener listener,
            JaerUserFiles.Settings settings, File factory) {
        RecentFiles recent = new RecentFiles(history(chip, settings), menu, listener);
        String kind = settings == JaerUserFiles.Settings.DEVICE ? "bias settings" : "filter settings";
        var folders = new LinkedHashMap<File, String>();
        if (factory.isDirectory()) {
            folders.put(factory, "Factory " + kind + " (read-only)…");
        }
        try {
            folders.put(settings.saveDirectory(factory), "My " + kind + "…");
        } catch (IOException e) {
            Logger.getLogger("net.sf.jaer").warning(e.toString());
        }
        recent.setFolderShortcuts(folders);
        return recent;
    }

    public static void select(JFileChooser chooser, File location) {
        if (location.isDirectory()) {
            chooser.setCurrentDirectory(location);
        } else {
            chooser.setSelectedFile(location.getAbsoluteFile());
        }
    }

    static JFileChooser xmlChooser(JaerUserFiles.Settings settings, File previous) throws IOException {
        JFileChooser chooser = new JFileChooser(settings.saveDirectory(previous));
        chooser.setFileFilter(new XMLFileFilter());
        if (previous != null && previous.isFile() && JaerUserFiles.xmlFile(previous).equals(previous)) {
            chooser.setSelectedFile(new File(chooser.getCurrentDirectory(), previous.getName()));
        }
        return chooser;
    }

    public static File chooseXml(Component parent, JaerUserFiles.Settings settings, File previous,
            String title) throws IOException {
        JFileChooser chooser = xmlChooser(settings, previous);
        chooser.setDialogTitle(title);
        while (chooser.showSaveDialog(parent) == JFileChooser.APPROVE_OPTION) {
            File file = JaerUserFiles.xmlFile(chooser.getSelectedFile());
            try {
                JaerUserFiles.checkDestination(file);
            } catch (IOException e) {
                JOptionPane.showMessageDialog(parent, e.getMessage(), title, JOptionPane.WARNING_MESSAGE);
                continue;
            }
            if (!file.exists() || JOptionPane.showConfirmDialog(parent, "Replace " + file + "?",
                    title, JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
                return file;
            }
        }
        return null;
    }
}
