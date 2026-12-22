package app.buddy.assistant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Questions from a Bangle.js 2 watch (its Ask AI app), and their answers back to it. Bangle.js Gadgetbridge carries
 * both, with "Allow Intents" on for the watch: what the watch sends arrives here as a broadcast, and what Buddy sends
 * goes to Gadgetbridge as one, which writes it to the watch.
 *
 * Any app can send a broadcast, so each one carries the key the watch was given when the user connected it
 * (Settings → Bangle.js watch); without it nothing happens, and nothing is answered. A question starts a chat of its
 * own, a follow-up goes on in the last one. They run as the user's own messages do, except without Linux tools; approval
 * cards wait on the phone, and the watch only says that one does.
 *
 * The watch says when it has shown an answer. When it doesn't (the app was closed, the watch is away), the answer comes
 * as a notification instead, as a scheduled task's does. Main thread.
 */
public final class Watch extends BroadcastReceiver {
    static final String GADGETBRIDGE = "com.espruino.gadgetbridge.banglejs";
    private static final String ACTION = "app.buddy.assistant.WATCH", TO_WATCH = "com.banglejs.uart.tx";
    /** How often the run is looked at, the least between two progress lines, and the most (the watch gives up later). */
    private static final long LOOK_MS = 500, STEP_GAP_MS = 2500, ALIVE_MS = 45_000;
    /** A failed run may go on by itself with another agent (see Fallback): this long before it counts as over. */
    private static final long FAILED_MS = 2000;
    private static final long SHOWN_MS = 10_000, WAKE_MS = 30 * 60_000L, UNLOCK_MS = 45_000;
    private static final int MAX_QUESTION = 2000;

    /** A question of the watch's, from its arrival until the watch has shown the answer. */
    private static final class Ask {
        final String id, chat;
        /** What the watch was told last, and when. */
        String told = "";
        long toldAt, endedAt;
        /** The answer went out; only the watch's word that it shows is missing. */
        boolean answered;
        /** A phone tool waits for the user to unlock the phone. */
        volatile boolean unlock;

        Ask(String id, String chat) {
            this.id = id;
            this.chat = chat;
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile Ask current;
    private static String lastId = "";
    /** The chat whose run the watch stopped: its end needs no notification either. */
    private static String stopped = "";
    private static PowerManager.WakeLock wake;
    private static Context app;
    /** The settings screen, while it waits for the watch's hello. */
    static Runnable onHello;

    @Override
    public void onReceive(Context c, Intent i) {
        if (!ACTION.equals(i.getAction())) return;
        app = c.getApplicationContext();
        String key = Prefs.watchKey(app), got = i.getStringExtra("key");
        if (key.isEmpty() || got == null || !MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),
                got.getBytes(StandardCharsets.UTF_8))) return;
        String id = str(i, "id");
        switch (str(i, "type")) {
            case "hello":
                Prefs.setWatchApp(app, str(i, "app"));
                if (onHello != null) onHello.run();
                break;
            case "ask":
                ask(id, str(i, "text").trim(), "1".equals(str(i, "more")));
                break;
            case "shown":
                if (current != null && current.answered && current.id.equals(id)) current = null;
                break;
            case "stop":
                if (current != null && !current.answered && current.id.equals(id)) stop();
                break;
            default:
                break;
        }
    }

    private static String str(Intent i, String name) {
        String s = i.getStringExtra(name);
        return s == null ? "" : s;
    }

    // ------------------------------------------------------------- connecting

    /** Gives the watch its key; it answers with a hello when everything between the two works. */
    static void connect(Context c) {
        app = c.getApplicationContext();
        send(WatchLink.connect(Prefs.makeWatchKey(app), ACTION, app.getPackageName(), Watch.class.getName()));
    }

    static void disconnect(Context c) {
        app = c.getApplicationContext();
        Prefs.forgetWatch(app);
        current = null; // (a run that's still going ends as any other)
        releaseWake();
        send(WatchLink.disconnect());
    }

    static boolean gadgetbridge(Context c) {
        try {
            c.getPackageManager().getPackageInfo(GADGETBRIDGE, 0);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // --------------------------------------------------------------- questions

    private static void ask(String id, String text, boolean more) {
        if (id.isEmpty() || id.equals(lastId)) return; // (the same one again)
        lastId = id;
        current = null; // the watch asks something else: it isn't waiting for the last answer any more
        if (text.isEmpty()) return;
        if (text.length() > MAX_QUESTION) text = text.substring(0, MAX_QUESTION);
        ChatHub hub = ChatHub.get(app);
        Sessions.Session s = more ? hub.sessions.find(Prefs.watchChat(app)) : null;
        if (s != null && s.running) {
            tell(id, "error", app.getString(R.string.watch_still_working));
            return;
        }
        String agent = s != null ? s.backend : Prefs.watchBackend(app);
        if (!SetupState.signedIn(app, agent)) {
            tell(id, "error", app.getString(R.string.rules_log_not_signed_in, Account.nameOf(agent)));
            return;
        }
        boolean fresh = s == null;
        if (fresh) {
            s = hub.create(agent, false, false); // not the bubble's chat, and no Linux tools
            hub.setModel(s, Prefs.watchModel(app));
        }
        current = new Ask(id, s.id); // (before it runs: the end of a run asks for it)
        holdWake();
        String err = hub.sendFromWatch(s, text, prompt(s, text));
        if (err != null) {
            current = null;
            releaseWake();
            if (fresh) hub.delete(s); // nothing was said in it
            tell(id, "error", err);
            return;
        }
        Prefs.setWatchChat(app, s.id);
        look.run();
    }

    private static String prompt(Sessions.Session s, String text) {
        StringBuilder b = new StringBuilder("[BUDDY_WATCH] The user sent the message below from their watch, and reads your "
                + "last reply there, on a tiny screen: answer in at most 50 words of plain text, without markdown, lists, "
                + "links or emoji. For the way somewhere, use the navigation tool: the watch then shows the turns "
                + "itself. The message may be typed with predictive text, so a word that doesn't fit may be another one on "
                + "the same phone keys (abc def ghi jkl mno pqrs tuv wxyz). If you can answer without using the phone, do. "
                + "Approval cards and questions only show on the phone, so ask in your reply instead of with a question.\n");
        if (Triggers.locked(app) && !Background.on(app, s.id)) {
            b.append("The phone is locked right now. A phone tool that needs its screen asks the user, on the watch, to unlock it "
                    + "and waits for that, so only use one when the answer needs it.\n");
        }
        return b.append('\n').append(text).toString();
    }

    /**
     * A phone tool needs the screen for a question from the watch, but the phone is locked, usually in a pocket: the
     * watch asks the user to unlock it, and the tool waits a little (on its own thread). True once it is unlocked.
     */
    static boolean awaitUnlock(String chat) throws InterruptedException {
        Ask a = current;
        if (a == null || a.answered || !a.chat.equals(chat)) return false;
        a.unlock = true;
        try {
            long end = SystemClock.elapsedRealtime() + UNLOCK_MS;
            while (Triggers.locked(app) && current == a && SystemClock.elapsedRealtime() < end) {
                Thread.sleep(LOOK_MS);
                main.post(() -> ChatHub.get(app).onToolActivity()); // waiting for the user isn't the agent hanging
            }
            return current == a && !Triggers.locked(app);
        } finally {
            a.unlock = false;
        }
    }

    private static void stop() {
        Sessions.Session s = ChatHub.get(app).sessions.find(current.chat);
        stopped = current.chat;
        current = null;
        releaseWake();
        if (s != null && s.running) ChatHub.get(app).stop(s);
    }

    /** The end of this chat's run is the watch's to show: no notification for it now (see ChatHub.runEnded). */
    static boolean takes(Sessions.Session s) {
        if (stopped.equals(s.id) && "stopped".equals(s.outcome)) return true;
        return current != null && !current.answered && current.chat.equals(s.id);
    }

    /** Follows the run: tells the watch what it is doing, and its answer when it is over. */
    private static final Runnable look = new Runnable() {
        @Override
        public void run() {
            main.removeCallbacks(this);
            Ask a = current;
            if (a == null || a.answered) return;
            Sessions.Session s = ChatHub.get(app).sessions.find(a.chat);
            long now = SystemClock.elapsedRealtime();
            if (s == null) {
                answer(a, null, "error", app.getString(R.string.watch_chat_deleted));
                return;
            }
            if (s.running) {
                a.endedAt = 0;
                boolean card = BuddyService.cardWaiting(s.id);
                boolean user = card || a.unlock; // (the watch buzzes)
                String text = card ? app.getString(R.string.watch_card_waits) : a.unlock ? app.getString(R.string.watch_unlock) : s.status;
                String what = (user ? "card" : "work") + text;
                if (!what.equals(a.told) && now - a.toldAt >= STEP_GAP_MS || now - a.toldAt >= ALIVE_MS) {
                    a.told = what;
                    a.toldAt = now;
                    tell(a.id, user ? "card" : "work", text);
                }
            } else {
                if (a.endedAt == 0) a.endedAt = now;
                if (s.outcome == null && !s.lastReply.isEmpty()) {
                    answer(a, s, "answer", Ui.linkText(s.lastReply));
                    return;
                }
                if ("stopped".equals(s.outcome)) {
                    answer(a, s, "error", app.getString(R.string.hub_stopped));
                    return;
                }
                if (now - a.endedAt >= FAILED_MS) {
                    answer(a, s, "error", lastError(s));
                    return;
                }
            }
            main.postDelayed(this, LOOK_MS);
        }
    };

    private static void answer(Ask a, Sessions.Session s, String state, String text) {
        a.answered = true;
        tell(a.id, state, text);
        main.postDelayed(() -> {
            if (current == a) {
                current = null;
                if (s != null && !s.running) KeepAwake.notifyEnded(app, s); // the watch never said it shows it
            }
            if (current == null) releaseWake();
        }, SHOWN_MS);
    }

    private static String lastError(Sessions.Session s) {
        for (int i = s.messages.size() - 1; i >= 0; i--) {
            Sessions.Msg m = s.messages.get(i);
            if (m.kind == Bubble.Kind.USER) break;
            if (m.kind == Bubble.Kind.ERROR && !m.text.trim().isEmpty()) return m.text;
        }
        return app.getString(R.string.hub_something_wrong);
    }

    // ------------------------------------------------------------- to the watch

    private static void tell(String id, String state, String text) {
        send(WatchLink.message(id, state, text));
    }

    /** Only to Gadgetbridge: another app listening for the same broadcast doesn't get the key or the answers. */
    private static void send(String line) {
        app.sendBroadcast(new Intent(TO_WATCH).setPackage(GADGETBRIDGE).putExtra("line", line)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
    }

    /** The phone is usually asleep in a pocket: the run, and the look at it, go on. */
    private static void holdWake() {
        if (wake == null) {
            wake = app.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "buddy:watch");
            wake.setReferenceCounted(false);
        }
        wake.acquire(WAKE_MS);
    }

    private static void releaseWake() {
        if (wake != null && wake.isHeld()) wake.release();
    }
}
