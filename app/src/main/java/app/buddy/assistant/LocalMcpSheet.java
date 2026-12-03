package app.buddy.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static app.buddy.assistant.Ui.*;

/**
 * Settings → MCP servers → a local server (issue #43): its command, arguments, variables, folder, install command and
 * how it runs; for one Buddy keeps running, how it's doing (state, last lines, restart, stop). Like a URL server, it
 * is only saved once it has listed its tools. See LocalMcp.
 */
final class LocalMcpSheet {
    private static final int OUTPUT_LINES = 120, LOG_SHOWN = 40;

    private LocalMcpSheet() {
    }

    /** The row's second line in the list: its command, and how it runs (or how it's doing). */
    static String summary(Context c, McpServers.S s) {
        return s.kept() ? c.getString(R.string.mcp_local_row_buddy, s.host(), LocalMcp.stateText(c, s.id))
                : c.getString(R.string.mcp_local_row_agent, s.host());
    }

    /** What the form says, checked; error is set when it can't be saved. */
    private static final class Form {
        String id, command, cwd, install, mode, error;
        JSONArray args = new JSONArray(), names = new JSONArray();
        JSONObject env = new JSONObject();
        View focus;

        JSONObject spec() throws Exception {
            return LocalMcp.spec(command, args, cwd, env);
        }
    }

    static void open(final Activity a, final McpServers.S s, final Runnable changed) {
        final Context app = a.getApplicationContext();
        final boolean adding = s == null;
        LinearLayout c = column(a);
        c.addView(title(a, adding ? a.getString(R.string.mcp_local_add) : s.id, 18));
        final EditText name = field(a, a.getString(R.string.mcp_name_hint), false);
        if (adding) {
            c.addView(text(a, a.getString(R.string.mcp_local_intro), 13, MUTED), gap(a, 6));
            c.addView(name, gap(a, 12));
        } else {
            LinearLayout use = switchRow(a, a.getString(R.string.mcp_use), a.getString(R.string.mcp_use_info), s.on, on -> {
                McpServers.setOn(a, s, on);
                changed.run();
            });
            use.setPaddingRelative(0, dp(a, 8), 0, dp(a, 4));
            c.addView(use, gap(a, 8));
        }
        final EditText command = field(a, a.getString(R.string.mcp_local_command_hint), false);
        final EditText args = field(a, a.getString(R.string.mcp_local_args_hint), false);
        multiLine(args, 2);
        final EditText cwd = field(a, a.getString(R.string.mcp_local_cwd_hint), false);
        final EditText install = field(a, a.getString(R.string.mcp_local_install_hint), false);
        if (!adding) {
            command.setText(s.command);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < s.args.length(); i++) b.append(i == 0 ? "" : "\n").append(s.args.optString(i));
            args.setText(b);
            cwd.setText(s.cwd);
            install.setText(s.install);
        }
        c.addView(command, gap(a, 8));
        c.addView(args, gap(a, 8));
        c.addView(text(a, a.getString(R.string.mcp_local_args_info), 12, MUTED), gap(a, 4));
        c.addView(cwd, gap(a, 8));
        c.addView(install, gap(a, 8));
        c.addView(text(a, a.getString(R.string.mcp_local_install_info), 12, MUTED), gap(a, 4));

        // how it runs
        c.addView(sectionLabel(a, a.getString(R.string.mcp_local_mode)), gap(a, 16));
        final String[] mode = {adding ? LocalMcp.BY_AGENT : s.mode};
        final LinearLayout modeBox = column(a);
        c.addView(modeBox, gap(a, 6));
        final Runnable[] paintMode = new Runnable[1];
        paintMode[0] = () -> {
            modeBox.removeAllViews();
            modeBox.addView(segmented(a, new String[][]{{LocalMcp.BY_AGENT, a.getString(R.string.mcp_local_by_agent)},
                    {LocalMcp.BY_BUDDY, a.getString(R.string.mcp_local_by_buddy)}}, mode[0], false, v -> {
                mode[0] = v;
                paintMode[0].run();
            }), full());
            modeBox.addView(text(a, a.getString(LocalMcp.BY_BUDDY.equals(mode[0]) ? R.string.mcp_local_by_buddy_info
                    : R.string.mcp_local_by_agent_info), 12, MUTED), gap(a, 6));
        };
        paintMode[0].run();

        // its variables: a value is never shown again, an empty one keeps what's saved
        c.addView(sectionLabel(a, a.getString(R.string.mcp_local_env)), gap(a, 16));
        c.addView(text(a, a.getString(R.string.mcp_local_env_info), 12, MUTED), gap(a, 4));
        final LinearLayout envBox = column(a);
        c.addView(envBox, full());
        final List<EditText[]> envRows = new ArrayList<>();
        final Set<String> saved = new HashSet<>();
        if (!adding) for (int i = 0; i < s.env.length(); i++) {
            saved.add(s.env.optString(i));
            envRow(a, envBox, envRows, s.env.optString(i), true);
        }
        Button addVar = button(a, a.getString(R.string.mcp_local_env_add), false);
        addVar.setOnClickListener(v -> envRow(a, envBox, envRows, "", false));
        c.addView(addVar, tall(a, 8));

        // how a kept-running server is doing
        final LinearLayout statusBox = column(a);
        c.addView(statusBox, gap(a, 16));
        final Runnable paintStatus = () -> paintStatus(a, statusBox, s);
        paintStatus.run();

        final TextView status = text(a, "", 13, MUTED);
        status.setVisibility(View.GONE);
        c.addView(status, gap(a, 12));
        final TextView outLabel = sectionLabel(a, a.getString(R.string.mcp_local_output));
        outLabel.setVisibility(View.GONE);
        c.addView(outLabel, gap(a, 10));
        final TextView output = codeText(a);
        output.setVisibility(View.GONE);
        c.addView(output, gap(a, 6));

        final Button save = button(a, "", true);
        final Runnable label = () -> save.setText(install.getText().toString().trim().isEmpty()
                || !adding && install.getText().toString().trim().equals(s.installed)
                ? R.string.mcp_local_test_save : R.string.mcp_local_save);
        label.run();
        install.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence x, int st, int n, int after) {
            }

            public void onTextChanged(CharSequence x, int st, int before, int n) {
            }

            public void afterTextChanged(Editable e) {
                label.run();
            }
        });
        c.addView(save, tall(a, 14));
        final List<Button> busy = new ArrayList<>();
        busy.add(save);
        final Dialog[] sheet = new Dialog[1];
        final LinearLayout tools = column(a);
        if (!adding) {
            Button test = button(a, a.getString(R.string.mcp_local_test), false);
            c.addView(test, tall(a, 8));
            busy.add(test);
            Button inst = button(a, a.getString(R.string.mcp_local_install), false);
            c.addView(inst, tall(a, 8));
            busy.add(inst);
            Button remove = button(a, a.getString(R.string.api_keys_remove), false);
            c.addView(remove, tall(a, 8));
            remove.setOnClickListener(v -> confirmSheet(a, a.getString(R.string.api_keys_remove_title, s.id),
                    a.getString(R.string.mcp_local_remove_text), a.getString(R.string.api_keys_remove), true, () -> {
                        sheet[0].dismiss();
                        McpServers.remove(a, s.id);
                        changed.run();
                    }));
            test.setOnClickListener(v -> {
                JSONObject spec;
                try {
                    spec = LocalMcp.spec(s.command, s.args, s.cwd, LocalMcp.env(app, s.id));
                } catch (Exception e) {
                    return;
                }
                enable(busy, false);
                say(status, a.getString(R.string.mcp_local_testing), MUTED);
                clear(output, outLabel);
                new Thread(() -> {
                    String err = null;
                    JSONArray list = null;
                    try {
                        list = LocalMcp.test(app, s.id, spec, line -> append(a, output, outLabel, line));
                        McpServers.setTools(app, s, list);
                    } catch (Exception e) {
                        err = message(e);
                    }
                    final JSONArray found = list;
                    final String error = err;
                    a.runOnUiThread(() -> {
                        enable(busy, true);
                        if (found == null) say(status, a.getString(R.string.mcp_local_test_failed, error), ERR);
                        else {
                            say(status, a.getString(R.string.mcp_local_test_ok, found.length()), OK);
                            showTools(a, tools, found);
                            changed.run();
                        }
                    });
                }, "mcp-local-test").start();
            });
            inst.setOnClickListener(v -> {
                final String cmd = install.getText().toString().trim();
                if (cmd.isEmpty()) {
                    install.requestFocus();
                    return;
                }
                enable(busy, false);
                say(status, a.getString(R.string.mcp_local_installing), MUTED);
                clear(output, outLabel);
                new Thread(() -> {
                    final String err = runInstall(app, cmd, line -> append(a, output, outLabel, line));
                    if (err == null && cmd.equals(s.install)) {
                        s.installed = cmd;
                        try {
                            McpServers.save(app, s, null);
                        } catch (Exception ignored) {
                        }
                    }
                    a.runOnUiThread(() -> {
                        enable(busy, true);
                        label.run();
                        say(status, err == null ? a.getString(R.string.mcp_local_install_done) : err, err == null ? OK : ERR);
                    });
                }, "mcp-local-install").start();
            });
        }
        c.addView(tools, gap(a, 16));
        if (!adding) showTools(a, tools, s.tools);
        c.addView(text(a, a.getString(R.string.mcp_local_note), 12, MUTED), gap(a, 16));

        sheet[0] = bottomSheet(a, protect(c)); // variables are keys: agents never read this sheet
        // state and lines as they come, at most a few times a second
        final boolean[] queued = {false};
        LocalMcp.listen(() -> {
            synchronized (queued) {
                if (queued[0]) return;
                queued[0] = true;
            }
            statusBox.postDelayed(() -> {
                synchronized (queued) {
                    queued[0] = false;
                }
                paintStatus.run();
            }, 300);
        });
        sheet[0].setOnDismissListener(d -> {
            LocalMcp.listen(null);
            changed.run();
        });
        sheet[0].show();

        save.setOnClickListener(v -> {
            final Form f = form(a, adding ? McpServers.slug(name.getText().toString()) : s.id, adding, command, args, cwd,
                    install, mode[0], envRows, adding ? new JSONObject() : LocalMcp.env(app, s.id));
            if (adding && f.error == null && !McpServers.free(f.id)) {
                f.error = a.getString(f.id.isEmpty() ? R.string.mcp_need_name : R.string.mcp_name_taken);
                f.focus = name;
            }
            if (f.error != null) {
                if (f.focus != null) f.focus.requestFocus();
                Toast.makeText(a, f.error, Toast.LENGTH_LONG).show();
                return;
            }
            final boolean runInstall = !f.install.isEmpty() && (adding || !f.install.equals(s.installed));
            enable(busy, false);
            clear(output, outLabel);
            say(status, a.getString(runInstall ? R.string.mcp_local_installing : R.string.mcp_local_testing), MUTED);
            new Thread(() -> {
                String err = null;
                JSONArray list = null;
                if (runInstall) err = runInstall(app, f.install, line -> append(a, output, outLabel, line));
                if (err == null) {
                    a.runOnUiThread(() -> say(status, a.getString(R.string.mcp_local_testing), MUTED));
                    try {
                        list = LocalMcp.test(app, f.id, f.spec(), line -> append(a, output, outLabel, line));
                    } catch (Exception e) {
                        err = a.getString(R.string.mcp_local_test_failed, message(e));
                    }
                }
                final JSONArray found = list;
                final String error = err;
                a.runOnUiThread(() -> {
                    enable(busy, true);
                    if (found == null) { // nothing is saved: what's saved is known to start
                        say(status, error, ERR);
                        return;
                    }
                    McpServers.S q = adding ? new McpServers.S(f.id) : s;
                    q.kind = "local";
                    q.command = f.command;
                    q.args = f.args;
                    q.cwd = f.cwd;
                    q.install = f.install;
                    if (runInstall || f.install.isEmpty()) q.installed = f.install;
                    q.mode = f.mode;
                    q.env = f.names;
                    q.tools = found;
                    try {
                        LocalMcp.putEnv(app, f.id, f.env); // (before the list: what Linux gets is written from both)
                        McpServers.save(app, q, null);
                    } catch (Exception e) {
                        say(status, a.getString(R.string.mcp_local_test_failed, message(e)), ERR);
                        return;
                    }
                    changed.run();
                    if (adding) {
                        sheet[0].dismiss();
                        Toast.makeText(a, a.getString(R.string.mcp_saved, f.id, found.length()), Toast.LENGTH_LONG).show();
                    } else {
                        say(status, a.getString(R.string.mcp_saved, f.id, found.length()), OK);
                        showTools(a, tools, found);
                        label.run();
                        paintStatus.run();
                    }
                });
            }, "mcp-local-save").start();
        });
    }

    /** Reads and checks the form. The variables: a typed value, else the saved one (an existing name left empty). */
    private static Form form(Activity a, String id, boolean adding, EditText command, EditText args, EditText cwd,
                             EditText install, String mode, List<EditText[]> envRows, JSONObject savedEnv) {
        Form f = new Form();
        f.id = id;
        f.mode = mode;
        f.command = command.getText().toString().trim();
        f.cwd = cwd.getText().toString().trim();
        f.install = install.getText().toString().trim();
        for (String line : args.getText().toString().split("\n")) {
            line = line.replace("\r", "");
            if (!line.trim().isEmpty()) f.args.put(line);
        }
        if (f.command.isEmpty()) {
            f.error = a.getString(R.string.mcp_local_need_command);
            f.focus = command;
            return f;
        }
        if (!f.cwd.isEmpty() && !f.cwd.startsWith("/")) {
            f.error = a.getString(R.string.mcp_local_cwd_bad);
            f.focus = cwd;
            return f;
        }
        try {
            for (EditText[] r : envRows) {
                if (r[0].getParent() == null) continue; // removed
                String n = r[0].getText().toString().trim(), v = r[1].getText().toString();
                if (n.isEmpty() && v.isEmpty()) continue;
                if (!n.matches("[A-Za-z_][A-Za-z0-9_]*") || f.env.has(n)) {
                    f.error = a.getString(R.string.mcp_local_env_bad, n);
                    f.focus = r[0];
                    return f;
                }
                if (v.isEmpty() && savedEnv.has(n)) v = savedEnv.optString(n);
                f.env.put(n, v);
                f.names.put(n);
            }
        } catch (Exception e) {
            f.error = message(e);
        }
        return f;
    }

    /** One variable: its name, and its value (hidden as typed; a saved one is never filled in). */
    private static void envRow(Activity a, LinearLayout box, List<EditText[]> rows, String name, boolean saved) {
        LinearLayout r = row(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        EditText n = field(a, a.getString(R.string.mcp_local_env_name_hint), false);
        n.setText(name);
        EditText v = field(a, a.getString(saved ? R.string.mcp_local_env_kept_hint : R.string.mcp_local_env_value_hint), true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        r.addView(n, np);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        vp.setMarginStart(dp(a, 6));
        r.addView(v, vp);
        ImageButton x = iconButton(a, R.drawable.ms_close, a.getString(R.string.mcp_local_env_remove));
        x.setOnClickListener(b -> {
            n.setText("");
            v.setText("");
            box.removeView(r);
        });
        r.addView(x, new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40)));
        box.addView(r, gap(a, 6));
        rows.add(new EditText[]{n, v});
    }

    private static void paintStatus(Activity a, LinearLayout box, McpServers.S s) {
        box.removeAllViews();
        if (s == null || !s.kept() || McpServers.find(s.id) != s) return;
        box.addView(sectionLabel(a, a.getString(R.string.mcp_local_status)));
        String st = LocalMcp.state(s.id);
        LinearLayout line = row(a);
        line.setGravity(Gravity.CENTER_VERTICAL);
        int color = LocalMcp.RUNNING.equals(st) ? OK : LocalMcp.CRASHED.equals(st) ? ERR : MUTED;
        line.addView(dot(a, color, 8));
        TextView t = text(a, LocalMcp.stateText(a, s.id), 14, LocalMcp.CRASHED.equals(st) ? ERR : TEXT);
        t.setPaddingRelative(dp(a, 8), 0, 0, 0);
        line.addView(t, weight1());
        box.addView(line, gap(a, 6));
        if (s.on && BuddyService.get() != null) {
            LinearLayout buttons = row(a);
            Button restart = button(a, a.getString(R.string.mcp_local_restart), false);
            restart.setOnClickListener(v -> LocalMcp.restart(a, s.id));
            buttons.addView(restart, new LinearLayout.LayoutParams(0, dp(a, 44), 1));
            if (!LocalMcp.STOPPED.equals(st)) {
                Button stop = button(a, a.getString(R.string.mcp_local_stop), false);
                stop.setOnClickListener(v -> LocalMcp.stop(s.id));
                LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(a, 44), 1);
                p.setMarginStart(dp(a, 8));
                buttons.addView(stop, p);
            }
            box.addView(buttons, gap(a, 8));
        }
        box.addView(sectionLabel(a, a.getString(R.string.mcp_local_last_lines)), gap(a, 10));
        List<String> log = LocalMcp.log(s.id);
        TextView lines = codeText(a);
        lines.setText(log.isEmpty() ? a.getString(R.string.mcp_local_no_lines)
                : String.join("\n", log.subList(Math.max(0, log.size() - LOG_SHOWN), log.size())));
        box.addView(lines, gap(a, 6));
    }

    /** Runs the install command; null when it went through, else what went wrong. */
    private static String runInstall(Context c, String cmd, java.util.function.Consumer<String> out) {
        try {
            int code = LocalMcp.install(c, cmd, out);
            return code == 0 ? null : code < 0 ? c.getString(R.string.mcp_local_install_timeout)
                    : c.getString(R.string.mcp_local_install_failed, code);
        } catch (Exception e) {
            return message(e);
        }
    }

    // ------------------------------------------------------------ small pieces

    private static void append(Activity a, TextView out, TextView label, String line) {
        a.runOnUiThread(() -> {
            label.setVisibility(View.VISIBLE);
            out.setVisibility(View.VISIBLE);
            @SuppressWarnings("unchecked")
            ArrayDeque<String> lines = (ArrayDeque<String>) out.getTag();
            if (lines == null) out.setTag(lines = new ArrayDeque<>());
            lines.addLast(line);
            while (lines.size() > OUTPUT_LINES) lines.removeFirst();
            out.setText(String.join("\n", lines));
        });
    }

    private static void clear(TextView out, TextView label) {
        out.setTag(null);
        out.setText("");
        out.setVisibility(View.GONE);
        label.setVisibility(View.GONE);
    }

    private static void say(TextView status, String s, int color) {
        status.setVisibility(View.VISIBLE);
        status.setTextColor(color);
        status.setText(s);
    }

    private static void enable(List<Button> buttons, boolean on) {
        for (Button b : buttons) b.setEnabled(on);
    }

    private static String message(Exception e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    private static TextView codeText(Context c) {
        TextView t = monoText(c, "", 11, CODE_TEXT);
        t.setTextIsSelectable(true);
        t.setPaddingRelative(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        t.setBackground(rounded(c, CODE, 12));
        return t;
    }

    private static void showTools(Activity a, LinearLayout into, JSONArray list) {
        into.removeAllViews();
        if (list.length() == 0) return;
        into.addView(sectionLabel(a, a.getString(R.string.mcp_tools_count, list.length())));
        for (int i = 0; i < list.length(); i++) {
            JSONObject t = list.optJSONObject(i);
            if (t == null) continue;
            TextView n = monoText(a, t.optString("sig", t.optString("name")), 13, TEXT);
            n.setPaddingRelative(0, dp(a, 8), 0, 0);
            into.addView(n, full());
            String d = t.optString("description");
            if (!d.isEmpty()) into.addView(text(a, d, 12, MUTED), full());
        }
    }

    private static EditText field(Context c, String hint, boolean secret) {
        EditText et = new EditText(c);
        et.setHint(hint);
        et.setHintTextColor(MUTED);
        et.setTextColor(TEXT);
        et.setTypeface(mono(c, 400));
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setInputType(secret ? android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                : android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        et.setPaddingRelative(dp(c, 12), dp(c, 12), dp(c, 12), dp(c, 12));
        et.setBackground(outlined(c, BG, 12, OUTLINE, 1));
        return et;
    }

    private static void multiLine(EditText et, int lines) {
        et.setSingleLine(false);
        et.setMinLines(lines);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    }

    private static LinearLayout.LayoutParams gap(Context c, int top) {
        LinearLayout.LayoutParams p = full();
        p.topMargin = dp(c, top);
        return p;
    }

    private static LinearLayout.LayoutParams tall(Context c, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 48));
        p.topMargin = dp(c, top);
        return p;
    }
}
