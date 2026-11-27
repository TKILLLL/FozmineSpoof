package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.TabCompleteEvent;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tab Completion Listener for the AI Help Bot (ai-help.bot-name).
 * Only active when AI chat mode AND ai-help are enabled and the helper bot is online.
 */
public class ChatTabCompleteListener implements Listener {

    private final FozmineSpoofCore plugin;

    private static final Set<String> PM_COMMANDS = Set.of(
            "msg", "tell", "w", "whisper", "pm", "m", "emsg", "etell", "ewhisper", "t"
    );

    private static final List<String> FALLBACK_QUESTION_STARTERS = List.of(
            "gameplay", "shop", "discord", "how to", "what is", "where is", "help", "rules", "donate"
    );

    public ChatTabCompleteListener(FozmineSpoofCore plugin) {
        this.plugin = plugin;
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

    private void handlePublicChatTab(TabCompleteEvent event, String buffer, String tagPrefix, String helpBotName, AiConfig aiConfig) {
        int lastPrefixIndex = tagPrefix.isEmpty() ? buffer.lastIndexOf(' ') + 1 : buffer.lastIndexOf(tagPrefix);

        if (!tagPrefix.isEmpty()) {
            if (lastPrefixIndex == -1) {
                return;
            }
            // Do not trigger inside an email or mid-word token (must be at start or preceded by whitespace)
            if (lastPrefixIndex > 0 && !Character.isWhitespace(buffer.charAt(lastPrefixIndex - 1))) {
                return;
            }
        }

        String afterPrefix = (lastPrefixIndex != -1) ? buffer.substring(lastPrefixIndex) : buffer;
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
