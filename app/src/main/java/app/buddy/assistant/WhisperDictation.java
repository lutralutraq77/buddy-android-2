package app.buddy.assistant;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Voice input on this phone, for phones without Google's speech recognition (GrapheneOS): whisper.cpp in Buddy's
 * Linux, through pywhispercpp's prebuilt wheel (whisper-get installs it and the model; nothing is compiled). Buddy
 * records the microphone itself (MicServer's capture), ends on a pause (Voice.EndOfSpeech), writes a WAV into Buddy's
 * Linux and hands its path to a Python worker that keeps the model loaded, so a second dictation doesn't wait for it
 * again. The worker stops once it has been idle for a few minutes. Nothing leaves the phone.
 */
final class WhisperDictation {
    /** whisper-get's folder in Buddy's Linux: the models, the recordings while they're transcribed. */
    static final String DIR = "/root/.buddy/whisper";
    /** pywhispercpp's version, as whisper-get writes it once installed. */
    private static final String VERSION = "1.5.1";
    private static final long IDLE_MS = 4 * 60_000L, LOAD_MS = 120_000L, TRANSCRIBE_MS = 180_000L;

    /** A speech model: whisper.cpp's multilingual ones (not .en), so every voice language works. */
    static final class Model {
        final String id, label;
        /** About this many bytes, for the download's progress until Hugging Face says exactly. */
        final long size;
        /** What it's like (R.string). */
        final int note;

        Model(String id, String label, long size, int note) {
            this.id = id;
            this.label = label;
            this.size = size;
            this.note = note;
        }

        String file() {
            return "ggml-" + id + ".bin";
        }
    }

    static final Model[] MODELS = {
            new Model("tiny", "Tiny", 77_691_713L, R.string.whisper_note_tiny),
            new Model("base", "Base", 147_951_465L, R.string.whisper_note_base),
            new Model("small", "Small", 487_601_967L, R.string.whisper_note_small),
    };

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Voice.Listener listener;
    private static boolean finishing;
    private static String listenLang = "en";

    private WhisperDictation() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("whisper", Context.MODE_PRIVATE);
    }

    static Model model(String id) {
        for (Model m : MODELS) if (m.id.equals(id)) return m;
        return null;
    }

    /** The model chosen in Settings (Base unless the user picked another). */
    static Model chosen(Context c) {
        Model m = model(sp(c).getString("model", "base"));
        return m != null ? m : MODELS[1];
    }

    static void choose(Context c, Model m) {
        sp(c).edit().putString("model", m.id).apply();
    }

    private static File dir(Context c) {
        return new File(Linux.root(c), DIR.substring(1));
    }

    static boolean engineReady(Context c) {
        try {
            byte[] b = java.nio.file.Files.readAllBytes(new File(dir(c), "engine-ok").toPath());
            return VERSION.equals(new String(b, StandardCharsets.UTF_8).trim());
        } catch (Exception e) {
            return false;
        }
    }

    static boolean downloaded(Context c, Model m) {
        return new File(dir(c), "models/" + m.file()).isFile();
    }

    /** Ready to listen: whisper.cpp installed and the chosen model on the phone. */
    static boolean ready(Context c) {
        return Linux.installed(c) && engineReady(c) && downloaded(c, chosen(c));
    }

    static boolean active() {
        return listener != null;
    }

    /** whisper.cpp's threads: the Pixel 9a's Tensor G4 has 8 cores, 4 of them small; 4 threads use the big ones. */
    private static int threads() {
        return Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    }

    // ------------------------------------------------------------------ listening

    /** Start listening. Returns an error message, or null when started. */
    static String listen(Context c, String lang, Voice.Listener l) {
        final Context app = c.getApplicationContext();
        if (!ready(app)) return c.getString(R.string.whisper_not_ready);
        listener = l;
        finishing = false;
        listenLang = lang;
        l.onPartial("");
        final Voice.EndOfSpeech eos = new Voice.EndOfSpeech(c);
        MicServer.levels = v -> main.post(() -> {
            if (listener != l || finishing) return;
            l.onLevel(v);
            if (eos.feed(v)) finish(); // the user paused: send, like the phone's recognizer does
        });
        if (!MicServer.startCapture(app)) {
            listener = null;
            MicServer.levels = null;
            return c.getString(R.string.dictation_mic_failed);
        }
        l.onStatus(null);
        warm(app); // the model loads while the user talks
        return null;
    }

    /** Load the model ahead of time (a chat opened), so the first dictation is quick. */
    static void prepare(Context c) {
        if (ready(c)) warm(c.getApplicationContext());
    }

    private static void warm(final Context app) {
        new Thread(() -> {
            try {
                ensureWorker(app, chosen(app));
            } catch (Exception ignored) { // (said when a recording is transcribed)
            }
            main.post(WhisperDictation::idleLater);
        }, "whisper-warm").start();
    }

    /** The user is done: stop the microphone, then transcribe what was recorded. */
    static void finish() {
        if (listener == null || finishing) return;
        finishing = true;
        final Voice.Listener l = listener;
        l.onStatus(BuddyApp.str(R.string.dictation_transcribing));
        MicServer.stopCapture();
        final Context app = BuddyApp.context();
        final String lang = listenLang.split("-")[0].toLowerCase(java.util.Locale.ROOT);
        new Thread(() -> {
            String text = null, err = null;
            File wav = null;
            try {
                Thread.sleep(100); // the capture's last read
                byte[] pcm = pullAll();
                MicServer.levels = null;
                MicServer.endCapture();
                if (pcm.length >= 16000 * 2 * 3 / 10) { // under 0.3 s: a tap, not words
                    wav = new File(dir(app), "tmp/rec-" + System.nanoTime() + ".wav");
                    writeWav(wav, pcm);
                    text = transcribe(app, chosen(app), DIR + "/tmp/" + wav.getName(), lang);
                }
            } catch (Exception e) {
                err = app.getString(R.string.whisper_failed, String.valueOf(e.getMessage()));
            } finally {
                if (wav != null) //noinspection ResultOfMethodCallIgnored
                    wav.delete();
            }
            final String said = text, why = err;
            main.post(() -> {
                idleLater();
                if (listener != l) return; // cancelled meanwhile
                listener = null;
                finishing = false;
                if (why != null) l.onEnd(why);
                else if (said == null || said.trim().isEmpty()) l.onEnd(BuddyApp.str(R.string.dictation_no_speech));
                else l.onFinal(said.trim());
            });
        }, "whisper-dictation").start();
    }

    static void cancel() {
        Voice.Listener l = listener;
        listener = null;
        finishing = false;
        MicServer.levels = null;
        MicServer.endCapture();
        if (l != null) l.onEnd(null);
    }

    /** Everything captured since the tap. */
    private static byte[] pullAll() {
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        for (byte[] b; (b = MicServer.pull(1 << 16)).length > 0; ) all.write(b, 0, b.length);
        return all.toByteArray();
    }

    /** 16 kHz mono 16-bit PCM in a WAV file, as whisper.cpp takes it. */
    private static void writeWav(File f, byte[] pcm) throws java.io.IOException {
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length).put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(16000).putInt(16000 * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length);
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(h.array());
            o.write(pcm);
        }
    }

    // ------------------------------------------------------------------ the worker

    private static final Object WORKER = new Object();
    private static Process worker;
    private static OutputStream toWorker;
    private static LinkedBlockingQueue<String> fromWorker;
    private static String workerModel;
    /** What ends the reader's queue: the worker's output closed. */
    private static final String EOF = "\u0000eof";

    /** The worker with this model, started (and its model loaded) if it isn't running. */
    private static void ensureWorker(Context app, Model m) throws Exception {
        synchronized (WORKER) {
            if (worker != null && worker.isAlive() && m.id.equals(workerModel)) return;
            stopWorker0();
            Helper.sync(app); // (the worker comes with the app's Linux files)
            File log = new File(dir(app), "worker.log");
            //noinspection ResultOfMethodCallIgnored
            log.getParentFile().mkdirs();
            ProcessBuilder pb = Linux.builder(app, "python3", "-I", "/root/bin/whisper-worker.py",
                    DIR + "/models/" + m.file(), String.valueOf(threads()));
            pb.redirectErrorStream(false); // stdout carries only the worker's answers
            pb.redirectError(log);
            Process p = pb.start();
            final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    for (String s; (s = r.readLine()) != null; ) lines.add(s);
                } catch (Exception ignored) {
                }
                lines.add(EOF);
            }, "whisper-worker-out");
            reader.setDaemon(true);
            reader.start();
            worker = p;
            toWorker = p.getOutputStream();
            fromWorker = lines;
            workerModel = m.id;
            JSONObject first = answer(LOAD_MS);
            if (first == null || !first.optBoolean("ready")) {
                stopWorker0();
                throw new Exception(first != null && first.has("error") ? first.optString("error")
                        : app.getString(R.string.whisper_no_start, lastLog(log)));
            }
        }
    }

    /** The worker's next answer (a JSON line); null if it ended or took too long. Holding WORKER. */
    private static JSONObject answer(long timeoutMs) throws InterruptedException {
        long until = System.currentTimeMillis() + timeoutMs;
        while (true) {
            long left = until - System.currentTimeMillis();
            String s = left <= 0 ? null : fromWorker.poll(left, TimeUnit.MILLISECONDS);
            if (s == null || EOF.equals(s)) return null;
            if (!s.trim().startsWith("{")) continue; // (not an answer)
            try {
                return new JSONObject(s);
            } catch (Exception ignored) {
            }
        }
    }

    /** The words in that WAV (a path inside Buddy's Linux), from the worker. Its path and language go as JSON on stdin. */
    private static String transcribe(Context app, Model m, String wavPath, String lang) throws Exception {
        synchronized (WORKER) { // (one lock for both: the idle stop can't come in between)
            ensureWorker(app, m);
            String req = new JSONObject().put("wav", wavPath).put("lang", lang).toString() + "\n";
            toWorker.write(req.getBytes(StandardCharsets.UTF_8));
            toWorker.flush();
            JSONObject a = answer(TRANSCRIBE_MS);
            if (a == null) { // ended, or stuck: a fresh one next time
                stopWorker0();
                throw new Exception(app.getString(R.string.whisper_no_answer));
            }
            if (a.has("error")) throw new Exception(a.optString("error"));
            return a.optString("text", "");
        }
    }

    private static String lastLog(File log) {
        try {
            byte[] b = java.nio.file.Files.readAllBytes(log.toPath());
            String s = new String(b, Math.max(0, b.length - 300), Math.min(300, b.length), StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? BuddyApp.str(R.string.dictation_no_details) : s;
        } catch (Exception e) {
            return BuddyApp.str(R.string.dictation_no_details);
        }
    }

    private static int idleGen;

    /** Stop the worker (and free its memory) once nothing has used it for a few minutes. Main thread. */
    private static void idleLater() {
        final int gen = ++idleGen;
        main.postDelayed(() -> {
            if (gen == idleGen && listener == null) stopWorker();
        }, IDLE_MS);
    }

    /** Stops the worker (in the background: ending it waits on Buddy's Linux). */
    static void stopWorker() {
        new Thread(() -> {
            synchronized (WORKER) {
                stopWorker0();
            }
        }, "whisper-stop").start();
    }

    /** Holding WORKER. Closing its input ends it; one that doesn't end in a moment is ended with all it started. */
    private static void stopWorker0() {
        Process p = worker;
        worker = null;
        workerModel = null;
        fromWorker = null;
        if (toWorker != null) try {
            toWorker.close();
        } catch (Exception ignored) {
        }
        toWorker = null;
        if (p == null) return;
        try {
            if (!p.waitFor(2, TimeUnit.SECONDS)) Linux.killTree(p);
        } catch (InterruptedException e) {
            Linux.killTree(p);
        }
    }

    // ------------------------------------------------------------------ downloads

    private static final Object DOWNLOADS = new Object();
    /** The model being fetched now (its id), or null. */
    static volatile String downloading;
    /** Set when the user cancels a download: its end isn't shown as a failure. */
    static volatile boolean cancelled;

    /** Bytes of it on the phone so far (a download in progress: its .part file). */
    static long progress(Context c, Model m) {
        File f = new File(dir(c), "models/" + m.file() + ".part");
        return f.isFile() ? f.length() : 0;
    }

    /** Its exact size once Hugging Face said it (during the download), else about. */
    static long size(Context c, Model m) {
        try {
            byte[] b = java.nio.file.Files.readAllBytes(new File(dir(c), "models/ggml-" + m.id + ".size").toPath());
            return Long.parseLong(new String(b, StandardCharsets.UTF_8).trim());
        } catch (Exception e) {
            return m.size;
        }
    }

    /** Installs whisper.cpp (if needed) and fetches the model; null when done, else what went wrong. */
    static String download(Context c, Model m) {
        final Context app = c.getApplicationContext();
        synchronized (DOWNLOADS) {
            downloading = m.id;
            cancelled = false;
            try {
                if (!Linux.installed(app)) return app.getString(R.string.helper_linux_missing);
                String err = engineReady(app) ? null : get(app, "engine");
                if (err == null && !downloaded(app, m)) err = get(app, "model", m.id);
                return err;
            } finally {
                downloading = null;
            }
        }
    }

    /** Runs whisper-get in Buddy's Linux (no shell: its arguments are fixed words); null when it went through. */
    private static String get(Context c, String... args) {
        try {
            Helper.sync(c); // (the script comes with the app's Linux files)
            String[] cmd = new String[args.length + 2];
            cmd[0] = "/bin/bash";
            cmd[1] = "/root/bin/whisper-get";
            System.arraycopy(args, 0, cmd, 2, args.length);
            Process p = Linux.builder(c, cmd).redirectErrorStream(true).start();
            p.getOutputStream().close();
            StringBuilder out = new StringBuilder();
            try (InputStream in = p.getInputStream()) {
                byte[] b = new byte[4096];
                int n;
                while ((n = in.read(b)) > 0) if (out.length() < 4000) out.append(new String(b, 0, n, StandardCharsets.UTF_8));
            }
            int code = p.waitFor();
            String said = out.toString().trim();
            return code == 0 && said.endsWith("OK") ? null : said.isEmpty() ? "exit " + code : said;
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
    }

    /** Stops the download under way (in the background: it waits on Buddy's Linux). */
    static void cancelDownload(Context c) {
        cancelled = true;
        final Context app = c.getApplicationContext();
        new Thread(() -> {
            try { // the transfer and pip first, then the script; the [x] keeps each pattern from matching this shell
                Linux.exec(app, "pkill -f '[c]url -sSfL --retry 3 .*whisper' ; pkill -f '[w]hisper/tmp/requirements'"
                        + " ; pkill -f '[w]hisper-get'", 10);
            } catch (Exception ignored) {
            }
        }, "whisper-cancel").start();
    }

    static void delete(Context c, Model m) {
        if (m.id.equals(workerModel)) stopWorker();
        //noinspection ResultOfMethodCallIgnored
        new File(dir(c), "models/" + m.file()).delete();
        //noinspection ResultOfMethodCallIgnored
        new File(dir(c), "models/" + m.file() + ".part").delete();
    }
}
