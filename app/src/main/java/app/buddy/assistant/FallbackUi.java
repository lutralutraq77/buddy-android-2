package app.buddy.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

import static app.buddy.assistant.Ui.*;

/** The screens of Fallback (issue #32): the card in a chat that asks, and its setting in Settings → Agents. */
final class FallbackUi {
    private FallbackUi() {
    }

    /**
     * "Claude Code reached its limit (resets at 15:00). Continue with Codex?" with Not now / Continue, above the
     * message box while the switch waits for the user (see Fallback.ASK). box: the chat's card area, already cleared.
     */
    static void card(Activity a, LinearLayout box, Sessions.Session ses, ChatHub hub) {
        Fallback.Offer o = Fallback.offer(ses);
        if (o == null) return;
        LinearLayout card = column(a);
        card.setBackground(rounded(a, CARD, 14));
        card.setPaddingRelative(dp(a, 14), dp(a, 12), dp(a, 14), dp(a, 10));
        card.addView(text(a, Fallback.cardText(a, o), 14, TEXT));
        TextView why = text(a, a.getString(R.string.fallback_card_info, Account.nameOf(o.to)), 13, MUTED);
        why.setPaddingRelative(0, dp(a, 4), 0, 0);
        card.addView(why);
        LinearLayout btns = row(a);
        btns.setPaddingRelative(0, dp(a, 10), 0, 0);
        Button no = button(a, a.getString(R.string.fallback_not_now), false);
        no.setOnClickListener(v -> Fallback.dismiss(hub, ses));
        Button go = button(a, a.getString(R.string.fallback_continue), true);
        go.setOnClickListener(v -> Fallback.accept(hub, ses));
        btns.addView(no, new LinearLayout.LayoutParams(0, dp(a, 44), 1));
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(0, dp(a, 44), 1);
        gp.setMarginStart(dp(a, 8));
        btns.addView(go, gp);
        card.addView(btns, full());
        LinearLayout.LayoutParams cp = full();
        if (box.getChildCount() > 0) cp.topMargin = dp(a, 8);
        box.addView(protect(card), cp); // only the user answers it
    }

    /** Settings: what happens when an agent reaches its limit, and which agents carry on, in order. after: on a change. */
    static void sheet(Activity a, Runnable after) {
        final Dialog[] d = new Dialog[1];
        LinearLayout c = column(a);
        c.addView(title(a, a.getString(R.string.fallback_setting), 18));
        TextView info = text(a, a.getString(R.string.fallback_info), 13, MUTED);
        info.setPaddingRelative(0, dp(a, 4), 0, dp(a, 8));
        c.addView(info);
        String mode = Fallback.mode(a);
        for (String m : new String[]{Fallback.STOP, Fallback.ASK, Fallback.GO}) {
            LinearLayout r = row(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPaddingRelative(dp(a, 4), dp(a, 12), dp(a, 4), dp(a, 12));
            r.setBackgroundResource(ripple(a, false));
            r.addView(radio(a, m.equals(mode)));
            TextView t = title(a, a.getString(Fallback.modeName(m)), 15);
            t.setPaddingRelative(dp(a, 14), 0, 0, 0);
            r.addView(t, weight1());
            r.setOnClickListener(v -> {
                Fallback.setMode(a, m);
                d[0].dismiss();
                if (after != null) after.run();
                sheet(a, after); // (the list below says whether it's in use now)
            });
            c.addView(r, full());
        }
        c.addView(sectionLabel(a, a.getString(R.string.fallback_order)));
        LinearLayout list = column(a);
        c.addView(list, full());
        orderRows(a, list, !Fallback.STOP.equals(mode));
        d[0] = bottomSheet(a, c);
        d[0].show();
    }

    /** The agents in the order they're tried, each with up, down, and off or on again. */
    private static void orderRows(Activity a, LinearLayout list, boolean inUse) {
        list.removeAllViews();
        final List<String> order = Fallback.order(a);
        if (order.size() < 2) {
            TextView none = text(a, a.getString(R.string.fallback_order_none), 14, MUTED);
            none.setPaddingRelative(dp(a, 4), dp(a, 8), dp(a, 4), dp(a, 8));
            list.addView(none, full());
            return;
        }
        for (int i = 0; i < order.size(); i++) {
            final String agent = order.get(i);
            final int at = i;
            boolean off = Fallback.removed(a, agent);
            LinearLayout r = row(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPaddingRelative(0, dp(a, 6), 0, dp(a, 6));
            r.setAlpha(off || !inUse ? 0.5f : 1f);
            r.addView(agentTile(a, agent));
            LinearLayout t = column(a);
            t.setPaddingRelative(dp(a, 12), 0, dp(a, 8), 0);
            t.addView(single(title(a, Account.nameOf(agent), 15)));
            String state = off ? a.getString(R.string.fallback_off)
                    : Fallback.limited(a, agent) ? a.getString(R.string.fallback_limited) : "";
            if (!state.isEmpty()) t.addView(single(text(a, state, 12, MUTED)));
            r.addView(t, weight1());
            ImageButton up = iconButton(a, R.drawable.ms_expand_less, a.getString(R.string.fallback_move_up), MUTED);
            up.setEnabled(at > 0);
            up.setAlpha(at > 0 ? 1f : 0.3f);
            up.setOnClickListener(v -> {
                java.util.Collections.swap(order, at, at - 1);
                Fallback.setOrder(a, order);
                orderRows(a, list, inUse);
            });
            r.addView(up, new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40)));
            ImageButton down = iconButton(a, R.drawable.ms_expand_more, a.getString(R.string.fallback_move_down), MUTED);
            down.setEnabled(at < order.size() - 1);
            down.setAlpha(at < order.size() - 1 ? 1f : 0.3f);
            down.setOnClickListener(v -> {
                java.util.Collections.swap(order, at, at + 1);
                Fallback.setOrder(a, order);
                orderRows(a, list, inUse);
            });
            r.addView(down, new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40)));
            ImageButton x = iconButton(a, off ? R.drawable.ms_add : R.drawable.ms_close,
                    a.getString(off ? R.string.fallback_use : R.string.fallback_remove), MUTED);
            x.setOnClickListener(v -> {
                Fallback.setRemoved(a, agent, !off);
                orderRows(a, list, inUse);
            });
            r.addView(x, new LinearLayout.LayoutParams(dp(a, 40), dp(a, 40)));
            list.addView(r, full());
        }
    }
}
