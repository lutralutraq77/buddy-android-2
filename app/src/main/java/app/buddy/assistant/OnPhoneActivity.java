package app.buddy.assistant;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.HashMap;
import java.util.Map;

import static app.buddy.assistant.Ui.*;

/** Settings → Agents and models → Models on this phone: download a model and pick where it runs (see OnPhone). */
public class OnPhoneActivity extends Screen {
    private LinearLayout body;
    private OnPhonePanel panel;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        HeaderBar bar = headerBar(this, getString(R.string.onphone_title), this::finish);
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
        setContentView(protect(frame)); // the user's own: downloads of GBs and the engine
        panel = new OnPhonePanel(this, body, true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        panel.resume();
    }

    @Override
    protected void onPause() {
        super.onPause();
        panel.pause();
    }
}
