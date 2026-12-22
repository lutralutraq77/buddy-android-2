package app.buddy.assistant;

import java.text.Normalizer;

/**
 * What Buddy writes to a Bangle.js watch, as the lines of JavaScript that Bangle.js Gadgetbridge passes on to it. No
 * Android in here, so WatchLinkTest can check it on a computer.
 */
final class WatchLink {
    /** The first version of the watch's Ask AI app that can ask Buddy. */
    static final String FIRST_VERSION = "0.03";
    /** An answer longer than this is cut: it's read on a screen of 176 pixels, a few words a line. */
    private static final int MAX_TEXT = 1200;

    private WatchLink() {
    }

    /** A message for the watch's apps, as Gadgetbridge sends its own (0x10: the watch doesn't echo the line). */
    static String message(String id, String state, String text) {
        return "\u0010GB({t:\"buddy\",id:" + literal(id) + ",state:" + literal(state) + ",text:" + literal(plain(text)) + "})\n";
    }

    /**
     * Stores the key in the watch's Ask AI settings, next to what is there, and has the watch say hello with it: an
     * answer shows that both directions work, and which version of Ask AI the watch has ("" for none).
     */
    static String connect(String key, String action, String pkg, String cls) {
        return "\u0010(s=>{let j=s.readJSON(\"askai.json\",1)||{};j.buddy=" + literal(key) + ";s.writeJSON(\"askai.json\",j);"
                + "Bluetooth.println(\"\");Bluetooth.println(JSON.stringify({t:\"intent\",action:" + literal(action)
                + ",package:" + literal(pkg) + ",class:" + literal(cls) + ",flags:[\"FLAG_RECEIVER_FOREGROUND\"],extra:{key:"
                + literal(key) + ",type:\"hello\",app:\"\"+((s.readJSON(\"askai.info\",1)||{}).version||\"\")}}))})(require(\"Storage\"))\n";
    }

    /** Takes the key out of the watch's Ask AI settings again. */
    static String disconnect() {
        return "\u0010(s=>{let j=s.readJSON(\"askai.json\",1);if(j&&j.buddy){delete j.buddy;s.writeJSON(\"askai.json\",j);}})(require(\"Storage\"))\n";
    }

    /** Is this version of Ask AI ("0.03", "" for none) one that can ask Buddy? */
    static boolean canAsk(String version) {
        String[] have = version.split("\\."), need = FIRST_VERSION.split("\\.");
        for (int i = 0; i < need.length; i++) {
            int h;
            try {
                h = i < have.length ? Integer.parseInt(have[i]) : 0;
            } catch (NumberFormatException e) {
                return false;
            }
            if (h != Integer.parseInt(need[i])) return h > Integer.parseInt(need[i]);
        }
        return true;
    }

    /**
     * The text in letters the watch's fonts have (up to 255), at most MAX_TEXT of them. The watch also handles a string
     * without any others better: it stores the rest as UTF-8.
     */
    static String plain(String text) {
        StringBuilder b = new StringBuilder();
        String t = text.replace("\r", "").trim();
        for (int i = 0; i < t.length(); ) {
            int c = t.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\n' || c >= 32 && c < 127 || c > 160 && c < 256 && c != 173) b.append((char) c);
            else b.append(other(c));
        }
        String out = b.toString().replaceAll(" +", " ").replaceAll(" ?\n ?", "\n").replaceAll("\n{3,}", "\n\n");
        return out.length() <= MAX_TEXT ? out : out.substring(0, MAX_TEXT - 3) + "...";
    }

    private static String other(int c) {
        switch (c) {
            case '\t': case 0xA0: case 0x2009: case 0x202F: return " ";
            case 0x2018: case 0x2019: return "'";
            case 0x201C: case 0x201D: case 0x201E: return "\"";
            case 0x2010: case 0x2011: case 0x2012: case 0x2013: case 0x2014: case 0x2212: return "-";
            case 0x2022: return "*";
            case 0x2026: return "...";
            case 0x2192: return "->";
            case 0x20AC: return "EUR";
            case 0xFE0F: case 0x200B: case 0x200D: case 0xAD: return ""; // (parts of an emoji, and invisible)
            default:
        }
        if (c < 160 || Character.getType(c) == Character.OTHER_SYMBOL) return ""; // (control characters and emoji)
        // a letter with an accent the fonts don't have: without it
        String base = Normalizer.normalize(new String(Character.toChars(c)), Normalizer.Form.NFKD).replaceAll("\\p{M}", "");
        for (int i = 0; i < base.length(); i++) if (base.charAt(i) > 126 || base.charAt(i) < 32) return "?";
        return base; // (a combining accent on its own: nothing)
    }

    /** A JavaScript string. Gadgetbridge writes the line as ISO 8859-1, and the watch acts on control characters. */
    private static String literal(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c >= 32 && c < 127) b.append(c);
            else b.append(String.format("\\x%02x", c & 255));
        }
        return b.append('"').toString();
    }
}
