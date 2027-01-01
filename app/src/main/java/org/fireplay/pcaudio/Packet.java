package org.fireplay.pcaudio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

final class Packet {
    static final int HEADER = 20;
    static final int MAX_BYTES = 980; // 20-byte header + 240 stereo PCM16 frames
    final int session, seq, rate, frames;
    final byte[] pcm;

    Packet(int session, int seq, int rate, int frames, byte[] pcm) {
        this.session = session;
        this.seq = seq;
        this.rate = rate;
        this.frames = frames;
        this.pcm = pcm;
    }

    static Packet decode(byte[] data, int length) {
        if (length < HEADER || length > MAX_BYTES || length > data.length ||
                data[0] != 'P' || data[1] != 'L' || data[2] != '0' || data[3] != '1') return null;
        ByteBuffer b = ByteBuffer.wrap(data, 4, HEADER - 4).order(ByteOrder.LITTLE_ENDIAN);
        int session = b.getInt(), seq = b.getInt(), rate = b.getInt();
        int frames = b.getShort() & 0xffff, channels = b.get() & 0xff, flags = b.get() & 0xff;
        if ((rate != 44100 && rate != 48000) || frames != rate / 200 ||
                channels != 2 || flags != 0 || length != HEADER + frames * 4) return null;
        return new Packet(session, seq, rate, frames, Arrays.copyOfRange(data, HEADER, length));
    }
}
