package org.fireplay.pcaudio;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Bounded, sequence-aware jitter buffer. Missing packets are replaced with a
 * single PCM silence packet; stale backlog is discarded instead of increasing latency.
 * Sequence arithmetic intentionally uses signed int subtraction (wrap-safe for nearby packets).
 */
final class JitterBuffer {
    private static final int MAX_AHEAD = 64;
    private final Map<Integer, Packet> packets = new HashMap<>();
    private final int target, frames, rate;
    private final byte[] silence;
    private boolean closed, begun, initialized;
    private int expected, highest;
    private long firstNs;
    private long received, late, duplicate, missing, dropped, reordered, resync, waits;

    JitterBuffer(int rate, int frames, int targetMs) {
        this.rate = rate; this.frames = frames;
        target = Math.max(2, (int)Math.round(targetMs * rate / 1000.0 / frames));
        silence = new byte[frames * 4];
    }

    synchronized void offer(Packet p) {
        if (closed) return;
        received++;
        if (!initialized) {
            initialized = true; expected = highest = p.seq; firstNs = System.nanoTime();
        }
        int delta = p.seq - expected;
        if (delta < 0) {
            if (!begun && delta >= -MAX_AHEAD) expected = p.seq;
            else { late++; return; }
        }
        if (p.seq - expected > MAX_AHEAD) {
            dropped += packets.size(); packets.clear();
            expected = highest = p.seq; firstNs = System.nanoTime(); resync++;
        }
        if (packets.containsKey(p.seq)) { duplicate++; return; }
        if (p.seq - highest < 0) reordered++;
        else highest = p.seq;
        packets.put(p.seq, p);
        trim();
        notifyAll();
    }

    // Keep at most target+6 packets worth of waiting audio, including sequence gaps.
    private void trim() {
        int ahead = highest - expected;
        int limit = target + 6;
        if (ahead >= limit) {
            int advance = ahead - target + 1;
            expected += advance; dropped += advance;
            Iterator<Integer> it = packets.keySet().iterator();
            while (it.hasNext()) if (it.next() - expected < 0) it.remove();
        }
    }

    synchronized boolean awaitReady() throws InterruptedException {
        while (!closed) {
            if (initialized && !packets.isEmpty() &&
                    (packets.size() >= target || System.nanoTime() - firstNs >= 100_000_000L)) {
                begun = true; return true;
            }
            wait(10);
        }
        return false;
    }

    synchronized byte[] take() throws InterruptedException {
        if (closed) return null;
        long deadline = 0;
        boolean counted = false;
        while (!closed) {
            Packet p = packets.remove(expected);
            if (p != null) { expected++; return p.pcm; }
            if (!counted) { waits++; counted = true; }
            // WASAPI can deliver several datagrams in a single burst.
            // No later packet yet: wait for data or idle shutdown, without
            // inserting a whole extra 5 ms of silence between bursts.
            if (highest - expected <= 0) { wait(); continue; }
            if (deadline == 0) deadline = System.nanoTime() + 2_000_000L;
            long left = deadline - System.nanoTime();
            if (left <= 0) { expected++; missing++; return silence; }
            wait(left / 1_000_000L, (int)(left % 1_000_000L));
        }
        return null;
    }

    synchronized void close() { closed = true; packets.clear(); notifyAll(); }
    synchronized Calibration.Sample sample(Object id, long underruns, long played, int pending) {
        return new Calibration.Sample(id,received-duplicate,missing+dropped+resync,underruns,played,
            (packets.size()*frames+pending)*1000.0/rate);
    }
    synchronized int depth() { return packets.size(); }
    synchronized String stats() {
        return "RX " + received + " | missing " + missing + " | late " + late +
                " | reordered " + reordered + " | dup " + duplicate +
                " | skipped " + dropped + " | resync " + resync + " | waits " + waits;
    }
}
