package uk.smartdev.wave;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Real loopback HTTP. No device, multicast or permissions required. */
public final class RelayTest {
    private static final String PHONE = "127.0.0.1";

    private static void check(boolean pass, String hint) {
        if (!pass) throw new AssertionError(hint);
    }

    private static Socket open(URI endpoint, String method, String path) throws IOException {
        Socket client = new Socket(endpoint.getHost(), endpoint.getPort());
        client.setSoTimeout(2000);
        if (method != null) {
            String request = method + " " + path + " HTTP/1.1\r\nHost: " + endpoint.getAuthority()
                    + "\r\nRange: bytes=0-\r\nIcy-MetaData: 1\r\n\r\n";
            client.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
        }
        return client;
    }

    private static void headers(Socket client, int status) throws IOException {
        StringBuilder result = new StringBuilder();
        InputStream in = client.getInputStream();
        while (result.indexOf("\r\n\r\n") == -1) {
            int b = in.read();
            check(b >= 0 && result.length() < 8192, "Malformed HTTP response");
            result.append((char) b);
        }
        String header = result.toString();
        check(header.startsWith("HTTP/1.1 " + status + " "), header);
        if (status == 200) {
            check(header.contains("Content-Type: audio/mpeg\r\n"), header);
            check(header.contains("Connection: close\r\n"), header);
            check(header.contains("icy-br: 192\r\n"), header);
            check(!header.contains("Content-Length") && !header.contains("Transfer-Encoding"), header);
        }
    }

    private static byte[] frame(int marker) {
        byte[] b = new byte[626];
        Arrays.fill(b, (byte) marker);
        return b;
    }

    private static void read(Socket client, int from, int to) throws IOException {
        DataInputStream in = new DataInputStream(client.getInputStream());
        byte[] actual = new byte[626];
        for (int i = from; i <= to; i++) {
            in.readFully(actual);
            check(Arrays.equals(frame(i), actual), "Missing or corrupt frame " + i);
        }
    }

    private static void eof(Socket socket) throws IOException {
        try { check(socket.getInputStream().read() < 0, "Expected closed connection"); }
        catch (SocketException reset) { /* closed before reading the request */ }
    }

    public static void main(String[] args) throws Exception {
        try {
            new Relay("0.0.0.0", PHONE).close();
            throw new AssertionError("Wildcard bind accepted");
        } catch (IOException expected) { /* must bind one interface */ }
        String first;
        try (Relay denied = new Relay(PHONE, "127.0.0.2")) {
            URI endpoint = URI.create(denied.url());
            first = endpoint.getPath();
            try (Socket client = open(endpoint, null, null)) { eof(client); }
        }
        try (Relay relay = new Relay(PHONE, PHONE)) {
            URI uri = URI.create(relay.url());
            String path = uri.getPath();
            check(!first.equals(path) && path.matches("/[a-f0-9]{32}\\.mp3"), "Session token");
            for (int i = 1; i <= 100; i++) relay.push(frame(i));
            try (Socket bad = open(uri, "GET", first)) {
                headers(bad, 404);
                eof(bad);
            }
            try (Socket head = open(uri, "HEAD", path)) {
                headers(head, 200);
                eof(head);
            }
            check(relay.bytesSent() == 0 && !relay.connected(), "Probe counted as audio");
            try (Socket live = open(uri, "GET", path)) {
                headers(live, 200);
                read(live, 82, 100);
                relay.push(new byte[0]);
                for (int i = 101; i <= 120; i++) relay.push(frame(i));
                read(live, 101, 120);
                for (int i = 0; i < 100 && !relay.connected(); i++) Thread.sleep(5);
                check(relay.connected(), "Healthy listener missing");
                try (Socket second = open(uri, "GET", relay.url())) {
                    headers(second, 200);
                    read(second, 102, 120);
                    relay.push(frame(121));
                    read(live, 121, 121);
                    read(second, 121, 121);
                    for (int i = 0; i < 100 && relay.bytesSent() < 60 * 626; i++) Thread.sleep(5);
                    check(relay.bytesSent() == 60 * 626, "Payload accounting");
                }
            }
            // Force ring wrap at faster than real time, with a client that does not read.
            try (Socket slow = open(uri, "GET", path)) {
                headers(slow, 200);
                for (int i = 1; i <= 20000; i++) relay.push(frame(i));
                try (Socket fresh = open(uri, "GET", path)) {
                    headers(fresh, 200);
                    read(fresh, 19982, 20000);
                    relay.close();
                    eof(fresh);
                    check(!relay.connected(), "Still connected after shutdown");
                }
            }
        }
        System.out.println("Relay passed: private endpoint, probes, live frames, reconnect, backpressure and shutdown.");
    }
}
