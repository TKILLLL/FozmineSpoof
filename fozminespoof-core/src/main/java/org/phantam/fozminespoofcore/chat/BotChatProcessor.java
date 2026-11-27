package org.phantam.fozminespoofcore.chat;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Handles asynchronous translation, safe placeholder substitution, and broadcasting of simulated bot chat messages.
 */
public class BotChatProcessor {

    private static final int MAX_CHAT_LENGTH = 256;
    private static final Pattern PLACEHOLDER_TOKEN_PATTERN = Pattern.compile("\\[name]|%name%|\\[bot]|%bot%");
    private static final Pattern FORMAT_PLACEHOLDER_PATTERN = Pattern.compile(
            "%fakeplayer_name%|%fakeplayer_message%|\\{name}|\\{bot}|\\{message}|\\{prefix}"
    );
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    private final FozmineSpoofCore plugin;
    private final FakePlayerManager playerManager;
    private final ConfigManager configManager;
    private final TranslatorService translator;
    private final Logger logger;

    public BotChatProcessor(FozmineSpoofCore plugin, FakePlayerManager playerManager, ConfigManager configManager) {
        this.plugin = plugin;
        this.playerManager = playerManager;
        this.configManager = configManager;
        this.translator = new TranslatorService();
        this.logger = plugin.getLogger();
    }

    public void processChatAsync(Player bot, String rawMessage, ChatConfig chatConfig) {
        processChatAsync(bot, rawMessage, chatConfig, Collections.emptyMap());
    }

    /**
     * Translates {@code rawMessage} asynchronously BEFORE substituting player/bot placeholders so
     * usernames are never mangled by external translation APIs.
     */
    public void processChatAsync(Player bot, String rawMessage, ChatConfig chatConfig, Map<String, String> explicitPlaceholders) {
        if (bot == null || rawMessage == null || rawMessage.trim().isEmpty() || !plugin.isEnabled()) {
            return;
        }

        String botName = bot.getName();
        if (!playerManager.isBotOnline(botName)) {
            DebugLogger.logFine(logger, "BotChatProcessor: bot %s is not online, skipping", botName);
            return;
        }

        DebugLogger.log(logger, "BotChatProcessor: processing chat for %s: '%s'", botName, rawMessage);

        // Snapshot candidate online player names on the main thread (excluding speaking bot if others exist)
        List<String> onlineNames = collectCandidatePlayerNames(botName);
        TokenizedMessage tokenized = tokenizePlaceholders(rawMessage, botName, explicitPlaceholders, onlineNames);

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                if (!plugin.isEnabled() || !playerManager.isBotOnline(botName)) {
                    return;
                }

                String targetLang = (chatConfig != null && chatConfig.getTranslationTarget() != null)
                        ? chatConfig.getTranslationTarget() : "en";
                String provider = (chatConfig != null) ? chatConfig.getTranslationProvider() : "google";
                String apiKey = (chatConfig != null) ? chatConfig.getTranslationApiKey() : "";

                DebugLogger.logFine(logger, "BotChatProcessor: translating with provider '%s' to %s", provider, targetLang);
                String translated = translator.translate(tokenized.text(), targetLang, provider, apiKey);

                if (translated == null || translated.trim().isEmpty()) {
                    DebugLogger.log(logger, "BotChatProcessor: translation result empty for %s", botName);
                    return;
                }

                String restored = restorePlaceholders(translated, tokenized.tokens());
                String sanitized = sanitizeChatText(restored);
                if (sanitized == null || sanitized.isEmpty()) {
                    return;
                }

                boolean useCustomFormat = configManager.isMessageFormatEnable();
                if (!plugin.isEnabled()) {
                    return;
                }

                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!plugin.isEnabled() || !bot.isOnline() || !playerManager.isBotOnline(botName)) {
                        DebugLogger.log(logger, "BotChatProcessor: bot %s left before chat broadcast", botName);
                        return;
                    }

                    if (useCustomFormat) {
                        String finalMessage = buildCustomFormatMessage(bot, sanitized);
                        DebugLogger.log(logger, "BotChatProcessor: broadcasting NMS chat for %s: %s", botName, finalMessage);
                        plugin.getBridge().broadcastNMSChat(bot, finalMessage);
                    } else {
                        String safePublicChat = stripLeadingSlashes(sanitized);
                        if (safePublicChat.isEmpty()) {
                            return;
                        }
                        DebugLogger.log(logger, "BotChatProcessor: triggering normal chat event for %s: %s", botName, safePublicChat);
                        bot.chat(safePublicChat);
                    }
                });

            } catch (Exception e) {
                logger.warning("[BotChatProcessor] Error processing chat for bot " + botName + ": " + e.getMessage());
            }
        });
    }

    private List<String> collectCandidatePlayerNames(String speakerBotName) {
        if (!Bukkit.isPrimaryThread()) {
            return Collections.emptyList();
        }
        List<String> others = new ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online != null && online.getName() != null && !online.getName().equalsIgnoreCase(speakerBotName)) {
                others.add(online.getName());
            }
        }
        return others;
    }

    record TokenizedMessage(String text, Map<String, String> tokens) {}

    static TokenizedMessage tokenizePlaceholders(String rawMessage, String botName,
                                                 Map<String, String> explicitPlaceholders,
                                                 List<String> candidateOnlineNames) {
        Map<String, String> tokens = new LinkedHashMap<>();
        Matcher matcher = PLACEHOLDER_TOKEN_PATTERN.matcher(rawMessage);
        StringBuilder sb = new StringBuilder(rawMessage.length());
        int index = 0;

        while (matcher.find()) {
            String placeholder = matcher.group();
            String value;
            if (explicitPlaceholders != null && explicitPlaceholders.containsKey(placeholder)) {
                value = explicitPlaceholders.get(placeholder);
            } else if ("[bot]".equals(placeholder) || "%bot%".equals(placeholder)) {
                value = botName != null ? botName : "";
            } else {
                // [name] or %name% fallback: pick a random online player name
                if (candidateOnlineNames != null && !candidateOnlineNames.isEmpty()) {
                    value = candidateOnlineNames.get(ThreadLocalRandom.current().nextInt(candidateOnlineNames.size()));
                } else {
                    value = "";
                }
            }

            String token = "FOZPH" + (index++) + "X";
            tokens.put(token, value != null ? value : "");
            matcher.appendReplacement(sb, token);
        }
        matcher.appendTail(sb);
        return new TokenizedMessage(sb.toString(), tokens);
    }

    static String restorePlaceholders(String text, Map<String, String> tokens) {
        if (text == null || tokens == null || tokens.isEmpty()) {
            return text;
        }
        String result = text;
        for (Map.Entry<String, String> entry : tokens.entrySet()) {
            result = Pattern.compile(Pattern.quote(entry.getKey()), Pattern.CASE_INSENSITIVE)
                    .matcher(result)
                    .replaceAll(Matcher.quoteReplacement(entry.getValue()));
        }
        return result;
    }

    static String sanitizeChatText(String text) {
        if (text == null) return null;
        String cleaned = CONTROL_CHARS_PATTERN.matcher(text).replaceAll(" ");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            return "";
        }
        if (cleaned.length() > MAX_CHAT_LENGTH) {
            cleaned = cleaned.substring(0, MAX_CHAT_LENGTH).trim();
        }
        return cleaned;
    }

    static String stripLeadingSlashes(String text) {
        if (text == null) return "";
        return text.replaceFirst("^/+", "").trim();
    }

    private String buildCustomFormatMessage(Player bot, String message) {
        return formatCustomTemplate(configManager.getChatFormat(), bot.getName(), message);
    }

    static String formatCustomTemplate(String rawFormat, String botName, String message) {
        String coloredTemplate = ColorUtils.colorize(rawFormat != null ? rawFormat : "<%fakeplayer_name%> %fakeplayer_message%");
        String safeBot = botName != null ? botName : "";
        String safeMsg = message != null ? message : "";

        Matcher matcher = FORMAT_PLACEHOLDER_PATTERN.matcher(coloredTemplate);
        StringBuilder sb = new StringBuilder(coloredTemplate.length() + safeMsg.length());
        while (matcher.find()) {
            String token = matcher.group();
            String replacement = switch (token) {
                case "%fakeplayer_name%", "{name}", "{bot}" -> safeBot;
                case "{prefix}" -> "";
                default -> safeMsg;
            };
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }
}
