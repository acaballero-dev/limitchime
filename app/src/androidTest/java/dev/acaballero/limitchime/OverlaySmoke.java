package dev.acaballero.limitchime;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.WindowManager;
import java.util.HashSet;
import java.util.Set;

public final class OverlaySmoke {
    public static String run(Context context) {
        SharedPreferences scratch = context.getSharedPreferences("limitchime_overlay_smoke_only", Context.MODE_PRIVATE);
        scratch.edit().clear().putInt("overlay_width_dp", 247).putInt("overlay_x_px", 40).commit();
        OverlayPrefs prefs = new OverlayPrefs(scratch);
        try {
            OverlayStyle legacy = prefs.load();
            check(legacy.getWidthDp() == 247 && legacy.getHeightDp() == 96 && prefs.x(200, 8)==40,"legacy geometry");
            OverlayStyle paper = OverlayPreset.PAPER.getModel();
            prefs.savePlacement(paper,80,100,100,400);
            check(prefs.load().equals(paper.safe()),"preset persistence");
            check(prefs.x(40,0)==32 && prefs.y(200,0)==50,"normalized orientation anchor");
            prefs.reset();
            check(prefs.load().equals(new OverlayStyle()) && prefs.x(130,100)==100,"reset clears placement and appearance");

            OverlayGeometry huge = new OverlayGeometry(-42,480,1400,800).inBounds(910,710,1f);
            check(huge.getX()==0 && huge.getY()==0 && huge.getWidth()==910 && huge.getHeight()==710,"viewport rather than arbitrary cap");
            OverlayGeometry small = new OverlayGeometry(1_000,1_000,82,42).inBounds(450,900,1f);
            check(small.getWidth()==82 && small.getHeight()==42 && small.getX()==368 && small.getY()==858,"independent compact dimensions + reachable");

            OverlayWindowPolicy rules = OverlayWindowPolicy.INSTANCE;
            check((rules.flags(false) & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)!=0,"locked: touch-through flag");
            check((rules.flags(true) & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)==0,"editing: touchable");
            check(rules.opacity(100,.65f,false) < .65f,"locked: Android device opacity cap");
            check(rules.opacity(20,.65f,false)==.2f && rules.opacity(20,.65f,true)==1f,"custom alpha and edit mode");

            OverlayFace renderer = new OverlayFace(context);
            Set<Integer> backgrounds = new HashSet<>();
            DriveState mock = new DriveState(true,126,120,false,false,null,null,null,null,false,null,null);
            DriveState unknown = new DriveState(true,36,null,false,false,null,null,45,null,false,null,null);
            for (OverlayPreset preset : OverlayPreset.values()) {
                OverlayStyle model = preset.getModel().safe();
                backgrounds.add(model.getBackground());
                for (int[] size : new int[][] {{82,42},{198,77},{108,262},{600,48},{340,680}}) {
                    Bitmap b = Bitmap.createBitmap(size[0],size[1],Bitmap.Config.ARGB_8888);
                    try {
                        renderer.draw(new Canvas(b),size[0],size[1],1f,model,mock,false);
                        int red = 0, text = 0;
                        for (int y=0;y<size[1];y++) for (int x=0;x<size[0];x++) {
                            int color = b.getPixel(x,y);
                            if (color==0xffab3024) red++;
                            if (color==model.getForeground()) text++;
                        }
                        check(red>8 && text>8,"legible speed and sign: "+preset+" at "+size[0]+"×"+size[1]);
                        b.eraseColor(0);
                        renderer.draw(new Canvas(b),size[0],size[1],1f,model,unknown,false);
                        int fakeSigns = 0;
                        for (int y=0;y<size[1];y++) for (int x=0;x<size[0];x++)
                            if (b.getPixel(x,y)==0xffab3024) fakeSigns++;
                        check(fakeSigns==0,"unknown limit must not draw a speed sign");
                    } finally { b.recycle(); }
                }
            }
            check(backgrounds.size()==OverlayPreset.values().length,"visually different preset palettes");
            OverlayStyle repaired = paper.withColors(0xffbbbbaa,0xffbbbbaa);
            check(OverlayStyle.Companion.contrast(repaired.getBackground(),repaired.getForeground())>=4.5,"contrast repair");
            return "PASS: five popup styles at five aspect sizes, unknown-limit display, legacy + persistence, viewport clamp, Android passthrough policy";
        } finally { scratch.edit().clear().commit(); }
    }

    private static void check(boolean pass, String message) {
        if (!pass) throw new IllegalStateException(message);
    }
}
