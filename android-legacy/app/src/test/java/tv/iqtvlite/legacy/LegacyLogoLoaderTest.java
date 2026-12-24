package tv.iqtvlite.legacy;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LegacyLogoLoaderTest {
    private static final int LIMIT = 2 * 1024 * 1024;

    @Test public void allowsExactLimit() throws IOException {
        assertEquals(LIMIT, LegacyLogoLoader.readBytes(new ByteArrayInputStream(new byte[LIMIT])).length);
    }

    @Test(expected = IOException.class)
    public void rejectsUnknownLengthOverLimit() throws IOException {
        LegacyLogoLoader.readBytes(new ByteArrayInputStream(new byte[LIMIT + 1]));
    }

    @Test public void writeAtomicallyReplacesAndLeavesNoTempFiles() throws Exception {
        File dir = File.createTempFile("legacy-logo", "");
        assertTrue(dir.delete());
        assertTrue(dir.mkdirs());
        try {
            File target = new File(dir, "abc.img");
            assertTrue(LegacyLogoLoader.writeAtomically(target, new byte[]{1, 2, 3, 4}, 1L));
            assertEquals(4L, target.length());
            assertTrue(LegacyLogoLoader.writeAtomically(target, new byte[]{9, 8}, 2L));
            assertEquals(2L, target.length());
            File[] files = dir.listFiles();
            assertEquals("no lingering .tmp files", 1, files.length);
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }

    @Test public void pruneDiskDirEvictsOldestAndPreservesActiveTempFiles() throws Exception {
        File dir = File.createTempFile("legacy-logo-prune", "");
        assertTrue(dir.delete());
        assertTrue(dir.mkdirs());
        try {
            long now = 1_000_000L;
            File oldImg = new File(dir, "old.img");
            FileOutputStream o1 = new FileOutputStream(oldImg); o1.write(new byte[100]); o1.close();
            oldImg.setLastModified(now - 50_000L);

            File newImg = new File(dir, "new.img");
            FileOutputStream o2 = new FileOutputStream(newImg); o2.write(new byte[100]); o2.close();
            newImg.setLastModified(now - 10_000L);

            File activeTmp = new File(dir, "writing.1.tmp");
            FileOutputStream o3 = new FileOutputStream(activeTmp); o3.write(new byte[10]); o3.close();
            activeTmp.setLastModified(now - 2_000L);

            File staleTmp = new File(dir, "dead.2.tmp");
            FileOutputStream o4 = new FileOutputStream(staleTmp); o4.write(new byte[10]); o4.close();
            staleTmp.setLastModified(now - 200_000L);

            long reclaimed = LegacyLogoLoader.pruneDiskDir(dir, 120L, 120_000L, now);
            assertEquals(100L, reclaimed);
            assertFalse(oldImg.exists());
            assertTrue(newImg.exists());
            assertTrue(activeTmp.exists());
            assertFalse(staleTmp.exists());
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
    }
}
