package com.example.ponycui_home.svgaplayer;

import android.app.Activity;
import android.os.Bundle;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.opensource.svgaplayer.SVGAParser;
import com.opensource.svgaplayer.SVGAVideoEntity;
import com.opensource.svgaplayer.utils.log.SVGALogger;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Temporary benchmark. Removed after the run. */
public class BenchActivity extends Activity {
    static final String TAG = "BENCH";
    static final String[] NAMES = {
            "MerryChristmas.svga", "angel.svga", "rose.svga", "Castle.svga",
            "heartbeat.svga", "gradientBorder.svga", "rose_2.0.0.svga", "mp3_to_long.svga"
    };
    static final int WARMUP = 1;
    static final int ROUNDS = 5;
    final Handler handler = new Handler(Looper.getMainLooper());
    SVGAParser parser;
    final List<SVGAVideoEntity> held = new ArrayList<SVGAVideoEntity>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SVGALogger.INSTANCE.setLogEnabled(true);
        parser = SVGAParser.Companion.shareParser();
        parser.init(this);
        parser.setFrameSize(720, 720);
        handler.postDelayed(new Runnable() { public void run() { cold(0, 0); } }, 800);
    }

    void probeZip() {
        final String[] zip = {"posche.svga", "Goddess.svga"};
        probeZipAt(zip, 0);
    }

    void probeZipAt(final String[] zip, final int i) {
        if (i >= zip.length) { cold(0, 0); return; }
        parser.decodeFromAssets(zip[i], new SVGAParser.ParseCompletion() {
            @Override public void onComplete(@NotNull SVGAVideoEntity v) {
                Log.i(TAG, "zip " + zip[i] + " ok");
                v.clear();
                probeZipAt(zip, i + 1);
            }
            @Override public void onError() {
                Log.i(TAG, "zip " + zip[i] + " error");
                probeZipAt(zip, i + 1);
            }
        }, null);
    }

    long pssKb() {
        Debug.MemoryInfo info = new Debug.MemoryInfo();
        Debug.getMemoryInfo(info);
        return info.getTotalPss();
    }

    void cold(final int index, final int round) {
        if (index >= NAMES.length) { Log.i(TAG, "DONE"); return; }
        if (round >= WARMUP + ROUNDS) { summarize(NAMES[index]); cold(index + 1, 0); return; }
        parser.clearMemoryCache();
        System.gc();
        handler.postDelayed(new Runnable() { public void run() {
            final String name = NAMES[index];
            final long before = pssKb();
            final long start = SystemClock.elapsedRealtimeNanos();
            parser.decodeFromAssets(name, new SVGAParser.ParseCompletion() {
                @Override public void onComplete(@NotNull final SVGAVideoEntity v) {
                    final long ms = (SystemClock.elapsedRealtimeNanos() - start) / 1000000;
                    handler.postDelayed(new Runnable() { public void run() {
                        if (round >= WARMUP) {
                            Log.i(TAG, "cold " + name + " r=" + round + " ms=" + ms + " pssDeltaKb=" + (pssKb() - before));
                        }
                        v.clear();
                        cold(index, round + 1);
                    } }, 250);
                }
                @Override public void onError() {
                    Log.i(TAG, "cold " + name + " error");
                    cold(index, WARMUP + ROUNDS);
                }
            }, null);
        } }, 200);
    }

    final java.util.HashMap<String, ArrayList<Long>> samples = new java.util.HashMap<String, ArrayList<Long>>();

    void summarize(String name) {
        // printed from log lines; nothing else
    }

    void concurrent(final int round) {
        if (round >= NAMES.length) { multi(0); return; }
        parser.clearMemoryCache();
        System.gc();
        handler.postDelayed(new Runnable() { public void run() {
            final String name = NAMES[round];
            final int n = 6;
            final AtomicInteger done = new AtomicInteger();
            final AtomicInteger errors = new AtomicInteger();
            final long start = SystemClock.elapsedRealtimeNanos();
            final Runnable timeout = new Runnable() { public void run() {
                if (done.get() < n) {
                    Log.i(TAG, "concurrent6 " + name + " timeout done=" + done.get());
                    concurrent(round + 1);
                }
            } };
            handler.postDelayed(timeout, 8000);
            for (int i = 0; i < n; i++) {
                parser.decodeFromAssets(name, new SVGAParser.ParseCompletion() {
                    @Override public void onComplete(@NotNull SVGAVideoEntity v) { finishOne(false); }
                    @Override public void onError() { finishOne(true); }
                    void finishOne(boolean error) {
                        if (error) errors.incrementAndGet();
                        if (done.incrementAndGet() == n) {
                            handler.removeCallbacks(timeout);
                            Log.i(TAG, "concurrent6 " + name + " ms=" + ((SystemClock.elapsedRealtimeNanos() - start) / 1000000) + " err=" + errors.get());
                            concurrent(round + 1);
                        }
                    }
                }, null);
            }
        } }, 200);
    }

    void multi(final int index) {
        if (index >= NAMES.length) {
            Log.i(TAG, "multi held=" + held.size() + " pssKb=" + pssKb());
            Log.i(TAG, "DONE");
            return;
        }
        parser.decodeFromAssets(NAMES[index], new SVGAParser.ParseCompletion() {
            @Override public void onComplete(@NotNull SVGAVideoEntity v) { held.add(v); multi(index + 1); }
            @Override public void onError() { multi(index + 1); }
        }, null);
    }
}
