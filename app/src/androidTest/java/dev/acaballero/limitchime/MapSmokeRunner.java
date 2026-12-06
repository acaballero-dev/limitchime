package dev.acaballero.limitchime;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteDatabase;
import android.location.Location;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;

public class MapSmokeRunner extends Instrumentation {
    @Override public void onCreate(Bundle args) { super.onCreate(args); start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context c = getTargetContext();
            OfflineLimits.Companion.prepareBundled(c);
            if (c.getAssets().list("").length > 0) {
                for (String file : c.getAssets().list("")) {
                    if ("limitchime-offline.sqlite".equals(file)) {
                        check(OfflineLimits.Companion.isUsingBundled(c), "Pack included but not selected");
                        result.putString("bundle", "embedded pack auto-installed");
                    }
                }
            }
            File root = new File(c.getCacheDir(), "map-smoke-" + SystemClock.elapsedRealtime());
            check(root.mkdir(), "Could not create fixture directory");
            Context test = new ContextWrapper(c) {
                @Override public Context getApplicationContext() { return this; }
                @Override public File getNoBackupFilesDir() { return root; }
            };
            File input = new File(root, "fixture.sqlite");
            createFixture(input, false);
            install(test, input);
            try (OfflineLimits limits = new OfflineLimits(test)) {
                check(limits.lookup(fix(0, 3)) == null, "First fix must wait for confirmation");
                check(Integer.valueOf(30).equals(limits.lookup(fix(0, 3))), "Known limit did not confirm");
                check(limits.lookup(fix(0, 35)) == null, "Bad accuracy produced a limit");
                check(limits.lookup(fix(1, 3)) == null, "Out-of-coverage fix produced a limit");
            }
            createFixture(input, true);
            install(test, input);
            try (OfflineLimits limits = new OfflineLimits(test)) {
                check(limits.lookup(fix(0, 4)) == null && limits.lookup(fix(0, 4)) == null,
                    "Parallel 30/50 lanes produced a limit");
            }
            result.putString("map", "PASS: confirmation, weak GPS, out of coverage, parallel roads");
            TomTomPrefs tomTom = new TomTomPrefs(c);
            if (!tomTom.getHasKey()) {
                check(!tomTom.getEnabled(), "TomTom was enabled without a key");
                check(!tomTom.save("x"), "Invalid key accepted");
                String fixtureKey = "fixtureNotARealApiKey12345";
                try {
                    check(tomTom.save(fixtureKey), "Could not store test key");
                    check(fixtureKey.equals(tomTom.readKey()), "Could not read test key back");
                    check(!tomTom.getEnabled(), "Saving a key enabled GPS sharing");
                    check(!tomTom.getPreferences().getAll().containsValue(fixtureKey), "Test key saved in plaintext");
                    tomTom.toggle(true);
                    check(tomTom.getEnabled(), "Explicit opt in did not enable");
                    tomTom.toggle(false);
                    check(!tomTom.getEnabled(), "Opt out did not disable");
                } finally {
                    tomTom.forget();
                }
                check(!tomTom.getHasKey() && tomTom.readKey() == null, "Deleted test key still present");
                result.putString("tomtomKey", "PASS: encrypted storage, explicit consent, deletion");
            }
            result.putString("tomtomMock", TomTomSmoke.run());
            result.putString("audio", SoundSmokeChecks.run(c));
            result.putString("movingRoute", MovingRouteSmoke.run(c,root));
            result.putString("overlay", OverlaySmoke.run(c));
            finish(Activity.RESULT_OK, result);
        } catch (Exception | AssertionError error) {
            result.putString("error", error.toString());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void createFixture(File path, boolean parallel) {
        if (path.exists()) path.delete();
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(path.getAbsolutePath(), null,
                SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            db.execSQL("PRAGMA application_id=1279479629");
            db.execSQL("PRAGMA user_version=1");
            db.execSQL("CREATE TABLE segments(id INTEGER PRIMARY KEY,road INTEGER,ax REAL,ay REAL,bx REAL,by REAL,f INTEGER,b INTEGER,direction INTEGER)");
            db.execSQL("CREATE TABLE tiles(x INTEGER,y INTEGER,segment INTEGER)");
            db.execSQL("CREATE INDEX tiles_by_position ON tiles(x,y,segment)");
            db.execSQL("INSERT INTO segments VALUES (1,1,-0.0008,0,0.0008,0,30,30,0)");
            db.execSQL("INSERT INTO tiles VALUES (0,0,1),(-1,0,1)");
            if (parallel) {
                db.execSQL("INSERT INTO segments VALUES (2,2,-0.0008,0.00005,0.0008,0.00005,50,50,0)");
                db.execSQL("INSERT INTO tiles VALUES (0,0,2),(-1,0,2)");
            }
        }
    }

    private static void install(Context context, File input) throws Exception {
        try (FileInputStream f = new FileInputStream(input)) {
            OfflineLimits.Companion.install(context, f);
        }
    }

    private static Location fix(double lat, float accuracy) {
        Location location = new Location("test");
        location.setLatitude(lat);
        location.setLongitude(0);
        location.setAccuracy(accuracy);
        location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        return location;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
