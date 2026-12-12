package uk.smartdev.wave;

import de.sciss.jump3r.mp3.*;
import de.sciss.jump3r.mpg.Common;
import de.sciss.jump3r.mpg.Interface;
import de.sciss.jump3r.mpg.MPGLib;
import java.util.Arrays;

/**
 * Continuous MPEG-1 Layer III encoder. One instance belongs to one capture thread.
 * Uses Jump3r's core directly so that Android needs no Java Sound or desktop APIs.
 */
public final class Mp3 implements AutoCloseable {
    private final Lame engine = new Lame();
    private final LameGlobalFlags config;
    private final int[] left = new int[1152], right = new int[1152];
    private final byte[] buffer = new byte[9216]; // > 7200 + 1.25 × 1152
    private boolean closed;

    public Mp3() {
        GainAnalysis gain = new GainAnalysis();
        BitStream stream = new BitStream();
        de.sciss.jump3r.mp3.Presets presets = new de.sciss.jump3r.mp3.Presets();
        QuantizePVT tables = new QuantizePVT();
        Quantize quantizer = new Quantize();
        VBRTag vbr = new VBRTag();
        Version version = new Version();
        ID3Tag id3 = new ID3Tag();
        Reservoir reservoir = new Reservoir();
        Takehiro huffman = new Takehiro();
        MPGLib decoder = new MPGLib();
        Interface decoderApi = new Interface();
        Common common = new Common();

        engine.setModules(gain, stream, presets, tables, quantizer, vbr, version, id3, decoder);
        stream.setModules(gain, decoder, version, vbr);
        id3.setModules(stream, version);
        presets.setModules(engine);
        quantizer.setModules(stream, reservoir, tables, huffman);
        tables.setModules(huffman, reservoir, engine.enc.psy);
        reservoir.setModules(stream);
        huffman.setModules(tables);
        vbr.setModules(engine, stream, version);
        decoder.setModules(decoderApi, common);
        decoderApi.setModules(vbr, common);

        config = engine.lame_init();
        config.num_channels = 2;
        config.in_samplerate = config.out_samplerate = 44100;
        config.mode = MPEGMode.JOINT_STEREO;
        config.VBR = VbrMode.vbr_off;
        config.brate = 192;
        config.quality = 5;
        config.disable_reservoir = true; // A reconnect can begin on any frame.
        config.bWriteVbrTag = false;
        config.write_id3tag_automatic = false;
        config.findReplayGain = false;
        int result = engine.lame_init_params(config);
        if (result != 0) {
            close();
            throw new IllegalStateException("MP3 initialisation failed (" + result + ")");
        }
    }

    /**
     * Accepts 0 to 2304 signed 16-bit stereo samples, counting both channels.
     * Returns a fresh array, possibly empty during startup or with short reads.
     */
    public byte[] encode(short[] interleaved, int count) {
        if (closed) throw new IllegalStateException("MP3 encoder is closed");
        if (count < 0 || count > interleaved.length || count > 2304 || (count & 1) != 0)
            throw new IllegalArgumentException("Expected at most 1152 stereo sample pairs");
        int frames = count / 2;
        // The integer entry point expects full-scale signed 32-bit samples.
        for (int i = 0; i < frames; ++i) {
            left[i] = interleaved[2 * i] << 16;
            right[i] = interleaved[2 * i + 1] << 16;
        }
        int bytes = engine.lame_encode_buffer_int(config, left, right, frames, buffer, 0, buffer.length);
        if (bytes < 0) throw new IllegalStateException("MP3 encoding failed (" + bytes + ")");
        return Arrays.copyOf(buffer, bytes);
    }

    @Override public void close() {
        if (!closed) {
            closed = true;
            // This is a live stream. Do not append file padding or trailing tags.
            engine.lame_close(config);
        }
    }
}
