package app.buddy.assistant;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static app.buddy.assistant.Ui.*;

/** Settings → Bangle.js watch: connects the watch's Ask AI app to Buddy, and picks the agent that answers it (see Watch). */
public class WatchActivity extends Screen {
    /** How long the watch gets to answer Connect. */
    private static final long WAIT_MS = 8000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private LinearLayout body;
    private boolean connecting;
    /** The last try got no answer. */
    private boolean silent;

    private final Runnable gaveUp = () -> {
        connecting = false;
        silent = true;
        render();
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        HeaderBar bar = headerBar(this, getString(R.string.watch_title), this::finish);
        root.addView(bar, full());
        ScrollView sv = new ScrollView(this);
        bar.follow(sv);
        body = column(this);
        body.setPaddingRelative(dp(this, 20), dp(this, 4), dp(this, 20), dp(this, 32));
        sv.addView(body);
        root.addView(sv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(BG);
        frame.setFitsSystemWindows(true);
        frame.addView(root);
        setContentView(protect(frame)); // only the user lets a watch in
    }

    @Override
    protected void onResume() {
        super.onResume();
        Watch.onHello = () -> {
            main.removeCallbacks(gaveUp);
            connecting = silent = false;
            render();
        };
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        Watch.onHello = null;
        main.removeCallbacks(gaveUp);
        connecting = false;
    }

    private void render() {
        body.removeAllViews();
        body.addView(text(this, getString(R.string.watch_intro), 13, MUTED), full());
        boolean connected = Prefs.watchConnected(this);
        LinearLayout box = column(this);
        box.setBackground(outlined(this, CARD, 16, OUTLINE, 1));
        box.setPaddingRelative(dp(this, 16), dp(this, 14), dp(this, 16), dp(this, 14));
        String version = Prefs.watchApp(this);
        boolean old = connected && !WatchLink.canAsk(version);
        box.addView(title(this, getString(connecting ? R.string.watch_connecting : connected ? R.string.watch_connected
                : R.string.watch_not_connected), 15));
        String more = connecting ? null : !Watch.gadgetbridge(this) ? getString(R.string.watch_no_gadgetbridge)
                : silent ? getString(R.string.watch_silent)
                : old ? version.isEmpty() ? getString(R.string.watch_no_app, WatchLink.FIRST_VERSION)
                        : getString(R.string.watch_old_app, version, WatchLink.FIRST_VERSION)
                : getString(connected ? R.string.watch_ready : R.string.watch_before);
        if (more != null) box.addView(text(this, more, 13, silent || old ? ERR : MUTED), gap(4));
        LinearLayout buttons = row(this);
        Button go = button(this, getString(connected ? R.string.watch_connect_again : R.string.watch_connect), !connected);
        go.setEnabled(!connecting);
        go.setOnClickListener(v -> {
            connecting = true;
            silent = false;
            Watch.connect(this);
            main.postDelayed(gaveUp, WAIT_MS);
            render();
        });
        buttons.addView(go, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(this, 40)));
        if (connected) {
            Button off = button(this, getString(R.string.watch_disconnect), false);
            off.setTextColor(ERR);
            off.setOnClickListener(v -> {
                main.removeCallbacks(gaveUp);
                connecting = silent = false;
                Watch.disconnect(this);
                render();
            });
            LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(this, 40));
            op.setMarginStart(dp(this, 8));
            buttons.addView(off, op);
        }
        box.addView(buttons, gap(12));
        body.addView(box, gap(14));
        agent();
        body.addView(text(this, getString(R.string.watch_safety), 13, MUTED), gap(20));
    }

    /** The agent and model that answer: the ones new chats use, until the user picks others. */
    private void agent() {
        body.addView(title(this, getString(R.string.watch_agent), 15), gap(24));
        List<String[]> agents = new ArrayList<>();
        Set<String> notReady = new HashSet<>();
        for (Account a : Account.ALL) {
            agents.add(new String[]{a.agent, a.name()});
            if (!SetupState.signedIn(this, a.agent)) notReady.add(a.agent);
        }
        String now = Prefs.watchBackend(this), picked = Prefs.watchModel(this);
        body.addView(segmented(this, agents.toArray(new String[0][]), now, false, v -> {
            Prefs.setWatchAgent(this, v, ""); // (model names differ per agent)
            render();
        }, notReady, v -> Toast.makeText(this, getString(R.string.perms_reviewer_sign_in, Account.nameOf(v)),
                Toast.LENGTH_LONG).show()), gap(8));
        LinearLayout model = row(this);
        model.setGravity(Gravity.CENTER_VERTICAL);
        model.setPaddingRelative(dp(this, 12), dp(this, 10), dp(this, 12), dp(this, 10));
        model.setBackground(outlined(this, CARD, 12, OUTLINE, 1));
        model.addView(text(this, getString(R.string.chat_model), 15, MUTED), weight1());
        model.addView(single(monoText(this, Models.label(now, picked), 13, TEXT)));
        model.addView(icon(this, R.drawable.ms_expand_more, MUTED, 20));
        model.setOnClickListener(v -> modelSheet(this, now, picked, getString(R.string.watch_model_default), m -> {
            Prefs.setWatchAgent(this, now, m);
            render();
        }));
        body.addView(model, gap(8));
        body.addView(text(this, getString(R.string.watch_agent_info), 13, MUTED), gap(6));
    }

    private LinearLayout.LayoutParams gap(int top) {
        LinearLayout.LayoutParams p = full();
        p.topMargin = dp(this, top);
        return p;
    }
}
