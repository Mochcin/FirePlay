package org.fireplay.pcaudio;

import java.util.ArrayList;
import java.util.Comparator;

// Called on the UI thread, time in monotonic milliseconds.
final class Calibration {
    static final int[][] PAIRS = {{20,20},{15,20},{10,20},{20,15},{15,15},
        {10,15},{20,10},{15,10},{10,10},{40,40}};
    static final class Sample {
        final Object stream;
        final long packets, gaps, underruns, played;
        final double queued;
        Sample(Object stream, long packets, long gaps, long underruns, long played, double queued) {
            this.stream=stream; this.packets=packets; this.gaps=gaps;
            this.underruns=underruns; this.played=played; this.queued=queued;
        }
    }
    static final class Result {
        final int index;
        final double score;
        Result(int index, double score) { this.index=index; this.score=score; }
    }
    private final ArrayList<Result> clean = new ArrayList<>();
    private int index, attempts;
    private long opened, since;
    private Sample base;
    private double sum;
    private int count;
    private Object source;
    private boolean verifying;
    String reason = "";
    String last = "";
    enum Action { WAIT, NEXT, SAVE, ABORT }
    int net() { return PAIRS[index][0]; }
    int track() { return PAIRS[index][1]; }
    void reset(long now) {
        opened=now; base=null; sum=0; count=0; source=null;
    }
    String progress(long now) {
        String stage = verifying ? "Verify" : "Test " + (index+1) + "/" + PAIRS.length;
        return stage + "   " + net() + " / " + track() + " ms   " +
            (base==null ? "Waiting for continuous PC audio..." :
            Math.max(0, ((verifying ? 20000 : 8000) - (now-since)+999)/1000) + " s") +
            "\n" + last;
    }
    private Action abort(String msg) { reason=msg; return Action.ABORT; }
    Action tick(long now, Sample s) {
        if (s==null || s.played==0) {
            if (source!=null || now-opened>15000) return abort("PC stream stopped or unavailable.");
            return Action.WAIT;
        }
        if (source==null) { source=s.stream; since=now; }
        if (s.stream!=source) return abort("Stream restarted.");
        if (base==null) {
            if (now-since>=2000) { base=s; since=now; }
            return Action.WAIT;
        }
        sum+=s.queued; count++;
        long ms=now-since;
        if (ms<(verifying ? 20000 : 8000)) return Action.WAIT;
        long n=s.packets-base.packets;
        if (n<ms*0.19 || n>ms*0.21 || s.played<=base.played || count<ms/900)
            return abort("Irregular stream. Play continuous music and retry.");
        long gaps=s.gaps-base.gaps, u=s.underruns-base.underruns;
        double score=sum/count;
        last=net()+"/"+track()+"   gaps "+gaps+"   underruns "+u+"   avg queue ~"+Math.round(score)+" ms";
        if (gaps==0 && u==0) {
            if (verifying) return Action.SAVE;
            clean.add(new Result(index,score));
        }
        if (!verifying && ++index<PAIRS.length) return Action.NEXT;
        verifying=true;
        if (clean.isEmpty() || attempts>=3) return abort("No stable profile verified.");
        clean.sort(Comparator.comparingDouble(r -> r.score));
        index=clean.remove(0).index;
        attempts++;
        return Action.NEXT;
    }
}
