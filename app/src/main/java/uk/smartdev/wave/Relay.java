package uk.smartdev.wave;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** One local, finite-lifetime radio endpoint. No audio is written to storage. */
public final class Relay implements AutoCloseable {
    // 1152 stereo samples per MP3 frame at 44100 Hz. New readers start near live.
    private static final int PREROLL = 19, CAPACITY = 76, MAX_PEERS = 4;
    private static final long SECOND = 1_000_000_000L;
    private static final byte[] OK = ascii("HTTP/1.1 200 OK\r\n"
            + "Content-Type: audio/mpeg\r\nConnection: close\r\nCache-Control: no-store\r\n"
            + "Accept-Ranges: none\r\nicy-name: SoYes\r\nicy-br: 192\r\nicy-pub: 0\r\n\r\n");
    private static final byte[] MISSING = ascii("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
    private final ServerSocket server;
    private final InetAddress speaker;
    private final String path, url;
    private final AtomicLong sent = new AtomicLong();
    private final List<Peer> peers = new ArrayList<>();
    private final byte[][] audio = new byte[CAPACITY][];
    private final long[] times = new long[CAPACITY];
    private long end;
    private volatile boolean closed;

    /** Bind on the phone's Wi-Fi address only. Call from a background thread. */
    public Relay(String phoneIp, String speakerIp) throws IOException {
        InetAddress phone = address(phoneIp);
        speaker = address(speakerIp);
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        StringBuilder token = new StringBuilder("/");
        for (byte b : nonce) token.append(Integer.toHexString(256 + (b & 255)), 1, 3);
        path = token + ".mp3";
        server = new ServerSocket();
        try {
            server.bind(new InetSocketAddress(phone, 0), MAX_PEERS);
            server.setSoTimeout(1000);
            url = "http://" + phone.getHostAddress() + ":" + server.getLocalPort() + path;
            start("SoYes server", this::accept);
        } catch (IOException | RuntimeException e) {
            dispose(server);
            throw e;
        }
    }

    private static InetAddress address(String text) throws IOException {
        if (text == null || !text.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))
            throw new IOException("Expected an IPv4 address.");
        String[] parts = text.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            int n = Integer.parseInt(parts[i]);
            if (n > 255) throw new IOException("Invalid IPv4 address.");
            bytes[i] = (byte) n;
        }
        InetAddress addr = InetAddress.getByAddress(bytes);
        if (addr.isAnyLocalAddress() || addr.isMulticastAddress())
            throw new IOException("Expected a specific unicast address.");
        return addr;
    }

    public String url() { return url; }
    public long bytesSent() { return sent.get(); }

    public synchronized boolean connected() {
        long now = System.nanoTime();
        for (Peer peer : peers) {
            if (peer.wroteAudio && now - peer.progress < 2 * SECOND) return true;
        }
        return false;
    }

    /** Takes ownership of a fresh independent MP3 frame. Never waits for network I/O. */
    public synchronized void push(byte[] frame) {
        if (closed || frame.length == 0) return;
        int index = (int) (end++ % CAPACITY);
        times[index] = System.nanoTime();
        audio[index] = frame;
        notifyAll();
    }

    private synchronized byte[] next(Peer peer) throws InterruptedException {
        while (!closed && !peer.socket.isClosed()) {
            if (peer.cursor < 0 || end - peer.cursor > CAPACITY)
                peer.cursor = Math.max(0, end - PREROLL);
            long now = System.nanoTime();
            while (peer.cursor < end) {
                int index = (int) (peer.cursor++ % CAPACITY);
                if (now - times[index] < 2 * SECOND) return audio[index];
            }
            wait(1000);
        }
        return null;
    }

    private void accept() {
        try {
            while (!closed) {
                // Socket write timeouts are unavailable on Android. Close a stalled
                // connection from this thread, freeing its slot for a reconnect.
                long now = System.nanoTime();
                Peer[] current;
                synchronized (this) { current = peers.toArray(new Peer[0]); }
                for (Peer peer : current)
                    if (now - peer.progress > 6 * SECOND) dispose(peer.socket);
                Socket socket;
                try { socket = server.accept(); }
                catch (SocketTimeoutException idle) { continue; }
                Peer peer = new Peer(socket);
                boolean allowed;
                synchronized (this) {
                    allowed = !closed && peers.size() < MAX_PEERS && speaker.equals(socket.getInetAddress());
                    if (allowed) peers.add(peer);
                }
                if (allowed) start("SoYes listener", peer);
                else dispose(socket);
            }
        } catch (IOException ignored) {
            // Closing the server wakes a pending accept().
        } finally { close(); }
    }

    private final class Peer implements Runnable {
        final Socket socket;
        long cursor = -1;
        volatile long progress = System.nanoTime();
        volatile boolean wroteAudio;
        Peer(Socket socket) { this.socket = socket; }

        @Override public void run() {
            try {
                socket.setSoTimeout(3000);
                socket.setSendBufferSize(12 * 1024);
                socket.setTcpNoDelay(true);
                String[] request = readRequest(socket.getInputStream()).split(" ", 3);
                OutputStream out = socket.getOutputStream();
                if (request.length != 3 || !(request[1].equals(path) || request[1].equals(url))
                        || !(request[0].equals("GET") || request[0].equals("HEAD"))) {
                    out.write(MISSING);
                    return;
                }
                // Live streams have no byte offsets. Ignore any Range probe and
                // use close-delimited HTTP, with no chunk markers or ICY metadata.
                out.write(OK);
                if (request[0].equals("HEAD")) return;
                byte[] frame;
                while ((frame = next(this)) != null) {
                    out.write(frame);
                    sent.addAndGet(frame.length);
                    progress = System.nanoTime();
                    wroteAudio = true;
                }
            } catch (IOException ignored) {
                // Normal when the player probes, disconnects, or changes sources.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (Relay.this) { peers.remove(this); }
                dispose(socket);
            }
        }
    }

    private static String readRequest(InputStream stream) throws IOException {
        BufferedInputStream in = new BufferedInputStream(stream);
        StringBuilder first = new StringBuilder();
        boolean firstLine = true, empty = true;
        for (int i = 0; i < 8192; i++) {
            int b = in.read();
            if (b < 0) break;
            if (b == '\r') continue;
            if (b == '\n') {
                if (empty) return first.toString();
                empty = true;
                firstLine = false;
            } else {
                empty = false;
                if (firstLine) first.append((char) b);
            }
        }
        throw new IOException("Incomplete or oversized HTTP request.");
    }

    private static void start(String name, Runnable job) {
        Thread thread = new Thread(job, name);
        thread.setDaemon(true);
        thread.start();
    }

    private static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }
    private static void dispose(Closeable resource) {
        try { resource.close(); } catch (IOException ignored) {}
    }

    @Override public void close() {
        Peer[] current;
        synchronized (this) {
            if (closed) return;
            closed = true;
            current = peers.toArray(new Peer[0]);
            peers.clear();
            Arrays.fill(audio, null);
            notifyAll();
        }
        dispose(server);
        for (Peer peer : current) dispose(peer.socket);
    }
}
