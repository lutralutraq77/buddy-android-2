package app.buddy.assistant;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LaTeX maths in a reply (issue #110) as Unicode text: α, ∑, √(x + 1), x², ℝ… and runs of it to style (italic
 * variables, raised and lowered scripts that have no Unicode character). Text, not a WebView: it shows in the bubble
 * too, and stays light. No Android here, so it can be tried on a plain JVM (app/src/test/java/…/MathTextTest.java).
 * It never throws: what it doesn't know stays readable (the backslash gone, the braces' content kept).
 */
final class MathText {
    private MathText() {
    }

    /**
     * Kinds of runs (see Result.runs). A FRAC run is {FRAC, start, end, numStart, numEnd, denStart, denEnd}: a
     * fraction written as (a)/(b) that a formula on lines of its own shows stacked (Ui.FractionSpan).
     */
    static final int ITALIC = 1, BOLD = 2, SUP = 3, SUB = 4, FRAC = 5;

    /** A run moved by off: every index it holds (a FRAC run's parts too). */
    static int[] shifted(int[] r, int off) {
        int[] n = r.clone();
        for (int k = 1; k < n.length; k++) n[k] += off;
        return n;
    }

    /** Maths as text, and its runs to style: {kind, start, end}, ends exclusive. */
    static final class Result {
        final String text;
        final List<int[]> runs;

        Result(String text, List<int[]> runs) {
            this.text = text;
            this.runs = runs;
        }

        /** As plain text: a raised run as ^(…) and a lowered one as _(…) (^x for one character). */
        String plain() {
            StringBuilder b = new StringBuilder();
            int n = text.length();
            for (int i = 0; i <= n; i++) {
                // closings first (the innermost first), then openings (the outermost first)
                List<int[]> ends = new ArrayList<>(), starts = new ArrayList<>();
                for (int[] r : runs) {
                    if (r[0] != SUP && r[0] != SUB) continue;
                    if (r[2] == i) ends.add(r);
                    if (r[1] == i) starts.add(r);
                }
                ends.sort((x, y) -> y[1] - x[1]);
                for (int[] r : ends) if (!single(r)) b.append(')');
                starts.sort((x, y) -> y[2] - x[2]);
                for (int[] r : starts) b.append(r[0] == SUP ? '^' : '_').append(single(r) ? "" : "(");
                if (i < n) b.append(text.charAt(i));
            }
            return b.toString();
        }

        private boolean single(int[] r) {
            return text.codePointCount(r[1], r[2]) == 1;
        }
    }

    /** LaTeX (without its $ … $) as text with its runs; malformed input comes out as readable as it can. */
    static Result convert(String latex) {
        if (latex == null) latex = "";
        try {
            Conv c = new Conv(latex, 0, false, false);
            c.parse();
            Out o = c.o;
            o.trimEnd();
            int lead = 0;
            while (lead < o.b.length() && o.b.charAt(lead) == ' ') lead++;
            return o.result(lead);
        } catch (RuntimeException | StackOverflowError e) { // (never: a reply must always show)
            return new Result(latex.replaceAll("\\\\([A-Za-z]+)", "$1").replaceAll("[{}]", "").trim(), new ArrayList<>());
        }
    }

    /** The plain text of convert (copying, previews, the tests). */
    static String plain(String latex) {
        return convert(latex).plain();
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Finding maths in a reply

    /**
     * Maths within a line, three groups: $$…$$, $…$ and \(…\). A $…$ only where it can't be a price or a shell
     * variable: the opening $ not after a letter or digit nor followed by a space, the closing one not after a space
     * nor followed by a letter or digit, both on one line, and "$5 and 10$"-like text (a number then nothing
     * mathematical) isn't maths. ($HOME/$USER: followed by a letter.) Ui puts it after `code` in its pattern, so
     * nothing in code is ever maths.
     */
    static final String INLINE_MATH = "\\$\\$(?![\\s$])([^$\\n]+?)\\$\\$"
            + "|(?<![\\\\$\\w])\\$(?![\\s$])(?!\\d[^$\\n\\\\^_={}+*/<>()\\-]*\\$)([^$\\n]*?[^\\s$\\\\])\\$(?![\\w$])"
            + "|\\\\\\((.+?)\\\\\\)";

    private static final Pattern FIND = Pattern.compile("`[^`\\n]+`|" + INLINE_MATH);

    /** A line with its maths converted to plain text, code spans left as they are (as Ui does, for the tests). */
    static String plainInline(String line) {
        Matcher m = FIND.matcher(line);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            b.append(line, last, m.start());
            String tex = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            b.append(tex == null ? m.group() : plain(tex).replace('\n', ' '));
            last = m.end();
        }
        return b.append(line.substring(last)).toString();
    }

    /** A formula on lines of its own: the last of its lines and its LaTeX. */
    static final class Block {
        final int end;
        final String latex;

        Block(int end, String latex) {
            this.end = end;
            this.latex = latex;
        }
    }

    private static final Pattern BEGIN = Pattern.compile("\\\\begin\\{(equation|align|gather|multline|eqnarray|"
            + "displaymath|math)(\\*?)\\}.*");

    /**
     * The formula that starts at line i, if one does: $$…$$ or \[…\] on lines of their own (one line or several),
     * or a bare \begin{equation|align|…} … \end{…}. Null when there's none or it is never closed (then it is text).
     * Not called inside code blocks.
     */
    static Block display(String[] lines, int i) {
        String t = lines[i].trim();
        String open, close;
        Matcher bm = BEGIN.matcher(t);
        if (t.startsWith("$$")) {
            open = "$$";
            close = "$$";
        } else if (t.startsWith("\\[")) {
            open = "\\[";
            close = "\\]";
        } else if (bm.matches()) {
            open = "";
            close = "\\end{" + bm.group(1) + bm.group(2) + "}";
        } else {
            return null;
        }
        String first = t.substring(open.length());
        int at = first.indexOf(close);
        if (at >= 0) { // closed on the same line: a block only when nothing follows it
            String in = first.substring(0, at).trim();
            if (!first.substring(at + close.length()).trim().isEmpty() || (open.isEmpty() ? t : in).isEmpty()) return null;
            return new Block(i, open.isEmpty() ? t : in);
        }
        StringBuilder b = new StringBuilder(open.isEmpty() ? t : first.trim());
        for (int j = i + 1; j < lines.length && j <= i + 80; j++) {
            String l = lines[j].trim();
            if (l.isEmpty() || l.startsWith("```")) return null; // (LaTeX has no blank line in a formula)
            if (l.endsWith(close)) {
                String last = open.isEmpty() ? l : l.substring(0, l.length() - close.length()).trim();
                if (!open.isEmpty() && last.contains(close)) return null;
                if (!last.isEmpty()) b.append(b.length() > 0 ? "\n" : "").append(last);
                String tex = b.toString().trim();
                return tex.isEmpty() ? null : new Block(j, tex);
            }
            if (l.contains(close)) return null;
            b.append(b.length() > 0 ? "\n" : "").append(l);
        }
        return null;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The conversion

    /** Text being built, with its runs. */
    private static final class Out {
        final StringBuilder b = new StringBuilder();
        final List<int[]> runs = new ArrayList<>();

        void run(int kind, int from) {
            if (b.length() > from) runs.add(new int[]{kind, from, b.length()});
        }

        void append(Out o) {
            int off = b.length();
            b.append(o.b);
            for (int[] r : o.runs) runs.add(shifted(r, off));
        }

        boolean onlyItalic() {
            for (int[] r : runs) if (r[0] != ITALIC) return false;
            return true;
        }

        /** Trailing spaces off (runs end where the text does). */
        void trimEnd() {
            int n = b.length();
            while (n > 0 && b.charAt(n - 1) == ' ') n--;
            b.setLength(n);
            clamp();
        }

        void clamp() {
            int n = b.length();
            for (int i = runs.size() - 1; i >= 0; i--) {
                int[] r = runs.get(i);
                if (r[0] == FRAC && r[2] > n) { // a fraction cut short can't be stacked
                    runs.remove(i);
                    continue;
                }
                r[1] = Math.min(r[1], n);
                r[2] = Math.min(r[2], n);
                if (r[2] <= r[1]) runs.remove(i);
            }
        }

        char last() {
            for (int i = b.length() - 1; i >= 0; i--) if (b.charAt(i) != ' ') return b.charAt(i);
            return 0;
        }

        /** The text and runs from lead on; italic runs next to each other merged. */
        Result result(int lead) {
            String t = b.substring(lead);
            List<int[]> rs = new ArrayList<>();
            runs.sort((x, y) -> x[1] != y[1] ? x[1] - y[1] : y[2] - x[2]);
            for (int[] r : runs) {
                int s = Math.max(0, r[1] - lead), e = Math.max(0, r[2] - lead);
                if (e <= s) continue;
                if (r[0] == FRAC) {
                    if (r[1] >= lead) rs.add(shifted(r, -lead));
                    continue;
                }
                int[] prev = rs.isEmpty() ? null : rs.get(rs.size() - 1);
                if (prev != null && r[0] == ITALIC && prev[0] == ITALIC && prev[2] == s) prev[2] = e;
                else rs.add(new int[]{r[0], s, e});
            }
            return new Result(t, rs);
        }
    }

    private static final Map<String, String> SYM = new HashMap<>(), BIN = new HashMap<>(), REL = new HashMap<>(),
            BIG = new HashMap<>();
    private static final java.util.Set<String> FUNCS = new java.util.HashSet<>();

    private static void put(Map<String, String> m, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
    }

    static {
        put(SYM, "alpha", "α", "beta", "β", "gamma", "γ", "delta", "δ", "epsilon", "ϵ", "varepsilon", "ε", "zeta", "ζ",
                "eta", "η", "theta", "θ", "vartheta", "ϑ", "iota", "ι", "kappa", "κ", "varkappa", "ϰ", "lambda", "λ",
                "mu", "μ", "nu", "ν", "xi", "ξ", "omicron", "ο", "pi", "π", "varpi", "ϖ", "rho", "ρ", "varrho", "ϱ",
                "sigma", "σ", "varsigma", "ς", "tau", "τ", "upsilon", "υ", "phi", "ϕ", "varphi", "φ", "chi", "χ",
                "psi", "ψ", "omega", "ω", "Gamma", "Γ", "Delta", "Δ", "Theta", "Θ", "Lambda", "Λ", "Xi", "Ξ", "Pi", "Π",
                "Sigma", "Σ", "Upsilon", "Υ", "Phi", "Φ", "Psi", "Ψ", "Omega", "Ω", "varGamma", "Γ", "varDelta", "Δ",
                "varTheta", "Θ", "varLambda", "Λ", "varPi", "Π", "varSigma", "Σ", "varPhi", "Φ", "varPsi", "Ψ",
                "varOmega", "Ω", "digamma", "ϝ");
        put(SYM, "infty", "∞", "partial", "∂", "nabla", "∇", "forall", "∀", "exists", "∃", "nexists", "∄",
                "emptyset", "∅", "varnothing", "∅", "ldots", "…", "dots", "…", "dotsc", "…", "dotsb", "⋯", "cdots", "⋯",
                "vdots", "⋮", "ddots", "⋱", "prime", "′", "angle", "∠", "triangle", "△", "therefore", "∴",
                "because", "∵", "hbar", "ℏ", "hslash", "ℏ", "ell", "ℓ", "Re", "ℜ", "Im", "ℑ", "aleph", "ℵ", "beth", "ℶ",
                "wp", "℘", "top", "⊤", "bot", "⊥", "degree", "°", "langle", "⟨", "rangle", "⟩", "lvert", "|",
                "rvert", "|", "vert", "|", "lVert", "‖", "rVert", "‖", "Vert", "‖", "lfloor", "⌊", "rfloor", "⌋",
                "lceil", "⌈", "rceil", "⌉", "backslash", "\\", "surd", "√", "checkmark", "✓", "dagger", "†",
                "ddagger", "‡", "S", "§", "P", "¶", "copyright", "©", "pounds", "£", "euro", "€", "yen", "¥",
                "square", "□", "Box", "□", "blacksquare", "■", "diamond", "⋄", "Diamond", "◇", "lozenge", "◊",
                "neg", "¬", "lnot", "¬", "flat", "♭", "sharp", "♯", "natural", "♮", "clubsuit", "♣",
                "diamondsuit", "♢", "heartsuit", "♡", "spadesuit", "♠", "imath", "ı", "jmath", "ȷ", "complement", "∁",
                "mho", "℧", "eth", "ð", "infin", "∞", "lbrace", "{", "rbrace", "}", "lbrack", "[", "rbrack", "]",
                "{", "{", "}", "}", "%", "%", "$", "$", "&", "&", "_", "_", "#", "#", "|", "‖", "textbackslash", "\\",
                "colon", ":", "sphericalangle", "∢", "measuredangle", "∡", "Finv", "Ⅎ", "Game", "⅁");
        put(BIN, "times", "×", "cdot", "·", "pm", "±", "mp", "∓", "div", "÷", "ast", "∗", "star", "⋆", "circ", "∘",
                "bullet", "∙", "oplus", "⊕", "otimes", "⊗", "ominus", "⊖", "odot", "⊙", "oslash", "⊘", "cup", "∪",
                "cap", "∩", "setminus", "∖", "smallsetminus", "∖", "wedge", "∧", "land", "∧", "vee", "∨", "lor", "∨",
                "sqcup", "⊔", "sqcap", "⊓", "uplus", "⊎", "amalg", "⨿", "wr", "≀", "dotplus", "∔", "ltimes", "⋉",
                "rtimes", "⋊", "boxplus", "⊞", "boxtimes", "⊠", "cdotp", "·", "centerdot", "·", "intercal", "⊺");
        put(REL, "le", "≤", "leq", "≤", "ge", "≥", "geq", "≥", "ne", "≠", "neq", "≠", "approx", "≈", "equiv", "≡",
                "sim", "∼", "simeq", "≃", "cong", "≅", "propto", "∝", "in", "∈", "notin", "∉", "ni", "∋",
                "subset", "⊂", "subseteq", "⊆", "supset", "⊃", "supseteq", "⊇", "subsetneq", "⊊", "supsetneq", "⊋",
                "nsubseteq", "⊈", "to", "→", "rightarrow", "→", "leftarrow", "←", "gets", "←", "leftrightarrow", "↔",
                "Rightarrow", "⇒", "Leftarrow", "⇐", "Leftrightarrow", "⇔", "implies", "⟹", "impliedby", "⟸",
                "iff", "⟺", "mapsto", "↦", "longrightarrow", "⟶", "longleftarrow", "⟵", "longleftrightarrow", "⟷",
                "Longrightarrow", "⟹", "Longleftarrow", "⟸", "Longleftrightarrow", "⟺", "longmapsto", "⟼",
                "ll", "≪", "gg", "≫", "prec", "≺", "succ", "≻", "preceq", "⪯", "succeq", "⪰", "perp", "⊥",
                "parallel", "∥", "nparallel", "∦", "mid", "∣", "nmid", "∤", "vdash", "⊢", "dashv", "⊣", "models", "⊨",
                "leqslant", "⩽", "geqslant", "⩾", "doteq", "≐", "triangleq", "≜", "coloneqq", "≔", "eqqcolon", "≕",
                "uparrow", "↑", "downarrow", "↓", "Uparrow", "⇑", "Downarrow", "⇓", "updownarrow", "↕",
                "hookrightarrow", "↪", "hookleftarrow", "↩", "rightharpoonup", "⇀", "leftharpoonup", "↼",
                "rightleftharpoons", "⇌", "leftrightarrows", "⇆", "rightrightarrows", "⇉", "twoheadrightarrow", "↠",
                "nearrow", "↗", "searrow", "↘", "nwarrow", "↖", "swarrow", "↙", "lneq", "≨", "gneq", "≩", "nleq", "≰",
                "ngeq", "≱", "nless", "≮", "ngtr", "≯", "asymp", "≍", "bowtie", "⋈", "lesssim", "≲", "gtrsim", "≳",
                "approxeq", "≊", "sqsubseteq", "⊑", "sqsupseteq", "⊒", "nsim", "≁", "ncong", "≇", "equal", "=",
                "leadsto", "⇝", "vDash", "⊨", "Vdash", "⊩", "nvdash", "⊬", "owns", "∋", "lll", "⋘", "ggg", "⋙");
        put(BIG, "sum", "∑", "prod", "∏", "coprod", "∐", "int", "∫", "iint", "∬", "iiint", "∭", "oint", "∮",
                "oiint", "∯", "bigcup", "⋃", "bigcap", "⋂", "bigoplus", "⨁", "bigotimes", "⨂", "bigodot", "⨀",
                "bigvee", "⋁", "bigwedge", "⋀", "bigsqcup", "⨆", "biguplus", "⨄", "intop", "∫", "smallint", "∫");
        for (String f : ("sin cos tan cot sec csc arcsin arccos arctan arccot sinh cosh tanh coth sech csch arsinh "
                + "arcosh artanh log ln lg exp lim limsup liminf max min sup inf det dim ker deg gcd lcm arg Pr hom "
                + "sgn tr rank argmax argmin injlim projlim").split(" ")) FUNCS.add(f);
    }

    /** Characters with a raised or lowered form (others make a run: SuperscriptSpan or ^(…)). */
    private static final String SUP_FROM = "0123456789+-−=()niT", SUP_TO = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁻⁼⁽⁾ⁿⁱᵀ",
            SUB_FROM = "0123456789+-−=()aeoxijhklmnprstuv", SUB_TO = "₀₁₂₃₄₅₆₇₈₉₊₋₋₌₍₎ₐₑₒₓᵢⱼₕₖₗₘₙₚᵣₛₜᵤᵥ";

    /** s in raised (or lowered) characters, or null when one of them has none. */
    static String scriptChars(String s, boolean sup) {
        String from = sup ? SUP_FROM : SUB_FROM, to = sup ? SUP_TO : SUB_TO;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            int k = from.indexOf(s.charAt(i));
            if (k < 0) return null;
            b.append(to.charAt(k));
        }
        return b.length() == 0 ? null : b.toString();
    }

    private static boolean isScriptChar(char ch) {
        return SUP_TO.indexOf(ch) >= 0 || SUB_TO.indexOf(ch) >= 0 || (ch >= '̀' && ch <= 'ͯ')
                || (ch >= '⃐' && ch <= '⃿') || ch == '′' || ch == '″' || ch == '‴';
    }

    /** One thing in a fraction's place or under a root: x, 2, 3.14, α, x², not 2a or x + 1 (they get brackets). */
    private static boolean atom(String s) {
        if (s.matches("\\d+([.,]\\d+)?")) return true;
        int i = 0, n = s.length();
        if (n == 0) return false;
        i = Character.charCount(s.codePointAt(0));
        if (!Character.isLetterOrDigit(s.codePointAt(0)) && "∞∂∇…".indexOf(s.charAt(0)) < 0) return false;
        for (; i < n; i++) if (!isScriptChar(s.charAt(i))) return false;
        return true;
    }

    /** Text with nothing that would bind looser than "/" (no spaces, no operators). */
    private static boolean tight(String s) {
        if (s.isEmpty()) return false;
        int d = 0; // (inside brackets they don't count: n(n + 1)/2)
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[') d++;
            else if ((c == ')' || c == ']') && d > 0) d--;
            else if (d == 0 && " +−-=±∓×·÷<>≤≥/,\n".indexOf(c) >= 0) return false;
        }
        return d == 0;
    }

    /** Double-struck, script and Fraktur letters: those in the BMP, else from the maths block. */
    private static String font(String s, String kind) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            b.appendCodePoint(fontChar(c, kind));
        }
        return b.toString();
    }

    private static int fontChar(int c, String kind) {
        boolean up = c >= 'A' && c <= 'Z', low = c >= 'a' && c <= 'z', dig = c >= '0' && c <= '9';
        switch (kind) {
            case "bb": {
                int k = "CHNPQRZ".indexOf(c);
                if (up && k >= 0) return "ℂℍℕℙℚℝℤ".charAt(k);
                if (up) return 0x1D538 + c - 'A';
                if (low) return 0x1D552 + c - 'a';
                if (dig) return 0x1D7D8 + c - '0';
                return c;
            }
            case "cal": {
                int k = "BEFHILMRego".indexOf(c);
                if ((up || low) && k >= 0) return "ℬℰℱℋℐℒℳℛℯℊℴ".charAt(k);
                if (up) return 0x1D49C + c - 'A';
                if (low) return 0x1D4B6 + c - 'a';
                return c;
            }
            case "frak": {
                int k = "CHIRZ".indexOf(c);
                if (up && k >= 0) return "ℭℌℑℜℨ".charAt(k);
                if (up) return 0x1D504 + c - 'A';
                if (low) return 0x1D51E + c - 'a';
                return c;
            }
            default:
                return c;
        }
    }

    /** A parser over one piece of LaTeX, writing to o; a group or an argument is parsed by another (sub). */
    private static final class Conv {
        final String s;
        final int n, depth;
        final boolean compact; // in a script: no spaces around operators
        final boolean upright; // \mathrm, \text…: letters not in italic
        final Out o = new Out();
        int pos;
        boolean spaceNext; // after sin, ∑ᵢ, \text{…}: a space if a word follows
        boolean afterFrac; // after a/b: a space if a factor follows (a/b x: a/bx would read as a over bx)

        Conv(String s, int depth, boolean compact, boolean upright) {
            if (depth > 60) throw new IllegalStateException("too deep");
            this.s = s;
            this.n = s.length();
            this.depth = depth;
            this.compact = compact;
            this.upright = upright;
        }

        Out sub(String t) {
            return sub(t, compact, upright);
        }

        Out sub(String t, boolean compact, boolean upright) {
            Conv c = new Conv(t, depth + 1, compact, upright);
            c.parse();
            c.o.trimEnd();
            Out r = c.o;
            // (leading spaces off too, runs moved with the text)
            int lead = 0;
            while (lead < r.b.length() && r.b.charAt(lead) == ' ') lead++;
            if (lead == 0) return r;
            Result x = r.result(lead);
            Out t2 = new Out();
            t2.b.append(x.text);
            t2.runs.addAll(x.runs);
            return t2;
        }

        void parse() {
            while (pos < n) {
                char c = s.charAt(pos);
                if (spaceNext && !Character.isWhitespace(c)) {
                    spaceNext = false;
                    if (Character.isLetterOrDigit(c) || c == '{' || (c == '\\' && pos + 1 < n
                            && Character.isLetter(s.charAt(pos + 1)) && !s.startsWith("right", pos + 1)
                            && !s.startsWith("end", pos + 1) && !BIN.containsKey(peekName())
                            && !REL.containsKey(peekName()))) {
                        o.b.append(' ');
                    }
                }
                if (afterFrac && !Character.isWhitespace(c)) {
                    afterFrac = false;
                    if (factorNext() && o.b.charAt(o.b.length() - 1) != ' ') o.b.append(' ');
                }
                if (c == '\\') {
                    command();
                } else if (c == '{') {
                    o.append(sub(braced()));
                } else if (c == '}' || c == '$') {
                    pos++; // stray
                } else if (c == '^' || c == '_') {
                    pos++;
                    script(c == '^', arg());
                } else if (c == '&') {
                    pos++;
                    o.b.append("  ");
                } else if (Character.isWhitespace(c)) {
                    pos++; // TeX's maths has no spaces of its own
                } else if (c == '\'') {
                    int k = 0;
                    while (pos < n && s.charAt(pos) == '\'') {
                        pos++;
                        k++;
                    }
                    o.trimEnd();
                    o.b.append(k == 1 ? "′" : k == 2 ? "″" : k == 3 ? "‴" : "′′′′".substring(0, Math.min(k, 4)));
                } else if (c == '~') {
                    pos++;
                    o.b.append(' ');
                } else if (c == '-' || c == '+' || c == '*') {
                    pos++;
                    op(c == '-' ? "−" : c == '+' ? "+" : "∗", true);
                } else if (s.startsWith(":=", pos)) {
                    pos += 2;
                    op(":=", false);
                } else if (c == '=' || c == '<' || c == '>') {
                    pos++;
                    op(String.valueOf(c), false);
                } else if (c == ',' || c == ';' || (c == ':' && !s.startsWith(":=", pos))) {
                    pos++;
                    o.trimEnd();
                    o.b.append(c);
                    // f(x, y) as TeX shows it; not 1,000
                    if (!compact && pos < n && !Character.isDigit(s.charAt(pos))) o.b.append(' ');
                } else {
                    int cp = s.codePointAt(pos);
                    pos += Character.charCount(cp);
                    int from = o.b.length();
                    o.b.appendCodePoint(cp);
                    if (!upright && ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z'))) o.run(ITALIC, from);
                }
            }
        }

        /** Commands that aren't a factor of what's before them: closing brackets, spaces and layout. */
        private static final java.util.Set<String> NO_FACTOR = new java.util.HashSet<>(java.util.Arrays.asList(("right end middle "
                + "over choose bigr Bigr biggr Biggr rangle rvert rVert rfloor rceil rbrace rbrack vert Vert quad qquad enspace "
                + "thinspace displaystyle textstyle limits nolimits nonumber notag label tag hline prime").split(" ")));

        /** What's at pos multiplies what's before it: a letter, a number, an opening bracket, \alpha, \sqrt… */
        boolean factorNext() {
            char c = s.charAt(pos);
            if (c != '\\') return Character.isLetterOrDigit(c) || c == '(' || c == '[' || c == '{';
            String name = peekName();
            if (name.isEmpty()) return s.startsWith("\\{", pos);
            if (BIN.containsKey(name) || REL.containsKey(name) || NO_FACTOR.contains(name)) return false;
            int k = pos + 1 + name.length(); // the text (or bracket) it's about
            if (name.startsWith("text") || name.equals("mbox")) return !s.startsWith("{ ", k);
            if (name.matches("[bB]igg?")) return k < n && "([\\".indexOf(s.charAt(k)) >= 0 && !s.startsWith("\\}", k);
            return true;
        }

        String peekName() {
            int i = pos + 1;
            while (i < n && Character.isLetter(s.charAt(i))) i++;
            return s.substring(pos + 1, i);
        }

        /** A binary operator (unary where nothing comes before it) or a relation, with spaces around it. */
        void op(String sym, boolean binary) {
            if (compact) {
                o.b.append(sym);
                return;
            }
            char prev = o.last();
            if (binary && (prev == 0 || "([{|,;=<>≤≥≠≈≡→⇒⟹⇔↦∈±∓×·÷+−\n".indexOf(prev) >= 0
                    || REL.containsValue(String.valueOf(prev)))) {
                o.b.append(sym); // −x, (−b, = −1
                return;
            }
            if (prev == '\n') {
                o.b.append(sym).append(' ');
                return;
            }
            o.trimEnd();
            o.b.append(' ').append(sym).append(' ');
        }

        void skipSpaces() {
            while (pos < n && Character.isWhitespace(s.charAt(pos))) pos++;
        }

        /** The content of the group at pos ({…}), pos after it; an unclosed one runs to the end. */
        String braced() {
            int start = ++pos, d = 1;
            while (pos < n) {
                char c = s.charAt(pos);
                if (c == '\\') {
                    pos += 2;
                    continue;
                }
                if (c == '{') d++;
                else if (c == '}' && --d == 0) return s.substring(start, pos++);
                pos++;
            }
            pos = n;
            return s.substring(Math.min(start, n));
        }

        /** The next argument, raw: a group's content, a command (\alpha) or one character. */
        String arg() {
            skipSpaces();
            if (pos >= n) return "";
            char c = s.charAt(pos);
            if (c == '{') return braced();
            if (c == '\\') {
                int start = pos++;
                if (pos < n && Character.isLetter(s.charAt(pos))) {
                    while (pos < n && Character.isLetter(s.charAt(pos))) pos++;
                } else if (pos < n) {
                    pos++;
                }
                return s.substring(start, pos);
            }
            int cp = s.codePointAt(pos);
            pos += Character.charCount(cp);
            return new String(Character.toChars(cp));
        }

        /** An optional argument, [ … ], or null. */
        String optArg() {
            skipSpaces();
            if (pos >= n || s.charAt(pos) != '[') return null;
            int end = s.indexOf(']', pos);
            if (end < 0) return null;
            String a = s.substring(pos + 1, end);
            pos = end + 1;
            return a;
        }

        /** ^x or _x on what came before: Unicode characters where all have one, else a run. */
        void script(boolean sup, String raw) {
            Out a = sub(raw, true, upright);
            String t = a.b.toString();
            o.trimEnd();
            if (sup && (t.equals("∘") || t.equals("\\circ"))) {
                o.b.append('°');
                return;
            }
            if (sup && t.matches("[′″‴]+")) {
                o.b.append(t);
                return;
            }
            String u = a.onlyItalic() ? scriptChars(t, sup) : null;
            if (u != null) {
                o.b.append(u);
                return;
            }
            int from = o.b.length();
            o.append(a);
            o.run(sup ? SUP : SUB, from);
        }

        /** The scripts right after a big operator or a function, then a space before what follows. */
        void scriptsThenSpace() {
            while (true) {
                skipSpaces();
                if (pos < n && (s.charAt(pos) == '^' || s.charAt(pos) == '_')) {
                    boolean sup = s.charAt(pos++) == '^';
                    script(sup, arg());
                } else if (s.startsWith("\\limits", pos) || s.startsWith("\\nolimits", pos)) {
                    pos += s.startsWith("\\limits", pos) ? 7 : 9;
                } else {
                    break;
                }
            }
            spaceNext = true;
        }

        void word(String w) {
            char prev = o.last();
            if (!compact && prev != 0 && (Character.isLetterOrDigit(prev) || prev == ')') && o.b.charAt(o.b.length() - 1) != ' ')
                o.b.append(' ');
            o.b.append(w);
        }

        void command() {
            pos++; // the backslash
            if (pos >= n) return;
            char c = s.charAt(pos);
            String name;
            if (Character.isLetter(c)) {
                int start = pos;
                while (pos < n && Character.isLetter(s.charAt(pos))) pos++;
                name = s.substring(start, pos);
            } else {
                pos++;
                name = String.valueOf(c);
            }
            switch (name) {
                case "\\": // a new line; \\[2pt] has its space dropped
                    if (pos < n && s.charAt(pos) == '[') optArg();
                    o.trimEnd();
                    o.b.append('\n');
                    return;
                case ",":
                case ">":
                case ":":
                    o.b.append(compact ? "" : " ");
                    return;
                case ";":
                case " ":
                    o.b.append(' ');
                    return;
                case "!":
                case "/":
                    return;
                case "quad":
                    o.b.append(" ");
                    return;
                case "qquad":
                    o.b.append("  ");
                    return;
                case "enspace":
                case "thinspace":
                    o.b.append(' ');
                    return;
                case "frac":
                case "dfrac":
                case "tfrac":
                case "cfrac":
                    frac(sub(arg()), sub(arg()));
                    return;
                case "over": // {a \over b}: what came before over what follows
                {
                    Out num = new Out();
                    num.append(o);
                    num.trimEnd();
                    o.b.setLength(0);
                    o.runs.clear();
                    Out den = sub(s.substring(pos));
                    pos = n;
                    frac(num, den);
                    return;
                }
                case "binom":
                case "dbinom":
                case "tbinom":
                case "choose": {
                    Out a = sub(arg()), b = sub(arg());
                    o.b.append("C(");
                    o.append(a);
                    o.b.append(", ");
                    o.append(b);
                    o.b.append(')');
                    return;
                }
                case "sqrt":
                    sqrt(optArg(), sub(arg()));
                    return;
                case "left":
                case "right":
                case "middle":
                case "big":
                case "Big":
                case "bigg":
                case "Bigg":
                case "bigl":
                case "bigr":
                case "Bigl":
                case "Bigr":
                case "biggl":
                case "biggr":
                case "Biggl":
                case "Biggr":
                case "bigm":
                case "Bigm": {
                    skipSpaces();
                    if (pos < n && s.charAt(pos) == '.') pos++; // \left. shows nothing
                    if (name.equals("middle")) {
                        String d = sub(arg()).b.toString();
                        op(d, false);
                    }
                    return;
                }
                case "displaystyle":
                case "textstyle":
                case "scriptstyle":
                case "scriptscriptstyle":
                case "limits":
                case "nolimits":
                case "nonumber":
                case "notag":
                case "label":
                case "tag":
                case "phantom":
                case "hphantom":
                case "vphantom":
                case "color":
                case "hline":
                case "allowbreak":
                case "strut":
                    if (name.equals("label") || name.equals("tag") || name.equals("color") || name.endsWith("phantom")) {
                        skipSpaces();
                        if (pos < n && s.charAt(pos) == '{') braced();
                    }
                    return;
                case "textcolor":
                case "colorbox": {
                    arg();
                    o.append(sub(arg()));
                    return;
                }
                case "text":
                case "textrm":
                case "textnormal":
                case "mbox":
                case "hbox":
                case "textup":
                case "textsf":
                case "texttt":
                case "textit":
                case "textbf":
                case "emph": {
                    int from = o.b.length();
                    text(arg());
                    if (name.equals("textit") || name.equals("emph")) o.run(ITALIC, from);
                    if (name.equals("textbf")) o.run(BOLD, from);
                    spaceNext = o.b.length() > from && Character.isLetter(o.b.charAt(o.b.length() - 1));
                    return;
                }
                case "mathrm":
                case "mathup":
                case "mathsf":
                case "mathtt":
                case "rm":
                case "mathnormal":
                    if (name.equals("rm")) return;
                    o.append(sub(arg(), compact, true));
                    return;
                case "mathit":
                    o.append(sub(arg(), compact, false));
                    return;
                case "mathbf":
                case "boldsymbol":
                case "bm":
                case "pmb":
                case "bf": {
                    if (name.equals("bf")) return;
                    int from = o.b.length();
                    o.append(sub(arg(), compact, !name.equals("boldsymbol") && !name.equals("bm")));
                    o.run(BOLD, from);
                    return;
                }
                case "mathbb":
                case "Bbb":
                case "mathds":
                case "mathcal":
                case "mathscr":
                case "mathfrak": {
                    String kind = name.equals("mathfrak") ? "frak" : name.startsWith("mathcal") || name.equals("mathscr")
                            ? "cal" : "bb";
                    o.b.append(font(sub(arg(), true, true).b.toString(), kind));
                    return;
                }
                case "operatorname":
                case "mathop": {
                    if (pos < n && s.charAt(pos) == '*') pos++;
                    word(sub(arg(), true, true).b.toString());
                    scriptsThenSpace();
                    return;
                }
                case "hat":
                case "widehat":
                    accent(arg(), '̂', false);
                    return;
                case "check":
                    accent(arg(), '̌', false);
                    return;
                case "tilde":
                case "widetilde":
                    accent(arg(), '̃', false);
                    return;
                case "bar":
                    accent(arg(), '̄', false);
                    return;
                case "overline":
                    accent(arg(), '̅', true);
                    return;
                case "underline":
                    accent(arg(), '̲', true);
                    return;
                case "vec":
                case "overrightarrow":
                    accent(arg(), '⃗', false);
                    return;
                case "dot":
                    accent(arg(), '̇', false);
                    return;
                case "ddot":
                    accent(arg(), '̈', false);
                    return;
                case "acute":
                    accent(arg(), '́', false);
                    return;
                case "grave":
                    accent(arg(), '̀', false);
                    return;
                case "breve":
                    accent(arg(), '̆', false);
                    return;
                case "overbrace":
                case "underbrace":
                case "boxed":
                case "fbox":
                case "mathstrut":
                case "smash":
                case "ensuremath":
                case "lefteqn":
                    if (!name.equals("mathstrut")) o.append(sub(arg()));
                    return;
                case "overset":
                case "stackrel":
                case "underset": {
                    String over = arg();
                    o.append(sub(arg()));
                    script(!name.equals("underset"), over);
                    return;
                }
                case "xrightarrow":
                case "xleftarrow": {
                    optArg();
                    String over = arg();
                    op(name.equals("xrightarrow") ? "→" : "←", false);
                    o.trimEnd();
                    script(true, over);
                    o.b.append(' ');
                    return;
                }
                case "not": {
                    Out a = sub(arg());
                    String t = a.b.toString();
                    String neg = t.equals("=") ? "≠" : t.equals("∈") ? "∉" : t.equals("⊂") ? "⊄" : t.equals("⊆") ? "⊈"
                            : t.equals("≡") ? "≢" : t.equals("∼") ? "≁" : t.equals("<") ? "≮" : t.equals(">") ? "≯"
                            : t.isEmpty() ? "/" : t.substring(0, Character.charCount(t.codePointAt(0))) + "̸"
                            + t.substring(Character.charCount(t.codePointAt(0)));
                    op(neg, false);
                    return;
                }
                case "pmod": {
                    Out a = sub(arg());
                    o.trimEnd();
                    o.b.append(compact ? "(mod " : " (mod ");
                    o.append(a);
                    o.b.append(')');
                    return;
                }
                case "bmod":
                case "mod":
                    o.trimEnd();
                    o.b.append(" mod ");
                    return;
                case "begin":
                    environment(arg());
                    return;
                case "end": // (one without its \begin)
                    arg();
                    return;
                default:
            }
            String v;
            if ((v = BIG.get(name)) != null) {
                if (!compact && o.b.length() > 0 && o.last() != 0 && o.b.charAt(o.b.length() - 1) != ' '
                        && o.b.charAt(o.b.length() - 1) != '(' && o.b.charAt(o.b.length() - 1) != '\n') o.b.append(' ');
                o.b.append(v);
                scriptsThenSpace();
            } else if (FUNCS.contains(name)) {
                word(name.startsWith("arg") && name.length() > 3 ? "arg " + name.substring(3) : name);
                scriptsThenSpace();
            } else if ((v = BIN.get(name)) != null) {
                op(v, true);
            } else if ((v = REL.get(name)) != null) {
                op(v, false);
            } else if ((v = SYM.get(name)) != null) {
                int from = o.b.length();
                o.b.append(v);
                // lowercase Greek leans as Latin letters do; capitals stand upright, as TeX has them
                if (!upright && v.length() == 1 && v.charAt(0) >= 'α' && v.charAt(0) <= 'ω') o.run(ITALIC, from);
            } else {
                // unknown: its name, readable; its arguments follow as groups
                o.b.append(name);
            }
        }

        /** \text{…}: its words as they are, with maths inside $…$ converted. */
        void text(String raw) {
            int i = 0;
            while (i < raw.length()) {
                char c = raw.charAt(i);
                if (c == '$') {
                    int end = raw.indexOf('$', i + 1);
                    if (end < 0) end = raw.length();
                    o.append(sub(raw.substring(i + 1, end), compact, false));
                    i = end + 1;
                } else if (c == '\\' && i + 1 < raw.length()) {
                    char d = raw.charAt(i + 1);
                    if (Character.isLetter(d)) {
                        int e = i + 1;
                        while (e < raw.length() && Character.isLetter(raw.charAt(e))) e++;
                        String nm = raw.substring(i + 1, e);
                        String v = SYM.get(nm);
                        o.b.append(v != null ? v : nm.equals("textbackslash") ? "\\" : nm);
                        i = e;
                    } else {
                        o.b.append(d == ' ' || d == ',' || d == ';' ? ' ' : d);
                        i += 2;
                    }
                } else if (c == '{' || c == '}') {
                    i++;
                } else {
                    o.b.append(c == '~' ? ' ' : c);
                    i++;
                }
            }
        }

        void frac(Out num, Out den) {
            String a = num.b.toString(), b = den.b.toString();
            if (a.matches("\\d{1,3}") && b.matches("\\d{1,3}")) { // ¹⁄₂
                o.b.append(scriptChars(a, true)).append('⁄').append(scriptChars(b, false));
                return;
            }
            // (df/dx as written, Leibniz's way)
            boolean wrapA = !tight(a), wrapB = !atom(b) && !b.matches("[d∂]\\p{L}[⁰¹²³⁴⁵⁶⁷⁸⁹]?");
            if (!o.b.toString().isEmpty() && !compact) {
                char prev = o.b.charAt(o.b.length() - 1);
                if (Character.isLetterOrDigit(prev) || prev == ')') o.b.append(' ');
            }
            int start = o.b.length();
            if (wrapA) o.b.append('(');
            int ns = o.b.length();
            o.append(num);
            int ne = o.b.length();
            if (wrapA) o.b.append(')');
            o.b.append('/');
            if (wrapB) o.b.append('(');
            int ds = o.b.length();
            o.append(den);
            int de = o.b.length();
            if (wrapB) o.b.append(')');
            if (!compact && ne > ns && de > ds) o.runs.add(new int[]{FRAC, start, o.b.length(), ns, ne, ds, de});
            afterFrac = true;
        }

        void sqrt(String index, Out a) {
            if (index != null) {
                String i = sub(index, true, true).b.toString().trim();
                if (i.equals("3")) o.b.append('∛');
                else if (i.equals("4")) o.b.append('∜');
                else {
                    String u = scriptChars(i, true);
                    if (u != null) {
                        o.b.append(u);
                    } else {
                        int from = o.b.length();
                        o.b.append(i);
                        o.run(SUP, from);
                    }
                    o.b.append('√');
                }
            } else {
                o.b.append('√');
            }
            boolean wrap = !atom(a.b.toString());
            if (wrap) o.b.append('(');
            o.append(a);
            if (wrap) o.b.append(')');
        }

        /** A combining mark after the argument's character (over each one when every is set: \overline{AB}). */
        void accent(String raw, char mark, boolean every) {
            Out a = sub(raw);
            String t = a.b.toString();
            if (t.isEmpty()) return;
            int off = o.b.length();
            StringBuilder b = new StringBuilder();
            int[] map = new int[t.length() + 1]; // old index → new
            int lastBase = -1;
            for (int i = 0; i < t.length(); i++) if (!isScriptChar(t.charAt(i)) && !Character.isLowSurrogate(t.charAt(i))) lastBase = i;
            for (int i = 0; i < t.length(); ) {
                int cp = t.codePointAt(i), len = Character.charCount(cp);
                for (int k = 0; k < len; k++) map[i + k] = b.length() + k;
                b.appendCodePoint(cp);
                i += len;
                if (every ? cp != ' ' : i - len == lastBase) b.append(mark);
                map[i] = b.length();
            }
            if (lastBase < 0) b.append(mark);
            o.b.append(b);
            for (int[] r : a.runs) {
                if (r[0] == FRAC) continue; // (in a script: never stacked)
                o.runs.add(new int[]{r[0], off + map[r[1]], off + map[r[2]]});
            }
        }

        /** \begin{name} … \end{name}: rows on lines of their own, cells side by side, brackets for a matrix. */
        void environment(String name) {
            String env = name.replace("*", "");
            if (env.equals("array") || env.equals("tabular") || env.equals("alignat")) arg(); // the columns' spec
            // the body, up to the \end of this one (others of the same name inside counted)
            int d = 1, i = pos, bodyEnd = n, after = n;
            String b = "\\begin{" + name + "}", e = "\\end{" + name + "}";
            while (i < n) {
                if (s.startsWith(b, i)) {
                    d++;
                    i += b.length();
                } else if (s.startsWith(e, i)) {
                    if (--d == 0) {
                        bodyEnd = i;
                        after = i + e.length();
                        break;
                    }
                    i += e.length();
                } else {
                    i++;
                }
            }
            String body = s.substring(pos, bodyEnd);
            pos = after;
            if (env.equals("equation") || env.equals("displaymath") || env.equals("math")) {
                o.append(sub(body));
                return;
            }
            boolean align = env.startsWith("align") || env.equals("split") || env.equals("eqnarray")
                    || env.equals("gather") || env.equals("gathered") || env.equals("multline");
            List<List<Out>> rows = new ArrayList<>();
            for (String row : splitTop(body, "\\\\")) {
                String r = row.replaceFirst("^\\s*\\[[^\\]]*\\]", ""); // \\[4pt]
                r = r.replace("\\hline", "");
                if (r.trim().isEmpty()) continue;
                List<Out> cells = new ArrayList<>();
                for (String cell : splitTop(r, "&")) cells.add(sub(cell, compact, upright));
                rows.add(cells);
            }
            if (rows.isEmpty()) return;
            int cols = 0;
            for (List<Out> r : rows) cols = Math.max(cols, r.size());
            int[] w = new int[cols];
            for (List<Out> r : rows) for (int k = 0; k < r.size(); k++) w[k] = Math.max(w[k], width(r.get(k)));
            String open, close;
            switch (env) {
                case "pmatrix":
                    open = "(⎛⎜⎝";
                    close = ")⎞⎟⎠";
                    break;
                case "bmatrix":
                    open = "[⎡⎢⎣";
                    close = "]⎤⎥⎦";
                    break;
                case "vmatrix":
                    open = "||||";
                    close = "||||";
                    break;
                case "Vmatrix":
                    open = "‖‖‖‖";
                    close = "‖‖‖‖";
                    break;
                case "Bmatrix":
                    open = "{⎧⎪⎩";
                    close = "}⎫⎪⎭";
                    break;
                case "cases":
                case "dcases":
                    open = "{⎧⎪⎩";
                    close = null;
                    break;
                case "rcases":
                    open = null;
                    close = "}⎫⎪⎭";
                    break;
                default:
                    open = close = null;
            }
            // later rows start under the first: as far in as the text before it on its line
            int lineStart = o.b.lastIndexOf("\n") + 1;
            int indent = o.b.codePointCount(lineStart, o.b.length());
            for (int r = 0; r < rows.size(); r++) {
                if (r > 0) {
                    o.b.append('\n');
                    for (int k = 0; k < indent; k++) o.b.append(' ');
                }
                int which = rows.size() == 1 ? 0 : r == 0 ? 1 : r == rows.size() - 1 ? 3 : 2;
                if (open != null) o.b.append(env.endsWith("cases") && rows.size() % 2 == 1 && r == rows.size() / 2
                        && rows.size() > 1 ? '⎨' : open.charAt(which)).append(' ');
                List<Out> cells = rows.get(r);
                for (int k = 0; k < cols; k++) {
                    Out cell = k < cells.size() ? cells.get(k) : new Out();
                    if (align) {
                        // a = b & c = d: the cells joined, the relation keeping its spaces
                        String t = cell.b.toString();
                        if (k > 0 && !t.isEmpty() && "=<>≤≥≈≡→⇒∼≠∝".indexOf(t.charAt(0)) >= 0
                                && o.b.length() > 0 && o.b.charAt(o.b.length() - 1) != '\n') o.b.append(' ');
                        else if (k > 0 && k % 2 == 0 && !t.isEmpty()) o.b.append(" ");
                        o.append(cell);
                        if (!t.isEmpty() && "=<>≤≥≈≡→⇒∼≠∝".indexOf(t.charAt(t.length() - 1)) >= 0) o.b.append(' ');
                        continue;
                    }
                    o.append(cell);
                    boolean lastCol = k == cols - 1;
                    if (!lastCol || close != null) for (int p = width(cell); p < w[k]; p++) o.b.append(' ');
                    if (!lastCol) o.b.append(env.endsWith("cases") ? " " : "  ");
                }
                if (close != null) o.b.append(' ').append(close.charAt(which));
                else o.trimEnd();
            }
        }

        private int width(Out c) {
            int k = 0;
            for (int i = 0; i < c.b.length(); i++) {
                char ch = c.b.charAt(i);
                if (!Character.isLowSurrogate(ch) && !(ch >= '̀' && ch <= 'ͯ') && !(ch >= '⃐' && ch <= '⃿'))
                    k++;
            }
            return k;
        }

        /** t split at sep where it isn't inside braces or a nested environment. */
        static List<String> splitTop(String t, String sep) {
            List<String> out = new ArrayList<>();
            int d = 0, env = 0, from = 0;
            for (int i = 0; i < t.length(); i++) {
                char c = t.charAt(i);
                if (t.startsWith("\\begin{", i)) env++;
                else if (t.startsWith("\\end{", i)) env--;
                if (d == 0 && env == 0 && t.startsWith(sep, i) && !(sep.equals("&") && i > 0 && t.charAt(i - 1) == '\\')) {
                    out.add(t.substring(from, i));
                    i += sep.length() - 1;
                    from = i + 1;
                    continue;
                }
                if (c == '\\') {
                    if (t.startsWith("\\\\", i) && !sep.equals("\\\\")) {
                        i++;
                        continue;
                    }
                    if (i + 1 < t.length() && (t.charAt(i + 1) == '{' || t.charAt(i + 1) == '}')) i++;
                    continue;
                }
                if (c == '{') d++;
                else if (c == '}') d = Math.max(0, d - 1);
            }
            out.add(t.substring(from));
            return out;
        }
    }
}
