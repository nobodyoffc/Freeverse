package fapi;

import data.feipData.Service;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The balance database's LOCK file: an old one left by an earlier run is reopened over as it is,
 * and one held by another running process makes the open fail without touching that process's
 * files (it used to be deleted by age, letting two servers share one database).
 */
class FapiBalanceLockTest {

    private static final String FID = "FTpL6L2X9owmwKnCgPDQapL7MzfPfLkQmh";
    private static final String SID = "balance-lock-test";

    private static FapiBalanceManager open(Path dir) {
        Service service = new Service();
        service.setId(SID);
        service.setPricePerKB("0");
        return new FapiBalanceManager(service, dir.toString(), FID, SID, null, null);
    }

    private static File dbFolder(Path dir) {
        return dir.resolve(FID + "_" + SID + "_fapi_balance").toFile();
    }

    @Test
    void anOldLockFileFromAnEarlierRunIsReopenedOverAndKept() throws Exception {
        Path dir = Files.createTempDirectory("balance_lock");
        open(dir).close();
        File lock = new File(dbFolder(dir), "LOCK");
        assertTrue(lock.exists(), "LevelDB leaves its LOCK file behind on close");
        assertTrue(lock.setLastModified(System.currentTimeMillis() - 24 * 3600_000L));

        FapiBalanceManager reopened = open(dir);
        try {
            assertTrue(lock.exists(), "reopened over the old LOCK file, not by deleting it");
        } finally {
            reopened.close();
        }
    }

    @Test
    void aLockHeldByAnotherProcessFailsTheOpenAndLeavesItsFilesAlone() throws Exception {
        Path dir = Files.createTempDirectory("balance_lock");
        open(dir).close();
        File folder = dbFolder(dir);
        File lock = new File(folder, "LOCK");
        assertTrue(lock.setLastModified(System.currentTimeMillis() - 24 * 3600_000L),
                "old enough that the former age check would have deleted it");
        File[] logsBefore = folder.listFiles((d, n) -> n.endsWith(".log"));
        assertNotNull(logsBefore);
        assertTrue(logsBefore.length > 0);

        String java = ProcessHandle.current().info().command().orElse("java");
        Process holder = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                FapiBalanceLockTest.class.getName(), lock.getAbsolutePath())
                .redirectErrorStream(true).start();
        try {
            BufferedReader out = new BufferedReader(new InputStreamReader(holder.getInputStream()));
            assertEquals("locked", out.readLine(), "the other process holds the lock");

            IllegalStateException e = assertThrows(IllegalStateException.class, () -> open(dir));
            Throwable cause = e.getCause();
            assertNotNull(cause);
            assertTrue(cause.getMessage().contains("in use by another process"), cause.getMessage());
            assertTrue(lock.exists(), "the other process's LOCK file is kept");
            for (File log : logsBefore) {
                assertTrue(log.exists(), "its live log " + log.getName() + " is not 'recovered' away");
            }
        } finally {
            holder.getOutputStream().close(); // the holder exits when its stdin closes
            if (!holder.waitFor(10, TimeUnit.SECONDS)) holder.destroyForcibly();
        }

        open(dir).close(); // once that process has ended, the database opens normally
    }

    /** Child process: lock the file the way LevelDB does, say so, and hold it until stdin closes. */
    public static void main(String[] args) throws Exception {
        try (RandomAccessFile file = new RandomAccessFile(args[0], "rw");
             FileLock ignored = file.getChannel().lock()) {
            System.out.println("locked");
            System.out.flush();
            while (System.in.read() != -1) { /* wait */ }
        }
    }
}
