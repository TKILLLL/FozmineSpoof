package org.phantam.fozminespoofcore.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MessageAndConfigReloadTest {

    @TempDir
    Path tempDir;

    private JavaPlugin plugin;
    private Logger testLogger;
    private List<LogRecord> records;
    private YamlConfiguration yamlConfig;

    @BeforeEach
    void setUp() throws Exception {
        DebugLogger.setDebugEnabled(false);

        Path messagesFile = tempDir.resolve("messages.yml");
        Files.writeString(messagesFile, "system:\n  prefix: \"&7[FozmineSpoof] \"\n  reload-success: \"&aReloaded!\"\n");

        records = new ArrayList<>();
        testLogger = Logger.getLogger("MessageAndConfigReloadTest-" + UUID.randomUUID());
        testLogger.setUseParentHandlers(false);
        testLogger.setLevel(Level.ALL);
        testLogger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        });

        yamlConfig = new YamlConfiguration();
        yamlConfig.set("debug", true);

        plugin = mock(JavaPlugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(testLogger);
        when(plugin.getConfig()).thenReturn(yamlConfig);
    }

    @AfterEach
    void tearDown() {
        DebugLogger.setDebugEnabled(false);
    }

    private long reloadLogCount() {
        return records.stream()
                .filter(r -> "[FozmineSpoof] Messages reloaded".equals(r.getMessage()))
                .count();
    }

    @Test
    @DisplayName("ConfigManager startup reloads messages.yml exactly once with DebugLogger already configured")
    void testConfigManagerReloadsMessagesOnceAndSetsDebugFirst() {
        ConfigManager configManager = new ConfigManager(plugin);

        assertEquals(1L, reloadLogCount(), "Startup must log 'Messages reloaded' exactly once");
        assertTrue(DebugLogger.isDebugEnabled(), "DebugLogger should be enabled from config.yml");
        assertTrue(
                records.stream().anyMatch(r -> r.getMessage() != null && r.getMessage().contains("MessageManager: reloaded")),
                "DebugLogger must be enabled BEFORE MessageManager.reload() runs"
        );
        assertTrue(configManager.getMessages().getMessage("system.reload-success").contains("Reloaded!"));

        // Explicit reloadAllConfigs() reloads messages once more
        configManager.reloadAllConfigs();
        assertEquals(2L, reloadLogCount());
    }

    @Test
    @DisplayName("MessageManager 1-arg constructor auto-loads once while autoLoad=false defers loading")
    void testMessageManagerAutoLoadConstructors() {
        MessageManager autoLoaded = new MessageManager(plugin);
        assertEquals(1L, reloadLogCount());
        assertTrue(autoLoaded.getOnlyMessage("system.reload-success").contains("Reloaded!"));

        MessageManager deferred = new MessageManager(plugin, false);
        assertEquals(1L, reloadLogCount(), "autoLoad=false must not reload in constructor");
        deferred.reload();
        assertEquals(2L, reloadLogCount());
    }
}
