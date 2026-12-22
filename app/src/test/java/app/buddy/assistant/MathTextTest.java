package app.buddy.assistant;

/**
 * MathText on a plain JVM, without Gradle (no test dependencies):
 * javac -encoding UTF-8 -d /tmp/mt app/src/main/java/app/buddy/assistant/MathText.java \
 *     app/src/test/java/app/buddy/assistant/MathTextTest.java
 * java -cp /tmp/mt app.buddy.assistant.MathTextTest
 */
public class MathTextTest {
    private static int failed, passed;

    private static void eq(String what, String got, String want) {
        if (got.equals(want)) {
            passed++;
            System.out.println("ok   " + what + "  →  " + got.replace("\n", "⏎"));
        } else {
            failed++;
            System.out.println("FAIL " + what + "\n     got:  " + got.replace("\n", "⏎") + "\n     want: "
                    + want.replace("\n", "⏎"));
        }
    }

    private static void tex(String latex, String want) {
        eq(latex, MathText.plain(latex), want.replace("⏎", "\n"));
    }

    private static void line(String text, String want) {
        eq("line: " + text, MathText.plainInline(text), want);
    }

    private static void block(String text, String want) {
        MathText.Block b = MathText.display(text.split("\n", -1), 0);
        eq("block: " + text.replace("\n", "⏎"), b == null ? "null" : b.end + ":" + b.latex, want.replace("⏎", "\n"));
    }

    private static void italic(String latex, String want) {
        MathText.Result r = MathText.convert(latex);
        StringBuilder b = new StringBuilder();
        for (int[] run : r.runs)
            if (run[0] == MathText.ITALIC) b.append(b.length() > 0 ? "," : "").append(r.text, run[1], run[2]);
        eq("italic: " + latex, b.toString(), want);
    }

    public static void main(String[] args) {
        // the converter
        tex("x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}", "x = (−b ± √(b² − 4ac))/(2a)");
        tex("e^{i\\pi} + 1 = 0", "e^(iπ) + 1 = 0");
        tex("E = mc^2", "E = mc²");
        tex("\\sum_{i=1}^{n} i = \\frac{n(n+1)}{2}", "∑ᵢ₌₁ⁿ i = n(n + 1)/2");
        tex("\\int_0^\\infty e^{-x^2} dx = \\frac{\\sqrt{\\pi}}{2}", "∫₀^∞ e^(−x²)dx = √π/2");
        tex("\\lim_{x \\to 0} \\frac{\\sin x}{x} = 1", "lim_(x→0) (sin x)/x = 1");
        tex("\\prod_{k=1}^{n} k = n!", "∏ₖ₌₁ⁿ k = n!");
        tex("\\oint_C \\vec{F} \\cdot d\\vec{r}", "∮_C F⃗ · dr⃗");
        tex("\\alpha + \\beta \\geq \\gamma", "α + β ≥ γ");
        tex("\\Omega \\neq \\omega", "Ω ≠ ω");
        tex("a \\times b \\div c", "a × b ÷ c");
        tex("x \\in \\mathbb{R}, \\forall \\epsilon > 0", "x ∈ ℝ, ∀ϵ > 0");
        tex("A \\subseteq B \\cup C", "A ⊆ B ∪ C");
        tex("f: \\mathbb{N} \\to \\mathbb{Z}", "f: ℕ → ℤ");
        tex("\\frac{1}{2}", "¹⁄₂");
        tex("\\frac{a}{b}", "a/b");
        tex("\\frac{x+1}{x-1}", "(x + 1)/(x − 1)");
        // (a factor after a fraction isn't part of its denominator)
        tex("\\frac{a}{b}x", "a/b x");
        tex("\\frac{d}{dx} f(x)", "d/dx f(x)");
        tex("\\frac{a}{b}(x + 1)", "a/b (x + 1)");
        tex("\\frac{a}{b}\\left(x + 1\\right)", "a/b (x + 1)");
        tex("\\frac{a}{b}\\alpha \\frac{c}{d}\\sqrt{2}", "a/b α c/d √2");
        tex("\\frac{a}{b}\\,x + \\frac{a}{b}\\quad y", "a/b\u2009x + a/b\u2003y");
        tex("\\frac{a}{b}\\ln x + \\frac{a}{b}\\sum_i x_i", "a/b ln x + a/b ∑ᵢ xᵢ");
        tex("\\frac{a}{b} = \\frac{a}{b}, \\left[\\frac{a}{b}\\right]", "a/b = a/b, [a/b]");
        tex("e^{\\frac{a}{b}x}", "e^(a/b x)");
        tex("\\frac{1}{2}mv^2", "¹⁄₂mv²");
        tex("\\sqrt{2}", "√2");
        tex("\\sqrt[3]{x}", "∛x");
        tex("\\sqrt[n]{x+1}", "ⁿ√(x + 1)");
        tex("x_1, x_2, \\ldots, x_n", "x₁, x₂, …, xₙ");
        tex("a_{ij}", "aᵢⱼ");
        tex("x^{n+1}", "xⁿ⁺¹");
        tex("2^{10} = 1024", "2¹⁰ = 1024");
        tex("x^{y^z}", "x^(y^z)");
        tex("A^T A", "AᵀA");
        tex("90^\\circ", "90°");
        tex("f'(x) = 2x", "f′(x) = 2x");
        tex("\\hat{x} + \\bar{y}", "x̂ + ȳ");
        tex("\\overline{AB}", "A̅B̅");
        tex("\\left( \\frac{a}{b} \\right)^2", "(a/b)²");
        tex("\\left. \\frac{df}{dx} \\right|_{x=0}", "df/dx|ₓ₌₀");
        tex("\\text{if } x > 0", "if x > 0");
        tex("\\mathbf{v} = \\mathrm{const}", "v = const");
        tex("\\operatorname{rank}(A) = 2", "rank(A) = 2");
        tex("\\mathcal{L}", "ℒ");
        tex("a \\equiv b \\pmod{n}", "a ≡ b (mod n)");
        tex("p \\Rightarrow q \\Leftrightarrow r", "p ⇒ q ⇔ r");
        tex("x \\mapsto x^2", "x ↦ x²");
        tex("\\nabla \\cdot \\mathbf{E} = \\frac{\\rho}{\\varepsilon_0}", "∇ · E = ρ/ε₀");
        tex("\\partial_t u = \\Delta u", "∂ₜu = Δu");
        tex("a \\quad b", "a\u2003b");
        tex("\\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}", "⎛ a  b ⎞⏎⎝ c  d ⎠");
        tex("A = \\begin{bmatrix} 1 & 0 \\\\ 0 & 1 \\end{bmatrix}", "A = ⎡ 1  0 ⎤⏎    ⎣ 0  1 ⎦");
        tex("|x| = \\begin{cases} x & x \\ge 0 \\\\ -x & x < 0 \\end{cases}",
                "|x| = ⎧ x \u2003x ≥ 0⏎      ⎩ −x\u2003x < 0");
        tex("\\begin{aligned} a &= b + c \\\\ &= d \\end{aligned}", "a = b + c⏎= d");
        tex("\\binom{n}{k}", "C(n, k)");
        tex("\\not\\in", "∉");
        tex("\\foo{bar}", "foobar");
        tex("\\unknowncommand x", "unknowncommandx");
        // malformed: never throws, stays readable
        tex("\\frac{a}{", "a/()");
        tex("x^", "x");
        tex("{{{{x", "x");
        tex("}}x{", "x");
        tex("\\", "");
        tex("\\sqrt", "√()");
        tex("\\begin{matrix} a & b", "a  b");
        tex("", "");
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 5000; i++) deep.append('{');
        eq("5000 open braces", String.valueOf(MathText.plain(deep + "x").contains("x")), "true");
        italic("f(x) = \\sin x + \\alpha y", "f,x,x,αy");
        italic("\\text{area} = \\pi r^2", "πr");
        tex("\\frac{n(n+1)(2n+1)}{6}", "n(n + 1)(2n + 1)/6");
        tex("\\mathbb{E}[X] = \\mu", "𝔼[X] = μ");
        tex("\\{x \\mid x > 0\\}", "{x ∣ x > 0}");
        tex("a := b", "a := b");

        // finding maths in a line
        line("It costs $5 and $10.", "It costs $5 and $10.");
        line("Between $5-$10 per item", "Between $5-$10 per item");
        line("Pay $20 now, $30 later", "Pay $20 now, $30 later");
        line("echo $HOME/$USER", "echo $HOME/$USER");
        line("Run `echo $x$` first", "Run `echo $x$` first");
        line("The area is $\\pi r^2$.", "The area is πr².");
        line("where $x$ is real", "where x is real");
        line("so $a^2 + b^2 = c^2$ holds", "so a² + b² = c² holds");
        line("Inline \\(E = mc^2\\) here", "Inline E = mc² here");
        line("Then $$\\sum_i x_i$$ again", "Then ∑ᵢ xᵢ again");
        line("A total of $2^{10}$ bytes", "A total of 2¹⁰ bytes");
        line("US$5 or 5$ or $ x $", "US$5 or 5$ or $ x $");
        line("price: $3.50 each", "price: $3.50 each");
        line("value $5 to $6 range", "value $5 to $6 range");
        line("from $5 to 10$ maybe", "from $5 to 10$ maybe");

        // display blocks
        block("$$\nx^2\n$$", "2:x^2");
        block("$$x^2$$", "0:x^2");
        block("\\[\na + b\n\\]", "2:a + b");
        block("\\[ a = b \\]", "0:a = b");
        block("$$ a\nb $$", "1:a⏎b");
        block("$$x$$ and more", "null");
        block("$$\nnever closed", "null");
        block("$$\na\n\nb\n$$", "null");
        block("\\begin{align}\na &= b\n\\end{align}", "2:\\begin{align}⏎a &= b⏎\\end{align}");

        System.out.println("\n" + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
