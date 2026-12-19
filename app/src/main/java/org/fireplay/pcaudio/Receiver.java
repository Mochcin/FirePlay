package org.fireplay.pcaudio;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Process;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;

final class Receiver {
    private static final int PORT = 5055;
    private static final long IDLE_NS = 1_600_000_000L;
    private final int networkMs, trackMs;
    private volatile boolean running;
    private volatile Stream stream;
    private volatile DatagramSocket socket;
    private Thread network, audio;
    private volatile String error = "";
    private volatile int trackBufferFrames, trackUnderruns, trackPendingFrames;

    static final class Stream {
        final InetAddress address;
        final int port, session, rate, frames;
        final JitterBuffer buffer;
        volatile long lastNs;
        Stream(DatagramPacket d, Packet p, int ms) {
            address = d.getAddress(); port = d.getPort(); session = p.session;
            rate = p.rate; frames = p.frames;
            buffer = new JitterBuffer(rate, frames, ms);
            lastNs = System.nanoTime();
        }
        boolean matches(DatagramPacket d, Packet p) {
            return address.equals(d.getAddress()) && port == d.getPort() &&
                    session == p.session && rate == p.rate && frames == p.frames;
        }
    }

    Receiver(int networkMs, int trackMs) { this.networkMs = networkMs; this.trackMs = trackMs; }

    void start() throws IOException {
        DatagramSocket s = new DatagramSocket(null);
        try {
            // Leave enough capacity for brief scheduler stalls; JitterBuffer discards stale backlog.
            s.setReceiveBufferSize(64 * 1024);
            s.bind(new InetSocketAddress(PORT));
            s.setSoTimeout(200);
        } catch (IOException e) { s.close(); throw e; }
        socket = s;
        running = true;
        network = new Thread(this::networkLoop, "PentaAudio-UDP");
        audio = new Thread(this::audioLoop, "PentaAudio-Track");
        network.start(); audio.start();
    }

    void stop() {
        running = false;
        DatagramSocket s = socket;
        if (s != null) s.close();
        Stream old = stream;
        if (old != null) old.buffer.close();
        if (audio != null) audio.interrupt();
        if (network != null) network.interrupt();
    }

    private volatile Stream playing;
    private volatile long playedFrames;
    Calibration.Sample sample() {
        Stream s=stream;
        if (!running || s==null || s!=playing || System.nanoTime()-s.lastNs>500_000_000L) return null;
        return s.buffer.sample(s,trackUnderruns,playedFrames,trackPendingFrames);
    }

    boolean isRunning() { return running; }
    String status() {
        if (!error.isEmpty()) return "ERROR: " + error;
        Stream st = stream;
        if (!running) return "Stopped";
        if (st == null) return "Waiting for PC on UDP " + PORT + "...";
        long queueMs = st.buffer.depth() * st.frames * 1000L / st.rate;
        long pendingMs = trackPendingFrames * 1000L / st.rate;
        return st.address.getHostAddress() + ":" + st.port + " | " + st.rate + " Hz | Stereo PCM16\n" +
            st.buffer.stats() + "\nJitter queue ~" + queueMs + " ms | AudioTrack pending ~" + pendingMs +
            " ms\nAudioTrack buffer " + trackBufferFrames + " frames (~" + Math.round(trackBufferFrames * 1000.0 / st.rate) + " ms) | underruns " + trackUnderruns +
            "\nValues do NOT include Alexa Home Theater delay.";
    }

    private void networkLoop() {
        byte[] bytes = new byte[Packet.MAX_BYTES + 1]; // reject oversize/truncated datagrams
        DatagramPacket d = new DatagramPacket(bytes, bytes.length);
        try {
            while (running) {
                try {
                    d.setLength(bytes.length);
                    socket.receive(d);
                    Packet p = Packet.decode(bytes, d.getLength());
                    if (p == null) continue;
                    Stream st = stream;
                    long now = System.nanoTime();
                    if (st == null || now - st.lastNs > IDLE_NS) {
                        if (st != null) st.buffer.close();
                        if (!running) break;
                        st = new Stream(d, p, networkMs);
                        stream = st;
                    }
                    // Lock to one source/session; ignore other LAN senders until idle.
                    if (!st.matches(d, p)) continue;
                    st.lastNs = now; st.buffer.offer(p);
                } catch (SocketTimeoutException ignored) {
                    Stream st = stream;
                    if (st != null && System.nanoTime() - st.lastNs > IDLE_NS) {
                        st.buffer.close(); stream = null;
                    }
                }
            }
        } catch (Exception e) {
            if (running) { error = e.toString(); stop(); }
        } finally {
            Stream st = stream;
            if (st != null) st.buffer.close();
            stream = null;
        }
    }

    static AudioTrack createTrack(int rate, int frames, int ms) {
        int wanted = Math.max(frames * 2, rate * ms / 1000);
        int minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IllegalStateException("AudioTrack minimum buffer: " + minimum);
        AudioTrack track = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(Math.max(minimum, wanted * 4))
            .setTransferMode(AudioTrack.MODE_STREAM).build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            track.release(); throw new IllegalStateException("AudioTrack initialization failed");
        }
        // API 24+; the system may impose a larger effective buffer on its output route.
        track.setBufferSizeInFrames(wanted);
        return track;
    }

    private void audioLoop() {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            while (running) {
                Stream st = stream;
                if (st == null) { Thread.sleep(10); continue; }
                if (!st.buffer.awaitReady() || !running || st != stream) continue;
                AudioTrack track = createTrack(st.rate, st.frames, trackMs);
                try {
                    trackBufferFrames = track.getBufferSizeInFrames();
                    trackPendingFrames = trackUnderruns = 0;
                    long written = 0, headWrap = 0, lastHead = 0;
                    byte[] first = st.buffer.take();
                    if (first == null || !running) continue;
                    written += writeAll(track, first);
                    track.play();
                    long lastReport = 0;
                    while (running && stream == st) {
                        byte[] pcm = st.buffer.take();
                        if (pcm == null || !running) break;
                        written += writeAll(track, pcm);
                        long now = System.nanoTime();
                        if (now - lastReport > 250_000_000L) {
                            lastReport = now;
                            long head = track.getPlaybackHeadPosition() & 0xffffffffL;
                            if (head < lastHead && lastHead - head > 0x80000000L) headWrap += 0x100000000L;
                            lastHead = head;
                            trackPendingFrames = (int)Math.max(0, Math.min(Integer.MAX_VALUE, written - headWrap - head));
                            trackUnderruns = track.getUnderrunCount();
                            playedFrames = headWrap + head;
                            playing = st;
                            trackBufferFrames = track.getBufferSizeInFrames();
                        }
                    }
                } finally {
                    playing = null;
                    try { track.pause(); track.flush(); } catch (Exception ignored) {}
                    track.release();
                }
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (running) { error = e.toString(); stop(); }
        }
    }

    static int writeAll(AudioTrack track, byte[] pcm) throws IOException {
        int offset = 0;
        while (offset < pcm.length) {
            if (Thread.currentThread().isInterrupted()) throw new IOException("Playback interrupted");
            int n = track.write(pcm, offset, pcm.length - offset, AudioTrack.WRITE_BLOCKING);
            if (n <= 0 || (n & 3) != 0) throw new IOException("AudioTrack.write: " + n);
            offset += n;
        }
        return offset / 4;
    }
}
