package app.buddy.assistant;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Reading aloud with eSpeak NG in Buddy's Linux, for phones with no text-to-speech engine at all (GrapheneOS without
 * one installed) or when the user picks it. A robotic voice, but offline and in many languages. The text goes to a
 * file and eSpeak NG writes a WAV (no shell: nothing of the text is ever a command), which Buddy plays like the other
 * voices. Piper's natural voices can't run in Buddy's Linux (onnxruntime has no Alpine build); a speech engine app such
 * as SherpaTTS brings them to the phone's own voice instead.
 */
final class ESpeak {
    private static final String DIR = "/root/.buddy/espeak";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private static Thread worker;
    private static volatile MediaPlayer player;
    private static volatile Process synth;
    private static volatile boolean busy;
    private static volatile int generation;

    private ESpeak() {
    }

    static boolean active() {
        return busy || !queue.isEmpty();
    }

    /** Read aloud after what's already being read (as the phone's voice queues). */
    static synchronized void speak(Context c, String text) {
        final Context app = c.getApplicationContext();
        queue.add(text);
        if (worker != null) return; // (it reads this too: it ends only under this lock, with nothing left)
        worker = new Thread(() -> {
            while (true) {
                String t = queue.poll();
                if (t == null) {
                    synchronized (ESpeak.class) {
                        if (queue.isEmpty()) {
                            worker = null;
                            return;
                        }
                    }
                    continue;
                }
                int gen = generation;
                busy = true;
                try {
                    File wav = say(app, t, gen);
                    if (wav != null && gen == generation) play(wav, gen);
                } catch (Exception e) {
                    final String why = e.getMessage();
                    if (gen == generation) main.post(() -> android.widget.Toast.makeText(app,
                            app.getString(R.string.espeak_failed, why), android.widget.Toast.LENGTH_LONG).show());
                } finally {
                    busy = false;
                }
            }
        }, "espeak-speech");
        worker.start();
    }

    private static boolean installed(Context c) {
        return new File(Linux.root(c), "usr/bin/espeak-ng").exists();
    }

    /** Installs eSpeak NG the first time (a fixed command), then writes the text's WAV; null if stopped meanwhile. */
    private static File say(Context app, String text, int gen) throws Exception {
        if (!Linux.installed(app)) throw new Exception(app.getString(R.string.helper_linux_missing));
        if (!installed(app)) {
            main.post(() -> android.widget.Toast.makeText(app, R.string.espeak_installing, android.widget.Toast.LENGTH_SHORT).show());
            String out = Linux.exec(app, Linux.apk(120) + "add -q espeak-ng 2>&1; command -v espeak-ng >/dev/null && echo ESPEAK_OK", 300);
            if (!out.contains("ESPEAK_OK")) throw new Exception(Linux.lockNote(app, out.trim()));
        }
        if (gen != generation) return null;
        File dir = new File(Linux.root(app), DIR.substring(1));
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File in = new File(dir, "say.txt"), wav = new File(dir, "say.wav");
        try (FileOutputStream o = new FileOutputStream(in)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        }
        //noinspection ResultOfMethodCallIgnored
        wav.delete();
        String voice = voice(app, text);
        String err = run(app, voice, gen);
        if ((err != null || !wav.isFile()) && !"en".equals(voice) && gen == generation) {
            err = run(app, "en", gen); // (a language it has no voice for)
        }
        if (gen != generation) return null;
        if (err != null || !wav.isFile()) throw new Exception(err == null || err.isEmpty() ? "no sound" : err);
        return wav;
    }

    /** espeak-ng with that voice on say.txt; null when it wrote say.wav, else what it said. */
    private static String run(Context app, String voice, int gen) throws Exception {
        Process p = Linux.builder(app, "espeak-ng", "-v", voice, "-b", "1", "-f", DIR + "/say.txt", "-w", DIR + "/say.wav").start();
        synth = p;
        p.getOutputStream().close();
        StringBuilder out = new StringBuilder();
        try (java.io.InputStream in = p.getInputStream()) {
            byte[] b = new byte[2048];
            int n;
            while ((n = in.read(b)) > 0) if (out.length() < 2000) out.append(new String(b, 0, n, StandardCharsets.UTF_8));
        }
        boolean done = p.waitFor(60, TimeUnit.SECONDS);
        synth = null;
        if (!done) {
            Linux.killTree(p);
            return "timed out";
        }
        if (gen != generation) return null;
        return p.exitValue() == 0 ? null : out.toString().trim();
    }

    /**
     * eSpeak NG's voice for the text: its language as detected (the phone's text classifier), else the user's voice
     * language; the region where eSpeak NG has one (en-us, pt-br).
     */
    private static String voice(Context c, String text) {
        java.util.Locale loc = Voice.detectLanguage(c, text);
        String tag = loc != null ? loc.toLanguageTag() : Prefs.voiceLang(c);
        String[] p = tag.toLowerCase(java.util.Locale.ROOT).split("[-_]");
        String lang = p[0], region = p.length > 1 ? p[1] : "";
        if (!lang.matches("[a-z]{2,3}")) return "en";
        if ("en".equals(lang)) return "gb".equals(region) ? "en" : "en-us";
        if ("pt".equals(lang)) return "br".equals(region) ? "pt-br" : "pt";
        return lang;
    }

    /** Plays it and waits until it has been heard (or stopped). */
    private static void play(File f, int gen) throws Exception {
        final Object done = new Object();
        final boolean[] over = {false};
        main.post(() -> {
            try (FileInputStream in = new FileInputStream(f)) {
                MediaPlayer mp = new MediaPlayer();
                // (as the phone's own voice reads: the assistant's speech)
                mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                mp.setDataSource(in.getFD());
                mp.setOnCompletionListener(m -> finish(m, done, over));
                mp.setOnErrorListener((m, what, extra) -> {
                    finish(m, done, over);
                    return true;
                });
                mp.prepare();
                if (gen != generation) {
                    finish(mp, done, over);
                    return;
                }
                player = mp;
                mp.start();
            } catch (Exception e) {
                synchronized (done) {
                    over[0] = true;
                    done.notifyAll();
                }
            }
        });
        synchronized (done) {
            while (!over[0] && gen == generation) done.wait(500);
        }
    }

    private static void finish(MediaPlayer m, Object done, boolean[] over) {
        try {
            m.release();
        } catch (Exception ignored) {
        }
        if (player == m) player = null;
        synchronized (done) {
            over[0] = true;
            done.notifyAll();
        }
    }

    static void stop() {
        queue.clear();
        generation++;
        Process p = synth;
        if (p != null) p.destroy();
        main.post(() -> {
            MediaPlayer mp = player;
            player = null;
            if (mp != null) try {
                mp.stop();
                mp.release();
            } catch (Exception ignored) {
            }
        });
    }
}
