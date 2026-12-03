package app.buddy.assistant;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * When a chat's agent reaches its plan's limit, another agent can carry the chat on (issue #32). Settings → Agents
 * says whether Buddy stops (as before), asks, or goes on by itself, and which agents to go on with, in order.
 *
 * The run's error texts and usage reports are gathered as they come (onEvent); when the run has ended (runEnded),
 * Limits decides whether it was the plan's limit. The chat then goes to the next agent through the same switch the
 * user makes by hand (ChatHub.switchAgent: the new agent gets the conversation so far), and the user's last request
 * is sent again, with what the stopped agent had already done and a word not to do any of it twice.
 *
 * Kept safe on purpose: one switch per message of the user's (the agent it went to isn't switched from again), an
 * agent that reported its limit isn't picked again until it resets, and the new agent's phone actions go through the
 * same approval cards as any other's (nothing that was allowed without asking carries over: see ChatHub.runEnded).
 * Not for a sub-agent's, a team's or a notification rule's chat.
 */
final class Fallback {
    static final String STOP = "stop", ASK = "ask", GO = "continue";
    /** How long an agent that reported its limit without saying when it resets is left out. */
    private static final long LIMITED_MS = 3 * DateUtils.HOUR_IN_MILLIS;
    /** The longest an agent is left out for, whatever its reset says (a weekly limit). */
    private static final long LIMITED_MAX_MS = 7 * DateUtils.DAY_IN_MILLIS;
    /** At most this many of the stopped agent's steps are listed for the next one (the latest). */
    private static final int MAX_STEPS = 40;

    private Fallback() {
    }

    // ------------------------------------------------------------------ settings

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("fallback", Context.MODE_PRIVATE);
    }

    /** STOP (the default: the chat stops and says why, as it always did), ASK or GO. */
    static String mode(Context c) {
        String m = sp(c).getString("mode", STOP);
        return ASK.equals(m) || GO.equals(m) ? m : STOP;
    }

    static void setMode(Context c, String mode) {
        sp(c).edit().putString("mode", mode).apply();
    }

    static int modeName(String mode) {
        return ASK.equals(mode) ? R.string.fallback_mode_ask : GO.equals(mode) ? R.string.fallback_mode_continue
                : R.string.fallback_mode_stop;
    }

    /**
     * Every agent that's set up, in the order they're tried: the user's order, then any set up since (at the end).
     * Untouched, agents on a plan come first (they have limits of their own and models to fall back on), then the
     * others, each in Buddy's usual order.
     */
    static List<String> order(Context c) {
        List<String> out = new ArrayList<>();
        for (String a : sp(c).getString("order", "").split(",")) {
            if (Account.known(a) && !out.contains(a) && SetupState.signedIn(c, a)) out.add(a);
        }
        for (int pass = 0; pass < 2; pass++) {
            for (Account a : Account.ALL) {
                if (out.contains(a.agent) || !SetupState.signedIn(c, a.agent)) continue;
                if ((pass == 0) == SetupState.planSignedIn(c, a.agent)) out.add(a.agent);
            }
        }
        return out;
    }

    static void setOrder(Context c, List<String> agents) {
        sp(c).edit().putString("order", android.text.TextUtils.join(",", agents)).apply();
    }

    /** Agents the user took off the list: never continued with. */
    static boolean removed(Context c, String agent) {
        return sp(c).getStringSet("off", java.util.Collections.emptySet()).contains(agent);
    }

    static void setRemoved(Context c, String agent, boolean off) {
        java.util.Set<String> s = new java.util.HashSet<>(sp(c).getStringSet("off", java.util.Collections.emptySet()));
        if (off) s.add(agent);
        else s.remove(agent);
        sp(c).edit().putStringSet("off", s).apply();
    }

    /** The agent reported its limit, and it hasn't reset yet (or, not knowing when, it did so in the last hours). */
    static boolean limited(Context c, String agent) {
        return sp(c).getLong("limited_" + agent, 0) > System.currentTimeMillis() || Usage.peak(c, agent) >= 100;
    }

    private static void setLimited(Context c, String agent, long resetAt) {
        long now = System.currentTimeMillis();
        long until = resetAt > now ? Math.min(resetAt, now + LIMITED_MAX_MS) : now + LIMITED_MS;
        sp(c).edit().putLong("limited_" + agent, until).apply();
    }

    /** The agent to continue with after from: the first on the list that's set up, not removed and not limited. */
    static String next(Context c, String from) {
        for (String a : order(c)) {
            if (!a.equals(from) && !removed(c, a) && !limited(c, a)) return a;
        }
        return null;
    }

    // ------------------------------------------------------------------ a chat's run

    /** What Buddy knows of a chat's current run. */
    private static final class Run {
        String request, from;
        List<String> files;
        /** The user's own message (or a scheduled one): another agent may answer it. Not a rule's or a team's turn. */
        boolean eligible, scheduled;
        /** This run is already the switch for its message: no second one. */
        boolean switched;
        /** Where the run's message is in the chat (its steps come after it). */
        int at;
        final StringBuilder errors = new StringBuilder();
        boolean rejected;
        long rejectedReset;
    }

    /** A switch waiting for the user's word (ASK): shown as a card in the chat. */
    static final class Offer {
        final String from, to, reset;
        final int said;
        final Run run;

        Offer(String from, String to, String reset, int said, Run run) {
            this.from = from;
            this.to = to;
            this.reset = reset;
            this.said = said;
            this.run = run;
        }
    }

    private static final Map<String, Run> runs = new java.util.HashMap<>();
    private static final Map<String, Offer> offers = new java.util.HashMap<>();
    /** Set while Buddy sends the switched chat's request again (main thread), for started to know. */
    private static Run resending;

    /**
     * A run starts (ChatHub.send, main thread). request: what the agent gets, before the hand-over and team texts;
     * own: a notification rule's or a team leader's own turn, which isn't sent again.
     */
    static void started(Sessions.Session ses, String request, List<String> files, boolean own, boolean scheduled) {
        Run r = new Run();
        if (resending != null) { // the switch itself: the same message, and no switch after it
            r.request = resending.request;
            r.files = resending.files;
            r.eligible = true;
            r.scheduled = resending.scheduled;
            r.switched = true;
        } else {
            r.request = request;
            r.files = files == null ? null : new ArrayList<>(files);
            r.eligible = !own && ses.parent.isEmpty() && ses.team == null;
            r.scheduled = scheduled;
            offers.remove(ses.id); // (the user went on: the offer is behind them)
        }
        r.from = ses.backend;
        r.at = ses.messages.size();
        runs.put(ses.id, r);
    }

    /** Each of the run's events (ChatHub.onEvent): its errors and usage reports, for runEnded. */
    static void onEvent(Sessions.Session ses, String type, JSONObject ev) {
        Run r = runs.get(ses.id);
        if (r == null) return;
        switch (type) {
            case "rate_limit_event": { // Claude Code (and Codex, through buddy-run): the plan's windows
                JSONObject info = ev.optJSONObject("rate_limit_info");
                if (info == null) break;
                // "rejected": the limit is reached and requests are refused (not overageStatus, which is about extra usage)
                if ("rejected".equals(info.optString("status"))) {
                    r.rejected = true;
                    r.rejectedReset = info.optLong("resetsAt", 0) * 1000;
                }
                JSONObject windows = info.optJSONObject("unifiedWindows");
                for (String w : new String[]{"five_hour", "seven_day"}) {
                    JSONObject o = windows == null ? null : windows.optJSONObject(w);
                    if (o == null) continue;
                    double u = o.optDouble("utilization", 0);
                    if ("rejected".equals(o.optString("status")) || (u > 1 ? u : u * 100) >= 100) {
                        r.rejected = true;
                        r.rejectedReset = Math.max(r.rejectedReset, o.optLong("resetsAt", 0) * 1000);
                    }
                }
                break;
            }
            case "result":
                if (ev.optBoolean("is_error") || !"success".equals(ev.optString("subtype", "success"))) {
                    error(r, ev.optString("result"));
                    if (ev.has("api_error_status")) error(r, "HTTP " + ev.optInt("api_error_status"));
                }
                break;
            case "buddy_error":
                error(r, ev.optString("text"));
                break;
            case "assistant": // Claude Code: an API error comes as a message of its own, marked with what it was
                if (ev.has("error")) {
                    JSONObject msg = ev.optJSONObject("message");
                    org.json.JSONArray content = msg == null ? null : msg.optJSONArray("content");
                    for (int i = 0; content != null && i < content.length(); i++) {
                        JSONObject c = content.optJSONObject(i);
                        if (c != null && "text".equals(c.optString("type"))) error(r, c.optString("text"));
                    }
                }
                break;
            default:
                break;
        }
    }

    private static void error(Run r, String text) {
        if (text == null || text.isEmpty() || r.errors.length() > 20_000) return;
        r.errors.append(text).append('\n');
    }

    /**
     * The chat's run is over (buddy_done, main thread), and no note of the user's is waiting to go: if it failed on
     * its plan's limit, stop, ask or go on with the next agent, as set.
     */
    static void runEnded(ChatHub hub, Sessions.Session ses) {
        Run r = runs.remove(ses.id);
        if (r == null || !"failed".equals(ses.outcome) || !r.from.equals(ses.backend)) return;
        Context c = hub.app;
        Limits.Result lim = Limits.classify(r.errors.toString(), r.rejected, r.rejectedReset, System.currentTimeMillis());
        if (lim.kind != Limits.Kind.PLAN) return;
        setLimited(c, r.from, lim.resetAt);
        boolean resetKnown = lim.resetAt > System.currentTimeMillis();
        String reset = resetKnown ? c.getString(R.string.fallback_reset_at, when(c, lim.resetAt))
                : lim.resetText.isEmpty() ? "" : c.getString(R.string.fallback_reset_text, lim.resetText);
        String mode = mode(c);
        String from = Account.nameOf(r.from);
        if (STOP.equals(mode)) {
            // (as before; only the reset, when Buddy read it as a time stamp the agent's own words don't show plainly)
            if (resetKnown) hub.note(ses, Bubble.Kind.NOTE, c.getString(R.string.fallback_stopped_reset, from, reset));
            return;
        }
        // one switch per message, and never for a sub-agent's, a team's or a rule's chat
        if (!r.eligible || r.switched || !ses.parent.isEmpty() || !ses.member.isEmpty() || ses.team != null) return;
        String to = next(c, r.from);
        if (to == null) {
            hub.note(ses, Bubble.Kind.NOTE, c.getString(R.string.fallback_none_left, from));
            return;
        }
        Offer o = new Offer(r.from, to, reset, ses.said, r);
        if (ASK.equals(mode)) {
            offers.put(ses.id, o);
            hub.changed();
        } else {
            // (after the run's end has done its part: its notification, the chat's state)
            new Handler(Looper.getMainLooper()).post(() -> go(hub, ses, o));
        }
    }

    /** The switch waiting for the user's word in this chat, or null (also once the chat has moved on). */
    static Offer offer(Sessions.Session ses) {
        Offer o = offers.get(ses.id);
        if (o == null) return null;
        if (ses.running || !o.from.equals(ses.backend) || ses.said != o.said) {
            offers.remove(ses.id);
            return null;
        }
        return o;
    }

    /** "Continue" on the card. */
    static void accept(ChatHub hub, Sessions.Session ses) {
        Offer o = offer(ses);
        offers.remove(ses.id);
        if (o != null) go(hub, ses, o);
        hub.changed();
    }

    /** "Not now" on the card: the chat stays with its agent, as it was. */
    static void dismiss(ChatHub hub, Sessions.Session ses) {
        offers.remove(ses.id);
        hub.changed();
    }

    /** The card's text: "Claude Code reached its limit (resets at 15:00). Continue with Codex?" */
    static String cardText(Context c, Offer o) {
        return o.reset.isEmpty() ? c.getString(R.string.fallback_card, Account.nameOf(o.from), Account.nameOf(o.to))
                : c.getString(R.string.fallback_card_reset, Account.nameOf(o.from), o.reset, Account.nameOf(o.to));
    }

    /** Hand the chat to o.to and send the stopped request again, with a line in the chat that says so. */
    private static void go(ChatHub hub, Sessions.Session ses, Offer o) {
        // (the chat moved on meanwhile: the user wrote, switched or deleted it)
        if (ses.running || !o.from.equals(ses.backend) || ses.said != o.said || !hub.sessions.all.contains(ses)) return;
        Context c = hub.app;
        String steps = steps(ses, o.run.at);
        hub.switchAgent(ses, o.to);
        if (!o.to.equals(ses.backend)) return;
        // the line this makes says it already: not "Switched to …, with your next message" as well
        String switched = c.getString(R.string.hub_agent_switched, Account.nameOf(o.to));
        Sessions.Msg last = ses.messages.isEmpty() ? null : ses.messages.get(ses.messages.size() - 1);
        if (last != null && last.kind == Bubble.Kind.NOTE && switched.equals(last.text)) {
            ses.messages.remove(ses.messages.size() - 1);
            hub.sessions.save(ses);
        }
        String line = c.getString(R.string.fallback_line, Account.nameOf(o.from), Account.nameOf(o.to));
        resending = o.run;
        try {
            ses.carryScheduled = o.run.scheduled; // (a scheduled run's end is told as one's)
            hub.carryOn(ses, line, o.run.files, prompt(Account.nameOf(o.from), steps, o.run.request));
        } finally {
            resending = null;
        }
    }

    /** The stopped agent's steps for the request (the chat's step lines after its message), one a line, or "". */
    private static String steps(Sessions.Session ses, int at) {
        List<String> out = new ArrayList<>();
        for (int i = Math.max(0, at); i < ses.messages.size(); i++) {
            Sessions.Msg m = ses.messages.get(i);
            if (m.kind == Bubble.Kind.STEP && m.text != null && !m.text.trim().isEmpty()) {
                String t = m.text.trim().replace('\n', ' ');
                out.add("- " + (t.length() > 200 ? t.substring(0, 200) + "…" : t));
            }
        }
        if (out.size() > MAX_STEPS) {
            int left = out.size() - MAX_STEPS;
            out = new ArrayList<>(out.subList(left, out.size()));
            out.add(0, "- (" + left + " earlier steps left out)");
        }
        return android.text.TextUtils.join("\n", out);
    }

    /**
     * What the new agent gets after the conversation so far (see ChatHub.handover): that the other one stopped
     * partway, what it did, and not to do any of it again. The agent's text, so in English as Buddy's other prompts.
     */
    static String prompt(String from, String steps, String request) {
        return "[From Buddy, not the user: " + from + " reached its usage limit and stopped partway through the "
                + "user's last request, so Buddy handed this chat to you to finish it. "
                + (steps.isEmpty() ? "Buddy saw no steps of " + from + "'s for this request before it stopped, but it "
                + "may still have done something.\n\n"
                : "The steps " + from + " had already taken for this request, oldest first (whether each one "
                + "went through isn't known):\n" + steps + "\n\n")
                + "Before you act, check where things stand now (read the screen, open the file, look at what was "
                + "sent) and only do what is still left. Do not redo anything that may already have been sent, "
                + "posted, bought, booked, paid or deleted: if you can't tell whether such a step went through, ask "
                + "the user rather than do it again.]\n\nThe user's request, again:\n\n" + request;
    }

    /** A reset time in the phone's format: the time today, otherwise with the weekday. */
    private static String when(Context c, long t) {
        int flags = DateUtils.FORMAT_SHOW_TIME;
        if (!DateUtils.isToday(t)) flags |= DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY;
        return DateUtils.formatDateTime(c, t, flags);
    }
}
