package org.fireplay.pcaudio;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioTrack;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.ScrollView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class PcAudioActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private static final Object MODE_LOCK = new Object();
    private static volatile PcAudioActivity active;
    private static int airPlayConnections;
    private volatile Receiver receiver;
    private volatile Thread pulseThread;

    /** Called before the native AirPlay renderer starts; stop PC audio immediately. */
    public static void onAirPlayWillStart() {
        synchronized (MODE_LOCK) {
            airPlayConnections++;
            PcAudioActivity current = active;
            if (current != null) {
                Receiver r = current.receiver;
                if (r != null) r.stop();
                Thread thread = current.pulseThread;
                if (thread != null) thread.interrupt();
                current.runOnUiThread(() -> { current.end(); current.finish(); });
            }
        }
    }

    public static void onAirPlayEnded() {
        synchronized (MODE_LOCK) {
            if (airPlayConnections > 0) airPlayConnections--;
        }
    }
    public static void onAirPlayServiceStopped() {
        synchronized (MODE_LOCK) { airPlayConnections = 0; }
    }
    public static boolean isAirPlayActive() {
        synchronized (MODE_LOCK) { return airPlayConnections > 0; }
    }
    private WifiManager.WifiLock wifiLock;
    private TextView status, flash;
    private Button start, stop, pulse, auto;
    private Calibration calibration;
    private String result = "";
    private int previousNet, previousTrack;
    private Receiver.Stream original;
    private long clock() { return android.os.SystemClock.elapsedRealtime(); }

    private void select(int n,int t) { network.check(100+n); presets.check(200+t); }

    private void startCalibration() {
        previousNet=network.getCheckedRadioButtonId()-100;
        previousTrack=presets.getCheckedRadioButtonId()-200;
        original=null;
        calibration=new Calibration();
        trial();
    }

    private void trial() {
        if (receiver!=null) receiver.stop();
        select(calibration.net(),calibration.track());
        calibration.reset(clock());
        begin();
        if (receiver==null || !receiver.isRunning()) cancelCalibration();
    }

    private void cancelCalibration() {
        if (calibration!=null) select(previousNet,previousTrack);
        calibration=null; original=null;
    }

    private void updateCalibration() {
        Calibration c=calibration;
        Calibration.Sample sample=receiver.sample();
        if (sample!=null) {
            Receiver.Stream source=(Receiver.Stream)sample.stream;
            if (original==null) original=source;
            if (source.session!=original.session || !source.address.equals(original.address)
                || source.port!=original.port || source.rate!=original.rate) {
                end(); status.setText("PC source changed. Settings unchanged."); return;
            }
        }
        long now=clock();
        switch(c.tick(now,sample)) {
            case NEXT: trial(); break;
            case SAVE:
                getPreferences(MODE_PRIVATE).edit().putInt("net",c.net()).putInt("track",c.track()).apply();
                result="Saved: "+c.last+"\n";
                calibration=null; original=null;
                status.setText(result+receiver.status()); break;
            case ABORT:
                end(); status.setText(c.reason+" Previous settings restored.\n"+c.last); break;
            default: status.setText(c.progress(now)+"\n"+receiver.status());
        }
    }
    private RadioGroup presets, network;
    private volatile boolean testing;
    private final Runnable refresh = new Runnable() {
        public void run() {
            if (receiver != null) {
                if (calibration!=null && receiver.isRunning()) updateCalibration();
                else status.setText(result+receiver.status());
                if (receiver!=null && !receiver.isRunning()) {
                    cancelCalibration();
                    releaseWifi(); setButtons(false);
                }
            }
            ui.postDelayed(this, 500);
        }
    };

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String name, int size) {
        TextView t = new TextView(this); t.setText(name); t.setTextSize(size); t.setTextColor(Color.WHITE);
        return t;
    }

    private RadioGroup addChoices(LinearLayout root, String title, int base, int initial) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(label(title, 16), new LinearLayout.LayoutParams(dp(160), -2));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        for (int ms : new int[]{10,15,20,40}) {
            RadioButton radio = new RadioButton(this);
            radio.setId(base + ms);
            radio.setText(ms + " ms");
            radio.setTextColor(Color.WHITE);
            group.addView(radio);
        }
        group.check(base + initial);
        row.addView(group);
        root.addView(row);
        return group;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(32), dp(16), dp(32), dp(16));
        root.setBackgroundColor(Color.rgb(17, 24, 39));
        root.addView(label("FirePlay  /  PC Audio", 26));
        root.addView(label("PCM stereo • UDP 5055 • Fire OS 6 • foreground playback", 16));

        network = addChoices(root, "Network startup", 100, 15);
        presets = addChoices(root, "AudioTrack", 200, 20);
        select(getPreferences(MODE_PRIVATE).getInt("net",15),getPreferences(MODE_PRIVATE).getInt("track",20));
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        start = new Button(this); start.setText("Start receiver");
        stop = new Button(this); stop.setText("Stop");
        pulse = new Button(this); pulse.setText("Local delay test");
        controls.addView(start); controls.addView(stop); controls.addView(pulse); root.addView(controls);
        auto = new Button(this); auto.setText("Auto benchmark   /   Play continuous music on PC first");
        root.addView(auto);
        auto.setOnClickListener(v -> startCalibration());

        status = label("Ready. Start receiver, then launch the Windows sender.", 16);
        status.setPadding(0, dp(12), 0, dp(12));
        root.addView(status);
        flash = label("LOCAL TEST: film the flash and listen to the beep", 16);
        flash.setGravity(Gravity.CENTER);
        flash.setBackgroundColor(Color.rgb(31, 41, 55));
        root.addView(flash, new LinearLayout.LayoutParams(-1, dp(45)));
        TextView foot = label("Keep this screen open. Only use on your trusted LAN.\nStop cancels the test. Only a verified result is saved.", 14);
        foot.setPadding(0, dp(8), 0, 0); root.addView(foot);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.addView(root);
        setContentView(scroll);

        start.setOnClickListener(v -> begin());
        stop.setOnClickListener(v -> end());
        pulse.setOnClickListener(v -> localPulse());
        setButtons(false);
        start.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        synchronized (MODE_LOCK) {
            if (airPlayConnections > 0) {
                finish();
                return;
            }
            active = this;
        }
        ui.post(refresh);
    }
    @Override protected void onStop() {
        ui.removeCallbacks(refresh);
        synchronized (MODE_LOCK) {
            if (active == this) active = null;
            end();
            Thread thread = pulseThread;
            if (thread != null) thread.interrupt();
        }
        super.onStop();
    }

    private void setButtons(boolean on) {
        start.setEnabled(!on && !testing); stop.setEnabled(on);
        auto.setEnabled(!on && !testing);
        pulse.setEnabled(!on && !testing);
        for (int i = 0; i < network.getChildCount(); i++) network.getChildAt(i).setEnabled(!on && !testing);
        for (int i = 0; i < presets.getChildCount(); i++) presets.getChildAt(i).setEnabled(!on && !testing);
    }

    private void begin() {
        synchronized (MODE_LOCK) {
            if (testing) return;
            if (airPlayConnections > 0) { status.setText("Disconnect AirPlay first."); return; }
            try {
                result="";
                receiver = new Receiver(network.getCheckedRadioButtonId() - 100, presets.getCheckedRadioButtonId() - 200);
                receiver.start();
                if (wifiLock==null) acquireWifi(); setButtons(true);
                status.setText(receiver.status()); stop.requestFocus();
            } catch (Exception e) {
                if (receiver != null) receiver.stop();
                receiver = null; releaseWifi(); setButtons(false); status.setText("ERROR: " + e);
            }
        }
    }

    private void end() {
        cancelCalibration();
        Receiver r = receiver; receiver = null;
        if (r != null) r.stop();
        releaseWifi();
        if (status != null && !testing) status.setText("Stopped.");
        if (start != null) setButtons(false);
    }

    private void acquireWifi() {
        try {
            WifiManager manager = (WifiManager)getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (manager != null) {
                wifiLock = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "PentaAudio");
                wifiLock.setReferenceCounted(false); wifiLock.acquire();
            }
        } catch (RuntimeException ignored) { wifiLock = null; }
    }

    private void releaseWifi() {
        if (wifiLock != null) {
            try { if (wifiLock.isHeld()) wifiLock.release(); } catch (RuntimeException ignored) {}
            wifiLock = null;
        }
    }

    private void localPulse() {
        synchronized (MODE_LOCK) {
            if (testing || airPlayConnections > 0 || (receiver != null && receiver.isRunning())) return;
            testing = true; setButtons(false);
            status.setText("Local test: the flash and tone are triggered nearly together. Approximate measurement only.");
            final int ms = presets.getCheckedRadioButtonId() - 200;
            pulseThread = new Thread(() -> {
                AudioTrack track = null;
                try {
                    track = Receiver.createTrack(48000, 240, ms);
                    byte[] wave = new byte[4800 * 4];
                    for (int i = 0; i < 4800; ++i) {
                        double env = Math.min(1.0, Math.min(i/240.0, (4800-i)/240.0));
                        short v = (short)(8000 * env * Math.sin(2 * Math.PI * 880 * i / 48000.0));
                        int o = i * 4;
                        wave[o] = wave[o+2] = (byte)v; wave[o+1] = wave[o+3] = (byte)(v >> 8);
                    }
                    // Queue just 5 ms, then trigger the visual cue before starting playback.
                    byte[] first = new byte[960];
                    System.arraycopy(wave, 0, first, 0, first.length);
                    Receiver.writeAll(track, first);
                    CountDownLatch shown = new CountDownLatch(1);
                    ui.post(() -> {
                        flash.setBackgroundColor(Color.WHITE); flash.setTextColor(Color.BLACK);
                        flash.setText("PULSE"); shown.countDown();
                        ui.postDelayed(() -> {
                            flash.setBackgroundColor(Color.rgb(31,41,55)); flash.setTextColor(Color.WHITE);
                            flash.setText("LOCAL TEST: film the flash and listen to the beep");
                        }, 300);
                    });
                    if (!shown.await(500, TimeUnit.MILLISECONDS)) throw new IllegalStateException("UI not ready");
                    track.play();
                    byte[] rest = new byte[wave.length - first.length];
                    System.arraycopy(wave, first.length, rest, 0, rest.length);
                    Receiver.writeAll(track, rest);
                    // Allow AudioTrack and downstream Home Theater to render the pulse.
                    Thread.sleep(1100);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    final String message = e.toString();
                    ui.post(() -> status.setText("Local test error: " + message));
                } finally {
                    if (track != null) {
                        try { track.pause(); track.flush(); } catch (Exception ignored) {}
                        track.release();
                    }
                    ui.post(() -> { testing = false; setButtons(false); });
                }
            }, "PentaAudio-local-test");
            pulseThread.start();
        }
    }
}
