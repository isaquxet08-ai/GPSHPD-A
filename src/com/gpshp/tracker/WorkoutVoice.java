package com.gpshp.tracker;

import android.content.Context;
import android.speech.tts.TextToSpeech;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.Locale;

/** v1.7.0 运动语音播报与震动提示：使用系统自带 TTS，不联网、无第三方库。 */
public class WorkoutVoice {
    private TextToSpeech tts;
    private volatile boolean ready = false;
    private final Handler main = new Handler(Looper.getMainLooper());

    public WorkoutVoice(Context ctx) {
        final Context app = ctx.getApplicationContext();
        main.post(new Runnable() {
            @Override public void run() {
                try {
                    tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                        @Override public void onInit(int status) {
                            if (status != TextToSpeech.SUCCESS || tts == null) return;
                            try {
                                int r = tts.setLanguage(Locale.SIMPLIFIED_CHINESE);
                                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                                    tts.setLanguage(Locale.CHINESE);
                                }
                                tts.setSpeechRate(1.0f);
                                ready = true;
                            } catch (Throwable ignored) { }
                        }
                    });
                } catch (Throwable ignored) { tts = null; }
            }
        });
    }

    public void speak(String text) {
        if (text == null || text.isEmpty()) return;
        main.post(new Runnable() {
            @Override public void run() {
                try {
                    if (tts != null && ready) {
                        tts.speak(text, TextToSpeech.QUEUE_ADD, null, "gpshp_" + System.currentTimeMillis());
                    }
                } catch (Throwable ignored) { }
            }
        });
    }

    public void shutdown() {
        main.post(new Runnable() {
            @Override public void run() {
                ready = false;
                try { if (tts != null) { tts.stop(); tts.shutdown(); } } catch (Throwable ignored) { }
                tts = null;
            }
        });
    }

    /** 短震动提示（计圈 / 目标 / 自动暂停切换）。 */
    public static void vibrate(Context ctx, long ms) {
        try {
            Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createOneShot(Math.max(20, ms), VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(Math.max(20, ms));
            }
        } catch (Throwable ignored) { }
    }
}
