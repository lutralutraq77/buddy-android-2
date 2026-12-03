package app.buddy.assistant;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a failed turn ended because the agent's plan ran out (its 5-hour, weekly or monthly limit, a quota, the
 * credits) rather than for any other reason (issue #32: then another agent can carry the chat on). Plain Java, no
 * Android, so it can be tested on its own (see app/src/test/java/…/LimitsTest.java, run with plain javac and java).
 *
 * Conservative on purpose: handing a chat to another agent that didn't need it is worse than not doing it. A plain
 * "429 Too Many Requests" or a per-minute rate limit passes in a moment (the agents retry those themselves) and
 * counts as BUSY, not as the plan's limit; so does anything that only says "rate limit".
 */
final class Limits {
    enum Kind { NONE, BUSY, PLAN }

    static final class Result {
        final Kind kind;
        /** When the limit resets (epoch ms), 0 when not known. */
        final long resetAt;
        /** The reset as the agent wrote it ("3pm (Europe/Berlin)"), "" when not given; shown when resetAt is 0. */
        final String resetText;

        Result(Kind kind, long resetAt, String resetText) {
            this.kind = kind;
            this.resetAt = resetAt;
            this.resetText = resetText == null ? "" : resetText;
        }
    }

    private Limits() {
    }

    private static Pattern p(String re) {
        return Pattern.compile(re, Pattern.CASE_INSENSITIVE);
    }

    /**
     * What a limit of the plan itself says, per agent (each as Buddy shows it, after buddy-run's "<Agent>: " prefix):
     * Claude Code: "You've hit your limit · resets 3pm", "5-hour limit reached ∙ resets …", "Weekly limit reached",
     *   older "Claude AI usage limit reached|<epoch>"; API keys: "Your credit balance is too low".
     * Codex: "You've hit your usage limit. … try again in 2 days 3 hours", error code usage_limit_reached.
     * Antigravity: "You have exhausted your capacity on this model. Your quota will reset after 2h31m".
     * Copilot: premium requests used up ("exceeded your … premium request allowance", "monthly limit").
     * Grok (xAI): "used all available credits or reached its monthly spending limit".
     * OpenAI-compatible services (Pi, OpenCode): insufficient_quota, "You exceeded your current quota", a
     *   per-day limit ("free-models-per-day").
     */
    private static final Pattern[] PLAN = {
            p("\\busage[ _]limit[ _](reached|has been reached|exceeded)"),
            p("\\b(hit|reached) your (\\w+[ -])?(\\w+ )?(usage |plan )?limit\\b"),
            p("\\b(5-hour|five-hour|session|daily|weekly|monthly|opus|sonnet)( usage)? limit (reached|hit|exceeded)"),
            p("\\busage_limit_reached\\b"),
            p("\\binsufficient_quota\\b"),
            p("exceeded your (current |monthly |daily |weekly )?quota"),
            p("exhausted your (capacity|quota)"),
            p("\\bquota will reset\\b"),
            p("\\b(daily|weekly|monthly) quota\\b.*\\b(reached|exceeded|exhausted|used)"),
            p("\\bpremium requests?\\b.*\\b(exceeded|monthly limit|allowance|quota|run out|used all|no more)"),
            p("\\b(exceeded|used up|run out of|reached) (your |the )?(\\w+ )?premium request"),
            p("\\bcredit balance is too low\\b"),
            p("\\bused all (available |your )?credits\\b"),
            p("\\b(monthly )?spending limit\\b"),
            p("\\bper[ -]day\\b.*\\b(limit|quota)|\\b(limit|quota)\\b.*\\bper[ -]day\\b"),
    };

    /** A limit that passes in seconds or a minute: not the plan's, whatever else the text says. */
    private static final Pattern SHORT = p("\\bper[ -](minute|min|second|sec)\\b|\\b(rpm|tpm|rps)\\b|per-min\\b"
            + "|tokens per min|requests per min|try again in [0-9.]+ ?(ms|s|sec|secs|seconds?)\\b");

    /** The context or a reply's length, not the plan: "limit" in these says nothing about usage. */
    private static final Pattern NOT_USAGE = p("\\bcontext (window|limit|length)|prompt is too long|\\btoken limit"
            + "|max(imum)?[ _]?(output[ _])?tokens|output limit|length limit");

    /** Busy or rate limited, without a word on the plan: the agents retry these, so no switch. */
    private static final Pattern BUSY = p("\\b429\\b|too many requests|rate[ _-]?limit|overloaded|\\b529\\b"
            + "|resource_exhausted|no capacity|free models turned this request down");

    /**
     * Classify the error texts of a failed turn (all of what it said as errors, joined). rejected: the agent's own
     * usage report said the plan's limit was reached (Claude Code's rate_limit_event with status "rejected", or a
     * window at 100%), with rejectedReset its reset in epoch ms (0 = not known). now: epoch ms, for "try again in".
     */
    static Result classify(String errors, boolean rejected, long rejectedReset, long now) {
        String t = errors == null ? "" : errors;
        boolean plan = rejected;
        if (!plan && !SHORT.matcher(t).find() && !NOT_USAGE.matcher(t).find()) {
            for (Pattern x : PLAN) {
                if (x.matcher(t).find()) {
                    plan = true;
                    break;
                }
            }
        }
        if (plan) {
            long at = rejected && rejectedReset > 0 ? rejectedReset : resetAt(t, now);
            return new Result(Kind.PLAN, at, at > 0 ? "" : resetText(t));
        }
        return new Result(BUSY.matcher(t).find() ? Kind.BUSY : Kind.NONE, 0, "");
    }

    private static final Pattern EPOCH = p("(?:\\|\\s*|\"?resets?_at\"?\\s*[:=]\\s*\"?)(1[6-9][0-9]{8})(?:[0-9]{3})?\\b");
    private static final Pattern IN_SECONDS = p("\"?resets?_in_seconds\"?\\s*[:=]\\s*([0-9]+)");
    private static final Pattern AFTER = p("(?:try again in|reset(?:s)? (?:after|in))\\s+((?:[0-9]+\\s*(?:days?|d|hours?|hrs?|h"
            + "|minutes?|mins?|m|seconds?|secs?|s)[\\s,]*(?:and\\s+)?)+)");
    // (no \b after the unit: Antigravity writes "2h31m10s")
    private static final Pattern PART = p("([0-9]+)\\s*(days?|d|hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)");
    private static final Pattern RESETS = p("\\b(?:resets at|reset at|resets|try again at|available again at)\\s+([^.\\n|·∙]{1,40})");

    /** The reset time the text gives as a time stamp or a wait ("try again in 2 days 3 hours"), else 0. */
    static long resetAt(String t, long now) {
        Matcher m = EPOCH.matcher(t);
        if (m.find()) return Long.parseLong(m.group(1)) * 1000;
        m = IN_SECONDS.matcher(t);
        if (m.find()) return now + Long.parseLong(m.group(1)) * 1000;
        m = AFTER.matcher(t);
        if (m.find()) {
            long ms = 0;
            Matcher part = PART.matcher(m.group(1));
            while (part.find()) {
                long n = Long.parseLong(part.group(1));
                char u = part.group(2).toLowerCase(Locale.ROOT).charAt(0);
                ms += n * (u == 'd' ? 86_400_000L : u == 'h' ? 3_600_000L : u == 'm' ? 60_000L : 1000L);
            }
            if (ms > 0) return now + ms;
        }
        return 0;
    }

    /** "3pm (Europe/Berlin)" from "… resets 3pm (Europe/Berlin)", or "". */
    static String resetText(String t) {
        Matcher m = RESETS.matcher(t);
        return m.find() ? m.group(1).trim() : "";
    }
}
