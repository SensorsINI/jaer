package net.sf.jaer.graphics;

import net.sf.jaer.util.JaerUserFiles;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import net.sf.jaer.util.FileAccessTimeout;
import net.sf.jaer.util.RecentFiles;
import net.sf.jaer.util.RecentFoldersComboAccessory;
import net.sf.jaer.util.RecordingDiskSpace;

/**
 * Directory chooser for an alternate recording location. The accessory shows
 * usable space of the selected folder in human units.
 */
public final class RecordingFolderChooser {

    private RecordingFolderChooser() {
    }

    /**
     * Modal folder chooser. Returns a directory with at least
     * {@link RecordingDiskSpace#MIN_FREE_BYTES} free, or {@code null} if the
     * user cancels. Approve button is {@code Record here}.
     */
    public static File chooseFolder(Component parent, File startDir, RecentFiles recentFiles) {
        return chooseFolder(parent, startDir, recentFiles, "Record here",
                "Choose recording folder (need at least "
                + RecordingDiskSpace.minFreeSpaceLabel() + " free)");
    }

    /**
     * Same as {@link #chooseFolder(Component, File, RecentFiles)} with a custom
     * approve button and dialog title (preferences vs start-recording prompt).
     */
    public static File chooseFolder(Component parent, File startDir, RecentFiles recentFiles,
            String approveText, String dialogTitle) {
        File initial = startDir != null ? startDir : JaerUserFiles.recordings();
        String approve = (approveText == null || approveText.isEmpty()) ? "OK" : approveText;
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setMultiSelectionEnabled(false);
        chooser.setDialogTitle(dialogTitle != null ? dialogTitle
                : "Choose recording folder (need at least "
                + RecordingDiskSpace.minFreeSpaceLabel() + " free)");
        chooser.setCurrentDirectory(initial);
        chooser.setSelectedFile(initial);
        chooser.setApproveButtonText(approve);
        FreeSpaceAccessory space = new FreeSpaceAccessory(chooser);
        JPanel accessory = new JPanel();
        accessory.setLayout(new BoxLayout(accessory, BoxLayout.Y_AXIS));
        space.setAlignmentX(Component.LEFT_ALIGNMENT);
        accessory.add(space);
        if (recentFiles != null) {
            accessory.add(Box.createVerticalStrut(8));
            RecentFoldersComboAccessory recent = new RecentFoldersComboAccessory(
                    recentFiles, chooser, space::refresh);
            recent.setAlignmentX(Component.LEFT_ALIGNMENT);
            accessory.add(recent);
        }
        accessory.add(Box.createVerticalGlue());
        chooser.setAccessory(accessory);
        // Aqua packs this chooser to 550px and puts the accessory on the left.
        // An unwrapped path is wider than that, so the folder list on the right
        // gets zero width unless the dialog is opened wider than the accessory.
        chooser.setPreferredSize(new Dimension(880, 480));

        while (true) {
            int ret = chooser.showDialog(parent, approve);
            if (ret != JFileChooser.APPROVE_OPTION) {
                return null;
            }
            File dir = resolveChosenDirectory(chooser.getCurrentDirectory(), chooser.getSelectedFile());
            if (dir == null) {
                JOptionPane.showMessageDialog(parent,
                        "That is not a usable folder. Choose another location.",
                        "Recording folder", JOptionPane.WARNING_MESSAGE);
                continue;
            }
            long free = RecordingDiskSpace.usableBytes(dir);
            if (free >= RecordingDiskSpace.MIN_FREE_BYTES) {
                return dir;
            }
            JOptionPane.showMessageDialog(parent,
                    "<html>Folder <code>" + dir.getAbsolutePath() + "</code><br>has only "
                    + RecordingDiskSpace.formatBytes(free) + " free.<br>Need at least "
                    + RecordingDiskSpace.minFreeSpaceLabel() + " to record.</html>",
                    "Not enough free space", JOptionPane.WARNING_MESSAGE);
        }
    }

    /**
     * Directory accepted by Use this folder.
     * <p>
     * On macOS Aqua a custom approve button keeps the filename field. Opening
     * already inside a folder puts that folder's name in the field
     * ({@code setSelectedFile} on a directory). Approve then resolves the name
     * under the open folder, so {@code flybox} becomes {@code flybox/flybox}.
     * That child is not the folder on screen. A different existing directory
     * (go up one level; the field still names the child) is left as chosen.
     */
    static File resolveChosenDirectory(File current, File selected) {
        File open = FileAccessTimeout.directoryOrNull(current);
        if (open != null && isNameOfOpenFolder(open, selected)) {
            return open;
        }
        File dir = selected != null ? selected : open;
        if (dir != null && FileAccessTimeout.isFile(dir)) {
            dir = dir.getParentFile();
        }
        return FileAccessTimeout.directoryOrNull(dir);
    }

    /**
     * True when {@code selected} is {@code open/open.getName()}, the path Aqua
     * builds by resolving the open folder's own name against itself.
     */
    private static boolean isNameOfOpenFolder(File open, File selected) {
        if (selected == null || !selected.getName().equals(open.getName())) {
            return false;
        }
        File parent = selected.getParentFile();
        return parent != null && parent.equals(open);
    }

    static final class FreeSpaceAccessory extends JPanel implements PropertyChangeListener {

        private final JFileChooser chooser;
        private final JLabel label;

        FreeSpaceAccessory(JFileChooser chooser) {
            this.chooser = chooser;
            setLayout(new BorderLayout());
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createTitledBorder("Free space"),
                    BorderFactory.createEmptyBorder(4, 8, 8, 8)));
            label = new JLabel();
            label.setFont(label.getFont().deriveFont(Font.PLAIN, 12f));
            add(label, BorderLayout.NORTH);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            chooser.addPropertyChangeListener(this);
            refresh();
        }

        /** Keep the left column narrow so Aqua's folder list stays visible. */
        static final int COLUMN_WIDTH = 280;

        @Override
        public Dimension getMaximumSize() {
            Dimension p = getPreferredSize();
            return new Dimension(COLUMN_WIDTH, p.height);
        }

        @Override
        public Dimension getPreferredSize() {
            Dimension p = super.getPreferredSize();
            return new Dimension(COLUMN_WIDTH, p.height);
        }

        void refresh() {
            File dir = chooser.getSelectedFile();
            if (dir == null) {
                dir = chooser.getCurrentDirectory();
            }
            if (dir != null && !dir.isDirectory()) {
                File parent = dir.getParentFile();
                if (parent != null) {
                    dir = parent;
                }
            }
            long free = RecordingDiskSpace.usableBytes(dir);
            boolean enough = free >= RecordingDiskSpace.MIN_FREE_BYTES;
            String path = dir != null ? dir.getAbsolutePath() : "(none)";
            label.setText("<html><body style='width:240px'>Selected folder:<br>" + escape(path)
                    + "<br><b>" + RecordingDiskSpace.formatBytes(free) + " free</b>"
                    + " (need " + RecordingDiskSpace.minFreeSpaceLabel() + ")</body></html>");
            label.setForeground(enough ? new Color(0x1B5E20) : new Color(0xB71C1C));
        }

        @Override
        public void propertyChange(PropertyChangeEvent evt) {
            String p = evt.getPropertyName();
            if (JFileChooser.DIRECTORY_CHANGED_PROPERTY.equals(p)
                    || JFileChooser.SELECTED_FILE_CHANGED_PROPERTY.equals(p)) {
                refresh();
            }
        }

        private static String escape(String s) {
            if (s == null) {
                return "";
            }
            return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        }
    }
}
