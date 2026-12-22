package app.buddy.assistant;

import java.util.HashMap;
import java.util.Map;

/**
 * Checks the links and texts of MapLink, with no Android and no test library:
 *   javac -d /tmp/mt app/src/main/java/app/buddy/assistant/MapLink.java app/src/test/java/app/buddy/assistant/MapLinkTest.java
 *   java -cp /tmp/mt app.buddy.assistant.MapLinkTest
 */
public final class MapLinkTest {
    private static int failed;

    public static void main(String[] args) {
        java.util.Locale.setDefault(java.util.Locale.GERMANY); // (a decimal comma must not get into a link)
        same(MapLink.route(51.5, -0.12, 51.507351, -0.127758, "Café & Bar", "pedestrian"),
                "cm://route?sll=51.500000,-0.120000&saddr=Start&dll=51.507351,-0.127758&daddr=Caf%C3%A9%20%26%20Bar&type=pedestrian");
        same(MapLink.search("post office"), "cm://search?query=post%20office");
        same(MapLink.type("") + MapLink.type("bike") + MapLink.type("drive") + MapLink.type("fly"), "pedestrianbicyclevehiclenull");
        same("" + MapLink.valid(51, 0) + MapLink.valid(Double.NaN, Double.NaN) + MapLink.valid(91, 0), "truefalsefalse");
        same(status("session_state", "OnRoute", "dist_to_target", "1.2\u00a0km", "total_time_seconds", "905", "car_direction",
                "TURN_SHARP_LEFT", "dist_to_turn", "80\u00a0m", "next_street", "High St"),
                "1.2 km to go, about 15 min. Next: turn sharp left in 80 m (High St).");
        same(status("session_state", "OffRoute", "dist_to_target", "90 km", "total_time_seconds", "7260", "car_direction",
                "NO_TURN", "pedestrian_direction", "NO_TURN"), "90 km to go, about 2 h 1 min. They have left the route.");
        same(status("session_state", "RouteFinished"), "The user has arrived.");
        same(status("session_state", "RouteNotStarted"), null);
        same(status(), null);
        System.out.println(failed == 0 ? "all passed" : failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static String status(String... pairs) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return MapLink.status(k -> m.getOrDefault(k, ""));
    }

    private static void same(String got, String want) {
        if (java.util.Objects.equals(got, want)) return;
        failed++;
        System.out.println("FAILED\n  got  " + got + "\n  want " + want);
    }
}
