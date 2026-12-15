package net.sf.jaer.util;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Answers {@code jaer-discover} on UDP {@link #PORT} with the control ports
 * bound in this process. One socket, shared by every viewer and chip.
 * The socket never dispatches a command.
 */
public final class RemoteControlDiscovery {

    public static final int PORT = 8994;
    public static final String PROBE = "jaer-discover";

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final RemoteControlDiscovery INSTANCE = new RemoteControlDiscovery();

    private final String processId;
    private final List<Service> services = new ArrayList<>();
    private DatagramSocket socket;
    private Thread thread;

    private RemoteControlDiscovery() {
        processId = Long.toHexString(UUID.randomUUID().getMostSignificantBits());
    }

    /** Advertise a control socket that has already bound. */
    public static void register(RemoteControl control, String role, String label) {
        if (control == null || role == null) {
            return;
        }
        INSTANCE.add(control, role, label == null ? "" : label);
    }

    public static void unregister(RemoteControl control) {
        if (control == null) {
            return;
        }
        INSTANCE.remove(control);
    }

    private void add(RemoteControl control, String role, String label) {
        synchronized (services) {
            removeLocked(control);
            Service service = new Service();
            service.control = control;
            service.role = role;
            service.port = control.getPort();
            service.label = label.replace('\n', ' ').replace('\r', ' ').trim();
            services.add(service);
        }
        ensureListening();
    }

    private void remove(RemoteControl control) {
        synchronized (services) {
            removeLocked(control);
        }
    }

    private void removeLocked(RemoteControl control) {
        services.removeIf(s -> s.control == control);
    }

    private void ensureListening() {
        synchronized (this) {
            if (socket != null && !socket.isClosed()) {
                return;
            }
            try {
                DatagramSocket opened = new DatagramSocket(null);
                opened.setReuseAddress(true);
                opened.bind(new InetSocketAddress(PORT));
                socket = opened;
            } catch (SocketException e) {
                log.warning("RemoteControl discovery not listening on UDP " + PORT + ": " + e);
                return;
            }
            thread = new Thread(this::loop, "RemoteControlDiscovery");
            thread.setDaemon(true);
            thread.start();
            log.info("RemoteControl discovery listening on UDP " + PORT);
        }
    }

    private void loop() {
        DatagramSocket bound = socket;
        while (bound != null && !bound.isClosed()) {
            try {
                byte[] buf = new byte[256];
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                bound.receive(packet);
                String line = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).trim();
                if (!PROBE.equals(line)) {
                    continue;
                }
                byte[] reply = replyText().getBytes(StandardCharsets.UTF_8);
                DatagramPacket out = new DatagramPacket(reply, reply.length, packet.getAddress(), packet.getPort());
                bound.send(out);
            } catch (SocketException e) {
                break;
            } catch (IOException e) {
                log.warning("RemoteControl discovery: " + e);
                break;
            }
        }
    }

    private String replyText() {
        StringBuilder sb = new StringBuilder();
        sb.append("jaer 1 ").append(processId).append('\n');
        synchronized (services) {
            for (Service service : services) {
                if ("chip".equals(service.role)) {
                    sb.append("chip ").append(service.port);
                    if (!service.label.isEmpty()) {
                        sb.append(' ').append(service.label);
                    }
                    sb.append('\n');
                } else {
                    sb.append("viewer ").append(service.port).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static final class Service {
        RemoteControl control;
        String role;
        int port;
        String label;
    }
}
