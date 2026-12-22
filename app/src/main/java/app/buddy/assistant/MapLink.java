package app.buddy.assistant;

import java.net.URLEncoder;
import java.util.Locale;
import java.util.function.Function;

/** The links CoMaps opens and what its navigation data says, for Navigation. No Android in here, so MapLinkTest can check it. */
final class MapLink {
    private MapLink() {
    }

    /** CoMaps' name for a way to go; walking when none is given, null for another one. */
    static String type(String mode) {
        switch (mode) {
            case "": case "walk": return "pedestrian";
            case "bike": return "bicycle";
            case "drive": return "vehicle";
            default: return null;
        }
    }

    static boolean valid(double lat, double lon) {
        return Math.abs(lat) <= 90 && Math.abs(lon) <= 180; // (false for NaN: not given)
    }

    /** Plans a route. CoMaps only takes these parameters in this order, with none missing. */
    static String route(double fromLat, double fromLon, double lat, double lon, String to, String type) {
        return "cm://route?sll=" + point(fromLat, fromLon) + "&saddr=" + encode("Start") + "&dll=" + point(lat, lon)
                + "&daddr=" + encode(to.isEmpty() ? "Destination" : to) + "&type=" + type;
    }

    static String search(String query) {
        return "cm://search?query=" + encode(query);
    }

    private static String point(double lat, double lon) {
        return String.format(Locale.ROOT, "%.6f,%.6f", lat, lon);
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }

    /** The route in words, from the columns of CoMaps' navigation data ("" for none); null when it isn't navigating. */
    static String status(Function<String, String> column) {
        String state = column.apply("session_state");
        if (state.equals("RouteFinished")) return "The user has arrived.";
        if (state.equals("RouteBuilding") || state.equals("RouteRebuilding") || state.equals("RouteNeedsRebuild"))
            return "CoMaps is working out the route again.";
        if (!state.equals("OnRoute") && !state.equals("OffRoute")) return null;
        StringBuilder b = new StringBuilder(column.apply("dist_to_target")).append(" to go");
        try {
            long minutes = Math.round(Double.parseDouble(column.apply("total_time_seconds")) / 60);
            b.append(", about ").append(minutes < 60 ? Math.max(1, minutes) + " min" : minutes / 60 + " h " + minutes % 60 + " min");
        } catch (NumberFormatException ignored) {
        }
        b.append('.');
        String turn = turn(column.apply("car_direction"), column.apply("pedestrian_direction"));
        String street = column.apply("next_street"), far = column.apply("dist_to_turn");
        if (!turn.isEmpty() && !far.isEmpty()) {
            b.append(" Next: ").append(turn).append(" in ").append(far);
            if (!street.isEmpty()) b.append(" (").append(street).append(')');
            b.append('.');
        }
        if (state.equals("OffRoute")) b.append(" They have left the route.");
        return b.toString().replace('\u00a0', ' ');
    }

    /** "TURN_SHARP_LEFT" as "turn sharp left"; the walking one counts when the driving one says nothing. */
    private static String turn(String car, String walk) {
        String t = car.isEmpty() || car.equals("NO_TURN") ? walk : car;
        return t.equals("NO_TURN") ? "" : t.toLowerCase(Locale.ROOT).replace("round_about", "roundabout").replace('_', ' ');
    }
}
