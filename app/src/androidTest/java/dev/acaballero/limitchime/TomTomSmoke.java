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
        verifyRefresh();
        return "PASS: TLS and parsing guards; continuous simulated refresh at 38–60 km/h, new segment and turn invalidate";
    }

    static void verifyRefresh() {
        for (int speed : new int[]{38,44,48,50,55,60}) {
            double mps = speed / 3.6;
            OnlineLimitWindow known = new OnlineLimitWindow(30, new TomFix(0,0,90,0,4L));
            TomFix pending = null;
            long replyAt = 0, last = 0, first = -1;
            for (int sec=0; sec<=30; sec++) {
                long t = sec * 1000L;
                TomFix point = new TomFix(sec*mps/111195.,0,90,t,4L);
                if (pending!=null && t>=replyAt) {
                    known = new OnlineLimitWindow(30,pending);
                    pending=null;
                }
                check(known.expiresAt(point,t)!=null, "online limit gap at "+speed+" km/h at second "+sec);
                if (pending==null && TomTomRefresh.INSTANCE.due(last,t,known,point,mps)) {
                    check(t-last>=TomTomPrefs.MIN_INTERVAL_MS,"local interval exceeded");
                    if (first<0) first=t;
                    pending=point; last=t; replyAt=t+2_000;
                }
            }
            if (speed==50) check(first==7_000,"expected request before the 10s gap");
        }
        check(!TomTomRefresh.INSTANCE.due(0L, 4000, null,
            new TomFix(0,0,90,4000,4L), 12),"too early retry with no verified limit");
        check(!TomTomRefresh.INSTANCE.due(0L, 11999, null,
            new TomFix(0,0,90,11999,4L),12),"normal no-match throttle broken");
        OnlineLimitWindow known = new OnlineLimitWindow(30,new TomFix(0,0,90,0,4L));
        check(known.expiresAt(new TomFix(.0002,0,90,2000,5L),2000)==null,"new segment kept old limit");
        check(known.expiresAt(new TomFix(.0002,0,0,2000,4L),2000)==null,"turn kept old limit");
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
