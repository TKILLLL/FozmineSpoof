package org.phantam.fozminespoofcore.listener;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for static methods on PluginListInterceptor that require no Bukkit server.
 */
class PluginListInterceptorTest {

    // ---- isListCommand ----

    @Test
    @DisplayName("isListCommand: recognizes all canonical list command variants")
    void testIsListCommandVariants() {
        assertTrue(PluginListInterceptor.isListCommand("plugins"));
        assertTrue(PluginListInterceptor.isListCommand("pl"));
        assertTrue(PluginListInterceptor.isListCommand("bukkit:plugins"));
        assertTrue(PluginListInterceptor.isListCommand("bukkit:pl"));
        assertTrue(PluginListInterceptor.isListCommand("paper:plugins"));
        assertTrue(PluginListInterceptor.isListCommand("paper:pl"));
    }

    @Test
    @DisplayName("isListCommand: case-insensitive matching")
    void testIsListCommandCaseInsensitive() {
        assertTrue(PluginListInterceptor.isListCommand("PLUGINS"));
        assertTrue(PluginListInterceptor.isListCommand("Pl"));
        assertTrue(PluginListInterceptor.isListCommand("PAPER:PLUGINS"));
    }

    @Test
    @DisplayName("isListCommand: returns false for non-list commands")
    void testIsListCommandFalse() {
        assertFalse(PluginListInterceptor.isListCommand("version"));
        assertFalse(PluginListInterceptor.isListCommand("spawn"));
        assertFalse(PluginListInterceptor.isListCommand(""));
    }

    @Test
    @DisplayName("isListCommand: returns false for null")
    void testIsListCommandNull() {
        assertFalse(PluginListInterceptor.isListCommand(null));
    }

    // ---- isDetailCommand ----

    @Test
    @DisplayName("isDetailCommand: recognizes canonical detail command variants")
    void testIsDetailCommandVariants() {
        assertTrue(PluginListInterceptor.isDetailCommand("version"));
        assertTrue(PluginListInterceptor.isDetailCommand("ver"));
        assertTrue(PluginListInterceptor.isDetailCommand("about"));
        assertTrue(PluginListInterceptor.isDetailCommand("icanhasbukkit"));
        assertTrue(PluginListInterceptor.isDetailCommand("bukkit:version"));
        assertTrue(PluginListInterceptor.isDetailCommand("paper:ver"));
    }

    @Test
    @DisplayName("isDetailCommand: case-insensitive matching")
    void testIsDetailCommandCaseInsensitive() {
        assertTrue(PluginListInterceptor.isDetailCommand("VERSION"));
        assertTrue(PluginListInterceptor.isDetailCommand("About"));
    }

    @Test
    @DisplayName("isDetailCommand: returns false for non-detail commands")
    void testIsDetailCommandFalse() {
        assertFalse(PluginListInterceptor.isDetailCommand("plugins"));
        assertFalse(PluginListInterceptor.isDetailCommand(null));
    }

    // ---- matchesCustomFakeCommand ----

    @Test
    @DisplayName("matchesCustomFakeCommand: matches exact command without leading slash")
    void testMatchesCustomFakeCommandDirect() {
        assertTrue(PluginListInterceptor.matchesCustomFakeCommand("myserver", "myserver"));
    }

    @Test
    @DisplayName("matchesCustomFakeCommand: strips leading slash from configured command")
    void testMatchesCustomFakeCommandWithSlash() {
        assertTrue(PluginListInterceptor.matchesCustomFakeCommand("myserver", "/myserver"));
        assertTrue(PluginListInterceptor.matchesCustomFakeCommand("myserver", "///myserver"));
    }

    @Test
    @DisplayName("matchesCustomFakeCommand: case-insensitive comparison")
    void testMatchesCustomFakeCommandCaseInsensitive() {
        assertTrue(PluginListInterceptor.matchesCustomFakeCommand("myserver", "MyServer"));
    }

    @Test
    @DisplayName("matchesCustomFakeCommand: returns false for different commands")
    void testMatchesCustomFakeCommandFalse() {
        assertFalse(PluginListInterceptor.matchesCustomFakeCommand("spawn", "myserver"));
    }

    @Test
    @DisplayName("matchesCustomFakeCommand: returns false for null/blank inputs")
    void testMatchesCustomFakeCommandNullBlank() {
        assertFalse(PluginListInterceptor.matchesCustomFakeCommand(null, "cmd"));
        assertFalse(PluginListInterceptor.matchesCustomFakeCommand("cmd", null));
        assertFalse(PluginListInterceptor.matchesCustomFakeCommand("cmd", "   "));
    }

    // ---- stripLeadingSlashes ----

    @Test
    @DisplayName("stripLeadingSlashes: removes all leading slashes")
    void testStripLeadingSlashes() {
        assertEquals("plugins", PluginListInterceptor.stripLeadingSlashes("/plugins"));
        assertEquals("plugins", PluginListInterceptor.stripLeadingSlashes("///plugins"));
        assertEquals("plugins", PluginListInterceptor.stripLeadingSlashes("plugins"));
    }

    @Test
    @DisplayName("stripLeadingSlashes: returns empty string for null")
    void testStripLeadingSlashesNull() {
        assertEquals("", PluginListInterceptor.stripLeadingSlashes(null));
    }

    @Test
    @DisplayName("stripLeadingSlashes: returns empty string for all-slash input")
    void testStripLeadingSlashesAllSlashes() {
        assertEquals("", PluginListInterceptor.stripLeadingSlashes("///"));
    }

    // ---- formatPluginList ----

    @Test
    @DisplayName("formatPluginList: sorts plugins alphabetically case-insensitively")
    void testFormatPluginListSorted() {
        List<PluginListInterceptor.PluginEntry> entries = List.of(
                new PluginListInterceptor.PluginEntry("Zorro", true),
                new PluginListInterceptor.PluginEntry("alpha", true),
                new PluginListInterceptor.PluginEntry("Middle", true)
        );
        String result = PluginListInterceptor.formatPluginList(entries);
        // "alpha" should appear before "Middle" which should appear before "Zorro"
        int alphaIdx = result.indexOf("alpha");
        int middleIdx = result.indexOf("Middle");
        int zorroIdx = result.indexOf("Zorro");
        assertTrue(alphaIdx < middleIdx, "alpha should come before Middle");
        assertTrue(middleIdx < zorroIdx, "Middle should come before Zorro");
    }

    @Test
    @DisplayName("formatPluginList: enabled plugins use &a color code, disabled use &c")
    void testFormatPluginListColors() {
        List<PluginListInterceptor.PluginEntry> entries = List.of(
                new PluginListInterceptor.PluginEntry("EnabledPlugin", true),
                new PluginListInterceptor.PluginEntry("DisabledPlugin", false)
        );
        String result = PluginListInterceptor.formatPluginList(entries);
        // Raw format string uses &a for enabled and &c for disabled before colorize
        // After colorize these are replaced with §a and §c
        int disabledPluginIdx = result.indexOf("DisabledPlugin");
        int enabledPluginIdx = result.indexOf("EnabledPlugin");
        // The color char before each plugin name should differ
        assertTrue(disabledPluginIdx > 0);
        assertTrue(enabledPluginIdx > 0);
        // Check the character before the disabled plugin name is the red color code (§c)
        assertEquals('§', result.charAt(disabledPluginIdx - 2));
        assertEquals('c', result.charAt(disabledPluginIdx - 1));
    }

    @Test
    @DisplayName("formatPluginList: empty list returns a valid formatted string")
    void testFormatPluginListEmpty() {
        String result = PluginListInterceptor.formatPluginList(List.of());
        assertNotNull(result);
        assertTrue(result.contains("0"));
    }

    @Test
    @DisplayName("formatPluginList: count matches number of entries")
    void testFormatPluginListCount() {
        List<PluginListInterceptor.PluginEntry> entries = List.of(
                new PluginListInterceptor.PluginEntry("A", true),
                new PluginListInterceptor.PluginEntry("B", true),
                new PluginListInterceptor.PluginEntry("C", false)
        );
        String result = PluginListInterceptor.formatPluginList(entries);
        assertTrue(result.contains("3"), "Should show count of 3");
    }
}
