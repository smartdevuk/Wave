package uk.smartdev.wave;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Random;

/** Host test for the live encoder. Run tests/test-mp3.sh for decode checks too. */
public final class Mp3Test {
    private static void check(boolean pass, String detail) {
        if (!pass) throw new AssertionError(detail);
    }

    private static void checkFrame(byte[] b) {
        check(b.length >= 6 && (b[0] & 255) == 255 && (b[1] & 255) == 251,
                "Expected MPEG-1 Layer III without CRC");
        check((b[2] & 252) == 176 && (b[3] & 192) != 192, "Expected 192 kbps / 44.1 kHz stereo");
        check(b.length == (144 * 192000 / 44100 + ((b[2] >> 1) & 1)), "Frame truncated");
        check(b[4] == 0 && (b[5] & 128) == 0, "Frame depends on a previous bit reservoir");
    }

    public static void main(String[] args) throws Exception {
        short[] samples = new short[2304];
        Random rng = new Random(2345);
        Mp3 probe = new Mp3();
        try (Mp3 enc = probe) {
            check(enc.encode(samples, 0).length == 0, "Zero-length input");
            try {
                enc.encode(samples, 13);
                throw new AssertionError("Accepted unpaired channels");
            } catch (IllegalArgumentException expected) { }
            int sent = 0, received = 0;
            for (int n = 0; n < 500; ++n) {
                int count = 2 * (1 + rng.nextInt(1152));
                // Alternating silence and full-scale noise, with irregular read sizes.
                for (int j = 0; j < count; ++j)
                    samples[j] = n % 40 < 20 ? 0 : (short) rng.nextInt();
                byte[] data = enc.encode(samples, count);
                sent += count;
                if (data.length > 0) {
                    checkFrame(data);
                    ++received;
                }
            }
            check(Math.abs(sent / 2304 - received) <= 2, "Partial read lost data");
        }
        probe.close();
        try {
            probe.encode(samples, 2);
            throw new AssertionError("Used closed encoder");
        } catch (IllegalStateException expected) { }

        int blocks = 1200;
        ThreadMXBean thread = ManagementFactory.getThreadMXBean();
        long cpu0 = thread.getCurrentThreadCpuTime();
        long start = System.nanoTime();
        try (Mp3 enc = new Mp3();
             OutputStream out = new BufferedOutputStream(new FileOutputStream(args[0]))) {
            for (int n = 0; n < blocks; ++n) {
                for (int i = 0; i < 1152; ++i) {
                    double phase = (n * 1152 + i) * (2 * Math.PI / 44100);
                    samples[i * 2] = (short) Math.round(20000 * Math.sin(440 * phase));
                    samples[i * 2 + 1] = (short) Math.round(10000 * Math.sin(660 * phase));
                }
                byte[] frame = enc.encode(samples, samples.length);
                if (n == 0) check(frame.length == 0, "Expected encoder warmup");
                else checkFrame(frame);
                out.write(frame);
            }
        }
        System.out.printf("Encoded %.2fs in %.2fs wall time, %.2fs main thread CPU (host)%n",
                blocks * 1152.0 / 44100, (System.nanoTime() - start) * 1e-9,
                (thread.getCurrentThreadCpuTime() - cpu0) * 1e-9);
    }
}
