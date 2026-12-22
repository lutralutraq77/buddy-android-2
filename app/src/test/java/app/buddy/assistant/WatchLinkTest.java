package app.buddy.assistant;

/**
 * Checks the lines WatchLink writes to the watch, with no Android and no test library:
 *   javac -d /tmp/wt app/src/main/java/app/buddy/assistant/WatchLink.java app/src/test/java/app/buddy/assistant/WatchLinkTest.java
 *   java -cp /tmp/wt app.buddy.assistant.WatchLinkTest
 */
public final class WatchLinkTest {
    private static int failed;

    public static void main(String[] args) {
        plain("It\u2019s \u201cfine\u201d \u2014 really\u2026", "It's \"fine\" - really...");
        plain("caf\u00e9, Gda\u0144sk, 5\u00a0\u20ac", "caf\u00e9, Gdansk, 5 EUR");
        plain("  a \n\n\n\n b\r\n", "a\n\nb");
        plain("\u732b\ud83d\ude00\ufe0f!", "?!");
        plain("a\u0007b\u0010c", "abc");
        String cut = WatchLink.plain(new String(new char[5000]).replace("\0", "x"));
        check("cut", cut.length() == 1200 && cut.endsWith("x..."));
        same("message", WatchLink.message("7", "answer", "\"a\\b\"\n\u00e9"),
                "\u0010GB({t:\"buddy\",id:\"7\",state:\"answer\",text:\"\\\"a\\\\b\\\"\\n\\xe9\"})\n");
        // nothing from an answer or an id can end the string and run on the watch
        same("quote", WatchLink.message("\");load();(\"", "work", ""),
                "\u0010GB({t:\"buddy\",id:\"\\\");load();(\\\"\",state:\"work\",text:\"\"})\n");
        String connect = WatchLink.connect("k", "A", "p", "p.C");
        check("one line", connect.indexOf('\n') == connect.length() - 1);
        check("versions", WatchLink.canAsk("0.03") && WatchLink.canAsk("0.10") && WatchLink.canAsk("1.0")
                && !WatchLink.canAsk("0.02") && !WatchLink.canAsk("") && !WatchLink.canAsk("x"));
        System.out.println(failed == 0 ? "all passed" : failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void plain(String in, String want) {
        same("plain", WatchLink.plain(in), want);
    }

    private static void same(String what, String got, String want) {
        check(what + ": " + got, want.equals(got));
    }

    private static void check(String what, boolean ok) {
        if (ok) return;
        failed++;
        System.out.println("FAILED " + what);
    }
}
