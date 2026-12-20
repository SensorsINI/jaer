package net.sf.jaer.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;

import org.junit.Test;

public class LocalPortOwnerTest {

    @Test
    public void findsThisProcessListeningOnALocalPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            int port = socket.getLocalPort();
            LocalPortOwner.Owner owner = LocalPortOwner.findTcpListener(port);
            assertTrue(owner.detail, owner.found());
            assertEquals(ProcessHandle.current().pid(), owner.pid.longValue());
        }
    }

    @Test
    public void parsesWindowsNetstatListenLine() {
        Long pid = LocalPortOwner.parseWindowsNetstatListenPid(
                "  TCP    127.0.0.1:14100        0.0.0.0:0              LISTENING       90124",
                14100);
        assertEquals(Long.valueOf(90124L), pid);
        Long ipv6 = LocalPortOwner.parseWindowsNetstatListenPid(
                "  TCP    [::ffff:127.0.0.1]:14102  [::]:0                 LISTENING       90124",
                14102);
        assertEquals(Long.valueOf(90124L), ipv6);
    }
}
