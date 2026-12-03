package app.buddy.assistant;

/**
 * Checks Limits.classify on the texts the agents really show, with no Android and no test library:
 *   javac -d /tmp/lt app/src/main/java/app/buddy/assistant/Limits.java app/src/test/java/app/buddy/assistant/LimitsTest.java
 *   java -cp /tmp/lt app.buddy.assistant.LimitsTest
 */
public final class LimitsTest {
    private static int failed;
    private static final long NOW = 1_800_000_000_000L;

    public static void main(String[] args) {
        // the plan's limit, per agent
        plan("Claude Code", "You've hit your limit · resets 3pm (Europe/Berlin)");
        plan("Claude Code", "5-hour limit reached ∙ resets 11pm");
        plan("Claude Code", "Weekly limit reached ∙ resets Oct 9, 10am");
        plan("Claude Code", "You've reached your Opus weekly limit");
        plan("Claude Code", "Claude AI usage limit reached|1800003600");
        plan("Claude Code", "Your credit balance is too low to access the Anthropic API. Please go to Plans & Billing.");
        plan("Codex", "Codex: You've hit your usage limit. Upgrade to Pro (https://openai.com/chatgpt/pricing) or try again in 2 days 3 hours 4 minutes.");
        plan("Codex", "Codex: {\"type\":\"error\",\"status\":429,\"error\":{\"type\":\"usage_limit_reached\",\"message\":\"The usage limit has been reached\",\"resets_in_seconds\":3600}}");
        plan("Antigravity", "Antigravity: You have exhausted your capacity on this model. Your quota will reset after 2h31m10s.");
        plan("Copilot", "Copilot: Execution failed: You have exceeded your monthly quota for premium requests.");
        plan("Copilot", "Copilot: Sorry, you've exceeded your Copilot premium request allowance.");
        plan("Grok", "Grok: Your team has either used all available credits or reached its monthly spending limit.");
        plan("Pi", "Pi: 429: {\"error\":{\"message\":\"You exceeded your current quota, please check your plan and billing details.\",\"type\":\"insufficient_quota\"}}");
        plan("OpenCode", "OpenCode: Rate limit exceeded: free-models-per-day. Add 10 credits to unlock 1000 free model requests per day");
        // passing limits: the agent retries, no switch
        busy("Pi: 429: {\"message\":\"Rate limit reached for gpt-4o in organization org-x on tokens per min (TPM): Limit 30000. Please try again in 1.2s.\"}");
        busy("Codex: exceeded retry limit, last status: 429 Too Many Requests");
        busy("Pi: 529: {\"message\":\"Overloaded\",\"type\":\"overloaded_error\"}");
        busy("OpenCode free models turned this request down (they sometimes do when busy). Try again in a moment, or pick another model.");
        busy("Antigravity: RESOURCE_EXHAUSTED: Quota exceeded for quota metric 'Generate Content API requests per minute'");
        busy("Copilot: Sorry, you have been rate-limited. Please wait a moment before trying again.");
        busy("OpenCode: Rate limit exceeded: free-models-per-min.");
        // other errors (the fixtures' texts): nothing to do with limits
        none("There's an issue with the selected model (no-such-model-xyz). It may not exist or you may not have access to it.");
        none("Codex: {\"type\":\"error\",\"status\":400,\"error\":{\"type\":\"invalid_request_error\",\"message\":\"The 'no-such-model-xyz' model is not supported when using Codex with a ChatGPT account.\",\"code\":\"model_not_found\"}}");
        none("Copilot: Execution failed: Model \"no-such-model-xyz\" is not available.");
        none("Grok: Couldn't set model 'no-such-model-xyz': Invalid params: \"unknown model id\".");
        none("OpenCode: Invalid model reference: no-such-model-xyz");
        none("Prompt is too long: you have reached your context limit");
        none("Claude Code failed: Invalid API key · Please run /login");
        none("");
        // the agent's own usage report said rejected: the plan's limit, with its reset
        Limits.Result r = Limits.classify("", true, NOW + 5000, NOW);
        check("rejected event", r.kind == Limits.Kind.PLAN && r.resetAt == NOW + 5000);
        // reset times
        check("epoch", Limits.classify("Claude AI usage limit reached|1800003600", false, 0, NOW).resetAt == 1_800_003_600_000L);
        check("in days", Limits.classify("You've hit your usage limit. Try again in 2 days 3 hours.", false, 0, NOW).resetAt
                == NOW + 2 * 86_400_000L + 3 * 3_600_000L);
        check("in h m s", Limits.classify("You have exhausted your capacity on this model. Your quota will reset after 2h31m10s.", false, 0, NOW).resetAt
                == NOW + 2 * 3_600_000L + 31 * 60_000L + 10_000L);
        check("in seconds", Limits.classify("usage_limit_reached \"resets_in_seconds\":3600", false, 0, NOW).resetAt == NOW + 3_600_000L);
        Limits.Result t = Limits.classify("You've hit your limit · resets 3pm (Europe/Berlin)", false, 0, NOW);
        check("reset text", t.resetAt == 0 && "3pm (Europe/Berlin)".equals(t.resetText));
        System.out.println(failed == 0 ? "all passed" : failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void plan(String agent, String text) {
        check(agent + ": " + text, Limits.classify(text, false, 0, NOW).kind == Limits.Kind.PLAN);
    }

    private static void busy(String text) {
        check("busy: " + text, Limits.classify(text, false, 0, NOW).kind == Limits.Kind.BUSY);
    }

    private static void none(String text) {
        check("none: " + text, Limits.classify(text, false, 0, NOW).kind == Limits.Kind.NONE);
    }

    private static void check(String what, boolean ok) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }
}
