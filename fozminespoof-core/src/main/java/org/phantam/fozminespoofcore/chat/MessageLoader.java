package org.phantam.fozminespoofcore.chat;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Loads and provides random chat messages from the configured YAML file.
 * Uses atomic immutable list publication for lock-free thread-safe reads during reloads.
 */
public class MessageLoader {

    private final JavaPlugin plugin;
    private final Logger logger;
    private volatile List<String> messagePool = List.of();

    public MessageLoader(JavaPlugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
    }

    MessageLoader(Logger logger) {
        this.plugin = null;
        this.logger = (logger != null) ? logger : Logger.getLogger(MessageLoader.class.getName());
    }

    public void loadMessages() {
        if (plugin == null) {
            return;
        }
        try {
            DebugLogger.log(logger, "MessageLoader: loading messages...");
            ensureDefaultFileExists();

            File file = new File(plugin.getDataFolder(), "chats/random-messages.yml");
            YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
            List<String> messages = config.getStringList("random-messages");

            loadFromList(messages);

            DebugLogger.log(logger, "MessageLoader: loaded %d messages (from %d raw entries)",
                    messagePool.size(), messages != null ? messages.size() : 0);

            if (messagePool.isEmpty()) {
                logger.warning("[MessageLoader] No messages loaded! Bots will not be able to chat.");
                logger.warning("[MessageLoader] Please add at least one message to chats/random-messages.yml");
            } else {
                logger.info("[MessageLoader] Successfully loaded " + messagePool.size() + " chat messages.");
            }

        } catch (Exception e) {
            logger.severe("[MessageLoader] Failed to load chats/random-messages.yml: " + e.getMessage());
            e.printStackTrace();
        }
    }

    void loadFromList(List<String> messages) {
        List<String> valid = new ArrayList<>();
        if (messages != null) {
            for (String msg : messages) {
                if (msg != null && !msg.trim().isEmpty()) {
                    valid.add(msg);
                }
            }
        }
        this.messagePool = List.copyOf(valid);
    }

    public String getRandomMessage() {
        List<String> pool = this.messagePool;
        if (pool.isEmpty()) {
            DebugLogger.logFine(logger, "MessageLoader: getRandomMessage called but pool is empty");
            return null;
        }
        int index = ThreadLocalRandom.current().nextInt(pool.size());
        String msg = pool.get(index);
        DebugLogger.logFine(logger, "MessageLoader: selected message #%d: %s", index, msg);
        return msg;
    }

    int size() {
        return this.messagePool.size();
    }

    private void ensureDefaultFileExists() {
        File folder = new File(plugin.getDataFolder(), "chats");
        if (!folder.exists()) {
            folder.mkdirs();
        }

        File file = new File(plugin.getDataFolder(), "chats/random-messages.yml");
        if (!file.exists()) {
            plugin.saveResource("chats/random-messages.yml", false);
            logger.info("[MessageLoader] Created default random-messages.yml file.");
        }
    }
}
