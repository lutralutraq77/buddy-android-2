package app.buddy.assistant;

import android.content.Context;
import android.system.Os;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The user's local MCP servers (issue #43): a command in Buddy's Linux, with its arguments, variables and folder,
 * run one of two ways.
 * <ul>
 * <li>Started by the agent: each agent starts it for its run, as a stdio server. Its description goes to
 * ~/.buddy/mcp-local/&lt;name&gt;.json (mode 600, as the variables may be keys) and the agents' settings only name
 * the runner, "mcp-stdio-bridge exec &lt;name&gt;" (see buddy-run). It ends with the run (proot's --kill-on-exit).</li>
 * <li>Kept running by Buddy: Buddy starts it once, in a proot of its own outside any run, while Buddy's service runs;
 * restarts it when it ends (waiting longer each time, and giving up after repeated quick crashes); keeps its last
 * lines. linux/mcp-stdio-bridge offers it at http://127.0.0.1:&lt;port&gt;/mcp with a token of its own, made for each
 * start; agents reach it on Buddy like a URL server (McpServers.relay adds the token), so they never see it.</li>
 * </ul>
 * Not done (yet): a root of its own per server (containers); each one sees all of Buddy's Linux.
 */
final class LocalMcp {
    static final String BY_AGENT = "agent", BY_BUDDY = "buddy";
    static final String STARTING = "starting", RUNNING = "running", RESTARTING = "restarting", CRASHED = "crashed",
            STOPPED = "stopped";
    static final String RUNNER = "/root/bin/mcp-stdio-bridge";
    private static final String READY = "BUDDY-BRIDGE-READY ";
    private static final int LOG_LINES = 200, QUICK_MS = 30_000, GIVE_UP_AFTER = 5;
    private static final long READY_WAIT_MS = 200_000; // the bridge waits 180 s for "initialize" (npx may download first)

    /** One kept-running server: its state and last lines, for the screen; its address and token, for the relay. */
    static final class Run {
        final String id;
        volatile String state = STOPPED, note = "";
        volatile int port;
        volatile String token;
        volatile boolean wanted = true;
        String key; // what it was started with: a change starts it again
        Process proc;
        Thread thread;
        final ArrayDeque<String> log = new ArrayDeque<>();
        Set<String> hide = new HashSet<>(); // its variables' values, kept out of the lines shown

        Run(String id) {
            this.id = id;
        }
    }

    private static final Map<String, Run> runs = new HashMap<>();
    private static volatile Runnable listener;
    private static volatile boolean pythonOk;
    private static final SecureRandom random = new SecureRandom();

    private LocalMcp() {
    }

    // ------------------------------------------------------------ variables

    static String envSecret(String id) {
        return "mcpenv_" + id;
    }

    /** The server's variables, name → value ({} when none). */
    static JSONObject env(Context c, String id) {
        String v = Secrets.get(c, envSecret(id));
        try {
            return v == null ? new JSONObject() : new JSONObject(v);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static void putEnv(Context c, String id, JSONObject env) throws Exception {
        if (env.length() == 0) Secrets.remove(c, envSecret(id));
        else Secrets.put(c, envSecret(id), env.toString());
    }

    /** What the runner starts: {command, args, cwd, env}. */
    static JSONObject spec(String command, JSONArray args, String cwd, JSONObject env) throws Exception {
        return new JSONObject().put("command", command).put("args", args).put("cwd", cwd).put("env", env);
    }

    private static JSONObject spec(Context c, McpServers.S s) throws Exception {
        return spec(s.command, s.args, s.cwd, env(c, s.id));
    }

    // ------------------------------------------------------------ keeping Linux in step with the list

    /**
     * After the list is saved (McpServers.store): the descriptions the agents' runner reads, only for servers they
     * start and that are on (so a switched-off server's keys don't stay in Linux), then the kept-running ones.
     */
    static void apply(Context c) {
        Context app = c.getApplicationContext();
        File dir = new File(Linux.root(app), "root/.buddy/mcp-local");
        Set<String> keep = new HashSet<>();
        for (McpServers.S s : McpServers.all()) {
            if (!s.local() || !s.on || s.kept()) continue;
            try {
                File f = new File(dir, s.id + ".json");
                if (dir.mkdirs()) chmod(dir, 0700);
                chmod(dir, 0700);
                Linux.write(f, spec(app, s).toString());
                chmod(f, 0600);
                keep.add(f.getName());
            } catch (Exception e) {
                android.util.Log.w("Buddy", "local MCP description", e);
            }
        }
        File[] old = dir.listFiles();
        for (File f : old == null ? new File[0] : old) if (!keep.contains(f.getName())) f.delete();
        sync(app);
    }

    /** Starts the kept-running servers that should run and aren't, stops the rest. Only while Buddy's service runs. */
    static void sync(Context c) {
        Context app = c.getApplicationContext();
        Map<String, String> want = new HashMap<>();
        if (BuddyService.get() != null) {
            for (McpServers.S s : McpServers.all()) {
                if (!s.kept() || !s.on) continue;
                try {
                    want.put(s.id, String.valueOf(spec(app, s).toString().hashCode()));
                } catch (Exception ignored) {
                }
            }
        }
        List<Run> stop = new ArrayList<>();
        synchronized (LocalMcp.class) {
            for (Run r : new ArrayList<>(runs.values())) {
                String k = want.get(r.id);
                if (k == null || !k.equals(r.key)) {
                    runs.remove(r.id);
                    stop.add(r);
                }
            }
            for (Map.Entry<String, String> e : want.entrySet()) {
                if (runs.containsKey(e.getKey())) continue;
                start(app, e.getKey(), e.getValue(), null);
            }
        }
        for (Run r : stop) end(r);
        if (!stop.isEmpty()) changed();
    }

    /** Buddy's service ends: so do the servers it kept running. */
    static void stopAll() {
        List<Run> all;
        synchronized (LocalMcp.class) {
            all = new ArrayList<>(runs.values());
            runs.clear();
        }
        for (Run r : all) end(r);
    }

    /** Starts it again now (after a stop, or when it gave up), keeping its lines. */
    static void restart(Context c, String id) {
        Context app = c.getApplicationContext();
        McpServers.S s = McpServers.find(id);
        if (s == null || !s.kept() || !s.on || BuddyService.get() == null) return;
        String key;
        try {
            key = String.valueOf(spec(app, s).toString().hashCode());
        } catch (Exception e) {
            return;
        }
        Run old;
        synchronized (LocalMcp.class) {
            old = runs.remove(id);
            start(app, id, key, old);
        }
        if (old != null) end(old);
    }

    /** Stops it until it's started again (Restart, a change, or Buddy's next start). */
    static void stop(String id) {
        Run r;
        synchronized (LocalMcp.class) {
            r = runs.get(id);
        }
        if (r != null) end(r);
        changed();
    }

    private static void start(Context app, String id, String key, Run old) {
        Run r = new Run(id);
        r.key = key;
        if (old != null) synchronized (old.log) {
            r.log.addAll(old.log);
        }
        runs.put(id, r);
        r.thread = new Thread(() -> supervise(app, r), "mcp-local-" + id);
        r.thread.start();
    }

    private static void end(Run r) {
        Process p;
        synchronized (r) {
            r.wanted = false;
            p = r.proc;
        }
        if (r.thread != null) r.thread.interrupt();
        if (p != null) Linux.killTree(p);
        r.state = STOPPED;
        r.note = "";
        r.port = 0;
        r.token = null;
    }

    // ------------------------------------------------------------ the supervisor

    private static void supervise(Context app, Run r) {
        int quick = 0;
        while (r.wanted) {
            r.state = STARTING;
            r.note = "";
            changed();
            McpServers.S s = McpServers.find(r.id);
            JSONObject spec;
            try {
                spec = s == null ? null : spec(app, s);
            } catch (Exception e) {
                spec = null;
            }
            String err = spec == null ? app.getString(R.string.mcp_local_gone) : prepare(app);
            if (err != null) {
                if (!r.wanted) break;
                r.state = CRASHED;
                r.note = err;
                changed();
                return;
            }
            Set<String> hide = secrets(spec);
            r.hide = hide;
            String token = token();
            long t0 = System.currentTimeMillis();
            Process p = null;
            int code = -1;
            try {
                p = Linux.builder(app, "/usr/bin/python3", RUNNER, "serve").start();
                synchronized (r) {
                    r.proc = p;
                    if (!r.wanted) break;
                }
                try (OutputStream o = p.getOutputStream()) { // on stdin, not in a file: the keys stay in memory
                    o.write(spec.put("token", token).toString().getBytes(StandardCharsets.UTF_8));
                }
                BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
                boolean ready = false;
                for (String line; (line = in.readLine()) != null; ) {
                    if (!ready && line.startsWith(READY)) {
                        ready = true;
                        try {
                            r.port = Integer.parseInt(line.substring(READY.length()).trim());
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        r.token = token;
                        r.state = RUNNING;
                        changed();
                        if (s.tools.length() == 0) fetchTools(app, s, r);
                        continue;
                    }
                    addLine(r, line);
                }
                code = p.waitFor();
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                addLine(r, String.valueOf(e.getMessage()));
            } finally {
                if (p != null) Linux.killTree(p); // (what the server started of its own goes too)
                r.port = 0;
                r.token = null;
            }
            if (!r.wanted) break;
            // a server that ran a while and then ended starts a fresh count; one that keeps failing at once is left
            quick = System.currentTimeMillis() - t0 < QUICK_MS ? quick + 1 : 0;
            if (quick >= GIVE_UP_AFTER) {
                r.state = CRASHED;
                r.note = app.getString(R.string.mcp_local_gave_up, GIVE_UP_AFTER, code);
                changed();
                return;
            }
            long wait = Math.min(60_000L, 1000L << Math.max(0, quick));
            r.state = RESTARTING;
            r.note = app.getString(R.string.mcp_local_restarting, code, (int) (wait / 1000));
            changed();
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                break;
            }
        }
        r.state = STOPPED;
        r.note = "";
        changed();
    }

    /** A server just added has no tools listed yet: asked once it runs, for the agents that list them by name. */
    private static void fetchTools(Context app, McpServers.S s, Run r) {
        final String u = "http://127.0.0.1:" + r.port + "/mcp";
        final String[] h = {"Authorization", "Bearer " + r.token};
        new Thread(() -> {
            try {
                JSONArray t = McpServers.discover(u, h);
                if (McpServers.find(s.id) == s) McpServers.setTools(app, s, t);
                changed();
            } catch (Exception e) {
                addLine(r, app.getString(R.string.mcp_local_no_tools, e.getMessage()));
            }
        }, "mcp-local-tools").start();
    }

    private static void addLine(Run r, String line) {
        for (String v : r.hide) line = line.replace(v, "…"); // a server may print its own key
        synchronized (r.log) {
            r.log.addLast(line);
            while (r.log.size() > LOG_LINES) r.log.removeFirst();
        }
        changed();
    }

    private static Set<String> secrets(JSONObject spec) {
        Set<String> out = new HashSet<>();
        JSONObject env = spec.optJSONObject("env");
        if (env != null) for (java.util.Iterator<String> it = env.keys(); it.hasNext(); ) {
            String v = env.optString(it.next());
            if (v.length() >= 4) out.add(v);
        }
        return out;
    }

    private static String token() {
        byte[] b = new byte[24];
        random.nextBytes(b);
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    /**
     * What a server needs in Buddy's Linux before it can start: the runner (Helper's files) and Python 3, which it is
     * written in. null when ready, else what went wrong.
     */
    static String prepare(Context c) {
        if (!Linux.installed(c)) return c.getString(R.string.mcp_local_no_linux);
        try {
            Helper.sync(c);
        } catch (Exception e) {
            return String.valueOf(e.getMessage());
        }
        if (pythonOk) return null;
        try {
            String out = Linux.exec(c, "command -v python3 >/dev/null 2>&1 || " + Linux.apk(120) + "add python3", 600);
            if (out.trim().endsWith("[exit 0]")) {
                pythonOk = true;
                return null;
            }
            return c.getString(R.string.mcp_local_no_python) + "\n" + Linux.lockNote(c, tail(out, 6));
        } catch (Exception e) {
            return c.getString(R.string.mcp_local_no_python) + "\n" + e.getMessage();
        }
    }

    private static String tail(String s, int lines) {
        String[] a = s.trim().split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = Math.max(0, a.length - lines); i < a.length; i++) b.append(b.length() == 0 ? "" : "\n").append(a[i]);
        return b.toString();
    }

    private static void chmod(File f, int mode) {
        try {
            Os.chmod(f.getPath(), mode);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------ for the relay and the screen

    private static synchronized Run run(String id) {
        return runs.get(id);
    }

    /** Where a kept-running server answers now, or null while it doesn't. */
    static String url(String id) {
        Run r = run(id);
        return r == null || r.port == 0 || r.token == null || !RUNNING.equals(r.state) ? null
                : "http://127.0.0.1:" + r.port + "/mcp";
    }

    static String[] header(String id) {
        Run r = run(id);
        String t = r == null ? null : r.token;
        return t == null ? null : new String[]{"Authorization", "Bearer " + t};
    }

    /** STARTING, RUNNING, RESTARTING, CRASHED or STOPPED. */
    static String state(String id) {
        Run r = run(id);
        return r == null ? STOPPED : r.state;
    }

    /** Its state in words, with why it stopped or when it starts again. */
    static String stateText(Context c, String id) {
        Run r = run(id);
        String st = r == null ? STOPPED : r.state;
        String note = r == null ? "" : r.note;
        int res = RUNNING.equals(st) ? R.string.mcp_local_running : STARTING.equals(st) ? R.string.mcp_local_starting
                : RESTARTING.equals(st) ? R.string.mcp_local_restart_wait : CRASHED.equals(st) ? R.string.mcp_local_crashed
                : BuddyService.get() == null ? R.string.mcp_local_no_service : R.string.mcp_local_stopped;
        return c.getString(res) + (note.isEmpty() ? "" : ": " + note);
    }

    static List<String> log(String id) {
        Run r = run(id);
        if (r == null) return new ArrayList<>();
        synchronized (r.log) {
            return new ArrayList<>(r.log);
        }
    }

    /** Called (on any thread) when a server's state or lines change; one listener, the open screen's. */
    static void listen(Runnable l) {
        listener = l;
    }

    private static void changed() {
        Runnable l = listener;
        if (l != null) l.run();
    }

    // ------------------------------------------------------------ install and test

    /**
     * Runs the server's install command (the user's own shell command, as they'd type it in a terminal) in /root;
     * each line of its output goes to out as it comes. Returns its exit status (-1: it ran out of time).
     */
    static int install(Context c, String command, Consumer<String> out) throws Exception {
        if (!Linux.installed(c)) throw new Exception(c.getString(R.string.mcp_local_no_linux));
        Process p = Linux.builder(c, "/bin/sh", "-c", command).start();
        p.getOutputStream().close();
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) out.accept(line);
            } catch (Exception ignored) {
            }
        }, "mcp-local-install");
        reader.start();
        boolean done = p.waitFor(20, java.util.concurrent.TimeUnit.MINUTES);
        if (!done) Linux.killTree(p);
        reader.join(2000);
        return done ? p.exitValue() : -1;
    }

    /**
     * Starts the server as described (on a bridge of its own, gone afterwards), and asks it for its tools as an
     * agent would: initialize, then tools/list. A kept-running server that runs is asked where it runs. Lines it
     * prints go to out. Throws with what went wrong, and its last lines.
     */
    static JSONArray test(Context c, String id, JSONObject spec, Consumer<String> out) throws Exception {
        String u = url(id);
        String[] h = header(id);
        if (u != null && h != null && String.valueOf(spec.toString().hashCode()).equals(keyOf(id))) {
            return McpServers.discover(u, h); // (the same command, variables and folder as the one running)
        }
        String err = prepare(c);
        if (err != null) throw new Exception(err);
        Set<String> hide = secrets(spec);
        String token = token();
        Process p = Linux.builder(c, "/usr/bin/python3", RUNNER, "serve").start();
        final int[] port = {0};
        final List<String> lines = new ArrayList<>();
        try {
            try (OutputStream o = p.getOutputStream()) {
                o.write(new JSONObject(spec.toString()).put("token", token).toString().getBytes(StandardCharsets.UTF_8));
            }
            final InputStream stream = p.getInputStream();
            final Object lock = new Object();
            Thread reader = new Thread(() -> {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                    for (String line; (line = in.readLine()) != null; ) {
                        if (port[0] == 0 && line.startsWith(READY)) {
                            try {
                                port[0] = Integer.parseInt(line.substring(READY.length()).trim());
                            } catch (NumberFormatException ignored) {
                            }
                            synchronized (lock) {
                                lock.notifyAll();
                            }
                            continue;
                        }
                        for (String v : hide) line = line.replace(v, "…");
                        synchronized (lines) {
                            lines.add(line);
                        }
                        out.accept(line);
                    }
                } catch (Exception ignored) {
                }
                synchronized (lock) {
                    lock.notifyAll();
                }
            }, "mcp-local-test");
            reader.start();
            long until = System.currentTimeMillis() + READY_WAIT_MS;
            synchronized (lock) {
                while (port[0] == 0 && reader.isAlive() && System.currentTimeMillis() < until) lock.wait(1000);
            }
            if (port[0] == 0) {
                String last;
                synchronized (lines) {
                    last = tail(String.join("\n", lines), 8);
                }
                throw new Exception(last.isEmpty() ? c.getString(R.string.mcp_local_didnt_start) : last);
            }
            return McpServers.discover("http://127.0.0.1:" + port[0] + "/mcp", new String[]{"Authorization", "Bearer " + token});
        } finally {
            Linux.killTree(p);
        }
    }

    private static synchronized String keyOf(String id) {
        Run r = runs.get(id);
        return r == null ? null : r.key;
    }
}
