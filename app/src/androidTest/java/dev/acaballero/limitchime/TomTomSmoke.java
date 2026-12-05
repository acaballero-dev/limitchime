package dev.acaballero.limitchime;

import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic fixtures: no network call, credentials, or personal location. */
final class TomTomSmoke {
    static String run() throws Exception {
        List<TomFix> points = Arrays.asList(
            new TomFix(0, 0, 0, 1000), new TomFix(0, .00010, 0, 2000), new TomFix(0, .00020, 0, 3000));
        TomTomWire wire = TomTomWire.INSTANCE;
        JSONObject valid = fixture(points);
        check(Integer.valueOf(30).equals(wire.confirmedLimit(valid, points)), "did not use routeIndex");
        JSONObject mixed = fixture(points);
        route(mixed, 1).getJSONObject("speedLimits").put("value", 50);
        check(wire.confirmedLimit(mixed, points) == null, "mixed speed through change");
        JSONObject low = fixture(points);
        route(low, 2).put("confidence", .55);
        check(wire.confirmedLimit(low, points) == null, "low confidence");
        JSONObject units = fixture(points);
        route(units, 2).getJSONObject("speedLimits").put("unit", "mph");
        check(wire.confirmedLimit(units, points) == null, "unsupported unit");
        JSONObject advisory = fixture(points);
        route(advisory, 2).getJSONObject("speedLimits").put("type", "Recommended");
        check(wire.confirmedLimit(advisory, points) == null, "advisory limit");
        JSONObject offroad = fixture(points);
        offroad.getJSONArray("projectedPoints").getJSONObject(2).getJSONObject("properties").put("snapResult", "OffRoad");
        check(wire.confirmedLimit(offroad, points) == null, "off-road position");
        JSONObject badProjection = fixture(points);
        badProjection.getJSONArray("projectedPoints").getJSONObject(2).getJSONObject("geometry")
            .put("coordinates", new JSONArray().put(.0003).put(.0002));
        check(wire.confirmedLimit(badProjection, points) == null, "distant projection");
        JSONObject badIndex = fixture(points);
        badIndex.getJSONArray("projectedPoints").getJSONObject(2).getJSONObject("properties").put("routeIndex", 4);
        check(wire.confirmedLimit(badIndex, points) == null, "bad route index");
        JSONObject fraction = fixture(points);
        route(fraction, 2).getJSONObject("speedLimits").put("value", 30.1);
        check(wire.confirmedLimit(fraction, points) == null, "fraction rounded");
        JSONObject privateRoad = fixture(points);
        route(privateRoad, 2).put("privateRoad", true);
        check(wire.confirmedLimit(privateRoad, points) == null, "private road");
        check(wire.httpStatus(401) == TomTomStatus.AUTH && wire.httpStatus(403) == TomTomStatus.AUTH &&
            wire.httpStatus(429) == TomTomStatus.QUOTA && wire.httpStatus(503) == TomTomStatus.NETWORK,
            "API status handling");
        String url = wire.endpoint("fixtureNotARealApiKey12345").toExternalForm();
        JSONObject body = new JSONObject(wire.body(points));
        check(url.startsWith("https://api.tomtom.com/snapToRoads/1?") && !url.contains("&points=") &&
            !url.contains("&headings=") && body.getJSONArray("points").length() == 3, "request shape");
        return "PASS: correct routeIndex; mixed, inaccurate, private, advisory, wrong units and invalid projections rejected; TLS POST and error status";
    }

    private static JSONObject fixture(List<TomFix> input) throws Exception {
        JSONArray points = new JSONArray();
        for (int i = 0; i < input.size(); i++) {
            TomFix p = input.get(i);
            points.put(new JSONObject().put("geometry", new JSONObject().put("type", "Point")
                .put("coordinates", new JSONArray().put(p.getLon()).put(p.getLat())))
                .put("properties", new JSONObject().put("routeIndex", i == 0 ? 1 : 2).put("snapResult", "Matched")));
        }
        JSONArray route = new JSONArray();
        for (int i : new int[]{120, 30, 30}) {
            route.put(new JSONObject().put("properties", new JSONObject().put("elementType", "Road")
                .put("confidence", .95).put("privateRoad", false)
                .put("speedLimits", new JSONObject().put("unit", "kmph").put("type", "Maximum").put("value", i))));
        }
        return new JSONObject().put("projectedPoints", points).put("route", route);
    }
    private static JSONObject route(JSONObject fixture, int index) throws Exception {
        return fixture.getJSONArray("route").getJSONObject(index).getJSONObject("properties");
    }
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
