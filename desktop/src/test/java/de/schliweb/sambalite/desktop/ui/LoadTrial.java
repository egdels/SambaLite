package de.schliweb.sambalite.desktop.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import de.schliweb.sambalite.desktop.core.Connection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import org.junit.Test;

/** A big folder going down while the user goes on: the window keeps answering. */
public class LoadTrial extends Trial {

    private static final int FILES = 5000;

    @Test
    public void theWindowAnswersWhileThousandsOfFilesGoDown() throws Exception {
        Path big = server.resolve("Daten/Gross");
        Files.createDirectories(big);
        byte[] some = new byte[64 * 1024];
        for (int i = 0; i < FILES; i++) {
            Files.write(big.resolve("datei-" + i + ".bin"), some);
        }
        file(server.resolve("Musik"), "lied.mp3", "x");
        Connection daten = connection("Daten", "Daten", "");
        Connection musik = connection("Musik", "Musik", "");
        connect(daten);
        folderChosen = home;
        select("Gross");
        run(() -> window.downloadSelected());
        until("queued", () -> transfers.all().size() == FILES);

        long worst = 0;
        long end = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < end) {
            worst = Math.max(worst, ping());
            Thread.sleep(20);
        }
        long started = System.nanoTime();
        run(() -> window.connect(musik));
        until("other share listed", () -> window.items.size() == 1 && "lied.mp3".equals(window.items.get(0).name()));
        long switched = (System.nanoTime() - started) / 1_000_000;
        long done = transfers.all().stream().filter(t -> t.state() == de.schliweb.sambalite.desktop.core.Transfer.State.DONE).count();
        System.out.println("LOAD worst answer " + worst + " ms, switch " + switched + " ms, done so far " + done);
        assertTrue("the window stood still for " + worst + " ms", worst < 150);
        assertTrue("switching took " + switched + " ms", switched < 500);
        assertEquals(List.of("lied.mp3"), names());
    }

    /** How long the window's thread takes to get to something new. */
    private static long ping() throws InterruptedException {
        long start = System.nanoTime();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(latch::countDown);
        if (!latch.await(30, TimeUnit.SECONDS)) {
            return 30_000;
        }
        return (System.nanoTime() - start) / 1_000_000;
    }
}
