package io.github.zakuro.android;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Host-side checks of setup's jobs: one runs at a time in work folders of its own (ExaltSetup.Workspace), and a page made
 * again finds the running job's progress and result (ExaltHome.Work) instead of starting a second job. Run with the
 * platform android.jar on the classpath.
 */
public final class SetupJobCheck {
    static int checks;

    static void require(boolean ok, String what) { checks++; if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("setup-job-check-").toFile();
        try { workspace(root); } finally { GameImport.remove(root); }
        work();
        System.out.println("SetupJob: " + checks + " checks passed");
    }

    static void workspace(File root) throws Exception {
        File setup = new File(root, "setup"), card = new File(root, "card/.setup");
        // what an older version or a job the app was closed in left: goes when the next job begins
        File stale = new File(setup, "work/title.so");
        GameImport.mkdir(stale.getParentFile());
        Files.write(stale.toPath(), "old".getBytes(StandardCharsets.UTF_8));

        ExaltSetup.Workspace first = ExaltSetup.Workspace.begin(setup);
        require(!stale.exists(), "leftovers go when a job begins");
        require(first.dir.isDirectory() && first.dir.getParentFile().equals(setup), "the job has a folder of its own in setup");
        File onCard = first.onCard(card);
        require(onCard.isDirectory() && onCard.getParentFile().equals(card) && first.onCard(card).equals(onCard), "one folder on the card");
        try { ExaltSetup.Workspace.begin(setup); require(false, "a second job began beside the first"); }
        catch (IOException e) { require(ExaltSetup.BUSY.equals(e.getMessage()), "a second job is refused: " + e.getMessage()); }
        require(first.dir.isDirectory() && onCard.isDirectory(), "the refused job deleted nothing of the running one");
        first.end();
        require(!first.dir.exists() && !onCard.exists(), "a job's folders go when it ends");

        ExaltSetup.Workspace second = ExaltSetup.Workspace.begin(setup);
        require(!second.dir.equals(first.dir), "each job has its own folder");
        second.end();
    }

    /** The main thread: work posted to it runs when the check drains it. */
    static final BlockingQueue<Runnable> MAIN = new LinkedBlockingQueue<>();

    static void drain() { for (Runnable r; (r = MAIN.poll()) != null; ) r.run(); }

    static void work() throws Exception {
        List<String> shownA = new ArrayList<>(), shownB = new ArrayList<>();
        ExaltHome.Work.Page pageA = w -> shownA.add((w.done ? "done:" : "") + w.status);
        ExaltHome.Work.Page remade = w -> shownB.add((w.done ? "done:" : "") + w.status);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        ExaltHome.Work job = ExaltHome.Work.start(pageA, "A", "Starting…", MAIN::add, w -> {
            w.say("Copying");
            release.await();
            w.made = "00040000000A0500";
            finished.countDown();
            return "Set up";
        });
        require(job != null && shownA.contains("Starting…"), "the starting page shows the job");
        require(ExaltHome.Work.start(pageA, "A", "Again", MAIN::add, w -> "no") == null, "no second job while one runs");
        require(ExaltHome.Work.start(remade, "B", "Other", MAIN::add, w -> "no") == null, "nor from another page");

        // the page is made again (turned): the old one lets go, the new one finds the job
        ExaltHome.Work.detach(pageA);
        ExaltHome.Work.attach(remade, "A");
        require(shownB.size() == 1 && shownB.get(0).equals("Starting…"), "the page made again shows the running job: " + shownB);
        release.countDown();
        require(finished.await(5, TimeUnit.SECONDS), "the job finished");
        // the worker has posted its result once its task returned; wait for the post to land
        long deadline = System.currentTimeMillis() + 5000;
        while (!shownB.contains("done:Set up") && System.currentTimeMillis() < deadline) { drain(); Thread.sleep(5); }
        require(shownB.contains("Copying") && shownB.contains("done:Set up"), "progress and result reach the page made again: " + shownB);
        require(!shownA.contains("done:Set up"), "the old page gets nothing after it let go");
        require("00040000000A0500".equals(job.made), "the title set up is passed on");

        // a result nobody saw waits for its page, and only its page
        CountDownLatch done = new CountDownLatch(1);
        List<String> shownC = new ArrayList<>();
        ExaltHome.Work.Page pageC = w -> shownC.add((w.done ? "done:" : "") + w.status);
        ExaltHome.Work.start(pageC, "C", "Exporting", MAIN::add, w -> { done.countDown(); return "Exported"; });
        ExaltHome.Work.detach(pageC);
        require(done.await(5, TimeUnit.SECONDS), "the second job ran");
        Thread.sleep(50);
        drain();
        List<String> other = new ArrayList<>();
        ExaltHome.Work.attach(w -> other.add(w.status), "D");
        require(other.isEmpty(), "another page doesn't take the result");
        List<String> back = new ArrayList<>();
        ExaltHome.Work.attach(w -> back.add((w.done ? "done:" : "") + w.status), "C");
        require(back.equals(java.util.Collections.singletonList("done:Exported")), "the page made again gets the result it missed: " + back);
        require(ExaltHome.Work.start(pageC, "C", "Next", MAIN::add, w -> "ok") != null, "once seen, a new job can start");
        Thread.sleep(50);
        drain();
    }
}
