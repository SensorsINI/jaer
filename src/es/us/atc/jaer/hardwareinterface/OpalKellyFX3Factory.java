/*
 * Copyright (C) 2021 arios.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,
 * MA 02110-1301  USA
 */
package es.us.atc.jaer.hardwareinterface;

import com.opalkelly.frontpanel.okFrontPanel;
import de.thesycon.usbio.PnPNotifyInterface;
import java.util.logging.Logger;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.HardwareInterfaceFactoryInterface;

/**
 *
 * @author Antonio Ríos, University of Seville, arios@us.es, 01/02/2021
 */
public class OpalKellyFX3Factory implements HardwareInterfaceFactoryInterface, PnPNotifyInterface {

    static final Logger log = Logger.getLogger("net.sf.jaer");
    final static Logger LOG = Logger.getLogger("net.sf.jaer");
    private static final String GUID = "{c4caf39f-201c-46d2-813b-9f6542cc7686}";
    private static final OpalKellyFX3Factory instance = new OpalKellyFX3Factory();
   /** classes can check this before trying to do things with UsbIo */
    private static boolean libraryLoaded = false;

    static {
        try {
            loadNativeLibraries();
            libraryLoaded = true;
        } catch (UnsatisfiedLinkError e) {
            log.info(e.getMessage() + ": OpalKelly DLL / library not loaded (OpalKelly devices disabled). Check that java.library.path matches the JVM bitness.");
        }
    }

    /**
     * Loads the Opal Kelly native libraries. On Windows the JNI library okjFrontPanel.dll depends on okFrontPanel.dll,
     * which the JVM does not find next to it unless it is already loaded, so it is loaded first. Both files must be in
     * java.library.path (the jars folder). Other platforms ship the dependency inside the JNI library.
     *
     * @throws UnsatisfiedLinkError if the JNI library cannot be loaded
     */
    static synchronized void loadNativeLibraries() {
        try {
            System.loadLibrary("okFrontPanel");
        } catch (UnsatisfiedLinkError e) {
            // not present as a separate library on this platform; the JNI library load below reports real problems
        }
        System.loadLibrary("okjFrontPanel");
    }

    public OpalKellyFX3Factory() {
    }

    @Override
    public int getNumInterfacesAvailable() {
        if(!libraryLoaded) return 0;
        okFrontPanel opalkelly = new okFrontPanel();
        int numInterfacesAvaible = opalkelly.GetDeviceCount();
        opalkelly.delete();
        return numInterfacesAvaible;
    }

    public static OpalKellyFX3Factory instance() {
        return instance;
    }

    @Override
    public HardwareInterface getFirstAvailableInterface() throws HardwareInterfaceException {
        return getInterface(0);
    }

    @Override
    public HardwareInterface getInterface(int n) throws HardwareInterfaceException {
        if (!libraryLoaded) {
            throw new HardwareInterfaceException("OpalKelly okjFrontPanel native library not loaded");
        }
        if (n < 0 || n >= getNumInterfacesAvailable()) {
            throw new HardwareInterfaceException("No Opal Kelly device with index " + n);
        }
        return new OpalKellyFX3Monitor(n);
    }

    @Override
    public String getGUID() {
        return this.GUID;
    }

    @Override
    public void onAdd() {
        LOG.info("Opal Kelly FX3 device added");
    }

    @Override
    public void onRemove() {
        LOG.info("Opal Kelly FX3 device removed");
    }

}
