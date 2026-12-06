package dev.acaballero.limitchime;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteDatabase;
import android.location.Location;
import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;

/** Moving samples in both sources, without a real route or any web request. */
public final class MovingRouteSmoke {
    static String run(Context app, File root) throws Exception {
        File dir = new File(root, "moving");
        check(dir.mkdir(), "could not create fixture directory");
        Context context = new ContextWrapper(app) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getNoBackupFilesDir() { return dir; }
        };
        File file = new File(dir,"moving.sqlite");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                SQLiteDatabase.CREATE_IF_NECESSARY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            db.execSQL("PRAGMA application_id=1279479629");
            db.execSQL("PRAGMA user_version=1");
            db.execSQL("CREATE TABLE segments(id INTEGER PRIMARY KEY,road INTEGER,ax REAL,ay REAL,bx REAL,by REAL,f INTEGER,b INTEGER,direction INTEGER)");
            db.execSQL("CREATE TABLE tiles(x INTEGER,y INTEGER,segment INTEGER)");
            db.execSQL("CREATE INDEX tiles_by_position ON tiles(x,y,segment)");
            db.execSQL("INSERT INTO segments VALUES (10,1,0,0,.00050,0,30,30,0),(20,2,.00050,0,.0010,0,NULL,NULL,0),(21,2,.0010,0,.00160,0,NULL,NULL,0)");
            db.execSQL("INSERT INTO tiles VALUES (0,0,10),(0,0,20),(0,0,21)");
        }
        try (FileInputStream in = new FileInputStream(file)) { OfflineLimits.Companion.install(context,in); }
        AlertGate gate = new AlertGate();
        AlertPattern pattern = new AlertPattern(AlertMode.COUNTED,1500,3);
        int[] metres = {8,16,30,44,51,63,76,90,104,118,132,147};
        int[] kmh =    {29,29,48,48,25,28,40,50,50,50,50,50};
        OnlineLimitWindow serviceReply = null;
        try (OfflineLimits osm = new OfflineLimits(context)) {
            for (int i=0; i<metres.length; i++) {
                long time = i*1000L;
                Location point = new Location("synthetic-moving");
                point.setLongitude(metres[i]/111195.0);
                point.setLatitude(0);
                point.setAccuracy(3);
                point.setBearing(90);
                point.setBearingAccuracyDegrees(3);
                point.setSpeed(kmh[i]/3.6f);
                if (i > 0) SystemClock.sleep(950);
                point.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
                Integer limit = osm.lookup(point);
                Long road = osm.getUnambiguousRoad();
                TomFix fix = new TomFix(point.getLongitude(), 0, 90, time, road);
                if (i==6) {
                    check(limit == null && Long.valueOf(2).equals(road),"online sample not on missing-limit road");
                    serviceReply = new OnlineLimitWindow(40, fix);
                }
                if (limit == null && serviceReply != null && serviceReply.expiresAt(fix,time)!=null)
                    limit = serviceReply.getSpeed();
                AlertGate.Decision decision = gate.decide(kmh[i],limit,4,pattern,true,time);
                if (i==3) check(limit == 30 && decision==AlertGate.Decision.CHIME,"moving OSM excess did not warn");
                if (i==4) check(decision==AlertGate.Decision.SILENCE,"slowing down did not silence alert");
                if (i==8) check(limit == 40 && decision==AlertGate.Decision.CHIME,"moving TomTom excess did not warn");
                if (i>=9) check(limit == 40,"moving TomTom limit disappeared during a refresh window");
            }
        }
        double lon = 145/111195.0;
        check(serviceReply.expiresAt(new TomFix(lon,0,90,13000,2L),13000)!=null,"same OSM road failed beyond the old five-second window");
        check(serviceReply.expiresAt(new TomFix(lon,0,90,13000,3L),13000)==null,"kept online reading on different OSM road");
        check(serviceReply.expiresAt(new TomFix(lon,0,0,13000,2L),13000)==null,"kept online reading after a turn");
        check(serviceReply.expiresAt(new TomFix(lon,0,90,19500,2L),19500)==null,"kept expired reading");
        return "PASS: moving 12-fix route; OSM and simulated TomTom warn; same-road geometry, slowing, turn and expiry checked";
    }
    private static void check(boolean ok,String message) { if (!ok) throw new AssertionError(message); }
}
