package net.sf.jaer.hardwareinterface.usb;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.DVXplorerFX3HardwareInterface;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.DVXplorerMicroFX3HardwareInterface;

/**
 * Headless checks: Interface menu must not {@code LibUsb.open} an already-open
 * FX3 (EDT hang / CypressFX3 ghost), chip selection stays on the EDT, and
 * Davis → None → Davis close/reopen order is preserved. Cannot drive the
 * Swing EDT; those contracts are source order.
 * Run after {@code ant compile}:
 * {@code java -cp build/classes;jars/*;lib/* net.sf.jaer.hardwareinterface.usb.UsbEnumerationSafetyDemo}
 */
public final class UsbEnumerationSafetyDemo {

    private static int assertions;

    private UsbEnumerationSafetyDemo() {
    }

    public static void main(String[] args) throws Exception {
        testSamePhysicalDeviceNullSafe();
        testCypressToStringDoesNotOpen();
        testFx3FactoryListsWithoutOpen();
        testViewerSkipsOpenDeviceByIdentity();
        testViewerSelectsOnEdtWithFriendlyLabels();
        testUsbTransferSubmitHandshake();
        testDavisNoneDavisReopenSequence();
        testHotplugUnplugDoesNotBlockReplug();
        testChipSwitchKeepsHotplugListener();
        testNrvClaimAfterHotplug();
        testNrvQuiesceStreamingForUsbRestart();
        testFactoryCacheDoesNotWaitForScan();
        testWindowsUsbPollSchedule();
        testRememberLastInterfaceMap();
        testUsbOpenSerializer();
        testSessionCameraOpenCoordinator();
        testDvxClassicVsMicroTypes();
        testUsbResetClosesAllInterfaces();
        testFx2AeReaderClosesOffReaderThread();
        testCtrlWAbortsActivityNotViewer();
        testRecordingStopStaysEnabledWithoutOpenCamera();
        testRecordingSleepResumeOffersSave();
        testLiveSemaphoreOffersForceQuit();
        testFlyEyePairClaimDoesNotOpenUsb();
        System.out.println("USB_ENUMERATION_SAFETY ASSERTIONS=" + assertions);
        System.out.println("USB_ENUMERATION_SAFETY PASS");
    }

    private static void testSamePhysicalDeviceNullSafe() {
        require(!UsbIds.samePhysicalDevice(null, null), "null devices are not the same");
        require(UsbIds.libUsbDevice(null) == null, "null hw has no libusb device");
        require(UsbIds.readDeviceDescriptor(null) == null, "null libusb device has no descriptor");
        require(!UsbIds.descriptorReadable(null), "null DeviceDescriptor is not readable");
        require("USB".equals(UsbIds.unopenedLabel(null, null).trim())
                || UsbIds.unopenedLabel(null, "USB").startsWith("USB"),
                "unopened label with null hw does not throw");
        require(Files.exists(Paths.get("src", "net", "sf", "jaer", "hardwareinterface",
                "CompositeHardwareInterface.java")),
                "CompositeHardwareInterface unwraps stereo/FlyEye for claim checks");
    }

    private static void testFlyEyePairClaimDoesNotOpenUsb() throws Exception {
        String usbIds = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "UsbIds.java"), StandardCharsets.UTF_8);
        require(usbIds.contains("CompositeHardwareInterface"),
                "UsbIds.samePhysicalDevice unwraps composite stereo/FlyEye children");
        require(usbIds.contains("public static HardwareInterface[] components("),
                "UsbIds.components lists wrapper children without LibUsb.open");
        String flyHw = Files.readString(Paths.get("src", "ch", "unizh", "ini", "jaer",
                "chip", "flyeye", "FlyEyeHardwareInterface.java"), StandardCharsets.UTF_8);
        require(flyHw.contains("getCachedNumInterfacesAvailable()"),
                "FlyEye pair claim uses the enumeration snapshot, not a USB scan");
        require(flyHw.contains("claimUnusedDvs128Pair"),
                "FlyEye claims two unused DVS128 wrappers");
        require(!methodBody(Paths.get("src", "ch", "unizh", "ini", "jaer", "chip", "flyeye",
                "FlyEyeHardwareInterface.java"),
                "public static FlyEyeHardwareInterface claimUnusedDvs128Pair",
                "private static boolean takenByOtherViewer")
                .contains(".open()"),
                "FlyEye claim must not LibUsb.open; ViewLoop opens the composite");
        String flyChip = Files.readString(Paths.get("src", "ch", "unizh", "ini", "jaer",
                "chip", "flyeye", "FlyEye.java"), StandardCharsets.UTF_8);
        require(flyChip.contains("@UsbDevices({})"),
                "FlyEye does not inherit DVS128 auto-offer for a single camera");
        require(flyHw.contains("getAssignedHardwareInterface()"),
                "FlyEye pair claim must not call getHardwareInterface (StackOverflowError)");
        require(flyChip.contains("getAeViewer() != null"),
                "FlyEye.getHardwareInterface must not claim during AEChip construction");
        String viewer = Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics",
                "AEViewer.java"), StandardCharsets.UTF_8);
        require(viewer.contains("runWithHardwareClaim("),
                "FlyEye pair bind shares HARDWARE_CLAIM_LOCK with autobind");
        require(viewer.contains("chip instanceof FlyEye && FlyEyeHardwareInterface.isDvs128Monitor(hw)"),
                "ensureChip must not switch FlyEye back to DVS128 on unique @UsbDevices match");
        require(viewer.contains("getAssignedHardwareInterface()"),
                "claim checks must not call FlyEye.getHardwareInterface (pair claim / StackOverflowError)");
        require(flyHw.contains("assignEyesBySerialAndPref"),
                "FlyEye assigns left/right from USB serial after open (not bus/addr)");
        require(flyHw.contains("isEyesSwapped()"),
                "FlyEye applies swap-eyes pref after serial order");
        require(flyChip.contains("!SwingUtilities.isEventDispatchThread()"),
                "FlyEye.getHardwareInterface must not claim a pair on the EDT");
        require(flyChip.contains("bindingPair"),
                "FlyEye bind must not re-enter from DVS128.update (StackOverflowError)");
        require(flyChip.contains("isUnusableAfterUnplug()"),
                "claimed-but-closed FlyEye pair must stay until ViewLoop opens it");
        require(flyHw.contains("isUnusableAfterUnplug"),
                "FlyEye drops a pair only after a child lost IN, not because !isOpen()");
        require(flyChip.contains("timestampMaster"),
                "FlyEye timestamp-master pref chooses sync-cable master or independent clocks");
        require(flyHw.contains("TIMESTAMP_RESET_TRIES"),
                "FlyEye open retries timestamp reset on both cameras");
        require(flyHw.contains("TIMESTAMP_ALIGN_US"),
                "FlyEye confirms reset when PacketBundle timestamps are within 10 ms");
        require(flyHw.contains("no polarity packets yet to measure"),
                "FlyEye timestamp reset must accept both firmware resets without polarity");
        require(flyHw.contains("resetEventsOnly"),
                "FlyEye must not warn when both cameras reset but polarity is still empty");
        require(flyChip.contains("adoptDvs128BiasesIfUninitialized"),
                "FlyEye must copy DVS128 pots when FlyEye prefs are all-zero");
        require(flyChip.contains("imported factory biases from"),
                "FlyEye imports deviceSettings/DVS128/FlyEye.xml when pots are zero");
        require(flyChip.contains("timestampMaster != TimestampMaster.NONE"),
                "FlyEye must not warn about timestamp master when Left/Right is already set");
        require(flyChip.contains("adopted DVS128 bias values"),
                "FlyEye logs when it adopts DVS128 bias values");
        String flyXml = Files.readString(Paths.get("deviceSettings", "DVS128", "FlyEye.xml"),
                StandardCharsets.UTF_8);
        require(flyXml.contains("name=\"FlyEye\""),
                "factory FlyEye.xml must import into /jaer/chips/FlyEye");
        require(flyXml.contains("IPot.Pr"),
                "factory FlyEye.xml must include DVS128 IPot values");
        require(!flyXml.contains("/home/"),
                "factory FlyEye.xml must not include machine paths");
        require(flyHw.contains("timestamp-master settings"),
                "FlyEye INFO-logs left/right syncEventEnabled after applying timestamp master");
        require(flyHw.contains("both DVS128s are timestamp masters"),
                "without Timestamp master, both cameras emit reset events (right must not stay slave)");
        String flyRen = Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics",
                "FlyEyeRenderer.java"), StandardCharsets.UTF_8);
        require(flyRen.contains("isSpecial()"),
                "FlyEyeRenderer must not pixmap-index special events (x=-1 OOB)");
        require(flyRen.contains("updateEventMapsByPolarity"),
                "FlyEye GrayLevel/RedGreen/RedBlue must use DVS ON/OFF coloring on both eyes");
        require(!flyRen.contains("isRight()"),
                "FlyEyeRenderer must not paint left as green and right as red");
        require(flyChip.contains("super(chip)"),
                "FlyEye extractor is bound to the panoramic chip, not a dummy DVS128");
        require(!flyChip.contains("SYNC_EVENT_BITMASK"),
                "FlyEye extract must not treat stereo bit 15 as DVS128 sync (right eye x=-1 OOB)");
        String stopRec = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics",
                "AEViewer.java"),
                "synchronized public File stopRecording(boolean confirmFilename, String autoStopMessage) {",
                "private File relocateRecordingFile(File dest) {");
        require(stopRec.contains("if (confirmFilename) {"),
                "single-viewer recording with File sync on must still show Save As");
        require(!stopRec.contains("!jaerViewer.isSyncEnabled()"),
                "isSyncEnabled must not hide the Save As dialog");
        String dvsUpdate = methodBody(Paths.get("src", "ch", "unizh", "ini", "jaer",
                "chip", "retina", "DVS128.java"),
                "public void update(Observable o, Object arg) {",
                "private void enableDVS128Menu");
        require(dvsUpdate.contains("getAssignedHardwareInterface()"),
                "DVS128.update must not call getHardwareInterface (FlyEye pair claim / StackOverflowError)");
        require(!dvsUpdate.contains("getHardwareInterface()"),
                "DVS128.update observer must use getAssignedHardwareInterface");
        String dvsMenu = methodBody(Paths.get("src", "ch", "unizh", "ini", "jaer",
                "chip", "retina", "DVS128.java"),
                "private void enableDVS128Menu(boolean yes) {",
                "public void onDeregistration() {");
        require(dvsMenu.contains("includeTimestampMasterMenuItem()"),
                "DVS128 Timestamp master menu must be added even when hardware is not open yet");
        require(!dvsMenu.contains("if (getHardwareInterface() instanceof HasSyncEventOutput)"),
                "DVS128 Timestamp master must not wait for HasSyncEventOutput at menu-build time");
        String fx2 = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx2libusb", "CypressFX2.java"),
                StandardCharsets.UTF_8);
        require(fx2.contains("inEndpointLost"),
                "DVS128 unplug must not retry IN enable (Windows native hang)");
        require(fx2.contains("markUsbInLost()"),
                "USB IN STALL must set inEndpointLost before any vendor request");
        require(methodBody(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx2libusb", "CypressFX2.java"),
                "protected synchronized void disableINEndpoint() {",
                "public PropertyChangeSupport getReaderSupport()")
                .contains("if (inEndpointLost"),
                "disableINEndpoint must skip vendor request after unplug (poll_windows.c fd != NULL)");
        require(fx2.contains("releaseAbandonedNativeHandle"),
                "unplug stashes native handle; pair close LibUsb.close after both readers stop");
        require(fx2.contains("isUnopenableAfterUnplug"),
                "FlyEye claim skips DVS128 wrappers whose IN was lost");
        String stereoClose = methodBody(Paths.get("src", "net", "sf", "jaer",
                "stereopsis", "StereoPairHardwareInterface.java"),
                "public void close (){",
                "public void open ()");
        require(stereoClose.contains("stopUsbReadersQuiet"),
                "FlyEye/stereo close stops both USB readers before LibUsb.close");
        require(stereoClose.contains("releaseAbandoned"),
                "FlyEye/stereo close LibUsb.close abandoned handles after readers stop");
        require(viewer.contains("dropped pair so WAITING can claim current DVS128s"),
                "FlyEye ACCESS must not set nullInterface (2nd DVS128 never bound)");
        require(viewer.contains("factoryCacheHasSingleDevice"),
                "composite still-plugged requires every child on the bus");
        String fx2IsOpen = methodBody(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx2libusb", "CypressFX2.java"),
                "public boolean isOpen() {",
                "final public int getTimestampTickUs()");
        require(!fx2IsOpen.contains("synchronized"),
                "FX2 isOpen must not take the USB monitor (Interface menu during hung IN enable)");
        String dvs128Usb = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx2libusb",
                "CypressFX2LibUsbDVS128HardwareInterface.java"), StandardCharsets.UTF_8);
        require(dvs128Usb.contains("final int sxm = 127"),
                "DVS128 USB demux decodes native 128 width (not panoramic FlyEye sizeX)");
    }

    private static void testCypressToStringDoesNotOpen() throws Exception {
        String toString = methodBody(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java"),
                "public String toString()",
                "public Device getLibUsbDevice()");
        require(!toString.contains("open_minimal_close()"),
                "CypressFX3.toString must not LibUsb.open for menu labels");
        require(toString.contains("UsbIds.unopenedLabel")
                || toString.contains("friendlyUnopenedTypeName"),
                "unopened FX3 label uses VID/PID without claiming the device");
        require(toString.contains("catch (RuntimeException"),
                "CypressFX3.toString must not throw after unplug (Welcome killed ViewLoop)");
        String ensure = methodBody(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java"),
                "public void ensureUsbDeviceDescriptor() {",
                "private short usbDescriptorShort");
        require(ensure.contains("UsbIds.readDeviceDescriptor"),
                "FX3 descriptor fill must not leave an uninitialized usb4java DeviceDescriptor");
        require(ensure.contains("UsbIds.descriptorReadable"),
                "FX3 must drop a DeviceDescriptor whose native pointer is dead");
    }

    private static void testFx3FactoryListsWithoutOpen() throws Exception {
        String list = methodBody(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "LibUsb3HardwareInterfaceFactory.java"),
                "private List<Device> buildCompatibleDevicesList()",
                "public USBInterface getFirstAvailableInterface()");
        require(!list.contains("LibUsb.open("),
                "FX3 factory must not LibUsb.open during USB scan");
        String fx3Factory = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "LibUsb3HardwareInterfaceFactory.java"),
                StandardCharsets.UTF_8);
        require(fx3Factory.contains("UsbIds.mergeLibUsbDeviceScan("),
                "FX3 factory refresh must keep Device refs by bus/addr, not Device.equals");
        require(Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                StandardCharsets.UTF_8).contains("USB still enumerated after close"),
                "closed wrapper still on the bus must not map-autobind in a loop");
        require(Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                StandardCharsets.UTF_8).contains("retry bind on next WAITING poll"),
                "still-enumerated close must not set nullInterface (cameras stayed WAITING)");
    }

    private static void testViewerSkipsOpenDeviceByIdentity() throws Exception {
        String menu = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                "public void buildInterfaceMenu(JMenu interfaceMenu, boolean forceUsbRescan)",
                "private volatile List<String> interfaceMenuDeviceLabels");
        require(menu.contains("UsbIds.samePhysicalDevice(hw, chip.getAssignedHardwareInterface())"),
                "Interface menu skips the already-open camera by USB bus/addr");
        require(menu.contains("interfaceChoiceLabel(hw, i)"),
                "Interface menu labels include other-viewer claims");
        require(menu.contains("viewerClaimingHardware(hw)"),
                "Interface menu marks cameras already bound in another AEViewer");
        require(menu.contains("already open"),
                "Interface menu disables factory wrappers that already have a USB handle");
        require(!menu.contains("hw.toString().equals(chip.getHardwareInterface().toString())"),
                "menu skip is not product-string equality (ghost CypressFX3)");
    }

    private static void testViewerSelectsOnEdtWithFriendlyLabels() throws Exception {
        String src = Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                StandardCharsets.UTF_8);
        require(!src.contains("openSelectedHardwareInterfaceOffEdt("),
                "Interface selection must not abandon chip chooser off the EDT");
        require(src.contains("Stop WAITING from rebinding"),
                "USB open ACCESS must stop auto-rebind (None until user picks Interface)");
        require(!src.contains("openSelectedHardwareInterfaceOffEdt"),
                "no off-EDT selector that abandons the AEChip chooser");
        require(src.contains("interfaceMenuLabel(hw)"),
                "Interface menu uses AEChip-family labels for newbies");
        require(src.contains("chipFamilyMenuLabel("),
                "Davis346 variants collapse to a readable family name");
        String action = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                "public void buildInterfaceMenu(JMenu interfaceMenu, boolean forceUsbRescan)",
                "private volatile List<String> interfaceMenuDeviceLabels");
        require(action.contains("getCachedNumInterfacesAvailable()"),
                "Interface menu must not scan USB on the EDT");
        require(action.contains("Refresh to rescan USB"),
                "Interface menu points users at Refresh instead of scanning");
        require(!action.contains("markUsbEnumerationDirty()"),
                "opening the Interface menu must not dirty/rescan USB");
        require(action.contains("ensureChipCompatibleWithLiveDevice(hw)"),
                "Davis / SciDVS chooser runs on the EDT during Interface selection");
        require(action.contains("bindLiveHardwareIfCompatible(bind,"),
                "selected interface is bound on the EDT so ViewLoop can go LIVE");
        require(action.indexOf("hardwareSwitchInProgress = false")
                < action.indexOf("interruptViewloop();"),
                "interruptViewloop runs after switch flag clears, not during bind");
        require(action.contains("HARDWARE_CLOSE_JOIN_MS"),
                "Prophesee ISSD close uses the 20 s join, not the 3 s watcher");
        require(action.contains("requestOpenAbort()")
                || action.contains("isOpenInProgress()"),
                "Interface switch aborts an in-progress Prophesee open (not only isOpen)");
        String ensure = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                "public void ensureChipCompatibleWithLiveDevice(HardwareInterface hw)",
                "private Class<? extends AEChip> loadRememberedLiveChip");
        require(!ensure.contains("probeSciDVSByFpgaGeometry()"),
                "ensureChip must not open USB to distinguish SciDVS from Davis346");
        require(ensure.contains("if (currentIsMatch)")
                && ensure.indexOf("if (currentIsMatch)")
                < ensure.indexOf("showOptionDialog"),
                "Davis red/blue/SciDVS chooser must not appear when current AEChip already matches");
        require(ensure.contains("liveChipOfferDeclinedKeys")
                && ensure.contains("not asking again until Interface is selected"),
                "Cancel on the AEChip chooser must not re-show on the next WAITING poll");
        require(ensure.contains("UsbIds.enumerationKey(hw)"),
                "AEChip chooser shows VID/PID and bus/addr");
        require(ensure.contains("liveChipPrefStorageKey("),
                "remembered AEChip prefs must clamp keys to Preferences.MAX_KEY_LENGTH");
        require(ensure.contains("liveChipChooserPrefKey"),
                "OK stores the AEChip dialog default without USB device address");
        String promptKey = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics",
                "AEViewer.java"),
                "private String liveDevicePromptKey(HardwareInterface hw, UsbIds.Pair ids)",
                "private void addChipClassesToMenu");
        require(promptKey.contains("UsbIds.prefsKey(hw)"),
                "liveDevicePromptKey must not store enumerationKey in Java Preferences");
        require(src.contains("SciDVS.class.getName()"),
                "SciDVS is a default AEChip for the shared Davis346 VID/PID");
        require(src.contains("jaer-aemon-open"),
                "aemon.open runs on a worker so ViewLoop can abandon a stuck open");
        require(src.contains("unbindAbandonedHardware("),
                "timed-out open unbinds the hung wrapper instead of retrying close/open");
        String fx3Src = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java"),
                StandardCharsets.UTF_8);
        require(fx3Src.contains("skipping USB string descriptors"),
                "CypressFX3 open must not issue USB string-descriptor transfers");
        require(fx3Src.contains("abortFailedOpen()"),
                "failed FX3 open must release the libusb handle (close() no-ops if !isOpened)");
        String dvxOpen = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                        "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"),
                "synchronized public void open() throws HardwareInterfaceException {",
                "public synchronized void spiConfigSend(");
        require(!dvxOpen.contains("cleanupCx3DataBuffers()"),
                "DVXplorer open must not VR_DATA_CLEANUP 0xC6 (native hang)");
        require(!dvxOpen.contains("dvxConfig()"),
                "DVXplorer dvxConfig runs after USB open returns, not inside open()");
        require(dvxOpen.contains("waitForDataEndpoints()"),
                "Mini/Micro open waits for bulk IN 0x82 after claim (hotplug SuperSpeed)");
        String waitEps = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                        "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"),
                "private void waitForDataEndpoints() throws HardwareInterfaceException {",
                "synchronized public void open() throws HardwareInterfaceException {");
        require(waitEps.contains("AE_MONITOR_ENDPOINT_ADDRESS"),
                "endpoint wait looks for bulk IN 0x82");
        require(waitEps.contains("CX3_DEBUG_ENDPOINT"),
                "endpoint wait looks for IMU interrupt 0x81");
        require(waitEps.contains("setInterfaceAltSetting"),
                "endpoint wait selects the alt-setting that has bulk IN");
        require(waitEps.contains("LIBUSB_ERROR_NOT_FOUND"),
                "missing 0x82 fails open instead of starting a dead AEReader");
        require(Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb",
                "DVXplorerFX3HardwareInterface.java"), StandardCharsets.UTF_8)
                .contains("skipping VR_DATA_CLEANUP 0xC6"),
                "CX3 buffer cleanup must not issue vendor 0xC6");
        String spiIn = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                        "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"),
                "public synchronized int spiConfigReceive(final short moduleAddr, final short paramAddr)",
                "synchronized public void setPowerDown");
        require(spiIn.contains("skipping SPI IN on Mini/Micro firmware"),
                "firmware 10+ must not LibUsb SPI IN (native hang / UI freeze)");
        require(!spiIn.contains("sendVendorRequestIN("),
                "next-gen spiConfigReceive must not issue 8-byte vendor IN");
        String spiOut = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                        "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"),
                "static boolean isNextGenStreamingParam",
                "public synchronized int spiConfigReceive(final short moduleAddr, final short paramAddr)");
        require(spiOut.contains("skipping SPI OUT on Mini/Micro firmware"),
                "firmware 10+ must not 8-byte SPI OUT for DVS_FLATTEN (hung open 8 s)");
        require(spiOut.contains("sendNextGenDvsRun("),
                "Mini/Micro DVS_RUN uses 8-byte SPI (4-byte stalled PIPE 8:58:38)");
        require(spiOut.contains("new byte[8]"),
                "firmware 10 DVS_RUN payload is 8 bytes");
        require(!spiOut.contains("Mini/Micro 4-byte SPI OUT"),
                "firmware 10 DVS_RUN must not use 4-byte wLength");
        require(spiOut.contains("DVX_IMU_RUN_ACCELEROMETER"),
                "Mini/Micro IMU_RUN_* uses 8-byte SPI like DVXplorerM (not skipped)");
        require(spiOut.contains("DVX_IMU_GYRO_DATA_RATE"),
                "Mini/Micro BMI160 gyro ODR uses 8-byte SPI (c6ec5a073 skip froze gyros)");
        require(spiOut.contains("FPGA_IMU"),
                "next-gen streaming params include MODULE_IMU=3");
        require(spiOut.contains("DVS_EFPS_S5K231Y"),
                "Mini/Micro ReadoutFPS uses 8-byte DVS_EFPS_S5K231Y (was skipped)");
        require(spiOut.contains("SPI OUT confirmed"),
                "Mini/Micro DVS bias SPI logs after vendor request succeeds");
    }

    /**
     * Davis LIVE → Interface None → Davis again (jAER 12:57:03). Cannot drive
     * the EDT, but the source order that hung WinUSB is checkable: close must
     * stop the AEReader while still open, None must not {@code close()} on the
     * EDT, and reopen must configure on {@code jaer-aemon-open} before LIVE.
     */
    private static void testDavisNoneDavisReopenSequence() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        Path fx3 = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java");

        String noneRadio = methodBody(viewer,
                "JRadioButtonMenuItem noneInterfaceButton = new JRadioButtonMenuItem(\"None\")",
                "noneInterfaceButton.setSelected(!interfaceAlreadyOpen)");
        require(noneRadio.contains("selectNoneInterface()"),
                "Interface → None radio delegates to selectNoneInterface");
        require(noneRadio.contains("VK_W"),
                "Interface → None shows the Ctrl+W accelerator");
        String none = methodBody(viewer,
                "public void selectNoneInterface() {",
                "public void closeOrAbortCurrentActivity() {");
        require(none.contains("clearOpeningCameraOverlay()"),
                "None restores idle Welcome overlay");
        require(none.contains("chip.setHardwareInterface(null)"),
                "None detaches the AEChip so ViewLoop cannot keep the live wrapper");
        require(none.contains("aemon = null"),
                "None clears aemon so WAITING does not acquire the closed Davis");
        require(none.contains("nullInterface = true"),
                "None blocks auto-rebind until the user picks a device");
        require(none.contains("requestOpenAbort()"),
                "None aborts an in-flight Prophesee ISSD open");
        require(none.contains("setPlayMode(PlayMode.WAITING)"),
                "None leaves LIVE so the next Davis select starts from WAITING");
        require(none.contains("closeHardwareInterfaceWithTimeout("),
                "None closes USB off the EDT");
        require(!none.contains("hw.close()"),
                "None must not call HardwareInterface.close on the EDT");

        String asyncClose = methodBody(viewer,
                "private Thread closeHardwareInterfaceWithTimeout(HardwareInterface hw, long timeoutMs, String actionLabel) {",
                "private String interfaceMenuLabel(HardwareInterface hw) {");
        require(asyncClose.contains("\"jaer-hw-close\""),
                "Davis close runs on jaer-hw-close, not the EDT");
        require(asyncClose.contains("closer.start()"),
                "async close starts before any join");
        require(asyncClose.contains("Do not block the EDT"),
                "close timeout join is on a watcher, not the menu click");
        require(asyncClose.contains("\"jaer-hw-close-watch\""),
                "EDT does not closer.join during None");
        require(asyncClose.contains("hardwareCloseThread = closer"),
                "closer is stored so the next open can join it");
        require(Files.readString(viewer, StandardCharsets.UTF_8).contains("awaitPendingHardwareClose()"),
                "ViewLoop waits for previous jaer-hw-close before aemon.open");
        String awaitClose = methodBody(viewer,
                "private void awaitPendingHardwareClose() {",
                "private Thread closeHardwareInterfaceWithTimeout(");
        require(awaitClose.contains("HARDWARE_CLOSE_JOIN_MS"),
                "ViewLoop joins previous close up to 20 s (Prophesee ISSD exceeds 3 s)");
        require(awaitClose.contains("interrupt during previous close wait; still waiting"),
                "interruptViewloop must not abort the previous-close join");
        require(!awaitClose.contains("unbindAbandonedHardware("),
                "close-wait interrupt must not unbind the next camera");
        String openWait = methodBody(viewer,
                "if (openDone.await(100, TimeUnit.MILLISECONDS)) {",
                "if (abandoned) {");
        require(openWait.contains("interrupt while waiting for open of"),
                "open wait logs Interface-switch interrupt");
        require(openWait.contains("; continuing"),
                "open wait continues after interruptViewloop instead of unbind");
        require(openWait.contains("ViewLoop stopping"),
                "only ViewLoop stop aborts open wait on interrupt");

        String stopAcq = methodBody(fx3,
                "public synchronized void setEventAcquisitionEnabled(final boolean enable) throws HardwareInterfaceException {",
                "public boolean isEventAcquisitionEnabled() {");
        require(stopAcq.contains("if (!isOpen())"),
                "setEventAcquisitionEnabled no-ops when isOpened is already false");
        require(stopAcq.indexOf("if (!isOpen())") < stopAcq.indexOf("stopAEReader()"),
                "clearing isOpened before close() skips AEReader stop");
        String disableAcq = stopAcq.substring(stopAcq.indexOf("} else {"));
        require(disableAcq.indexOf("stopAEReader()") < disableAcq.indexOf("setInEndpointEnabled(false)"),
                "disable acquisition stops AEReader before cutting IN (DVX IMU storm)");

        String dvxHi = Files.readString(Paths.get("src", "net", "sf", "jaer", "hardwareinterface",
                "usb", "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"), StandardCharsets.UTF_8);
        require(dvxHi.contains("private void logImuParseIssue"),
                "DVX IMU parse issues are throttled, not SEVERE per word");
        require(dvxHi.contains("if (!isReaderActive())"),
                "DVX translateEvents returns after AEReader stop");
        require(dvxHi.contains("skipSpiReadbackOnClose()"),
                "classic DVX close skips SPI readback that returns 0xff");
        String dvxChip = Files.readString(Paths.get("src", "ch", "unizh", "ini", "jaer",
                "chip", "retina", "DVXplorer.java"), StandardCharsets.UTF_8);
        require(dvxChip.contains("skipSpiReadbackOnClose()"),
                "spiConfigSendAndCheck does not SEVERE DVS_RUN=0 readback on close");

        String fx3Close = methodBody(fx3,
                "synchronized public void close() {",
                "public boolean stopAEReader()");
        require(fx3Close.indexOf("stopAEReader()") < fx3Close.indexOf("isOpened = false"),
                "FX3 close stops AEReader while still open (None then Davis hung)");
        require(fx3Close.indexOf("setInEndpointEnabled(false)") < fx3Close.indexOf("isOpened = false"),
                "FX3 close disables IN endpoint before clearing isOpened");
        require(fx3Close.indexOf("isOpened = false") < fx3Close.indexOf("LibUsb.close("),
                "handle is released only after the AEReader is stopped");
        require(fx3Close.contains("abandonNativeHandle(readerDead"),
                "FX3 must not LibUsb.close while AEReader is still in native USB");
        require(fx3Close.contains("quiesceSensorOnClose()"),
                "FX3 close offers a sensor-stop hook before USB abandon");
        require(fx3Close.indexOf("quiesceSensorOnClose()")
                < fx3Close.indexOf("abandonNativeHandle"),
                "sensor quiesce runs before abandoning a hung reader handle");
        require(Files.readString(fx3, StandardCharsets.UTF_8).contains("not starting USB-recover"),
                "failed AEReader join during close must not start a second LibUsb.close");

        String isOpen = methodBody(fx3,
                "public boolean isOpen() {",
                "final public int getTimestampTickUs()");
        require(!isOpen.contains("synchronized"),
                "isOpen must not take the USB monitor (EDT paint during hung SPI)");

        String select = methodBody(viewer,
                "if (currentHw != null && currentHw.isOpen()",
                "if (getPlayMode() != PlayMode.PLAYBACK && getPlayMode() != PlayMode.FILTER_INPUT) {");
        require(select.contains("nullInterface = false"),
                "selecting Davis after None clears nullInterface so ViewLoop may open");
        require(select.indexOf("nullInterface = false")
                < select.indexOf("bindLiveHardwareIfCompatible("),
                "nullInterface is cleared before bind, not after");
        require(select.contains("showOpeningCameraOverlay(hw)"),
                "Interface click shows Opening overlay before USB open");
        require(select.contains("currentHw != null && currentHw.isOpen()"),
                "after None currentHw is null, so Davis is not treated as already open");
        require(select.contains("bindLiveHardwareIfCompatible("),
                "Davis after None binds on the EDT");

        String opener = methodBody(viewer,
                "Thread opener = new Thread(() -> {",
                "}, \"jaer-aemon-open\");");
        require(opener.indexOf("opening.open()")
                < opener.indexOf("bg.sendConfiguration(bg)"),
                "reopen: USB open then sendConfiguration on the same worker");
        require(opener.contains("jaer-aemon-open sendConfiguration begin"),
                "bias sendConfiguration is logged on jaer-aemon-open before LIVE");
        String viewerSrc = Files.readString(viewer, StandardCharsets.UTF_8);
        require(!viewerSrc.contains("\"jaer-send-biases\""),
                "do not race LIVE with a parallel jaer-send-biases thread");
        require(viewerSrc.indexOf("bg.sendConfiguration(bg)")
                < viewerSrc.indexOf("setPlayMode(PlayMode.LIVE)"),
                "ViewLoop does not go LIVE until the open worker finished config");
        String[] opening = net.sf.jaer.Welcome.opening(null, "Davis346");
        require(String.join("\n", opening).contains("Welcome to jAER"),
                "opening overlay keeps the Welcome title");
        require(String.join("\n", opening).contains("Opening Davis346"),
                "Welcome.opening names the camera");
        require(!String.join("\n", opening).contains("Plug in a device"),
                "opening overlay does not tell the user to plug in a camera");
        require(String.join("\n", opening).contains("USB setup can take several seconds"),
                "opening overlay without a phase uses the generic USB hint");
        String[] issd = net.sf.jaer.Welcome.opening(null, "EVK4", "ISSD Init");
        require(String.join("\n", issd).contains("ISSD Init"),
                "opening overlay shows the current ISSD phase");
        require(!String.join("\n", issd).contains("USB setup can take several seconds"),
                "live ISSD phase replaces the generic USB hint");
        Path imx = Paths.get("src", "prophesee", "usb", "evk4", "Imx636Init.java");
        String imxSrc = Files.readString(imx, StandardCharsets.UTF_8);
        require(imxSrc.contains("beginPhase(progress, \"ISSD Stop\""),
                "ISSD Stop is reported to the overlay before the register writes");
        require(imxSrc.contains("beginPhase(progress, \"ISSD Destroy\""),
                "ISSD Destroy is reported to the overlay before the register writes");
        require(imxSrc.contains("ISSD Init — waiting 1 s"),
                "ISSD Init sleeps are named on the overlay");
        require(imxSrc.contains("Prophesee ISSD Stop begin"),
                "issdStop logs FINE at entry (close path too)");
        String viewerOpen = Files.readString(viewer, StandardCharsets.UTF_8);
        require(viewerOpen.contains("updateOpeningCameraStatus"),
                "AEViewer paints ISSD phase on the opening overlay");
        String skip = methodBody(
                Paths.get("src", "net", "sf", "jaer", "graphics", "ChipCanvas.java"),
                "private boolean shouldSkipChipDisplay() {",
                "private void drawSkipChipRenderingOverlayIfNeeded");
        require(skip.contains("isWelcomeOverlayActive()"),
                "WAITING welcome/opening overlay blanks the chip pixmap");
    }

    /**
     * Unplug while LIVE closed the wrapper then ViewLoop reopened it
     * ({@code devicePointer is not initialized}), set {@code nullInterface}, and
     * ignored the next libusb ARRIVED (jAER-0.log 17:44:59 / 17:46:00).
     */
    private static void testHotplugUnplugDoesNotBlockReplug() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String hotplug = methodBody(viewer,
                "private void onLibUsbHotplug(boolean arrived, int vid, int pid) {",
                "private static boolean isUsbDeviceGone(Throwable t) {");
        require(hotplug.contains("nullInterface = false"),
                "hotplug add must clear nullInterface so WAITING can open a replugged camera");
        require(hotplug.contains("nullifyHardware()"),
                "hotplug remove of the live camera unbinds the closed wrapper");
        require(hotplug.contains("PlayMode.LIVE"),
                "hotplug remove interrupts LIVE so ViewLoop does not reopen the dead wrapper");
        String open = methodBody(viewer,
                "private void openAEMonitor() {",
                "private void showUsbLinkOverlayAfterOpen()");
        require(open.contains("dropping closed hardware wrapper"),
                "openAEMonitor drops a closed wrapper instead of reopening devicePointer-null");
        require(open.contains("isUsbDeviceGone(e)"),
                "failed open of an unplugged device is distinguished from ACCESS");
        require(open.contains("isTransientUsbAccess(e)"),
                "ISSD TIMEOUT is not retried as USB ACCESS");
        require(open.contains("Interface → None: not reopening closed wrapper"),
                "None must not reopen the closed wrapper on the next WAITING tick");
        require(open.contains("MAX_USB_ACCESS_OPEN_RETRIES"),
                "ACCESS after Interface is retry-capped");
        require(open.contains("nullInterface = false"),
                "device-gone open failure must not block the next plug");
        String gone = methodBody(viewer,
                "private static boolean isUsbDeviceGone(Throwable t) {",
                "private static boolean isTransientUsbAccess(Throwable t) {");
        require(gone.contains("devicePointer"),
                "devicePointer-not-initialized is treated as USB device gone");
        require(gone.contains("LIBUSB_ERROR_NO_DEVICE"),
                "LIBUSB_ERROR_NO_DEVICE is treated as USB device gone");
        require(gone.contains("LIBUSB_ERROR_NOT_FOUND"),
                "claimInterface NOT_FOUND after hotplug must not set nullInterface");
        require(gone.contains("LIBUSB_ERROR_IO"),
                "SPI/control LIBUSB_ERROR_IO on unplug mid-open is treated as USB device gone");
        require(gone.contains("LIBUSB_ERROR_PIPE"),
                "LIBUSB_ERROR_PIPE is treated as USB device gone");
        require(!gone.contains("LIBUSB_ERROR_TIMEOUT"),
                "ISSD TIMEOUT is not treated as device-gone (that retried forever)");
        String access = methodBody(viewer,
                "private static boolean isTransientUsbAccess(Throwable t) {",
                "private void stopLiveAcquisitionForExit()");
        require(access.contains("LIBUSB_ERROR_ACCESS"),
                "only ACCESS/BUSY are retried after Interface select");
        require(access.contains("LIBUSB_ERROR_BUSY"),
                "BUSY is a transient USB ACCESS");
        require(!access.contains("LIBUSB_ERROR_TIMEOUT"),
                "TIMEOUT is not transient ACCESS");
        String welcome = methodBody(viewer,
                "public void showWelcomeOverlay() {",
                "public void showOpeningCameraOverlay(HardwareInterface hw) {");
        require(welcome.contains("clearUsbLinkOverlay()"),
                "Welcome overlay must hide the USB bus-speed overlay");
        require(welcome.contains("catch (RuntimeException"),
                "Welcome overlay must not throw after USB unplug (ViewLoop UCE)");
        require(welcome.contains("Welcome.defaultLines()"),
                "Welcome overlay falls back to default copy if device labels throw");
        require(Files.readString(viewer, StandardCharsets.UTF_8)
                .contains("grabInput failed; ViewLoop continues"),
                "ViewLoop must catch grabInput RuntimeException so unplug cannot kill the thread");
        String nullify = methodBody(viewer,
                "private void nullifyHardware() {",
                "private void openAEMonitor() {");
        require(nullify.contains("clearUsbLinkOverlay()"),
                "unplug nullifyHardware must hide the USB bus-speed overlay");
        String usbDraw = methodBody(
                Paths.get("src", "net", "sf", "jaer", "graphics", "ChipCanvas.java"),
                "private void drawUsbLinkOverlayIfNeeded(final GLAutoDrawable drawable) {",
                "public void displayChanged(final GLAutoDrawable drawable, final boolean modeChanged, final boolean deviceChanged) {");
        require(usbDraw.contains("isWelcomeOverlayActive()"),
                "USB bus-speed overlay is not painted over Welcome after unplug");
    }

    /**
     * setAeChipClass calls cleanup(); removing the hotplug listener there left
     * WAITING deaf after Davis→NRV (jAER-0.log 4:35:05).
     */
    private static void testChipSwitchKeepsHotplugListener() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String cleanup = methodBody(viewer,
                "private void cleanup() {",
                "private boolean isWindows() {");
        require(!cleanup.contains("LibUsbHotplug.removeListener"),
                "chip switch cleanup must not drop the libusb hotplug listener");
        String closing = methodBody(viewer,
                "private void formWindowClosing(java.awt.event.WindowEvent evt) {",
                "private void refreshInterfaceMenuItemActionPerformed");
        require(closing.contains("LibUsbHotplug.removeListener"),
                "window close still unregisters the hotplug listener");
        String notify = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb", "LibUsbHotplug.java"),
                "private static void notifyDeviceChange(boolean arrived, int vid, int pid) {",
                "private static void pumpEvents() {");
        require(notify.contains("getNumInterfacesAvailable()"),
                "hotplug notify rebuilds the Interface menu cache off the EDT");
    }

    /**
     * Linux NRV claimInterface NOT_FOUND after hotplug: unconfigured CX3, leaked
     * handle from EDT apply-on-bind, and no setConfiguration (unlike CypressFX3).
     */
    private static void testNrvClaimAfterHotplug() throws Exception {
        Path nrv = Paths.get("src", "nrv", "usb", "NRVHardwareInterface.java");
        String acquire = methodBody(nrv,
                "private void acquireDevice() throws HardwareInterfaceException {",
                "private void ensureUsbConfiguration() {");
        require(acquire.contains("ensureUsbConfiguration()"),
                "NRV claim sets USB configuration 1 before claimInterface");
        require(acquire.contains("CLAIM_RETRY_MS"),
                "NRV retries claimInterface after hotplug NOT_FOUND");
        String open = methodBody(nrv,
                "public synchronized void open() throws HardwareInterfaceException {",
                "private void closePartialOpen() {");
        require(open.contains("closePartialOpen()"),
                "failed NRV open closes the libusb handle before the next try");
        require(open.contains("skipping USB string descriptors"),
                "NRV open must not issue USB string-descriptor transfers");
        require(!open.contains("getStringDescriptor("),
                "NRV open must not call LibUsb.getStringDescriptor (WinUSB hang)");
        String disconnect = methodBody(nrv,
                "void markUsbDisconnected(int transferStatus) {",
                "void recoverFailedBufferReconfig(Exception cause) {");
        require(!disconnect.contains("synchronized (NRVHardwareInterface.this)"),
                "NRV disconnect closer must not hold the HI monitor across close()");
        require(disconnect.contains("NRV-USB-disconnect"),
                "NRV unplug still closes off the transfer thread");
        String cfg = methodBody(
                Paths.get("src", "nrv", "chip", "NRVConfig.java"),
                "public void setHardwareInterface(final BiasgenHardwareInterface hardwareInterface) {",
                "public List<NRVRegisterSetting> getLoadedSettings() {");
        require(!cfg.contains("ensureAppliedToHardware()"),
                "NRV bind must not open USB on the EDT");
        require(cfg.contains("tryEnsureSettingsParsedFromPreferences()"),
                "NRV bind still pre-parses settings without opening");
        require(cfg.contains("settingsFileMatchesProduct"),
                "NRV bind drops the other bridge's settings file before the first I2C write");
        String nrvFactory = Files.readString(
                Paths.get("src", "nrv", "usb", "NRVHardwareInterfaceFactory.java"),
                StandardCharsets.UTF_8);
        require(nrvFactory.contains("UsbIds.mergeLibUsbDeviceScan("),
                "NRV factory refresh must keep Device refs by bus/addr, not Device.equals");
    }

    /**
     * USBTransferThread never joins while S5KRC1S is filling bulk IN. FIFO
     * replace and playback pause must write MODE_SELECT=0 before join
     * (18 Sep 2026: 3 s timeout → abandonNativeHandle → ACCESS on Ctrl+W LIVE).
     */
    private static void testNrvQuiesceStreamingForUsbRestart() throws Exception {
        Path hw = Paths.get("src", "nrv", "usb", "NRVHardwareInterface.java");
        String hi = Files.readString(hw, StandardCharsets.UTF_8);
        require(hi.contains("void quiesceStreamingForUsbRestart()"),
                "NRV quiesceStreamingForUsbRestart writes MODE_SELECT=0");
        require(hi.contains("void resumeStreamingAfterUsbRestart()"),
                "NRV resumeStreamingAfterUsbRestart writes MODE_SELECT=1");
        require(hi.contains("REG_MODE_SELECT = 0x0100"),
                "MODE_SELECT_r is 0x0100 (settings files 20:0100=01)");
        String close = methodBody(hw, "public void close() {", "public boolean isOpen()");
        require(close.contains("quiesceStreamingForUsbRestart()"),
                "NRV close stream-off while I2C is still live");
        require(close.indexOf("quiesceStreamingForUsbRestart()")
                        < close.indexOf("abandonNativeHandle"),
                "MODE_SELECT=0 before abandoning a hung reader handle");
        require(close.indexOf("quiesceStreamingForUsbRestart()")
                        < close.indexOf("i2cTransport = null"),
                "must not null I2C before MODE_SELECT=0");
        String enable = methodBody(hw,
                "public void setEventAcquisitionEnabled(boolean enable) throws HardwareInterfaceException {",
                "public boolean isEventAcquisitionEnabled() {");
        require(enable.indexOf("aeReader.startThread()")
                        < enable.indexOf("resumeStreamingAfterUsbRestart()"),
                "playback→LIVE must queue URBs before MODE_SELECT=1");
        Path reader = Paths.get("src", "nrv", "usb", "NRVAEReader.java");
        String stop = methodBody(reader,
                "public boolean stopSession(long generation, long joinTimeoutMs) {",
                "public Config startSession(Config requested, long generation) throws Exception {");
        require(stop.contains("quiesceStreamingForUsbRestart()"),
                "FIFO replace stopSession must MODE_SELECT=0 before join");
        require(stop.indexOf("quiesceStreamingForUsbRestart()")
                        < stop.indexOf("interruptAndJoin"),
                "stream-off before interruptAndJoin");
        String start = methodBody(reader,
                "public Config startSession(Config requested, long generation) throws Exception {",
                "public void applyIdleConfig(Config config) {");
        require(start.indexOf("startThreadInternal(")
                        < start.indexOf("resumeStreamingAfterUsbRestart()"),
                "FIFO replace must not MODE_SELECT=1 until new URBs are queued");
        String stopThread = methodBody(reader,
                "public boolean stopThread() {",
                "public void resetTimestamps() {");
        require(stopThread.contains("quiesceStreamingForUsbRestart()"),
                "playback pause stopThread must MODE_SELECT=0 before join");
        require(stopThread.indexOf("quiesceStreamingForUsbRestart()")
                        < stopThread.indexOf("interruptAndJoin"),
                "stopThread stream-off before join");
    }

    /**
     * WAITING ViewLoop in {@code getNumInterfacesAvailable} held the factory
     * monitor during a hung WinUSB {@code getDeviceList} after NRV unplug;
     * Interface menu {@code getCachedNumInterfacesAvailable} then froze the EDT
     * (AEViewer #6, 2026-08-31). Cache reads must not share that lock.
     */
    private static void testFactoryCacheDoesNotWaitForScan() throws Exception {
        Path factory = Paths.get("src", "net", "sf", "jaer", "hardwareinterface",
                "HardwareInterfaceFactory.java");
        String cached = methodBody(factory,
                "public int getCachedNumInterfacesAvailable() {",
                "public void requestBackgroundScan() {");
        require(!cached.contains("synchronized"),
                "getCachedNumInterfacesAvailable must not wait on the USB scan monitor");
        require(cached.contains("interfaceSnapshot"),
                "Interface menu reads the last completed scan snapshot");
        String getIf = methodBody(factory,
                "public HardwareInterface getInterface(final int n) {",
                "public static UsbIds.Pair getUsbVidPid(HardwareInterface hw) {");
        require(getIf.contains("interfaceSnapshot"),
                "getInterface reads the snapshot, not an in-flight scan list");
        require(!getIf.contains("buildInterfaceList"),
                "getInterface must not scan USB");
        String build = methodBody(factory,
                "synchronized public void buildInterfaceList() {",
                "public void markUsbEnumerationDirty() {");
        require(build.contains("List.copyOf(built)"),
                "scan publishes the snapshot only after factories finish");
        require(!build.substring(0, Math.min(200, build.length())).contains("interfaceList.clear();"),
                "must not clear the published list at the start of a scan");
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String poll = methodBody(viewer,
                "private void openHardwareIfNonambiguous() {",
                "private static String usbDeviceFingerprint(int ninterfaces) {");
        require(poll.contains("requestBackgroundScan()"),
                "WAITING must not block ViewLoop on getNumInterfacesAvailable");
        require(poll.contains("getCachedNumInterfacesAvailable()"),
                "WAITING binds from the last completed scan");
        require(!poll.contains("getNumInterfacesAvailable()"),
                "WAITING poll must not call blocking getNumInterfacesAvailable");
        require(poll.contains("USB_OPEN_SERIAL_LOCK.isLocked()"),
                "WAITING must not getDeviceList during another camera's native open");
        String factorySrc = Files.readString(factory, StandardCharsets.UTF_8);
        require(factorySrc.contains("usbNativeOpenCount"),
                "factory tracks native open so background scan can skip getDeviceList");
        require(factorySrc.contains("awaitBackgroundScanIdle("),
                "open waits for an in-flight jaer-usb-scan before ISSD/I2C");
        Path viewerSrcPath = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String viewerOpen = Files.readString(viewerSrcPath, StandardCharsets.UTF_8);
        require(viewerOpen.contains("noteUsbNativeOpenBegin()"),
                "USB_OPEN_SERIAL_LOCK acquire marks native open for scan skip");
        require(viewerOpen.contains("awaitBackgroundScanIdle(2000)"),
                "open worker waits for background scan before aemon.open");
    }

    /**
     * USBTransferThread.allocateTransfers throws uncaught {@code LIBUSB_ERROR_NOT_FOUND}
     * when bulk IN is missing (Mini/Micro hotplug SuperSpeed). Do not go LIVE / DVS_RUN
     * until URBs are queued; close and WAITING if the reader dies.
     */
    private static void testUsbTransferSubmitHandshake() throws Exception {
        require(UsbTransferSubmit.isSubmitFailure(new IllegalStateException(
                "could not submit transfer libusb transfer 0x0, error: -5 - LIBUSB_ERROR_NOT_FOUND")),
                "NOT_FOUND submit wrap is a USBTransferThread start failure");
        require(UsbTransferSubmit.isUnrecoverableSubmitFailure(new IllegalStateException(
                "error: LIBUSB_ERROR_NO_DEVICE")),
                "NO_DEVICE is unrecoverable (do not shrink FIFO)");
        require(!UsbTransferSubmit.isSubmitFailure(new RuntimeException("unrelated")),
                "non-USB exceptions are not submit failures");
        Path submit = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "UsbTransferSubmit.java");
        require(Files.readString(submit, StandardCharsets.UTF_8).contains("awaitQueued"),
                "UsbTransferSubmit.awaitQueued joins until URBs are queued");
        Path fx3 = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java");
        String start = methodBody(fx3,
                "public void startThread() throws HardwareInterfaceException {",
                "public boolean stopThread()");
        require(start.contains("startBulkTransferThread("),
                "AEReader.startThread uses the queued-URB handshake");
        require(start.contains("UsbTransferSubmit.awaitQueued"),
                "AEReader waits for USBTransferThread allocateTransfers before readerStarted");
        require(start.contains("installFailureHandler"),
                "AEReader catches uncaught allocateTransfers IllegalStateException");
        require(start.indexOf("startBulkTransferThread(")
                        < start.indexOf("firePropertyChange(\"readerStarted\""),
                "readerStarted fires only after URBs are queued");
        String bulk = methodBody(fx3,
                "private void startBulkTransferThread(long generation) throws HardwareInterfaceException {",
                "public boolean stopThread()");
        require(bulk.contains("recoverFailedBufferReconfig"),
                "reader death after LIVE closes the device (ViewLoop WAITING)");
        String session = methodBody(fx3,
                "public Config startSession(Config requested, long generation) throws HardwareInterfaceException {",
                "public void applyIdleConfig(Config config) {");
        require(session.indexOf("startBulkTransferThread(")
                        < session.indexOf("resumeStreamingAfterUsbRestart()"),
                "buffer reconfig must not DVS_RUN until new URBs are queued");
        String startAe = methodBody(
                Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                        "cypressfx3libusb", "DVXplorerFX3HardwareInterface.java"),
                "public void startAEReader() throws HardwareInterfaceException {",
                "protected void quiesceStreamingForUsbRestart() {");
        require(startAe.indexOf("getAeReader().startThread()")
                        < startAe.indexOf("chip.dvxDataStart()"),
                "Mini/Micro DVS_RUN only after startThread confirms bulk IN queued");
        Path prophesee = Paths.get("src", "prophesee", "usb", "PropheseeAEReader.java");
        String propheseeSrc = Files.readString(prophesee, StandardCharsets.UTF_8);
        require(propheseeSrc.contains("UsbTransferSubmit.awaitQueued"),
                "Prophesee AEReader uses the same queued-URB handshake");
        require(propheseeSrc.contains("monitor.getLibUsbContext()"),
                "Prophesee AEReader pumps a dedicated libusb context, not the Cypress default");
        Path propheseeFactory = Paths.get("src", "prophesee", "usb", "PropheseeHardwareInterfaceFactory.java");
        require(Files.readString(propheseeFactory, StandardCharsets.UTF_8).contains("PropheseeLibUsb.context()"),
                "Prophesee factory enumerates on the dedicated libusb context");
        String aeViewerOpen = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics",
                "AEViewer.java"),
                "private void openAEMonitor() {",
                "private void showUsbLinkOverlayAfterOpen()");
        require(aeViewerOpen.contains("pauseSiblingEventAcquisition(leaveNrvStreaming)"),
                "exclusive USB open pauses sibling USB AEReaders (WinUSB bulk/SPI timeout)");
        require(aeViewerOpen.contains("leaveNrvStreaming = true"),
                "camera open leaves NRV streaming and does not write MODE_SELECT");
        require(aeViewerOpen.contains("pauseOtherLiveReaders"),
                "Linux open does not pause other live cameras; Windows WinUSB still may");
        String pauseSiblings = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics",
                "AEViewer.java"),
                "private java.util.List<AEMonitorInterface> pauseSiblingEventAcquisition(boolean leaveNrvStreaming) {",
                "private void resumeSiblingEventAcquisition(");
        require(pauseSiblings.contains("leaving NRV streaming (no MODE_SELECT)"),
                "NRV sibling is not stopped when another camera opens");
        require(pauseSiblings.contains("instanceof NRVHardwareInterface"),
                "the EVK4 pause skip is the NRV interface, not every sibling");
        require(aeViewerOpen.contains("LibUsbAsyncReaderRegistry.beginPauseEventLoops()"),
                "sibling acquire must not restart AEReaders during exclusive USB");
        require(aeViewerOpen.contains("siblingEventLoopsLive("),
                "pause whenever any sibling USBTransferThread is LIVE, not only EVK4");
        require(aeViewerOpen.contains("shouldDeferUntilEvk4Open(this)"),
                "ViewLoop defers non-EVK4 open until ISSD finishes");
        require(aeViewerOpen.indexOf("endPauseEventLoops()")
                        < aeViewerOpen.indexOf("resumeSiblingEventAcquisition("),
                "clear the ISSD pause flag before resuming sibling AEReaders (self-deadlock)");
        String propheseeAcquire = methodBody(Paths.get("src", "prophesee", "usb",
                "PropheseeHardwareInterface.java"),
                "public AEPacketRaw acquireAvailableEventsFromDriver() throws HardwareInterfaceException {",
                "public PacketBundle acquireAvailablePacketBundle() throws HardwareInterfaceException {");
        int pauseGuard = propheseeAcquire.indexOf("eventLoopsPausedForExclusiveSync()");
        int autostart = propheseeAcquire.indexOf("setEventAcquisitionEnabled(true)");
        require(pauseGuard >= 0 && autostart > pauseGuard,
                "Prophesee acquire must not restart the AEReader during an exclusive sibling open");
        String nrvEnable = methodBody(Paths.get("src", "nrv", "usb", "NRVHardwareInterface.java"),
                "public void setEventAcquisitionEnabled(boolean enable) throws HardwareInterfaceException {",
                "public boolean isEventAcquisitionEnabled() {");
        require(nrvEnable.contains("synchronized (acquisitionLock)"),
                "NRV enable is single-threaded so MODE_SELECT waits until URBs are queued");
        require(nrvEnable.contains("isTransferThreadAlive()"),
                "a second NRV enable must not pulse MODE_SELECT while the first start is in awaitQueued");
        String releasePartial = methodBody(Paths.get("src", "prophesee", "usb",
                "PropheseeHardwareInterface.java"),
                "private void releasePartialOpen() {",
                "boolean isUsbTypedDemuxActive()");
        require(releasePartial.contains("if (deviceInitialized)"),
                "failed firmware handshake must not ISSD shutdown (extra bulk timeouts)");
        String propheseeClaim = methodBody(Paths.get("src", "prophesee", "usb",
                "PropheseeHardwareInterface.java"),
                "private void acquireDevice() throws HardwareInterfaceException {",
                "private void ensureUsbConfiguration() {");
        require(propheseeClaim.contains("ensureUsbConfiguration()"),
                "EVK4 claim sets USB configuration 1 (config 0 is NOT_FOUND, not already-open)");
        require(propheseeClaim.contains("CLAIM_RETRY_MS"),
                "EVK4 retries claimInterface after NOT_FOUND like NRV");
        String evkCmd = Files.readString(Paths.get("src", "prophesee", "usb", "evk4",
                "Evk4BoardCommand.java"), StandardCharsets.UTF_8);
        require(evkCmd.contains("TIMEOUT_MS = 5000"),
                "EVK4 Treuzell bulk timeout is 5 s (sibling handleEvents is 1 s)");
        Path nrv = Paths.get("src", "nrv", "usb", "NRVAEReader.java");
        require(Files.readString(nrv, StandardCharsets.UTF_8).contains("UsbTransferSubmit.awaitQueued"),
                "NRV AEReader uses the same queued-URB handshake");
    }

    /**
     * Windows libusb has no hotplug; WAITING discovery decays 1 s → 3 s → 15 s
     * and restarts on enumerated-device change.
     */
    private static void testWindowsUsbPollSchedule() throws Exception {
        final long t0 = 1_000_000L;
        WindowsUsbPollSchedule s = new WindowsUsbPollSchedule(t0);
        require(s.intervalMs(t0) == WindowsUsbPollSchedule.FAST_INTERVAL_MS,
                "startup poll is 1 s");
        require(s.intervalMs(t0 + WindowsUsbPollSchedule.FAST_DURATION_MS - 1)
                        == WindowsUsbPollSchedule.FAST_INTERVAL_MS,
                "still 1 s just before 1 min");
        require(s.intervalMs(t0 + WindowsUsbPollSchedule.FAST_DURATION_MS)
                        == WindowsUsbPollSchedule.MEDIUM_INTERVAL_MS,
                "3 s after the first minute");
        require(s.intervalMs(t0 + WindowsUsbPollSchedule.FAST_DURATION_MS
                        + WindowsUsbPollSchedule.MEDIUM_DURATION_MS - 1)
                        == WindowsUsbPollSchedule.MEDIUM_INTERVAL_MS,
                "still 3 s just before 11 min");
        require(s.intervalMs(t0 + WindowsUsbPollSchedule.FAST_DURATION_MS
                        + WindowsUsbPollSchedule.MEDIUM_DURATION_MS)
                        == WindowsUsbPollSchedule.SLOW_INTERVAL_MS,
                "15 s after 1 min + 10 min");
        java.util.logging.Logger log = java.util.logging.Logger.getLogger("net.sf.jaer");
        require(!s.noteScanResult("none", t0, log), "first fingerprint is baseline");
        require(!s.noteScanResult("none", t0 + 5_000, log), "unchanged list does not reset");
        long later = t0 + WindowsUsbPollSchedule.FAST_DURATION_MS
                + WindowsUsbPollSchedule.MEDIUM_DURATION_MS;
        require(s.intervalMs(later) == WindowsUsbPollSchedule.SLOW_INTERVAL_MS,
                "pre-change interval is 15 s");
        require(s.noteScanResult("DAViSFX3 152a:841a bus1-addr3", later, log),
                "device appearance resets the schedule");
        require(s.intervalMs(later) == WindowsUsbPollSchedule.FAST_INTERVAL_MS,
                "after plug, poll is 1 s again");
        require(s.waitingSleepMs(t0) <= 600 && s.waitingSleepMs(t0) >= 200,
                "WAITING sleep is between 200 ms and 600 ms");
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String openHw = methodBody(viewer,
                "private void openHardwareIfNonambiguous() {",
                "private boolean bindUnambiguousInterfaceIfPossible");
        require(openHw.contains("windowsUsbPoll.intervalMs"),
                "WAITING uses WindowsUsbPollSchedule when hotplug is absent");
        require(openHw.contains("noteScanResult(usbDeviceFingerprint"),
                "Windows poll resets when the enumerated set changes");
        require(openHw.contains("logPhaseIfChanged"),
                "Windows poll interval changes are logged");
        String waiting = methodBody(viewer,
                "WAITING suppressHardwareOpen sleep interrupted",
                "case FILTER_INPUT:");
        require(waiting.contains("waitingSleepMs"),
                "WAITING sleep shortens so 1 s scans are reachable");
        String openMon = methodBody(viewer,
                "private void openAEMonitor() {",
                "private void showUsbLinkOverlayAfterOpen()");
        require(openMon.contains("resetWindowsUsbPoll(\"device removed\")"),
                "Windows unplug restarts 1 s scans");
        String src = Files.readString(viewer, StandardCharsets.UTF_8);
        require(src.contains("windowGainedFocus"),
                "AEViewer focus gained restarts Windows 1 s USB scans");
        require(src.contains("onViewerWindowGainedFocus()"),
                "focus-gained handler is wired");
        String focus = methodBody(viewer,
                "private void onViewerWindowGainedFocus() {",
                "public static void runWithHardwareClaim(Runnable action) {");
        require(focus.contains("getPlayMode() != PlayMode.WAITING"),
                "focus USB scan runs only while WAITING, not during PLAYBACK");
        require(focus.contains("isBackgroundScanQueued()"),
                "focus must not interrupt an in-flight jaer-usb-scan");
        require(focus.contains("requestBackgroundScan()"),
                "WAITING focus kicks an immediate background USB scan");
        require(focus.contains("resetWindowsUsbPoll(\"window focus gained\")"),
                "WAITING focus resets the Windows USB poll to 1 s");
        require(src.contains("lastInterfaceCheckTime = 0"),
                "focus gained forces the next WAITING tick to scan immediately");
    }

    private static void testRememberLastInterfaceMap() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String src = Files.readString(viewer, StandardCharsets.UTF_8);
        require(src.contains("prefs.getBoolean(\"rememberLastInterface\", true)"),
                "Remember last interface defaults to true");
        require(src.contains("EVENT_REMEMBER_LAST_INTERFACE"),
                "Remember last interface is a PropertyChange so all AEViewers stay in sync");
        require(src.contains("if (old == rememberLastInterface)"),
                "Remember last interface setter no-ops when unchanged (no PropertyChange loop)");
        String jvSync = Files.readString(Paths.get("src", "net", "sf", "jaer", "JAERViewer.java"),
                StandardCharsets.UTF_8);
        require(jvSync.contains("EVENT_REMEMBER_LAST_INTERFACE, viewer"),
                "new AEViewer listens to siblings for Remember last interface");
        require(jvSync.contains("removePropertyChangeListener(AEViewer.EVENT_REMEMBER_LAST_INTERFACE"),
                "closed AEViewer is removed from Remember last interface listeners");
        require(src.contains("EVENT_SYNC_ENABLED"),
                "Synchronized recording/playback is a PropertyChange so all AEViewers stay in sync");
        require(jvSync.contains("EVENT_SYNC_ENABLED, viewer"),
                "new AEViewer listens to siblings for synchronized recording");
        require(jvSync.contains("if (this.syncEnabled == syncEnabled)"),
                "setSyncEnabled no-ops when unchanged (no PropertyChange loop)");
        require(jvSync.contains("node(\"AEViewer\").putBoolean(\"syncEnabled\""),
                "sync enabled is stored on the shared AEViewer prefs node");
        require(!src.contains("no effect here - this event is handled by jAERViewer"),
                "File menu Synchronized recording/playback must call setSyncEnabled");
        String syncMenu = methodBody(viewer,
                "private void syncEnabledCheckBoxMenuItemActionPerformed",
                "private void openBlockingQueueInputMenuItemActionPerformed");
        require(syncMenu.contains("setSyncEnabled(syncEnabledCheckBoxMenuItem.isSelected())"),
                "File menu checkbox writes the selected state, not a warning");
        require(src.contains("ViewerInterfaceBindingMap"),
                "last camera is stored in the tmpdir map, not Preferences");
        require(src.contains("bindRememberedInterfaceIfPossible"),
                "WAITING rebinds this window's last USB camera");
        String remembered = methodBody(viewer,
                "private boolean bindRememberedInterfaceIfPossible(int ninterfaces) {",
                "private boolean hardwareTakenByOtherViewer");
        require(!remembered.contains("LibUsb.open"),
                "remembered-camera match must not LibUsb.open");
        require(!remembered.contains("getStringDescriptors"),
                "remembered-camera match must not read USB string descriptors");
        require(remembered.contains("ViewerInterfaceBindingMap.get(viewerInstanceIndex)"),
                "binding is per AEViewer-N window");
        require(remembered.contains("currentChipCanDrive"),
                "remembered USB is not bound if it does not match this window's AEChip");
        require(remembered.contains("firstUnusedMatchingThisChip"),
                "empty map still autobinds unused cameras matching the restored AEChip");
        require(remembered.contains("firstUnusedNotReservedForOtherViewer"),
                "stale map falls back to a leftover camera not reserved by another window");
        require(remembered.contains("hardwareReservedForOtherViewer"),
                "leftover fallback must not steal another viewer's remembered camera");
        require(remembered.contains("HARDWARE_CLAIM_LOCK"),
                "multi-viewer autobind claims one camera at a time");
        require(remembered.contains("autobindOnWaiting"),
                "File→New viewers do not autobind leftover cameras");
        String jv = Files.readString(Paths.get("src", "net", "sf", "jaer", "JAERViewer.java"),
                StandardCharsets.UTF_8);
        require(jv.contains("restoringSessionViewers"),
                "session restore is marked so extra viewers can skip autobind");
        require(src.contains("getCachedNumInterfacesAvailable() == 0"),
                "extra AEViewer must not rebuild the USB list while others are LIVE");
        Path map = Paths.get("src", "net", "sf", "jaer", "util", "ViewerInterfaceBindingMap.java");
        String mapSrc = Files.readString(map, StandardCharsets.UTF_8);
        require(mapSrc.contains("JaerTmpdir.file(FILE_NAME)"),
                "map file lives under java.io.tmpdir/jaer");
        require(mapSrc.contains("aeviewer-interface-map.properties"),
                "map file name is aeviewer-interface-map.properties");
        require(mapSrc.contains("in-memory map still used") || mapSrc.contains("cache()"),
                "map keeps an in-memory cache if Windows cannot replace the file");
        require(mapSrc.contains("public static synchronized void putNone"),
                "Interface → None with Remember last off persists none for the next start");
        require(src.contains("ViewerInterfaceBindingMap.putNone(viewerInstanceIndex)"),
                "None with Remember last off writes viewer.N.none");
        require(src.contains("not auto-opening OpenCV camera (select it from Interface)"),
                "sole OpenCV webcam is not auto-opened; user picks it from Interface");
        require(src.contains("loggedSkipOpenCvAutobind"),
                "OpenCV skip is logged once, not on every WAITING poll");
    }

    /**
     * Parallel AEViewer opens hung WinUSB (classic DVX SPI IN during Prophesee
     * ISSD, jAER 3:50:18). Bind stays under HARDWARE_CLAIM_LOCK; USB open+config
     * is one-at-a-time and the per-camera timeout starts after that lock.
     * Timeout releases the serializer so remaining cameras can open (jAER 4:20:44).
     */
    private static void testUsbOpenSerializer() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String src = Files.readString(viewer, StandardCharsets.UTF_8);
        require(src.contains("USB_OPEN_SERIAL_LOCK"),
                "AEViewers share a USB open serializer");
        require(src.contains("new ReentrantLock(true)"),
                "USB open serializer is fair");
        String open = methodBody(viewer,
                "private void openAEMonitor() {",
                "private void showUsbLinkOverlayAfterOpen()");
        require(open.contains("acquireUsbOpenSerialLock("),
                "openAEMonitor waits for the USB open serializer");
        require(open.contains("releaseUsbOpenSerialLock()"),
                "openAEMonitor releases the USB open serializer");
        int alreadyOpen = open.indexOf("aemon.isOpen()");
        int bind = open.indexOf("openHardwareIfNonambiguous()");
        int serial = open.indexOf("acquireUsbOpenSerialLock(");
        int deadline = open.indexOf("openDeadline");
        require(alreadyOpen >= 0 && alreadyOpen < serial,
                "already-open LIVE path does not take the USB open serializer");
        require(bind >= 0 && serial > bind,
                "USB open serializes after bind (AEChip chooser is not held)");
        require(serial >= 0 && deadline > serial,
                "per-camera open timeout starts after the serializer is held");
        require(!open.contains("opening.setEventAcquisitionEnabled(true)"),
                "opener does not start AEReader before releasing the serializer");
        require(!open.contains("releaseUsbOpenSerialLockWhenWorkerDone("),
                "timeout releases the serializer immediately so remaining cameras can open");
        require(open.contains("timeout-release"),
                "timeout unbinds the hung camera and releases the serializer");
        require(open.contains("UsbOpenTrace.event("),
                "USB open phases are written to usb-open-trace.log");
        Path trace = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "UsbOpenTrace.java");
        String traceSrc = Files.readString(trace, StandardCharsets.UTF_8);
        require(traceSrc.contains("usb-open-trace.log"),
                "session USB open trace is usb-open-trace.log under jaer tmpdir");
        require(traceSrc.contains("ui-restore -> running"),
                "trace header documents session restore then RUNNING autobind");
        Path dvx = Paths.get("src", "ch", "unizh", "ini", "jaer", "chip", "retina",
                "DVXplorer.java");
        String dvxSrc = Files.readString(dvx, StandardCharsets.UTF_8);
        require(dvxSrc.contains("skipping SPI IN init params"),
                "classic DVX skips SPI IN when sibling libusb AEReaders are LIVE");
        require(dvxSrc.contains("skipping SPI OUT opening config"),
                "classic DVX skips SPI OUT when sibling libusb AEReaders are LIVE");
        require(dvxSrc.contains("classicSpiBlockedBySiblingReaders"),
                "classic DVX SPI is gated on sibling USBTransferThread event loops");
        String dvxHi = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb",
                "DVXplorerFX3HardwareInterface.java"), StandardCharsets.UTF_8);
        require(dvxHi.contains("protected boolean shouldResetUsbDevice()")
                && dvxHi.contains("return false;"),
                "classic DVX must not USB-reset on close (takes down sibling cameras)");
        require(dvxHi.contains("classicSpiBlockedBySiblingReaders"),
                "classic FX3 HI skips 4-byte SPI when sibling event loops are LIVE");
        require(dvxHi.contains("allowClassicSpiOnClose")
                && dvxHi.contains("quiesceSensorOnClose()")
                && dvxHi.contains("chip.dvxDataStop()"),
                "DVX close best-attempt DVS_RUN=0 even when sibling SPI skip is active");
        require(dvxHi.contains("using 640x480 (sibling SPI skip or failed read)"),
                "classic DVX AEReader must not start at 0x0 when SPI IN is skipped");
        String fx3 = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java"),
                StandardCharsets.UTF_8);
        require(fx3.contains("Could not read FPGA logic revision (got 0"),
                "logic revision 0 is unreadable SPI, not a Flashy mismatch");
        require(fx3.contains("SwingUtilities.invokeLater(show)"),
                "firmware dialog is shown on the EDT, not SwingWorker.doInBackground");
        require(fx3.contains("CONTROL_TRANSFER_FINE_EVERY"),
                "vendor controlTransfer FINE logs are throttled (DVX SPI open)");
        require(fx3.contains("isLoggable(Level.FINEST)"),
                "per-transfer controlTransfer detail is FINEST, not every FINE");
        require(!fx3.contains("log.fine(String.format(\"controlTransfer OUT req"),
                "must not format every vendor controlTransfer at FINE");
        Path registry = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "LibUsbAsyncReaderRegistry.java");
        require(Files.readString(registry, StandardCharsets.UTF_8).contains("siblingEventLoopsLive"),
                "sibling USBTransferThread event loops are detected before classic SPI");
        require(src.contains("keeping newly bound"),
                "hung classic open must not nullInterface a newly selected camera");
        String acquire = methodBody(viewer,
                "private boolean acquireUsbOpenSerialLock(AEMonitorInterface opening) {",
                "private boolean waitUsbOpenSerialGapAfterPrevious() {");
        require(acquire.contains("tryLock(100, TimeUnit.MILLISECONDS)"),
                "serializer wait is interruptible in 100 ms slices");
        require(acquire.contains("PlayMode.PLAYBACK"),
                "file open aborts the serializer wait");
        require(acquire.contains("waitUsbOpenSerialGapAfterPrevious()"),
                "next camera waits for WinUSB settle after the previous open");
        String gapWait = methodBody(viewer,
                "private boolean waitUsbOpenSerialGapAfterPrevious() {",
                "private void releaseUsbOpenSerialLock() {");
        require(gapWait.contains("lastUsbOpenSerialReleaseMs <= 0"),
                "first USB open in the process does not wait 1.5 s");
        require(gapWait.contains("USB_OPEN_SERIAL_GAP_MS"),
                "serialized sibling opens leave a settle gap");
        require(gapWait.contains("viewLoop.stop"),
                "exit does not sleep the USB open gap");
        String release = methodBody(viewer,
                "private void releaseUsbOpenSerialLock() {",
                "private void openAEMonitor() {");
        require(!release.contains("Thread.sleep("),
                "the camera that just opened must not sleep 1.5 s before LIVE");
        require(src.contains("USB_OPEN_SERIAL_GAP_MS"),
                "serialized opens leave a settle gap after each camera");
    }

    /**
     * Session cameras stay closed until WindowSaver places every AEViewer.
     * After RUNNING, session viewers autobind; Interface never drops a click.
     * Native open is serialized by USB_OPEN_SERIAL_LOCK.
     */
    private static void testSessionCameraOpenCoordinator() throws Exception {
        Path coord = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "SessionCameraOpenCoordinator.java");
        String src = Files.readString(coord, StandardCharsets.UTF_8);
        require(src.contains("beginUiRestore("),
                "session USB open waits for UI restore");
        require(src.contains("uiRestoreComplete("),
                "RUNNING starts after WindowSaver");
        require(src.contains("Phase.RUNNING"),
                "coordinator has RUNNING (not STEADY-disables-autobind)");
        require(!src.contains("serial-skip"),
                "classic DVX is not skipped forever at session start");
        require(src.contains("viewerClosed("),
                "closed AEViewers are dropped from restorePending");
        require(src.contains("pruneRestorePendingLocked"),
                "classic DVX defer ignores windows that were closed");
        require(src.contains("live-acquiring") && src.contains("must not clear"),
                "LIVE ticks do not clear an Interface grant");
        require(src.contains("isClassicDvxHardware("),
                "classic FX3 DVX is identified without LibUsb.open");
        require(src.contains("shouldDeferUntilEvk4Open("),
                "session autobind opens EVK4 ISSD before other cameras");
        require(src.contains("isPropheseeViewer("),
                "EVK4 defer uses chip class / remembered VID:PID, not LibUsb.open");
        require(src.contains("evk4-first-defer"),
                "usb-open-trace logs EVK4-first wait");
        require(src.contains("DVXplorerMicroFX3HardwareInterface"),
                "classic vs Mini/Micro are different HardwareInterface types");
        require(src.contains("userRequestedOpen("),
                "Interface grants the clicking viewer");
        require(src.contains("always succeeds") || src.contains("Always succeeds"),
                "Interface click is never dropped");
        require(!src.contains("pendingUserGrant"),
                "Interface is not queued-and-dropped");
        require(src.contains("@return always {@code false}"),
                "noteEmptyBind does not set nullInterface");
        Path jv = Paths.get("src", "net", "sf", "jaer", "JAERViewer.java");
        String jvSrc = Files.readString(jv, StandardCharsets.UTF_8);
        require(jvSrc.contains("SessionCameraOpenCoordinator.beginUiRestore"),
                "RunningThread blocks USB before constructing AEViewers");
        require(jvSrc.contains("WindowSaver.runAfterQueuedRestores"),
                "RUNNING waits until WindowSaver apply bounds");
        require(jvSrc.indexOf("SessionCameraOpenCoordinator.beginUiRestore")
                < jvSrc.indexOf("restoringSessionViewers = true"),
                "UI restore gate is armed before session windows are created");
        require(jvSrc.contains("rebindPlaybackControlsOnAllViewers()"),
                "adding a viewer rebinds Pause/Space to SyncPlayer");
        Path ws = Paths.get("src", "net", "sf", "jaer", "util", "WindowSaver.java");
        String wsSrc = Files.readString(ws, StandardCharsets.UTF_8);
        require(wsSrc.contains("runAfterQueuedRestores"),
                "WindowSaver exposes a flush after loadSettings invokeLater");
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String v = Files.readString(viewer, StandardCharsets.UTF_8);
        require(v.contains("SessionCameraOpenCoordinator.mayOpenUsb(this)"),
                "ViewLoop bind/open is gated during UI restore");
        require(v.contains("SessionCameraOpenCoordinator.userRequestedOpen(AEViewer.this);"),
                "Interface always requests open (no early return)");
        require(v.contains("bindPlaybackControlsToActivePlayer()"),
                "Playback Pause/Space uses getAePlayer (SyncPlayer when synced)");
        require(v.contains("unpauseForLiveUsbOpen()"),
                "Interface/Refresh unpause so WAITING can open USB after playback pause");
        require(!v.contains("if (!SessionCameraOpenCoordinator.userRequestedOpen(AEViewer.this))"),
                "Interface does not drop the click when another camera is opening");
        require(v.contains("leftover same-family"),
                "restore leftover bind is same AEChip family only");
        require(v.contains("SessionCameraOpenCoordinator.waitReason(AEViewer.this)"),
                "WAITING shows UI restore / EVK4-first / classic-DVX defer");
        require(v.contains("SessionCameraOpenCoordinator.noteAcquiring(AEViewer.this)"),
                "LIVE acquire is traced");
        require(v.contains("liveOpenMisses"),
                "LIVE does not bounce to WAITING on a one-tick closed aemon");
        require(v.contains("USB ACCESS after Interface select"),
                "ACCESS after Interface on a still-enumerated device is retried");
        require(!v.contains("skipClassicDvxAutobind("),
                "classic FX3 DVX is autobound last, not skipped");
        require(v.contains("UsbIds.samePhysicalDevice(byIndex, hw)"),
                "Interface click binds the clicked camera, not a shifted factory index");
        require(v.contains("not waiting for close of"),
                "ViewLoop does not join a hung closer for a different camera");
        require(v.contains("keepInterfaceGrant"),
                "ACCESS retry keeps the Interface grant so map does not steal");
        require(v.contains("isHungNativeHardware("),
                "Interface does not close() a hung synchronized open");
        require(v.contains("join so leftover viewers do not get ACCESS")
                || v.contains("cleanup: USB close still running"),
                "closing a viewer joins aemon.close so remaining windows can open");
        int bundle = v.indexOf("hwBundle = aemon.acquireAvailablePacketBundle()");
        int note = v.indexOf("SessionCameraOpenCoordinator.noteAcquiring(AEViewer.this)");
        require(bundle >= 0 && note > bundle,
                "typed PacketBundle LIVE path notes acquiring (not only grabInput)");
        String hotplug = methodBody(viewer,
                "private void onLibUsbHotplug(boolean arrived, int vid, int pid) {",
                "public boolean isCameraOpenInProgress()");
        require(hotplug.contains("isUiRestore()"),
                "hotplug is ignored while windows are still restoring");
        require(hotplug.contains("mayOpenUsb(this)"),
                "hotplug add does not clear nullInterface on every viewer");
        Path tester = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "USBRebindTester.java");
        String testerSrc = Files.readString(tester, StandardCharsets.UTF_8);
        require(testerSrc.contains("jaer.usbRebindTester\", \"false\""),
                "USBRebindTester is off unless -Djaer.usbRebindTester=true");
        require(v.contains("injectInterfaceMenuClick("),
                "AEViewer exposes Interface doClick for the optional tester");
    }

    private static void testDvxClassicVsMicroTypes() throws Exception {
        Path factory = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "cypressfx3libusb", "LibUsb3HardwareInterfaceFactory.java");
        String fac = Files.readString(factory, StandardCharsets.UTF_8);
        require(fac.contains("hardwareClassForBcdDevice("),
                "factory picks DVX HI class from bcdDevice without LibUsb.open");
        require(Files.exists(Paths.get("src", "net", "sf", "jaer", "hardwareinterface",
                "usb", "cypressfx3libusb", "DVXplorerMicroFX3HardwareInterface.java")),
                "Mini/Micro has its own HardwareInterface subclass");
        require(Files.exists(Paths.get("src", "ch", "unizh", "ini", "jaer", "chip",
                "retina", "DVXplorerMicro.java")),
                "Mini/Micro has its own AEChip subclass");
        Path detector = Paths.get("src", "net", "sf", "jaer", "hardwareinterface", "usb",
                "LiveDeviceChipDetector.java");
        String det = Files.readString(detector, StandardCharsets.UTF_8);
        require(det.contains("chipCompatibleWithHardware("),
                "VID/PID match does not bind classic DVX chip to a Micro HI");
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        require(Files.readString(viewer, StandardCharsets.UTF_8).contains("DVXplorerMicro.class.getName()"),
                "DVXplorerMicro is a default AEChip");
        require(DVXplorerFX3HardwareInterface.isCx3MipiBcdDevice(0x040A),
                "bcdDevice 0x040A is CX3 type 4");
        require(!DVXplorerFX3HardwareInterface.isCx3MipiBcdDevice(0x0308),
                "bcdDevice 0x0308 is classic FX3 type 3");
        require(DVXplorerFX3HardwareInterface.hardwareClassForBcdDevice(0x040A)
                        == DVXplorerMicroFX3HardwareInterface.class,
                "type 4 constructs DVXplorerMicroFX3HardwareInterface");
        require(DVXplorerFX3HardwareInterface.hardwareClassForBcdDevice(0x0308)
                        == DVXplorerFX3HardwareInterface.class,
                "type 3 constructs DVXplorerFX3HardwareInterface");
        String crashKey = "AEViewer.liveChipOffer.chip."
                + "DVXplorerMicroFX3HardwareInterface 152a:8419 bus1-addr4";
        require(crashKey.length() > java.util.prefs.Preferences.MAX_KEY_LENGTH,
                "enumerationKey after live-chip prefix exceeds Windows Preferences max");
        String compact = "AEViewer.liveChipOffer.default.152a:8419.DVXplorerMicroFX3.b1a4";
        require(compact.length() <= java.util.prefs.Preferences.MAX_KEY_LENGTH,
                "compact DVX Micro prefs key must fit Windows Preferences.MAX_KEY_LENGTH");
        String usbIds = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "UsbIds.java"), StandardCharsets.UTF_8);
        require(usbIds.contains("public static String prefsKey("),
                "UsbIds.prefsKey is the compact Preferences identity");
        require(usbIds.contains("HardwareInterface"),
                "prefsKey strips HardwareInterface so Micro vs classic stay distinct");
        require(usbIds.contains("public static String chipChooserPrefsKey("),
                "AEChip chooser prefs identity omits bus/addr");
        String stable = UsbIds.chipChooserPrefsKey(
                new UsbIds.Pair((short) 0x152a, (short) 0x841a),
                "DAViSFX3HardwareInterface");
        require("152a:841a.DAViSFX3".equals(stable),
                "chooser prefs key is vid:pid plus type, not bus/addr: " + stable);
        String stored = "AEViewer.liveChipOffer.default." + stable;
        require(stored.length() <= java.util.prefs.Preferences.MAX_KEY_LENGTH,
                "stable Davis chooser key must fit Windows Preferences.MAX_KEY_LENGTH");
        String viewerSrc = Files.readString(Paths.get("src", "net", "sf", "jaer",
                "graphics", "AEViewer.java"), StandardCharsets.UTF_8);
        require(viewerSrc.contains("loadLiveChipPrefForVidPid"),
                "dialog default still reads older bus/addr keys for the same VID/PID");
    }

    /**
     * Interface → Reset USB must stop every open USB HI before any
     * {@code LibUsb.resetDevice} / reopen. AEReader parse state is cleared on
     * the next startThread.
     */
    private static void testUsbResetClosesAllInterfaces() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        Path fx3 = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java");
        String reset = methodBody(viewer,
                "final public class ResetHardwareIntefaceAction extends MyAction {",
                "final public class FrameRateIncreaseAction extends MyAction {");
        require(reset.contains("detachUsbHardwareForBusReset()"),
                "USB reset detaches sibling viewers first");
        require(reset.contains("closeHardwareInterfacesWithTimeout("),
                "USB reset closes every detached USB HI on one thread");
        require(reset.contains("thisHw, true"),
                "USB reset marks the closer as a bus-reset closer");
        String await = methodBody(viewer,
                "private void awaitPendingHardwareClose() {",
                "private Thread closeHardwareInterfaceWithTimeout(");
        require(await.contains("usbBusResetCloser"),
                "ViewLoop joins the bus-reset closer before any open");
        String start = methodBody(fx3,
                "public void startThread() throws HardwareInterfaceException {",
                "private void startBulkTransferThread(long generation)");
        require(start.contains("resetDecodeState()"),
                "AEReader start clears parse state before a new USBTransferThread");
        Path davis = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "DAViSFX3HardwareInterface.java");
        String davisSrc = Files.readString(davis, StandardCharsets.UTF_8);
        require(davisSrc.contains("protected void resetDecodeState()"),
                "DAViS RetinaAEReader resets APS counters and assembler");
        require(!davisSrc.contains("Enable 'Ensure APS data transfer'"),
                "APS shortage must not recommend WaitOnTransferStall");
        require(davisSrc.contains("USB reset does not reset FPGA APS logic"),
                "APS desync log says USB reset does not reset FPGA logic");
        require(davisSrc.contains("warnReplugDavisIfApsStuck()"),
                "three short APS frames offer a replug dialog on this AEViewer");
        String viewerSrc = Files.readString(viewer, StandardCharsets.UTF_8);
        require(viewerSrc.contains("public void warnDavisApsStuckNeedReplug()"),
                "AEViewer hosts the Davis APS stuck / replug dialog");
        require(viewerSrc.contains("Unplug the Davis USB cable"),
                "Davis APS stuck dialog tells the user to replug");
        Path chip = Paths.get("src", "eu", "seebetter", "ini", "chips", "davis", "DavisBaseCamera.java");
        require(Files.readString(chip, StandardCharsets.UTF_8).contains("resetUsbApsAssembler()"),
                "chip extractor assembler is reset with the USB reader");
    }

    /**
     * DVS128 AEReader exceptional-shutdown used to {@code close()} on the
     * transfer thread. {@code interruptAndJoin} then interrupted+joined itself,
     * returned immediately, and {@code abandonNativeHandle} left WinUSB
     * holding the device ({@code LIBUSB_ERROR_ACCESS} on Interface rebind).
     */
    private static void testFx2AeReaderClosesOffReaderThread() throws Exception {
        Path lifecycle = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "UsbAsyncBulkReaderLifecycle.java");
        String life = Files.readString(lifecycle, StandardCharsets.UTF_8);
        require(life.contains("closeHostOffReaderThreadUnlessExclusivePause"),
                "exceptional AEReader exit during EVK4 pause must not close() siblings");
        require(life.contains("thread == Thread.currentThread()"),
                "interruptAndJoin must not join the current (AEReader) thread");
        Path fx2 = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx2libusb", "CypressFX2.java");
        String fx2Src = Files.readString(fx2, StandardCharsets.UTF_8);
        require(fx2Src.contains("closeHostOffReaderThreadUnlessExclusivePause"),
                "FX2 AEReader exceptional shutdown must not close() a sibling paused for EVK4");
        require(fx2Src.contains("closeHostOffReaderThread(monitor::close)")
                        || fx2Src.contains("closeHostOffReaderThreadUnlessExclusivePause("),
                "FX2 AEReader exceptional shutdown must not close() on AEReader");
        require(fx2Src.contains("CypressFX2.close() from AEReader; deferring off that thread"),
                "FX2 close() defers when invoked from AEReader");
        require(!fx2Src.contains("() -> monitor.close()"),
                "FX2 must not pass monitor.close as the USBTransferThread shutdown callback");
        Path fx3 = Paths.get("src", "net", "sf", "jaer",
                "hardwareinterface", "usb", "cypressfx3libusb", "CypressFX3.java");
        String fx3Src = Files.readString(fx3, StandardCharsets.UTF_8);
        require(fx3Src.contains("closeHostOffReaderThreadUnlessExclusivePause"),
                "FX3 AEReader must not close() when EVK4 pause empties sibling URBs");
        Path nrv = Paths.get("src", "nrv", "usb", "NRVAEReader.java");
        String nrvSrc = Files.readString(nrv, StandardCharsets.UTF_8);
        require(nrvSrc.contains("closeHostOffReaderThreadUnlessExclusivePause"),
                "NRV AEReader exceptional shutdown must not close() a sibling paused for EVK4");
    }

    /**
     * Ctrl+W / File → Close abort recording, playback, or Interface → None.
     * Must not {@code stopMe()} (that kills ViewLoop on LIVE). The menu item
     * stays enabled in LIVE so the accelerator fires. Recording stops without
     * unbinding the camera; None is only when LIVE or opening and not recording.
     */
    private static void testCtrlWAbortsActivityNotViewer() throws Exception {
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String src = Files.readString(viewer, StandardCharsets.UTF_8);
        String closeItem = methodBody(viewer,
                "private void closeMenuItemActionPerformed",
                "private void exportVideoMenuItemActionPerformed");
        require(closeItem.contains("closeOrAbortCurrentActivity()"),
                "File → Close / Ctrl+W must abort activity, not stopMe()");
        require(!closeItem.contains("stopMe()"),
                "File → Close must not stop ViewLoop");
        String abort = methodBody(viewer,
                "public void closeOrAbortCurrentActivity() {",
                "public boolean isRememberLastInterface()");
        int rec = abort.indexOf("isRecordingEnabled()");
        int play = abort.indexOf("PlayMode.PLAYBACK");
        int none = abort.indexOf("selectNoneInterface()");
        require(rec >= 0 && play > rec && none > play,
                "Ctrl+W priority: stop recording, then close playback, then Interface → None");
        require(abort.contains("stopSynchronizedRecording()"),
                "Ctrl+W stops all recordings when synchronized");
        require(abort.contains("stopRecording(true)"),
                "Ctrl+W stops this viewer's recording without toggling start");
        require(!abort.contains("toggleRecording()"),
                "Ctrl+W must not toggle recording (that can start a file)");
        require(!abort.contains("startRecording()"),
                "Ctrl+W must not start a recording");
        require(abort.contains("PlayMode.LIVE"),
                "Ctrl+W closes the camera only when LIVE (or opening)");
        require(!abort.contains("hw.isOpen()"),
                "Ctrl+W must not close leftover USB while WAITING");
        require(src.contains("closeMenuItem.setEnabled(true)"),
                "Ctrl+W menu item stays enabled in LIVE so the accelerator fires");
        require(src.contains("VK_W"),
                "Ctrl+W remains the File → Close accelerator");
        String noneRadio = methodBody(viewer,
                "noneInterfaceButton.addActionListener(new ActionListener() {",
                "noneInterfaceButton.setSelected(!interfaceAlreadyOpen)");
        require(noneRadio.contains("selectNoneInterface()"),
                "Interface → None radio still unbinds (click is not Ctrl+W while recording)");
        require(src.contains("bindCtrlWAbortToRootPane()"),
                "Ctrl+W on Interface → None does not steal abort-from-recording");
    }

    /**
     * After laptop sleep the camera is WAITING and aemon is closed, but the
     * recording file is still open. Disabling the shared ToggleRecordingAction
     * then made Stop (toolbar, File menu, L) a no-op.
     */
    private static void testRecordingStopStaysEnabledWithoutOpenCamera() throws Exception {
        String fix = methodBody(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                "void fixRecordingControls() {",
                "private void setRecordingControlsEnabled");
        require(fix.contains("isRecordingEnabled()"),
                "fixRecordingControls checks whether a recording is already open");
        require(fix.contains("canStart"),
                "fixRecordingControls distinguishes start (needs a source) from stop");
        require(!fix.contains("recordingButton.setEnabled(false);\n                    recordingMenuItem.setEnabled(false);\n                    return;"),
                "fixRecordingControls must not disable Stop solely because aemon is closed");
        Path viewer = Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java");
        String src = Files.readString(viewer, StandardCharsets.UTF_8);
        require(src.contains("setRecordingControlsEnabled(true)"),
                "an in-progress recording keeps the Stop action enabled");
        require(src.contains("Stop recording"),
                "Stop recording remains the in-progress label");

        Path prophesee = Paths.get("src", "prophesee", "usb", "PropheseeHardwareInterface.java");
        String pClose = methodBody(prophesee, "public void close() {", "public boolean isOpen()");
        int shut = pClose.indexOf("Imx636Init.shutdown");
        int abandon = pClose.indexOf("abandonNativeHandle");
        require(shut >= 0 && abandon > shut,
                "Prophesee close best-attempt ISSD Stop/Destroy before abandoning the handle");
        Path nrv = Paths.get("src", "nrv", "usb", "NRVHardwareInterface.java");
        String nrvClose = methodBody(nrv, "public void close() {", "public boolean isOpen()");
        require(nrvClose.contains("quiesceStreamingForUsbRestart()"),
                "NRV close best-attempt MODE_SELECT=0 before abandoning the handle");
    }

    /**
     * Laptop sleep while recording must stop the file and offer Save As, using
     * captured duration (not wall time that includes sleep).
     */
    private static void testRecordingSleepResumeOffersSave() throws Exception {
        require(net.sf.jaer.graphics.AEViewer.looksLikeSleepResume(30_000L, 1_000L),
                "30 s wall vs 1 s nano is sleep/resume");
        require(!net.sf.jaer.graphics.AEViewer.looksLikeSleepResume(25_000L, 25_000L),
                "USB hang of 25 s (wall==nano) is not sleep");
        require(net.sf.jaer.graphics.AEViewer.looksLikeSleepResume(95_000L, 95_000L),
                "Windows QPC jump of 95 s (wall==nano) is sleep");
        require(!net.sf.jaer.graphics.AEViewer.looksLikeSleepResume(2_000L, 0L),
                "2 s pause is not sleep");
        require("5m12s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationHms(5 * 60_000L + 12_000L)),
                "compact 5m12s");
        require("1m37s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(97_000_000L)),
                "compact 1m37s");
        require("1.37s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(1_370_000L)),
                "compact 1.37s");
        require("1h5s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(3_605_000_000L)),
                "compact 1h5s");
        require("0s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(0L)),
                "compact 0s");
        long dayUs = 86_400_000_000L;
        require("1d".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(dayUs)),
                "compact 1d");
        require("1d1h".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(dayUs + 3_600_000_000L)),
                "compact 1d1h");
        require("6d".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(6L * dayUs)),
                "compact 6d");
        require("1w".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(7L * dayUs)),
                "compact 1w");
        require("2w1d13m12.92s".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(
                15L * dayUs + 13L * 60_000_000L + 12_920_000L)),
                "compact 2w1d");
        require("1mo".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(30L * dayUs)),
                "compact 1mo");
        require("1mo6d".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(36L * dayUs)),
                "compact 1mo6d");
        require("2y3mo6d13h".equals(net.sf.jaer.graphics.AEViewer.formatRecordingDurationUs(
                (2L * 365L + 3L * 30L + 6L) * dayUs + 13L * 3_600_000_000L)),
                "compact 2y3mo6d13h");
        require(net.sf.jaer.graphics.AEViewer.formatRecordingDurationSpoken(5 * 60_000L + 12_000L)
                .contains("5 minutes 12 seconds"),
                "spoken duration");
        String src = Files.readString(Paths.get("src", "net", "sf", "jaer", "graphics", "AEViewer.java"),
                StandardCharsets.UTF_8);
        require(src.contains("stopRecordingBecauseLiveSourceEnded"),
                "USB unplug and sleep share the recording-ended save path");
        require(src.contains("dropping closed hardware wrapper"),
                "closed live wrapper (unplug or sleep) stops recording");
        require(src.contains("Live camera connection was lost"),
                "resume/unplug dialog names USB unplug or sleep");
        require(src.contains("Yes, save"),
                "resume/unplug dialog offers Yes, save");
        require(src.contains("No, discard"),
                "resume/unplug dialog offers No, discard");
        require(src.contains("confirmSaveOrDiscardRecording"),
                "resume/unplug uses a two-button save/discard prompt");
        require(src.contains("maybeWarnHostSleepForTimeLimitedRecording"),
                "time-limited recording warns if OS sleep is shorter than the limit");
        require(src.contains("HostSleepTimeout.claimWarningThisJvm"),
                "sleep-timeout warning is once per JVM");
        require(!src.contains("Set recording time limit"),
                "time limit lives on RecordingSetupDialog, not File menu");
        require(src.contains("confirmIfNeeded"),
                "start recording uses RecordingSetupDialog.confirmIfNeeded");
    }

    /**
     * Leftover JAERViewerRunning.txt with a live PID must offer force-quit via
     * {@link ProcessHandle} (not taskkill/kill). Never destroy this JVM.
     */
    private static void testLiveSemaphoreOffersForceQuit() throws Exception {
        long self = ProcessHandle.current().pid();
        require(!net.sf.jaer.util.JaerIssueReporter.looksLikeJaerProcess(self, System.currentTimeMillis()),
                "the starting JVM is not treated as a leftover jAER");
        require(!net.sf.jaer.util.JaerIssueReporter.forceQuitPid(self),
                "forceQuitPid refuses to destroy this process");
        require(net.sf.jaer.util.JaerIssueReporter.forceQuitPid(1_000_000_000_000L)
                || !net.sf.jaer.util.JaerIssueReporter.isPidAlive(1_000_000_000_000L),
                "forceQuitPid on a missing PID is not an error");
        String viewer = Files.readString(Paths.get("src", "net", "sf", "jaer", "JAERViewer.java"),
                StandardCharsets.UTF_8);
        require(viewer.contains("Force quit previous"),
                "live-semaphore dialog offers Force quit previous");
        require(viewer.contains("JaerIssueReporter.forceQuitPid"),
                "live-semaphore Force quit uses ProcessHandle destroy");
        require(viewer.contains("looksLikeJaerProcess"),
                "Force quit is refused when the PID does not look like jAER");
        String reporter = Files.readString(Paths.get("src", "net", "sf", "jaer", "util", "JaerIssueReporter.java"),
                StandardCharsets.UTF_8);
        require(reporter.contains("destroyForcibly()"),
                "force quit escalates to destroyForcibly");
        require(reporter.contains("ProcessHandle.of"),
                "PID liveness uses ProcessHandle (OS independent)");
        require(reporter.contains("fileOpenHandoff=1"),
                "semaphore advertises file-open handoff for a second double-click");
        String fileOpen = Files.readString(
                Paths.get("src", "net", "sf", "jaer", "util", "Install4jFileOpen.java"),
                StandardCharsets.UTF_8);
        require(fileOpen.contains("tryHandoffToLiveInstance"),
                "second launch with a file can hand off to the live instance");
        require(fileOpen.contains("open-requests"),
                "Linux file-open handoff uses tmpdir open-requests");
    }

    private static String methodBody(Path path, String start, String end) throws Exception {
        String source = Files.readString(path, StandardCharsets.UTF_8);
        int from = source.indexOf(start);
        require(from >= 0, "source contains " + start + " in " + path);
        int to = source.indexOf(end, from + start.length());
        require(to > from, "source contains " + end + " in " + path);
        return source.substring(from, to);
    }

    private static void require(boolean cond, String msg) {
        assertions++;
        if (!cond) {
            throw new AssertionError(msg);
        }
    }
}
