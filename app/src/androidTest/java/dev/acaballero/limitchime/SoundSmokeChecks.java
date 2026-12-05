package dev.acaballero.limitchime;

import android.content.Context;
import android.content.SharedPreferences;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Runs without the live GPS service or playing audio. */
public final class SoundSmokeChecks {
    public static String run(Context context) throws Exception {
        SharedPreferences testPrefs = context.getSharedPreferences("limitchime_sound-smoke-only", Context.MODE_PRIVATE);
        testPrefs.edit().clear().commit();
        try {
            Method save = find("savePattern", 2);
            Method load = find("loadPattern", 1);
            AlertPattern counted = new AlertPattern(AlertMode.COUNTED, 2_000, 3);
            save.invoke(DriveService.Companion, testPrefs, counted);
            Object stored = load.invoke(DriveService.Companion, testPrefs);
            if (!counted.equals(stored)) throw new IllegalStateException("Sound pattern did not persist.");
            AlertGate gate = new AlertGate();
            List<Integer> ticks = new ArrayList<>();
            for (int tick = 0; tick < 10; tick++)
                if (gate.sample(54, 50, 4, counted, tick * 1000L)) ticks.add(tick);
            if (!ticks.equals(Arrays.asList(1, 3, 5))) throw new IllegalStateException("Unexpected repeat cadence: " + ticks);
            if (gate.decide(50, 50, 4, counted, true, 10_000) != AlertGate.Decision.SILENCE)
                throw new IllegalStateException("Dropping below threshold did not stop sound.");
            AlertGate.Companion thresholds = AlertGate.Companion;
            if (thresholds.threshold(30, thresholds.marginForPercent(30, 10)) != 33 ||
                thresholds.threshold(50, thresholds.marginForPercent(50, 10)) != 55 ||
                thresholds.threshold(50, thresholds.marginForPercent(50, 5)) != 53 ||
                thresholds.threshold(120, thresholds.marginForPercent(120, 30)) != 156 ||
                thresholds.threshold(50, thresholds.marginForPercent(50, 0)) != 51 ||
                thresholds.threshold(50, 4) != 54)
                throw new IllegalStateException("Margin units or rounding are incorrect.");
            AlertPattern fractional = new AlertPattern(AlertMode.COUNTED, 1_500, 3);
            save.invoke(DriveService.Companion, testPrefs, fractional);
            if (!fractional.equals(load.invoke(DriveService.Companion, testPrefs)))
                throw new IllegalStateException("Decimal interval did not persist.");
            AlertGate timer = new AlertGate();
            if (timer.sample(55, 50, 0, fractional, 0) || timer.repeatWithoutNewSample(800) != AlertGate.Decision.NONE ||
                !timer.sample(55, 50, 0, fractional, 1000) ||
                timer.repeatWithoutNewSample(2499) != AlertGate.Decision.NONE ||
                timer.repeatWithoutNewSample(2500) != AlertGate.Decision.CHIME ||
                timer.repeatWithoutNewSample(4000) != AlertGate.Decision.CHIME ||
                timer.repeatWithoutNewSample(5500) != AlertGate.Decision.NONE)
                throw new IllegalStateException("Fractional cadence or repeat count incorrect.");
            AlertGate stale = new AlertGate();
            stale.sample(55, 50, 0, fractional, 0);
            stale.sample(55, 50, 0, fractional, 1000);
            if (stale.repeatWithoutNewSample(7500) != AlertGate.Decision.NONE)
                throw new IllegalStateException("Timer extended stale GPS data.");
            AlertGate stopped = new AlertGate();
            stopped.sample(55, 50, 0, fractional, 0);
            stopped.sample(55, 50, 0, fractional, 1000);
            stopped.decide(49, 50, 0, fractional, true, 1100);
            if (stopped.nextRepeatAt() != null || stopped.repeatWithoutNewSample(2500) != AlertGate.Decision.NONE)
                throw new IllegalStateException("Repeats continued below the threshold.");
            return "PASS: decimal timing and persistence, percentage margin, no repeat after slow or stale GPS";
        } finally { testPrefs.edit().clear().commit(); }
    }

    private static Method find(String prefix, int count) throws NoSuchMethodException {
        for (Method method : DriveService.Companion.getClass().getMethods())
            if (method.getName().startsWith(prefix) && method.getParameterCount() == count) return method;
        throw new NoSuchMethodException(prefix);
    }
}
