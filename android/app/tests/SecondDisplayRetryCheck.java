package io.github.zakuro.android;

/**
 * Host-side checks of when the bottom screen's display is tried again after a failure (Game.SecondDisplayRetry): a few
 * times, further apart each time, with one message per streak, a late failure of a replaced surface ignored, and a new
 * streak trying again. Run with the platform android.jar on the classpath.
 */
public final class SecondDisplayRetryCheck {
    static int checks;

    static void require(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) {
        Game.SecondDisplayRetry retry = new Game.SecondDisplayRetry();
        int first = retry.next();
        require(!retry.stale(first), "the latest surface's failure counts");
        require(retry.failed() == Game.SecondDisplayRetry.FIRST_DELAY_MS && retry.tell(), "the first failure tells and tries again soon");

        int second = retry.next();
        require(retry.stale(first) && !retry.stale(second), "a late failure of the replaced surface is ignored");
        long last = Game.SecondDisplayRetry.FIRST_DELAY_MS, total = last;
        for (int i = 2; i <= Game.SecondDisplayRetry.RETRIES; i++) {
            retry.next();
            long delay = retry.failed();
            require(delay >= last && delay <= Game.SecondDisplayRetry.MAX_DELAY_MS, "each try waits longer, up to the cap: " + delay);
            require(!retry.tell(), "one message per streak");
            last = delay; total += delay;
        }
        require(!retry.givenUp(), "still trying after " + Game.SecondDisplayRetry.RETRIES + " failures");
        retry.next();
        require(retry.failed() < 0 && retry.givenUp(), "the streak stops after its tries (" + total + " ms of waiting)");

        // a new foreground session or a display change: a new streak, tried at once, with its own message
        retry.reset();
        require(!retry.givenUp(), "a new streak tries again");
        retry.next();
        require(retry.failed() == Game.SecondDisplayRetry.FIRST_DELAY_MS && retry.tell(), "a new streak tells again");
        System.out.println("SecondDisplayRetry: " + checks + " checks passed");
    }
}
