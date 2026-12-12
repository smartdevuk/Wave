package uk.smartdev.wave;

import java.io.IOException;

/** One validated Plex part per attempt. The caller owns the sink and commits
 * the completed track only after stream() returns successfully. */
interface PlexAudioSink {
    /** Each attempt starts at byte zero. A length of -1 means unknown. */
    void begin(String part,long length)throws IOException;
    /** Consume the first count bytes synchronously. The transport reuses block. */
    void write(byte[] block,int count)throws IOException;
}
