package com.anlandnext.terminal;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EnvConfigTest {
    @Test public void defaultPathIsTheDroidspacesEnvFile() {
        assertEquals("/data/user/0/com.anlandnext/files/env.conf",
                EnvConfig.DEFAULT_PATH);
    }

    @Test public void shellExportQuotesValuesForProfileD() {
        String out = EnvConfig.shellExport(
                "# comment\nFOO=bar baz\nQUOTED=\"q v\"\nSINGLE='s'\n"
                        + "export EXP=1\nBAD KEY=no\n");
        assertTrue(out.contains("export FOO='bar baz'\n"));
        assertTrue(out.contains("export QUOTED='q v'\n"));
        assertTrue(out.contains("export SINGLE='s'\n"));
        assertTrue(out.contains("export EXP='1'\n"));
        assertTrue(EnvConfig.shellExport("A=x'y\n").contains("export A='x'\\''y'\n"));
        assertFalse(out.contains("BAD KEY"));
    }

    @Test public void defaultContentIsOneAssignmentPerLine() {
        String[] lines = EnvConfig.DEFAULT_CONTENT.trim().split("\n");
        assertEquals(6, lines.length);
        for (String line : lines) {
            assertTrue(line, line.matches("[A-Za-z_][A-Za-z0-9_]*=.*"));
            // -E parses one assignment per line; no legacy "A=1 B=2" form.
            assertFalse(line, line.matches(".*\\s+[A-Za-z_][A-Za-z0-9_]*=.*"));
        }
    }
}
