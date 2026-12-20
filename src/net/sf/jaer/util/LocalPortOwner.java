package net.sf.jaer.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Finds the process that is listening on a localhost TCP port.
 * Linux reads {@code /proc/net/tcp} and {@code /proc/net/tcp6}.
 * Windows parses {@code netstat -ano -p TCP}. Both paths use
 * {@link ProcessHandle} for the program name.
 */
public final class LocalPortOwner {

    private static final int WINDOWS_NETSTAT_TIMEOUT_S = 4;

    private LocalPortOwner() {
    }

    /** Listening PID and a one-line description, or a short reason when unknown. */
    public static final class Owner {
        public final Long pid;
        public final String detail;

        Owner(Long pid, String detail) {
            this.pid = pid;
            this.detail = detail == null ? "" : detail;
        }

        public boolean found() {
            return pid != null;
        }
    }

    /**
     * Looks up the listener on {@code port}. Never throws. The lookup is meant
     * to stay short enough for a warning dialog.
     */
    public static Owner findTcpListener(int port) {
        if (port < 1 || port > 65535) {
            return new Owner(null, "invalid port " + port);
        }
        try {
            Long pid = isWindows() ? findWindowsTcpPid(port) : findLinuxTcpPid(port);
            if (pid == null) {
                return new Owner(null, "no listening process identified for TCP " + port);
            }
            String summary = JaerIssueReporter.processSummary(pid);
            String who = pid == ProcessHandle.current().pid()
                    ? "this jAER process (PID " + pid + ")"
                    : "PID " + pid;
            return new Owner(pid, who + ": " + summary);
        } catch (Exception e) {
            return new Owner(null, "could not identify the process on TCP " + port + ": " + e.getMessage());
        }
    }

    static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("win");
    }

    static Long findLinuxTcpPid(int port) throws IOException {
        Long inode = findLinuxListenInode(Path.of("/proc/net/tcp"), port, false);
        if (inode == null) {
            inode = findLinuxListenInode(Path.of("/proc/net/tcp6"), port, true);
        }
        if (inode == null) {
            return null;
        }
        return findPidForSocketInode(inode);
    }

    /**
     * {@code /proc/net/tcp} local address is {@code HEXIP:HEXPORT}. State
     * {@code 0A} is LISTEN. The inode is field 9 (0-based).
     */
    static Long findLinuxListenInode(Path table, int port, boolean ipv6) throws IOException {
        if (!Files.isRegularFile(table)) {
            return null;
        }
        String portHex = String.format("%04X", port);
        try (BufferedReader reader = Files.newBufferedReader(table, StandardCharsets.US_ASCII)) {
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (header) {
                    header = false;
                    continue;
                }
                String[] parts = line.trim().split("\\s+");
                if (parts.length < 10) {
                    continue;
                }
                if (!"0A".equalsIgnoreCase(parts[3])) {
                    continue;
                }
                String local = parts[1];
                int colon = local.lastIndexOf(':');
                if (colon < 0) {
                    continue;
                }
                if (!portHex.equalsIgnoreCase(local.substring(colon + 1))) {
                    continue;
                }
                if (ipv6 && colon != 32) {
                    continue;
                }
                if (!ipv6 && colon != 8) {
                    continue;
                }
                try {
                    return Long.parseLong(parts[9]);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    static Long findPidForSocketInode(long inode) throws IOException {
        String needle = "socket:[" + inode + "]";
        Path proc = Path.of("/proc");
        try (DirectoryStream<Path> pids = Files.newDirectoryStream(proc)) {
            for (Path pidDir : pids) {
                String name = pidDir.getFileName().toString();
                if (!isDecimal(name)) {
                    continue;
                }
                Path fdDir = pidDir.resolve("fd");
                if (!Files.isDirectory(fdDir)) {
                    continue;
                }
                try (DirectoryStream<Path> fds = Files.newDirectoryStream(fdDir)) {
                    for (Path fd : fds) {
                        try {
                            if (needle.equals(Files.readSymbolicLink(fd).toString())) {
                                return Long.parseLong(name);
                            }
                        } catch (IOException | SecurityException ignored) {
                            // Other users' fds, or a raced close.
                        }
                    }
                } catch (IOException | SecurityException ignored) {
                    // Permission denied for another user's process.
                }
            }
        }
        return null;
    }

    static Long findWindowsTcpPid(int port) throws IOException, InterruptedException {
        Process process = new ProcessBuilder("netstat", "-ano", "-p", "TCP")
                .redirectErrorStream(true)
                .start();
        boolean finished = process.waitFor(WINDOWS_NETSTAT_TIMEOUT_S, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            return null;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.US_ASCII))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Long pid = parseWindowsNetstatListenPid(line, port);
                if (pid != null) {
                    return pid;
                }
            }
        }
        return null;
    }

    /**
     * {@code TCP    127.0.0.1:14100    0.0.0.0:0    LISTENING    1234}
     * IPv6 forms use {@code [::]:14100} or {@code [::ffff:127.0.0.1]:14100}.
     */
    static Long parseWindowsNetstatListenPid(String line, int port) {
        if (line == null) {
            return null;
        }
        String trimmed = line.trim();
        if (!trimmed.regionMatches(true, 0, "TCP", 0, 3)) {
            return null;
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length < 5) {
            return null;
        }
        if (!"LISTENING".equalsIgnoreCase(parts[3])) {
            return null;
        }
        if (!windowsLocalPortMatches(parts[1], port)) {
            return null;
        }
        try {
            return Long.parseLong(parts[4]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static boolean windowsLocalPortMatches(String local, int port) {
        if (local == null) {
            return false;
        }
        int colon = local.lastIndexOf(':');
        if (colon < 0 || colon == local.length() - 1) {
            return false;
        }
        try {
            return Integer.parseInt(local.substring(colon + 1)) == port;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isDecimal(String s) {
        if (s == null || s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
