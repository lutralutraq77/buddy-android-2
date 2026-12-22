package app.buddy.assistant;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The navigation tool: directions in CoMaps, the offline maps app. Its route link (cm://route) only plans a route, from
 * a fixed place, so the buttons after it are pressed here: Start, OK to CoMaps' question whether to go from where the
 * phone is instead, and Start again. The buttons are found by their ids, whatever CoMaps' language. How the route is
 * going comes from CoMaps' navigation data (a permission of its own), which works with the phone locked.
 *
 * With CoMaps on in Gadgetbridge, the turns also show on the user's Bangle.js watch: that needs nothing from Buddy.
 */
final class Navigation {
    /** CoMaps from Google Play, F-Droid, its own site and Huawei's store. */
    static final String[] PACKAGES = {"app.comaps.google", "app.comaps.fdroid", "app.comaps", "app.comaps.huawei"};
    private static final long ROUTE_MS = 45_000, STOP_MS = 10_000, LOOK_MS = 400;
    /** After a press, before the next one: CoMaps takes a moment to react. */
    private static final long SETTLE_MS = 1500;
    /** A route's planned start only has to be somewhere near: an older location does. */
    private static final long OLD_MS = 24 * 3600_000L;
    private static final String LOCKED = "The phone is locked, and CoMaps needs its screen. Ask the user to unlock the phone "
            + "and ask again.";

    private final BuddyService svc;

    Navigation(BuddyService svc) {
        this.svc = svc;
    }

    String call(JSONObject a) throws Exception {
        String pkg = installed(svc);
        if (pkg == null) return "CoMaps isn't installed. It's a free maps app that works offline; the user can get it from "
                + "Google Play or F-Droid, and has to download the map of their area in it.";
        switch (a.optString("action")) {
            case "start": return start(pkg, a);
            case "status": return status(pkg, true);
            case "stop": return stop(pkg);
            default: return "Say which action: start, status or stop.";
        }
    }

    static String installed(Context c) {
        for (String pkg : PACKAGES) {
            try {
                c.getPackageManager().getPackageInfo(pkg, 0);
                return pkg;
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        return null;
    }

    // ----------------------------------------------------------------- start

    private String start(String pkg, JSONObject a) throws Exception {
        String type = MapLink.type(a.optString("mode"));
        if (type == null) return "mode is walk, bike or drive.";
        String to = a.optString("to").trim();
        double lat = a.optDouble("lat"), lon = a.optDouble("lon");
        boolean point = MapLink.valid(lat, lon);
        if (!point && to.isEmpty()) return "Say where to: an address in to, or lat and lon.";
        if (locked()) return LOCKED;
        if (!allowedLocation()) return "Buddy isn't allowed to use the location, which it needs to plan a route.";
        allowed(pkg, true); // (asked before CoMaps opens; without it, only the distance and time are missing below)
        Location here = here();
        if (here == null) return "The phone couldn't find its location just now, so there's no route yet. The user can "
                + "check that location is on, and try again outdoors.";
        String where = to;
        if (!point) {
            List<Address> found = find(to, here);
            if (found.size() != 1) return which(to, found);
            lat = found.get(0).getLatitude();
            lon = found.get(0).getLongitude();
            where = found.get(0).getAddressLine(0); // (so a wrong match shows)
        }
        String link = MapLink.route(here.getLatitude(), here.getLongitude(), lat, lon, to, type);
        svc.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String wrong = pressStart(pkg);
        if (wrong != null) return wrong;
        String how = status(pkg, false);
        return "Navigation started in CoMaps" + (where == null || where.isEmpty() ? "" : " to " + where) + "." + (how == null ? "" : " " + how);
    }

    /** Presses what CoMaps shows until it navigates; otherwise what to tell the agent. */
    private String pressStart(String pkg) throws InterruptedException {
        boolean pressed = false, moved = false;
        long end = System.currentTimeMillis() + ROUTE_MS;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(LOOK_MS);
            String held = svc.controlRevoked();
            if (held != null) return held;
            if (pressed && button(pkg, pkg + ":id/stop") != null) return null;
            AccessibilityNodeInfo ok = button(pkg, "android:id/button1");
            if (ok != null) {
                // the first dialog after Start asks whether to go from where the phone is. Any other is the user's to
                // answer: a map to download, or CoMaps' safety notice before the first navigation
                if (!pressed || moved) return "The route isn't started yet: CoMaps shows a message that the user has to answer "
                        + "themselves (see read_screen). Before the first navigation it's a safety notice to accept; a "
                        + "map of the area may also be missing. Tell the user to do that on the phone.";
                press(ok);
                moved = true;
                Thread.sleep(SETTLE_MS);
                continue;
            }
            AccessibilityNodeInfo start = button(pkg, pkg + ":id/start");
            if (start != null) {
                press(start);
                pressed = true;
                Thread.sleep(SETTLE_MS);
            }
        }
        return "CoMaps didn't start the route. Call read_screen to see what it shows: it may have found no way there, or "
                + "still be looking for the phone's location.";
    }

    // -------------------------------------------------------- status and stop

    /** How the route is going; ask: also when there's none, or when it can't be read (null otherwise). */
    private String status(String pkg, boolean ask) throws Exception {
        if (!allowed(pkg, ask && !Triggers.locked(svc))) return ask ? "Buddy isn't allowed to read CoMaps' navigation data"
                + (Triggers.locked(svc) ? ", and can only ask while the phone is unlocked." : ".") : null;
        ContentResolver cr = svc.getContentResolver();
        try (Cursor c = cr.query(Uri.parse("content://" + pkg + ".provider.navigation/live"), null, null, null, null)) {
            String s = c == null || !c.moveToFirst() ? null : MapLink.status(name -> {
                int i = c.getColumnIndex(name);
                return i < 0 || c.isNull(i) ? "" : c.getString(i);
            });
            return s != null || !ask ? s : "CoMaps isn't navigating right now.";
        } catch (SecurityException | IllegalArgumentException e) {
            return ask ? "CoMaps didn't share its navigation data: " + e.getMessage() : null;
        }
    }

    private String stop(String pkg) throws Exception {
        if (locked()) return LOCKED;
        Intent open = svc.getPackageManager().getLaunchIntentForPackage(pkg);
        if (open == null) return "CoMaps can't be opened.";
        svc.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        boolean pressed = false;
        long end = System.currentTimeMillis() + STOP_MS;
        while (System.currentTimeMillis() < end) {
            Thread.sleep(LOOK_MS);
            String held = svc.controlRevoked();
            if (held != null) return held;
            AccessibilityNodeInfo stop = button(pkg, pkg + ":id/stop");
            if (stop == null && pressed) return "Navigation stopped.";
            if (stop != null) {
                press(stop);
                pressed = true;
                Thread.sleep(SETTLE_MS);
            }
        }
        return pressed ? "CoMaps still shows its Stop button. Call read_screen to see." : "CoMaps isn't navigating: it shows no Stop button.";
    }

    /** Still locked, after a question from the watch waited for the user to unlock? */
    private boolean locked() throws InterruptedException {
        return Triggers.locked(svc) && !Watch.awaitUnlock(McpServer.CALLER_CHAT.get());
    }

    // --------------------------------------------------------------- buttons

    private AccessibilityNodeInfo button(String pkg, String id) {
        svc.forgetScreen(); // what CoMaps shows now, not what Android remembers of it
        for (AccessibilityWindowInfo w : svc.getWindows()) {
            AccessibilityNodeInfo root = w.getRoot();
            if (root == null || !pkg.contentEquals(String.valueOf(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo n : root.findAccessibilityNodeInfosByViewId(id)) {
                if (n.isVisibleToUser() && n.isEnabled()) return n;
            }
        }
        return null;
    }

    private static void press(AccessibilityNodeInfo n) {
        n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    // ---------------------------------------------------------------- places

    private boolean has(String permission) {
        return svc.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /** May Buddy read CoMaps' navigation data? ask: CoMaps' own permission, asked for when it's missing. */
    private boolean allowed(String pkg, boolean ask) throws InterruptedException {
        String p = pkg + ".permission.READ_NAVIGATION_DATA";
        return has(p) || ask && Boolean.TRUE.equals(PhoneToolActivity.run(svc, PhoneToolActivity.PERMISSION, p, 60));
    }

    private boolean allowedLocation() throws InterruptedException {
        return has(android.Manifest.permission.ACCESS_FINE_LOCATION) || has(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                || Boolean.TRUE.equals(PhoneToolActivity.run(svc, PhoneToolActivity.LOCATION_PERMISSION, null, 120));
    }

    /** Roughly where the phone is. It only goes to CoMaps and the phone's address search, not to the agent. */
    private Location here() throws InterruptedException {
        LocationManager lm = svc.getSystemService(LocationManager.class);
        if (lm == null || !lm.isLocationEnabled()) return null;
        try {
            Location best = null;
            for (String p : lm.getProviders(true)) {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
            }
            if (best != null && System.currentTimeMillis() - best.getTime() < OLD_MS) return best;
            String provider = lm.hasProvider(LocationManager.FUSED_PROVIDER) ? LocationManager.FUSED_PROVIDER
                    : lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ? LocationManager.NETWORK_PROVIDER : LocationManager.GPS_PROVIDER;
            AtomicReference<Location> got = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            lm.getCurrentLocation(provider, null, svc.getMainExecutor(), l -> {
                got.set(l);
                done.countDown();
            });
            done.await(25, TimeUnit.SECONDS);
            return got.get();
        } catch (SecurityException e) {
            return null;
        }
    }

    /** Places with this name or address: near the phone if there are any, otherwise anywhere. */
    @SuppressWarnings("deprecation")
    private List<Address> find(String to, Location here) {
        List<Address> out = new ArrayList<>();
        if (!Geocoder.isPresent()) return out;
        Geocoder g = new Geocoder(svc, Locale.getDefault());
        double lat = here.getLatitude(), lon = here.getLongitude(), by = 0.5;
        try {
            List<Address> l = g.getFromLocationName(to, 4, Math.max(-90, lat - by), Math.max(-180, lon - by),
                    Math.min(90, lat + by), Math.min(180, lon + by));
            if (l == null || l.isEmpty()) l = g.getFromLocationName(to, 4);
            if (l != null) for (Address a : l) if (a.hasLatitude() && a.hasLongitude()) out.add(a);
        } catch (java.io.IOException | IllegalArgumentException ignored) { // (offline: as when nothing is found)
        }
        return out;
    }

    private static String which(String to, List<Address> found) {
        if (found.isEmpty()) return "Not started: the phone's address search has nothing for \"" + to + "\". Search in CoMaps "
                + "instead: open_url " + MapLink.search(to) + ", read_screen, tap the right result, then its route button and Start.";
        StringBuilder b = new StringBuilder("Not started: there's more than one. Call start again with the lat and lon of the one "
                + "the user means, or ask them:");
        for (Address a : found) {
            b.append(String.format(Locale.ROOT, "\n- %s (lat %.6f, lon %.6f)", a.getAddressLine(0), a.getLatitude(), a.getLongitude()));
        }
        return b.toString();
    }
}
