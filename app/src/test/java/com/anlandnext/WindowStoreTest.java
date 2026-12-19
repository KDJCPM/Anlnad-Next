package com.anlandnext;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** On-disk contract of the per-window {@code <id>.window} files. */
public class WindowStoreTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private static WindowStore.State sample() {
        WindowStore.State s = new WindowStore.State();
        s.opacity = 0.85f;
        s.windowScale = 1.25f;
        s.titleBarDp = 42;
        s.borderDp = 3;
        s.fullscreen = true;
        s.widthDp = 640;
        s.heightDp = 480;
        return s;
    }

    @Test public void encodesExactRequestedFormat() {
        assertEquals("#window\n"
                        + "OPACITY=0.850\n"
                        + "WINDOWG=1.250\n"
                        + "TITLE_BAR=42\n"
                        + "BORDER=3\n"
                        + "FSCREEN=1\n"
                        + "WIDTH=640\n"
                        + "HEIGHT=480\n",
                WindowStore.encode(sample()));
    }

    @Test public void writeThenReadRoundTripsEveryField() throws Exception {
        File dir = tmp.newFolder("windowc");
        assertTrue(WindowStore.writeFile(dir, 17, sample()));
        File f = new File(dir, "17.window");
        assertTrue(f.isFile());
        assertFalse(new File(dir, "17.window.tmp").exists());

        WindowStore.State got = WindowStore.readFile(f);
        assertNotNull(got);
        assertEquals(0.85f, got.opacity, 0.0001f);
        assertEquals(1.25f, got.windowScale, 0.0001f);
        assertEquals(42, got.titleBarDp);
        assertEquals(3, got.borderDp);
        assertTrue(got.fullscreen);
        assertEquals(640, got.widthDp);
        assertEquals(480, got.heightDp);
    }

    @Test public void readsHandWrittenFileAndClampsToSpec() throws Exception {
        File f = tmp.newFile("9.window");
        Files.write(f.toPath(), ("#window\n"
                + "OPACITY=0.05\n"
                + "WINDOWG=9\n"
                + "TITLE_BAR=8\n"
                + "BORDER=99\n"
                + "FSCREEN=0\n"
                + "WIDTH=100\n"
                + "HEIGHT=50\n").getBytes(StandardCharsets.UTF_8));
        WindowStore.State got = WindowStore.readFile(f);
        assertNotNull(got);
        assertEquals(0.3f, got.opacity, 0.0001f);
        assertEquals(1.5f, got.windowScale, 0.0001f);
        assertEquals(32, got.titleBarDp);
        assertEquals(8, got.borderDp);
        assertFalse(got.fullscreen);
        assertEquals(220, got.widthDp);
        assertEquals(160, got.heightDp);
    }

    @Test public void missingHeaderIsNotAWindowFile() throws Exception {
        File f = tmp.newFile("3.window");
        Files.write(f.toPath(), "OPACITY=0.5\nWIDTH=800\n".getBytes(StandardCharsets.UTF_8));
        assertNull(WindowStore.readFile(f));
        assertNull(WindowStore.readFile(new File(tmp.getRoot(), "missing.window")));
    }

    @Test public void defaultsSurviveMissingOrInvalidValues() throws Exception {
        File f = tmp.newFile("4.window");
        Files.write(f.toPath(), ("#window\n"
                + "OPACITY=NaN\n"
                + "WINDOWG=abc\n"
                + "FSCREEN=1\n").getBytes(StandardCharsets.UTF_8));
        WindowStore.State got = WindowStore.readFile(f);
        assertNotNull(got);
        assertEquals(0.9f, got.opacity, 0.0001f);
        assertEquals(1f, got.windowScale, 0.0001f);
        assertEquals(38, got.titleBarDp);
        assertEquals(1, got.borderDp);
        assertTrue(got.fullscreen);
        assertEquals(0, got.widthDp);
        assertEquals(0, got.heightDp);
    }

    @Test public void pruneDropsUnknownIdsTmpAndForeignNames() throws Exception {
        File dir = tmp.newFolder("windowc");
        assertTrue(WindowStore.writeFile(dir, 7, sample()));
        assertTrue(WindowStore.writeFile(dir, 8, sample()));
        File tmpFile = new File(dir, "9.window.tmp");
        assertTrue(tmpFile.createNewFile());
        File junk = new File(dir, "junk.window");
        assertTrue(junk.createNewFile());
        File other = new File(dir, "notes.txt");
        assertTrue(other.createNewFile());

        WindowStore.pruneDir(dir, new HashSet<>(Arrays.asList(7L)));

        assertTrue(new File(dir, "7.window").isFile());
        assertFalse(new File(dir, "8.window").exists());
        assertFalse(tmpFile.exists());
        assertFalse(junk.exists());
        assertTrue("unrelated files must be left alone", other.exists());
    }
}
