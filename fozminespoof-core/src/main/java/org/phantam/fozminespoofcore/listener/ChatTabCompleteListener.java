package org.phantam.fozminespoofcore.listener;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.TabCompleteEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tab Completion Listener for the AI Help Bot ({@code ai-help.bot-name}).
 * Synchronizes modern MC 1.19.1+ client-side chat completions ({@code @FozmineBot}) via Paper's
 * {@code Player#addCustomChatCompletions} (with Spigot-safe reflection fallback) and augments
 * {@code /msg} tab-completion when AI chat mode and ai-help are active.
 */
public class ChatTabCompleteListener implements Listener {

    private final FozmineSpoofCore plugin;
    private final Map<UUID, Set<String>> appliedCustomCompletions = new ConcurrentHashMap<>();

    private static final Method ADD_CUSTOM_COMPLETIONS_METHOD = resolvePlayerCompletionsMethod("addCustomChatCompletions");
    private static final Method REMOVE_CUSTOM_COMPLETIONS_METHOD = resolvePlayerCompletionsMethod("removeCustomChatCompletions");

    private static final Set<String> PM_COMMANDS = Set.of(
            "msg", "tell", "w", "whisper", "pm", "m", "emsg", "etell", "ewhisper", "t"
    );

    private static final List<String> FALLBACK_QUESTION_STARTERS = List.of(
            "gameplay", "shop", "discord", "how to", "what is", "where is", "help", "rules", "donate"
    );

    public ChatTabCompleteListener(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    /**
     * Synchronizes {@code @<helpBotName>} custom chat completions for all online real players.
     * Safe to invoke after startup, helper bot spawn/despawn, and {@code /fp reload}.
     */
    public void syncChatCompletionsForAllPlayers() {
        if (plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            try {
                Bukkit.getScheduler().runTask(plugin, this::syncChatCompletionsForAllPlayers);
            } catch (IllegalPluginAccessException ignored) {
                // Plugin disabled concurrently
            }
            return;
        }

        Set<String> desired = computeDesiredCustomCompletions();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player == null || !player.isOnline() || isBotPlayer(player)) {
                continue;
            }
            syncChatCompletionsForPlayer(player, desired);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player == null || isBotPlayer(player)) {
            return;
        }
        syncChatCompletionsForPlayer(player, computeDesiredCustomCompletions());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            appliedCustomCompletions.remove(player.getUniqueId());
        }
    }

    private Set<String> computeDesiredCustomCompletions() {
        AiConfig aiConfig = plugin.getAiConfig();
        if (aiConfig == null || !aiConfig.isEnabled() || !aiConfig.isAiHelpEnabled()) {
            return Collections.emptySet();
        }
        String helpBotName = aiConfig.getAiHelpBotName();
        if (helpBotName == null || helpBotName.isBlank()) {
            return Collections.emptySet();
        }
        if (plugin.getFakePlayerManager() == null || !plugin.getFakePlayerManager().isBotOnline(helpBotName)) {
            return Collections.emptySet();
        }
        String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";
        String suggestion = tagPrefix.isEmpty() ? helpBotName : tagPrefix + helpBotName;
        return Set.of(suggestion);
    }

    private void syncChatCompletionsForPlayer(Player player, Set<String> desired) {
        UUID uuid = player.getUniqueId();
        Set<String> previous = appliedCustomCompletions.getOrDefault(uuid, Collections.emptySet());

        Set<String> toRemove = new LinkedHashSet<>();
        for (String oldEntry : previous) {
            if (!desired.contains(oldEntry)) {
                toRemove.add(oldEntry);
            }
        }
        Set<String> toAdd = new LinkedHashSet<>();
        for (String newEntry : desired) {
            if (!previous.contains(newEntry)) {
                toAdd.add(newEntry);
            }
        }

        if (!toRemove.isEmpty()) {
            invokeCustomCompletions(REMOVE_CUSTOM_COMPLETIONS_METHOD, player, toRemove);
        }
        if (!toAdd.isEmpty()) {
            invokeCustomCompletions(ADD_CUSTOM_COMPLETIONS_METHOD, player, toAdd);
        }

        if (desired.isEmpty()) {
            appliedCustomCompletions.remove(uuid);
        } else {
            appliedCustomCompletions.put(uuid, Set.copyOf(desired));
        }
    }

    private void invokeCustomCompletions(Method method, Player player, Collection<String> entries) {
        if (method == null || player == null || entries == null || entries.isEmpty()) {
            return;
        }
        try {
            method.invoke(player, entries);
        } catch (NoSuchMethodError | UnsupportedOperationException ignored) {
            // Spigot / non-Paper runtimes without custom chat completion packet support
        } catch (Exception e) {
            if (plugin != null && plugin.getLogger() != null) {
                DebugLogger.logFine(plugin.getLogger(), "ChatTabComplete: custom completion sync skipped: %s", e.getMessage());
            }
        }
    }

    private static Method resolvePlayerCompletionsMethod(String methodName) {
        try {
            return Player.class.getMethod(methodName, Collection.class);
        } catch (NoSuchMethodException | SecurityException e) {
            return null;
        }
    }

    private boolean isBotPlayer(Player player) {
        if (player == null) return true;
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(player.getUniqueId()))
                || player.hasMetadata("NPC")
                || (plugin.getFakePlayerManager() != null && plugin.getFakePlayerManager().isBotOnline(player.getName()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTabComplete(TabCompleteEvent event) {
        if (!(event.getSender() instanceof Player)) return;

        AiConfig aiConfig = plugin.getAiConfig();
        if (aiConfig == null || !aiConfig.isEnabled() || !aiConfig.isAiHelpEnabled()) {
            return;
        }

        String helpBotName = aiConfig.getAiHelpBotName();
        if (helpBotName == null || helpBotName.isBlank()) {
            return;
        }

        if (plugin.getFakePlayerManager() == null || !plugin.getFakePlayerManager().isBotOnline(helpBotName)) {
            return;
        }

        String buffer = event.getBuffer();
        if (buffer == null) return;

        String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";

        if (buffer.startsWith("/")) {
            handlePrivateMessageTab(event, buffer, helpBotName);
            return;
        }

        handlePublicChatTab(event, buffer, tagPrefix, helpBotName, aiConfig);
    }

    void handlePublicChatTab(TabCompleteEvent event, String buffer, String tagPrefix, String helpBotName, AiConfig aiConfig) {
        String afterPrefix;
        if (tagPrefix.isEmpty()) {
            int botMatchStart = findTrailingEmptyPrefixMentionStart(buffer, helpBotName);
            if (botMatchStart != -1) {
                afterPrefix = buffer.substring(botMatchStart);
            } else {
                int lastSpace = buffer.lastIndexOf(' ');
                afterPrefix = (lastSpace == -1) ? buffer : buffer.substring(lastSpace + 1);
            }
        } else {
            int lastPrefixIndex = buffer.lastIndexOf(tagPrefix);
            if (lastPrefixIndex == -1) {
                return;
            }
            // Do not trigger inside an email or mid-word token (must be at start or preceded by whitespace)
            if (lastPrefixIndex > 0 && !Character.isWhitespace(buffer.charAt(lastPrefixIndex - 1))) {
                return;
            }
            afterPrefix = buffer.substring(lastPrefixIndex);
        }

        int spaceIndex = afterPrefix.indexOf(' ');

        if (spaceIndex == -1) {
            String token = tagPrefix.isEmpty() ? afterPrefix : afterPrefix.substring(tagPrefix.length());
            String tokenLower = token.toLowerCase(Locale.ROOT);

            String fullTag = tagPrefix + helpBotName;
            if (helpBotName.toLowerCase(Locale.ROOT).startsWith(tokenLower)) {
                List<String> merged = mergeCompletions(event.getCompletions(), List.of(fullTag));
                event.setCompletions(merged);
                DebugLogger.logFine(plugin.getLogger(), "ChatTabComplete: suggested AI Help Bot tag '%s'", fullTag);
            }
            return;
        }

        String mentionedBotWithPrefix = afterPrefix.substring(0, spaceIndex);
        String mentionedBotName = tagPrefix.isEmpty()
                ? mentionedBotWithPrefix
                : (mentionedBotWithPrefix.startsWith(tagPrefix) ? mentionedBotWithPrefix.substring(tagPrefix.length()) : mentionedBotWithPrefix);

        if (!mentionedBotName.equalsIgnoreCase(helpBotName)) {
            return;
        }

        String afterSpace = afterPrefix.substring(spaceIndex + 1);
        String questionToken = afterSpace.trim().toLowerCase(Locale.ROOT);
        String unaccentedToken = StringUtils.stripDiacritics(questionToken).toLowerCase(Locale.ROOT);

        List<String> suggestions = new ArrayList<>();
        List<String> questionPool = getDynamicKnowledgeBaseQuestions(aiConfig);

        for (String question : questionPool) {
            if (question == null || question.isBlank()) continue;
            String questionLower = question.toLowerCase(Locale.ROOT);
            String questionUnaccented = StringUtils.stripDiacritics(questionLower);

            boolean matches = questionToken.isEmpty()
                    || questionLower.startsWith(questionToken)
                    || questionUnaccented.startsWith(unaccentedToken)
                    || questionLower.contains(questionToken)
                    || questionUnaccented.contains(unaccentedToken);

            if (matches && !containsIgnoreCase(suggestions, question)) {
                suggestions.add(question);
            }
        }

        if (!suggestions.isEmpty()) {
            event.setCompletions(mergeCompletions(event.getCompletions(), suggestions));
            DebugLogger.logFine(plugin.getLogger(), "ChatTabComplete: suggested %d knowledge-base questions for query '%s'",
                    suggestions.size(), questionToken);
        }
    }

    /**
     * Locates the last standalone {@code "<helpBotName> "} mention in {@code buffer} when {@code tagPrefix} is empty.
     */
    static int findTrailingEmptyPrefixMentionStart(String buffer, String helpBotName) {
        if (buffer == null || helpBotName == null || helpBotName.isBlank()) return -1;
        String lowerBuf = buffer.toLowerCase(Locale.ROOT);
        String target = helpBotName.toLowerCase(Locale.ROOT) + " ";
        int searchFrom = lowerBuf.length();
        while (searchFrom >= 0) {
            int idx = lowerBuf.lastIndexOf(target, searchFrom);
            if (idx == -1) return -1;
            if (idx == 0 || Character.isWhitespace(lowerBuf.charAt(idx - 1))) {
                return idx;
            }
            searchFrom = idx - 1;
        }
        return -1;
    }

    private List<String> getDynamicKnowledgeBaseQuestions(AiConfig aiConfig) {
        if (aiConfig != null) {
            Map<String, String> kb = aiConfig.getAiHelpServerKnowledgeBase();
            if (kb != null && !kb.isEmpty()) {
                return new ArrayList<>(kb.keySet());
            }
        }
        return FALLBACK_QUESTION_STARTERS;
    }

    private void handlePrivateMessageTab(TabCompleteEvent event, String buffer, String helpBotName) {
        String trimmedStart = buffer.stripLeading();
        String[] parts = trimmedStart.split("\\s+");
        if (parts.length == 0) return;

        String baseCmd = normalizeCommandName(parts[0]);
        if (!PM_COMMANDS.contains(baseCmd)) return;

        boolean trailingSpace = buffer.endsWith(" ");
        if ((parts.length == 1 && trailingSpace) || (parts.length == 2 && !trailingSpace)) {
            String query = (parts.length == 2) ? parts[1].toLowerCase(Locale.ROOT) : "";
            List<String> completions = new ArrayList<>(event.getCompletions());

            if (helpBotName.toLowerCase(Locale.ROOT).startsWith(query) && !containsIgnoreCase(completions, helpBotName)) {
                completions.add(0, helpBotName);
            }

            event.setCompletions(completions);
        }
    }

    static String normalizeCommandName(String rawToken) {
        if (rawToken == null || rawToken.isEmpty()) return "";
        String cmd = rawToken.toLowerCase(Locale.ROOT);
        while (cmd.startsWith("/")) {
            cmd = cmd.substring(1);
        }
        int colonIdx = cmd.indexOf(':');
        if (colonIdx != -1 && colonIdx + 1 < cmd.length()) {
            cmd = cmd.substring(colonIdx + 1);
        }
        return cmd;
    }

    static List<String> mergeCompletions(List<String> existing, List<String> additions) {
        List<String> merged = new ArrayList<>();
        if (existing != null) {
            merged.addAll(existing);
        }
        if (additions != null) {
            for (String item : additions) {
                if (item != null && !containsIgnoreCase(merged, item)) {
                    merged.add(item);
                }
            }
        }
        return merged;
    }

    private static boolean containsIgnoreCase(List<String> list, String candidate) {
        for (String existing : list) {
            if (existing != null && existing.equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }
}
