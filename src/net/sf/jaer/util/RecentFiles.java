/*
 * RecentFiles.java
 *
 * Created on October 27, 2005, 8:54 AM
 *
 * To change this template, choose Tools | Options and locate the template under
 * the Source Creation and Management node. Right-click the template and choose
 * Open. You can then make changes to the template in the Source Editor.
 */
package net.sf.jaer.util;

import java.awt.event.ActionListener;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JSeparator;

/**
 * Keeps track of recent files and folders opened.
 * @author tobi
 */
public class RecentFiles {
    transient Preferences prefs;
    ArrayList<File> fileList; // contains files and folders mixed together
    transient JMenu fileMenu;
    transient ActionListener listener;
    /** Default cap for recent files shown in the File menu. */
    public static final int DEFAULT_MAX_FILES = 10;
    /** Default cap for recent folders shown in the File menu. */
    public static final int DEFAULT_MAX_FOLDERS = 15;
    /** @deprecated use {@link #DEFAULT_MAX_FILES} / {@link #getMaxFiles()} */
    @Deprecated
    public static final int MAX_FILES = DEFAULT_MAX_FILES;
    /** @deprecated use {@link #DEFAULT_MAX_FOLDERS} / {@link #getMaxFolders()} */
    @Deprecated
    public static final int MAX_FOLDERS = DEFAULT_MAX_FOLDERS;
    public static final String PREF_MAX_FILES = "RecentFiles.maxFiles";
    public static final String PREF_MAX_FOLDERS = "RecentFiles.maxFolders";
    private int maxFiles;
    private int maxFolders;
    ArrayList<JMenuItem> fileMenuList=null;
    private static Logger log=Logger.getLogger("net.sf.jaer");

    /** Separator before recent files, between files and folders, and before Preferences. */
    private final JSeparator beforeFilesSep = new JSeparator();
    private final JSeparator beforeFoldersSep = new JSeparator();
    private final JSeparator beforePreferencesSep = new JSeparator();
    /** Disabled header above recent files and folders in the File menu. */
    private final JMenuItem recentFilesHeader = new JMenuItem("Recent files/folders");
    
    /** Creates a new instance of RecentFiles
     * @param prefs the Preferences node to store recent files in
     * @param fileMenu the File menu to load with recent files. Items are inserted
     * just above Preferences (if present) or Exit.
     * @param listener the MenuListener to call when one of the items is selected
     */
    public RecentFiles(Preferences prefs, JMenu fileMenu, ActionListener listener) {
        this.prefs=prefs;
        this.fileMenu=fileMenu;
        this.listener=listener;
        maxFiles = clampLimit(prefs.getInt(PREF_MAX_FILES, DEFAULT_MAX_FILES));
        maxFolders = clampLimit(prefs.getInt(PREF_MAX_FOLDERS, DEFAULT_MAX_FOLDERS));
        recentFilesHeader.setEnabled(false);
        getPrefs();
        fileMenuList=new ArrayList<JMenuItem>(maxFiles);
        buildMenu();
    }

    public int getMaxFiles() {
        return maxFiles;
    }

    public int getMaxFolders() {
        return maxFolders;
    }

    public void setMaxFiles(int maxFiles) {
        int n = clampLimit(maxFiles);
        if (this.maxFiles == n) {
            return;
        }
        this.maxFiles = n;
        prefs.putInt(PREF_MAX_FILES, this.maxFiles);
        pruneList();
        putPrefs();
        buildMenu();
    }

    public void setMaxFolders(int maxFolders) {
        int n = clampLimit(maxFolders);
        if (this.maxFolders == n) {
            return;
        }
        this.maxFolders = n;
        prefs.putInt(PREF_MAX_FOLDERS, this.maxFolders);
        pruneList();
        putPrefs();
        buildMenu();
    }

    /** Preferences-store and menu-display range for recent-file/folder caps. */
    public static final int MIN_LIMIT = 1, MAX_LIMIT = 50;

    private static int clampLimit(int n) {
        return Math.max(MIN_LIMIT, Math.min(MAX_LIMIT, n));
    }

    /**
     * Index at which to insert recent-file items: immediately before Preferences
     * (if present) or Exit. Keeps Exit as the last menu item.
     */
    private int getRecentFilesInsertIndex() {
        int prefsIdx = findMenuItemIndexByText("Preferences...");
        if (prefsIdx >= 0) {
            return prefsIdx;
        }
        int exitIdx = findMenuItemIndexByText("Exit");
        if (exitIdx >= 0) {
            return exitIdx;
        }
        return fileMenu.getItemCount();
    }

    private int findMenuItemIndexByText(String text) {
        for (int i = 0; i < fileMenu.getItemCount(); i++) {
            JMenuItem item = fileMenu.getItem(i);
            if (item != null && text.equals(item.getText())) {
                return i;
            }
        }
        return -1;
    }
    
    // Window-specific bookmarks stay visible even when the history limit is one.
    // They are rebuilt for the current installation, never serialized as user history.
    private final Map<File, String> shortcuts = new LinkedHashMap<>();

    public void setFolderShortcuts(Map<File, String> folders) {
        shortcuts.clear();
        folders.forEach((file, title) -> shortcuts.put(file.getAbsoluteFile(), title));
        buildMenu();
    }

    private JMenuItem folderItem(File dir, String title) {
        JMenuItem item = new JMenuItem(title);
        item.setActionCommand(dir.getPath());
        item.setToolTipText(dir.getPath());
        item.addActionListener(listener);
        return item;
    }

    private boolean buildingMenu;

    /** inserts the file items in the File menu */
    void buildMenu(){
        if (buildingMenu) {
            return;
        }
        buildingMenu = true;
        try {
            buildMenuBody();
        } finally {
            buildingMenu = false;
        }
    }

    private void buildMenuBody(){
        for(JMenuItem i:fileMenuList){
            fileMenu.remove(i);
        }
        fileMenuList.clear();
        fileMenu.remove(beforeFilesSep);
        fileMenu.remove(recentFilesHeader);
        fileMenu.remove(beforeFoldersSep);
        fileMenu.remove(beforePreferencesSep);

        ArrayList<JMenuItem> fileItems = new ArrayList<>();
        ArrayList<JMenuItem> folderItems = new ArrayList<>();
        shortcuts.forEach((file, title) -> folderItems.add(folderItem(file, title)));
        int fileIndex=0;
        int folderIndex=0;
        Map<File, FileAccessTimeout.Kind> kinds = FileAccessTimeout.classify(fileList);
        dropUnreachable(kinds);
        for(File f:fileList){
            if(f==null){
                System.err.println("RecentFiles.buildMenu(): null File in fileList");
                continue;
            }
            FileAccessTimeout.Kind k = kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING);
            if(k == FileAccessTimeout.Kind.FILE){
                String name=f.getName();
                if(fileIndex<9){
                    name=Integer.toString(fileIndex+1)+" "+f.getName();
                }
                JMenuItem item=new JMenuItem(name);
                item.setActionCommand(f.getPath());
                String path = f.getPath();
                String fname = f.getName().toLowerCase();
                if (fname.endsWith(".mp4") || fname.endsWith(".avi")) {
                    item.setToolTipText(String.format(
                            "<html>%s<p>Opens in the system video player<br>(Hold Shift and select to open folder)",
                            path));
                } else {
                    item.setToolTipText(String.format("<html>%s<p>(Hold Shift and select to open folder)", path));
                }
                item.addActionListener(listener);
                item.setMnemonic(item.getText().charAt(0));
                fileItems.add(item);
                fileIndex++;
                if(fileIndex>=maxFiles) break;
            }else if(k != FileAccessTimeout.Kind.DIRECTORY){
                log.info(String.format("File %s dis not a file or directory",f.toString()));
            }
        }
        for(File f:fileList){
            if(f==null){
                System.err.println("RecentFiles.buildMenu(): null File in fileList");
                continue;
            }
            FileAccessTimeout.Kind k = kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING);
            if (k == FileAccessTimeout.Kind.DIRECTORY && !shortcuts.containsKey(f.getAbsoluteFile())) {
                folderItems.add(folderItem(f, f.getName() + File.separator));
                folderIndex++;
                if(folderIndex>=maxFolders) break;
            }
        }

        boolean hasFiles = !fileItems.isEmpty();
        boolean hasFolders = !folderItems.isEmpty();

        // Always keep the recent-files block so File does not run Preferences/Exit
        // into the previous group when the list is empty (fresh prefs, new machine).
        // [sep] Recent files/folders [files...] [sep] folders... [sep] Preferences
        int idx = getRecentFilesInsertIndex();
        fileMenu.add(beforeFilesSep, idx++);
        fileMenu.insert(recentFilesHeader, idx++);
        if (!hasFiles && !hasFolders) {
            JMenuItem empty = new JMenuItem("No recent files");
            empty.setEnabled(false);
            fileMenu.insert(empty, idx++);
            fileMenuList.add(empty);
        } else {
            for (JMenuItem item : fileItems) {
                fileMenu.insert(item, idx++);
                fileMenuList.add(item);
            }
            if (hasFolders) {
                fileMenu.add(beforeFoldersSep, idx++);
                for (JMenuItem item : folderItems) {
                    fileMenu.insert(item, idx++);
                    fileMenuList.add(item);
                }
            }
        }
        fileMenu.add(beforePreferencesSep, idx);
    }
    
    void putPrefs(){
        try {
            // Serialize to a byte array
            ByteArrayOutputStream bos = new ByteArrayOutputStream() ;
            ObjectOutput out = new ObjectOutputStream(bos) ;
            out.writeObject(fileList);
            out.close();
            
            // Get the bytes of the serialized object
            byte[] buf = bos.toByteArray();
            prefs.putByteArray("recentFiles", buf);
        } catch (IOException e) {
            e.printStackTrace();
        }catch(IllegalArgumentException e2){
            log.warning("RecentFiles tried to store too many files in Preferences, fileList has "+fileList.size()+" files");
        }
        
    }
    
    @SuppressWarnings("unchecked")
    void getPrefs(){
        // Deserialize from a byte array
        try {
            byte[] bytes=prefs.getByteArray("recentFiles",null);
            if(bytes!=null){
                ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes));
                fileList = (ArrayList<File>) in.readObject();
                in.close();
            }else{
                fileList=new ArrayList<File>(maxFiles);
            }
        }catch(ClassCastException e){
            e.printStackTrace();
        } catch (ClassNotFoundException e) {
            e.printStackTrace();
        } catch (IOException e) {
            e.printStackTrace();
        }finally{
            if(fileList==null) fileList=new ArrayList<File>(maxFiles);
        }
    }
    
    /**
     * Add a directory to the recent-folders list without adding its parent.
     * No-op if {@code dir} is null or not a directory.
     */
    public void addFolder(File dir) {
        if (dir == null || !dir.isDirectory()) {
            log.warning("RecentFiles.addFolder(): not a directory: " + dir);
            return;
        }
        File abs = dir.getAbsoluteFile();
        fileList.removeIf(x -> x != null && samePath(x, abs));
        fileList.add(0, abs);
        pruneList();
        putPrefs();
        buildMenu();
    }

    /**
     * Snapshot of the stored recent files and folders (head first).
     */
    public List<File> snapshot() {
        if (fileList == null) {
            return List.of();
        }
        return List.copyOf(fileList);
    }

    /**
     * Drop {@code toRemove} then put {@code merged} at the head of recent files
     * (and its parent folder). One menu rebuild. Used after VCR merge so cassette
     * paths leave the File menu.
     */
    public void replaceFilesWithMerged(File merged, Iterable<File> toRemove) {
        if (toRemove != null) {
            for (File f : toRemove) {
                removeFromList(f);
            }
        }
        if (merged != null) {
            addFile(merged);
            return;
        }
        putPrefs();
        buildMenu();
    }

    /** adds files and their containing folders to list of recent files. List is pruned if too long.
     @param f a file to add
     */
    public void addFile(File f){
        if(f==null){
            log.warning("RecentFiles.addFile(): tried to add null File");
            return;
        }
        if(fileList.contains(f)) {
            fileList.remove(f);
            fileList.add(0,f); // put to head of list
        }else{
            fileList.add(0, f);
        }
        
        // add folder to list
        File parentFile=f.getParentFile();
        if(parentFile==null){
            log.warning("RecentFiles.addFile(): parent of File "+f+" is null, not adding directory");
        }else{
            if(fileList.contains(parentFile)) {
                fileList.remove(parentFile);
                fileList.add(0,parentFile); // put to head of list
            }else{
                fileList.add(0, parentFile);
            }
        }
        pruneList();
        putPrefs();
        buildMenu();
    }
    
    public void removeFile(File f){
        if (!removeFromList(f)) {
            return;
        }
        putPrefs();
        buildMenu();
    }

    private boolean removeFromList(File f) {
        if (f == null || fileList == null) {
            return false;
        }
        File abs = f.getAbsoluteFile();
        return fileList.removeIf(x -> x != null && samePath(x, abs));
    }

    private static boolean samePath(File a, File b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        return a.getAbsoluteFile().equals(b.getAbsoluteFile());
    }

    /**
     * Forget paths that timed out, are missing, or are neither file nor
     * directory. One failed probe is enough; otherwise a wedged UNC/Dropbox
     * folder is re-probed on every save dialog / menu rebuild.
     *
     * @return true if anything was removed
     */
    private boolean dropUnreachable(Map<File, FileAccessTimeout.Kind> kinds) {
        if (fileList == null || kinds == null) {
            return false;
        }
        ArrayList<File> removeList = new ArrayList<>();
        for (File f : fileList) {
            if (f == null) {
                removeList.add(f);
                continue;
            }
            FileAccessTimeout.Kind k = kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING);
            if (k != FileAccessTimeout.Kind.FILE && k != FileAccessTimeout.Kind.DIRECTORY) {
                removeList.add(f);
            }
        }
        if (removeList.isEmpty()) {
            return false;
        }
        fileList.removeAll(removeList);
        for (File f : removeList) {
            log.warning("Removing unreachable recent path " + f
                    + " (" + kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING) + ")");
        }
        putPrefs();
        return true;
    }
    
    // prunes list to maxFiles and maxFolders
    private void pruneList(){
        Map<File, FileAccessTimeout.Kind> kinds = FileAccessTimeout.classify(fileList);
        dropUnreachable(kinds);
        ArrayList<File> removeList=new ArrayList<File>();
        int nfiles=0, ndirs=0;
        for(File f:fileList){
            FileAccessTimeout.Kind k = kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING);
            if(k == FileAccessTimeout.Kind.FILE){
                nfiles++;
                if(nfiles>maxFiles){
                    removeList.add(f);
               }
            }else if(k == FileAccessTimeout.Kind.DIRECTORY){
                ndirs++;
                if(ndirs>maxFolders){
                    removeList.add(f);
                }
            }
        }
        fileList.removeAll(removeList);
    }
    
    /**
     * Existing directories from the recent list, most recent first (at most
     * {@link #getMaxFolders()}). Missing or timed-out paths are forgotten.
     */
    public List<File> getRecentFolders() {
        ArrayList<File> folders = new ArrayList<>(shortcuts.keySet());
        if (fileList == null) {
            return folders;
        }
        Map<File, FileAccessTimeout.Kind> kinds = FileAccessTimeout.classify(fileList);
        if (dropUnreachable(kinds)) {
            buildMenu();
        }
        for (File f : fileList) {
            if (f != null && !shortcuts.containsKey(f.getAbsoluteFile())
                    && kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING) == FileAccessTimeout.Kind.DIRECTORY) {
                folders.add(f);
                if (folders.size() >= shortcuts.size() + maxFolders) {
                    break;
                }
            }
        }
        return folders;
    }

    /** Returns most recent folder
     * 
     * @return most recent folder, or null if there is none
     */
    public File getMostRecentFolder(){
        List<File> folders = getRecentFolders();
        return folders.isEmpty() ? null : folders.get(0);
    }
    
    /** Returns most recent file
     * 
     * @return most recent file, or null if there is none
     */
    public File getMostRecentFile(){
        if(fileList==null || fileList.isEmpty()) return null;
        Map<File, FileAccessTimeout.Kind> kinds = FileAccessTimeout.classify(fileList);
        if (dropUnreachable(kinds)) {
            buildMenu();
        }
        for(File f:fileList){
            if(kinds.getOrDefault(f, FileAccessTimeout.Kind.MISSING) == FileAccessTimeout.Kind.FILE) return f;
        }
        return null;   
    }
    
    
}
