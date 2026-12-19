package org.fireplay.pcaudio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public final class ProtocolTest {
    private static int assertions;
    static void expect(boolean v, String name) {
        assertions++;
        if (!v) throw new AssertionError(name);
    }
    static byte[] encode(int session, int seq, int rate, int value) {
        int frames = rate / 200;
        ByteBuffer b = ByteBuffer.allocate(Packet.HEADER + frames * 4).order(ByteOrder.LITTLE_ENDIAN);
        b.put(new byte[]{'P','L','0','1'}).putInt(session).putInt(seq).putInt(rate);
        b.putShort((short)frames).put((byte)2).put((byte)0);
        for (int i=0; i<frames; ++i) b.putShort((short)value).putShort((short)-value);
        return b.array();
    }
    static Packet packet(int seq, int value) {
        byte[] data = encode(123, seq, 48000, value);
        return Packet.decode(data, data.length);
    }
    static int value(byte[] pcm) {
        return ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).getShort();
    }
    public static void main(String[] args) throws Exception {
        byte[] data = encode(999, -1, 48000, 300);
        Packet p = Packet.decode(data, data.length);
        expect(p != null && p.seq == -1 && p.session == 999 && p.frames == 240 && p.rate == 48000, "48k header");
        expect(value(p.pcm) == 300 && p.pcm.length == 960, "stereo PCM");
        expect(Packet.decode(data, data.length-1) == null, "truncated");
        expect(Packet.decode(data, 4) == null, "short");
        byte[] bad = data.clone(); bad[18] = 1;
        expect(Packet.decode(bad,bad.length) == null, "mono rejected");
        bad = data.clone(); bad[19] = 1;
        expect(Packet.decode(bad,bad.length) == null, "unknown flags rejected");
        bad = data.clone(); bad[0] = 0;
        expect(Packet.decode(bad,bad.length) == null, "magic rejected");
        byte[] low = encode(1,1,44100,500);
        p = Packet.decode(low,low.length);
        expect(p != null && p.frames == 220 && p.pcm.length == 880, "44.1k");
        bad = Arrays.copyOf(data, data.length+1);
        expect(Packet.decode(bad,bad.length) == null, "oversize rejected");

        JitterBuffer b = new JitterBuffer(48000,240,10);
        b.offer(packet(10,10)); b.offer(packet(12,12)); b.offer(packet(11,11)); b.offer(packet(11,11));
        expect(b.awaitReady(), "ready");
        expect(value(b.take()) == 10, "first");
        expect(value(b.take()) == 11, "reordered");
        expect(value(b.take()) == 12, "after reordered");
        expect(b.stats().contains("reordered 1") && b.stats().contains("dup 1"), "reorder/duplicate counters");
        final JitterBuffer burst = b;
        java.util.concurrent.FutureTask<byte[]> pending =
            new java.util.concurrent.FutureTask<>(burst::take);
        Thread worker = new Thread(pending);
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(25);
        expect(!pending.isDone(), "no silence injected between bursts");
        b.offer(packet(13,13));
        expect(value(pending.get(1, java.util.concurrent.TimeUnit.SECONDS)) == 13, "burst resumes");
        expect(b.depth() == 0, "no stale audio");
        b.offer(packet(15,15));
        expect(value(b.take()) == 0, "missing 14 -> silence");
        expect(value(b.take()) == 15, "after loss");
        b.offer(packet(14,14));
        expect(b.stats().contains("late 1") && b.stats().contains("missing 1"), "late/missing stats");
        b.close(); expect(b.take() == null, "closed");

        b = new JitterBuffer(48000,240,10);
        b.offer(packet(-2,20)); b.offer(packet(-1,21)); b.offer(packet(0,22)); b.offer(packet(1,23));
        expect(b.awaitReady(), "wrap ready");
        expect(value(b.take()) == 20 && value(b.take()) == 21 && value(b.take()) == 22 && value(b.take()) == 23, "uint32 sequence wrap");
        b.close();

        b = new JitterBuffer(48000,240,10);
        for (int i=0; i<24; i++) b.offer(packet(i,i+1));
        expect(b.depth() <= 8 && b.awaitReady(), "bounded queue");
        expect(value(b.take()) >= 17, "stale packets discarded");
        b.offer(packet(10000,1234));
        expect(b.stats().contains("resync 1"), "large jump");
        expect(value(b.take()) == 1234, "large jump resumes new audio");
        b.close();

        b = new JitterBuffer(48000,240,20);
        b.offer(packet(31,31)); b.offer(packet(30,30)); b.offer(packet(32,32)); b.offer(packet(33,33));
        expect(b.awaitReady() && value(b.take()) == 30, "startup reorder");
        b.close();
        System.out.println("PASS: " + assertions + " protocol/jitter assertions");
    }
}
