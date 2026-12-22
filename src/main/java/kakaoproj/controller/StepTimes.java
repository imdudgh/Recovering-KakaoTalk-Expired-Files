package kakaoproj.controller;

import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

/** Adds up the time spent in each step. Safe to use from several threads. */
class StepTimes {
    enum Step {
        LIST("List files", false),
        DETECT("Detect types", true),
        PLAN("Plan names", false),
        READ_JPEG("Read JPEGs", true),
        EXIF("Edit EXIF", true),
        WRITE_JPEG("Write JPEGs", true),
        COPY("Copy other files", true),
        TIMESTAMP("Set file dates", true);

        final String label;
        final boolean threaded;

        Step(String label, boolean threaded) {
            this.label = label;
            this.threaded = threaded;
        }
    }

    private final LongAdder[] nanos = new LongAdder[Step.values().length];

    StepTimes() {
        for (int i = 0; i < nanos.length; i++) {
            nanos[i] = new LongAdder();
        }
    }

    /** Records the time since startNanos and returns the current time, to start the next step from. */
    long add(Step step, long startNanos) {
        long now = System.nanoTime();
        nanos[step.ordinal()].add(now - startNanos);
        return now;
    }

    /** Threaded steps are divided by the thread count, to show roughly how much each adds to the run. */
    String summary(int threads, long totalNanos) {
        StringBuilder text = new StringBuilder();
        text.append(String.format(Locale.ROOT, "Total %.2f s with %d threads. Approximate share of each step:%n",
                totalNanos / 1e9, threads));
        for (Step step : Step.values()) {
            double seconds = nanos[step.ordinal()].sum() / 1e9 / (step.threaded ? threads : 1);
            text.append(String.format(Locale.ROOT, "  %-17s %8.2f s  %3.0f%%%n",
                    step.label, seconds, 100 * seconds * 1e9 / totalNanos));
        }
        return text.toString();
    }
}
