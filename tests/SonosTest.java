package uk.smartdev.wave;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Host-only integration tests. Uses real HTTP on loopback. No home network required.
 * Run in its own JVM, since URLStreamHandlerFactory is a process-wide setting.
 */
public final class SonosTest {
    private static final String SEED = "192.168.88.5";
    private static final String PLAYER = "RINCON_0000AAAABBBB01400";
    private static final String ROOM = "RINCON_0000AAAAFFFF01400";
    private static final String INSTANCE = "<InstanceID>0</InstanceID>";
    private static final String CHANNEL = "<Channel>Master</Channel>";
    private static final String AV = "AVTransport", GROUP = "GroupRenderingControl", RC = "RenderingControl";
    private static final String NS = "urn:schemas-upnp-org:service:";
    private static final Queue<Reply> requests = new ConcurrentLinkedQueue<>();
    private static final AtomicReference<Throwable> serverError = new AtomicReference<>();
    private static int calls;

    private static class Reply {
        final String service, action, response;
        final String[] expected;
        final int status;

        Reply(String service, String action, int status, String response, String... expected) {
            this.service = service;
            this.action = action;
            this.status = status;
            this.response = response;
            this.expected = expected;
        }
    }

    private static void expect(String service, String action, String response, String... expected) {
        requests.add(new Reply(service, action, 200,
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body>"
                + "<u:" + action + "Response xmlns:u=\"" + NS + service + ":1\">"
                + response + "</u:" + action + "Response></s:Body></s:Envelope>", expected));
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void handle(HttpExchange exchange) throws IOException {
        int code;
        byte[] bytes;
        try {
            Reply reply = requests.remove();
            String root = reply.service.equals("ZoneGroupTopology") ? "/" : "/MediaRenderer/";
            check(exchange.getRequestURI().getPath().equals(root + reply.service + "/Control"), "Wrong path");
            check(exchange.getRequestMethod().equals("POST"), "Expected POST");
            check(exchange.getRequestHeaders().getFirst("SOAPAction").equals(
                    "\"" + NS + reply.service + ":1#" + reply.action + "\""), "Wrong SOAP action");
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = exchange.getRequestBody()) {
                byte[] data = new byte[4096];
                int n;
                while ((n = in.read(data)) != -1) buf.write(data, 0, n);
            }
            String body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            check(body.contains("<u:" + reply.action + " xmlns:u=\"" + NS + reply.service + ":1\">"),
                    "Wrong XML action or namespace");
            if (!reply.service.equals("ZoneGroupTopology")) check(body.contains(INSTANCE), "Missing InstanceID");
            for (String s : reply.expected) check(body.contains(s), "Missing " + s + " in " + body);
            if (reply.status == 302) exchange.getResponseHeaders().add("Location", "http://example.invalid/");
            bytes = reply.response.getBytes(StandardCharsets.UTF_8);
            code = reply.status;
            calls++;
        } catch (Throwable e) {
            serverError.compareAndSet(null, e);
            code = 500;
            bytes = new byte[0];
        }
        exchange.getResponseHeaders().add("Content-Type", "text/xml; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try {
            exchange.getResponseBody().write(bytes);
        } finally {
            exchange.close();
        }
    }

    private interface Action { void run() throws IOException; }

    private static void fails(Action action, String detail) {
        try {
            action.run();
            throw new AssertionError("Expected an error about " + detail);
        } catch (IOException expected) {
            check(expected.getMessage().contains(detail), "Unexpected error " + expected);
        }
    }

    private static String xml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String member(String id, String name, String ip, String flags) {
        return "<ZoneGroupMember UUID=\"" + id + "\" ZoneName=\"" + name + "\" Location=\"http://"
                + ip + ":1400/xml/device_description.xml\" " + flags + "/>";
    }

    private static void checkTopology() throws Exception {
        String topology = "<ZoneGroupState><ZoneGroups><ZoneGroup Coordinator=\"" + PLAYER + "\">"
                + "<ZoneGroupMember UUID=\"" + PLAYER + "\" ZoneName=\"TV &amp; films\" Location=\"http://"
                + SEED + ":1400/xml/device_description.xml\"><Satellite UUID=\"RINCON_REAR\" "
                + "Location=\"http://192.168.88.6:1400/xml/device_description.xml\"/></ZoneGroupMember>"
                + member(ROOM, "Café", "192.168.88.8", "")
                + member(ROOM, "Duplicate", "192.168.88.9", "")
                + member("RINCON_HIDDEN", "Pair", "192.168.88.7", "Invisible=\"1\"")
                + member("RINCON_BRIDGE", "Bridge", "192.168.88.10", "IsZoneBridge=\"1\"")
                + member("RINCON_HOST", "Host", "example.invalid", "")
                + member("RINCON_PUBLIC", "External", "192.0.2.1", "")
                + "</ZoneGroup></ZoneGroups></ZoneGroupState>";
        expect("ZoneGroupTopology", "GetZoneGroupState",
                "<ZoneGroupState>" + xml(topology) + "</ZoneGroupState>");
        List<Sonos.Room> rooms = Sonos.topology(SEED);
        check(rooms.size() == 2, "Visible members only");
        Sonos.Room room = rooms.get(0);
        check(room.name.equals("Café") && room.id.equals(ROOM) && room.ip.equals("192.168.88.8")
                && room.coordinator.equals(PLAYER), "Room mapping or order");
        check(rooms.get(1).name.equals("TV & films"), "Escaped name");
    }

    private static void checkControls() throws Exception {
        expect(RC, "GetVolume", "<CurrentVolume>14</CurrentVolume>", CHANNEL);
        check(Sonos.volume(SEED) == 14, "Read individual level");
        expect(RC, "SetVolume", "", CHANNEL, "<DesiredVolume>0</DesiredVolume>");
        Sonos.volume(SEED, -1);
        expect(GROUP, "GetGroupVolume", "<CurrentVolume>24</CurrentVolume>");
        check(Sonos.groupVolume(SEED) == 24, "Read group level");
        expect(GROUP, "SnapshotGroupVolume", "");
        expect(GROUP, "SetGroupVolume", "", "<DesiredVolume>100</DesiredVolume>");
        Sonos.groupVolume(SEED, 101);
        expect(AV, "SetAVTransportURI", "", "<CurrentURI>x-rincon:" + PLAYER + "</CurrentURI>",
                "<CurrentURIMetaData></CurrentURIMetaData>");
        Sonos.join(SEED, PLAYER);
        expect(AV, "BecomeCoordinatorOfStandaloneGroup", "");
        Sonos.leave(SEED);
        String audio = "//192.168.88.1:52354/token.mp3?a=1&b=2";
        String uri = "x-rincon-mp3radio:" + audio;
        expect(AV, "SetAVTransportURI", "", "<CurrentURI>" + xml(uri) + "</CurrentURI>",
                "&lt;dc:title&gt;SoYes&lt;/dc:title&gt;", "object.item.audioItem.audioBroadcast");
        expect(AV, "Play", "", "<Speed>1</Speed>");
        Sonos.play(SEED, "http:" + audio);
        expect(AV, "GetMediaInfo", "<CurrentURI>" + xml(uri) + "</CurrentURI>");
        check(Sonos.currentUri(SEED).equals(uri), "Current radio URI");
        expect(AV, "GetTransportInfo", "<CurrentTransportState>PLAYING</CurrentTransportState>");
        check(Sonos.state(SEED).equals("PLAYING"), "Playing state");
        expect(AV, "Stop", "");
        Sonos.stop(SEED);
    }

    private static void checkBoundaries() throws Exception {
        String ssdp = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\nUSN: uuid:" + PLAYER;
        check(Sonos.speakerReply(ssdp), "ZonePlayer response");
        check(!Sonos.speakerReply(ssdp.replace("ZonePlayer", "Printer")), "Unexpected discovery reply");
        for (String good : new String[]{"172.16.0.4", "172.31.11.1", "10.0.0.3", "192.168.0.2"})
            check(Sonos.privateIp(good), "Expected valid LAN address");
        for (String bad : new String[]{"127.0.0.1", "172.32.0.7", "172.15.0.3", "10.0.256.1",
                "169.254.169.254", "10.001.0.2", "10.0.0.2:1400", "localhost", "10.0.0.1@host", ""})
            fails(() -> Sonos.topology(bad), "IPv4");
        fails(() -> Sonos.join(SEED, "<bad>"), "Invalid");
        fails(() -> Sonos.play(SEED, "http://example.invalid:1400/live.mp3"), "local network");
        fails(() -> Sonos.play(SEED, "http://name@10.0.0.3:1400/a.mp3"), "local network");
        requests.add(new Reply(AV, "Play", 500, "<Fault><errorCode>701</errorCode></Fault>"));
        fails(() -> Sonos.resume(SEED), "UPnP 701");
        requests.add(new Reply(AV, "Play", 302, "moved"));
        fails(() -> Sonos.resume(SEED), "HTTP 302");
        expect(RC, "GetVolume", "<CurrentVolume>-2</CurrentVolume>");
        fails(() -> Sonos.volume(SEED), "invalid volume");
        expect("ZoneGroupTopology", "GetZoneGroupState",
                "<ZoneGroupState>&lt;!DOCTYPE test&gt;&lt;test/&gt;</ZoneGroupState>");
        fails(() -> Sonos.topology(SEED), "XML declaration");
        requests.add(new Reply(AV, "GetMediaInfo", 200, "garbled"));
        fails(() -> Sonos.currentUri(SEED), "read the Sonos response");
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", SonosTest::handle);
        server.start();
        try {
            // Keep the JDK's default HTTP handler for a loopback fixture. Intercept every new
            // speaker URL so a test can never send a command to a physical speaker.
            URL fixture = new URL("http://127.0.0.1:" + server.getAddress().getPort() + "/");
            URL.setURLStreamHandlerFactory(protocol -> !"http".equals(protocol) ? null : new URLStreamHandler() {
                protected URLConnection openConnection(URL url) {
                    throw new AssertionError("Expected a direct connection");
                }
                protected URLConnection openConnection(URL url, Proxy proxy) throws IOException {
                    check(proxy == Proxy.NO_PROXY && SEED.equals(url.getHost()) && url.getPort() == 1400,
                            "Unexpected destination " + url);
                    return new URL(fixture, url.getPath()).openConnection(Proxy.NO_PROXY);
                }
            });
            checkTopology();
            checkControls();
            checkBoundaries();
            check(requests.isEmpty(), "Not all expected SOAP requests were made");
        } finally {
            server.stop(0);
            if (serverError.get() != null) throw new AssertionError("Fixture failure", serverError.get());
        }
        System.out.println("Sonos tests passed (" + calls + " loopback requests)");
    }
}
