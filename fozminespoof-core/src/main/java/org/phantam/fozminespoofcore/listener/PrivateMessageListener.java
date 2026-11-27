package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Intercepts player-to-player direct messaging commands directed towards simulated AI fake players.
 */
public class PrivateMessageListener implements Listener {

    private static final Set<String> PM_COMMANDS = Set.of(
            "msg", "tell", "w", "whisper", "pm", "m", "emsg", "epm", "etell", "ewhisper", "t"
    );

    private static final Pattern PM_PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{bot}|%fakeplayer_name%|\\{message}|%fakeplayer_message%"
    );

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private final AiChatProcessor aiProcessor;

    record ParsedPmCommand(String targetName, String message) {}

    public PrivateMessageListener(FozmineSpoofCore plugin, AiConfig aiConfig, AiChatProcessor aiProcessor) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.aiProcessor = aiProcessor;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (!plugin.isEnabled() || aiConfig == null || aiProcessor == null) {
            return;
        }

        Player sender = event.getPlayer();
        if (sender == null || isBotSender(sender)) {
            return;
        }

        ParsedPmCommand parsed = parsePmCommand(event.getMessage());
        if (parsed == null) {
            return;
        }

        String helpBotName = aiConfig.getAiHelpBotName();
        String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";
        String resolvedTarget = resolveTargetName(parsed.targetName(), helpBotName, tagPrefix);

        if (!aiConfig.isEnabled()) {
            if (plugin.getFakePlayerManager() != null
                    && (plugin.getFakePlayerManager().isBotOnline(resolvedTarget)
                    || (aiConfig.isAiHelpEnabled() && helpBotName != null && resolvedTarget.equalsIgnoreCase(helpBotName)))) {
                DebugLogger.log(plugin.getLogger(),
                        "PrivateMessageListener: Ignored PM from %s to '%s' because chat-system.mode is not 'ai' (or chat-system is disabled).",
                        sender.getName(), resolvedTarget);
            }
            return;
        }

        if (plugin.getFakePlayerManager() == null) {
            return;
        }

        boolean targetsHelpBot = aiConfig.isAiHelpEnabled()
                && helpBotName != null
                && !helpBotName.isBlank()
                && resolvedTarget.equalsIgnoreCase(helpBotName);

        Player bot = plugin.getFakePlayerManager().getOnlineBotEntity(resolvedTarget);
        if (bot == null || !bot.isOnline() || !plugin.getFakePlayerManager().isBotOnline(bot.getName())) {
            if (targetsHelpBot) {
                plugin.getLogger().warning("[PrivateMessageListener] Player " + sender.getName()
                        + " messaged AI Help Bot '" + helpBotName
                        + "', but the helper bot is not online.");
            }
            return;
        }

        boolean isHelpMode = targetsHelpBot;
        if (!isHelpMode && !aiConfig.isPlayerToAiEnabled()) {
            DebugLogger.log(plugin.getLogger(),
                    "PrivateMessageListener: Ignored PM from %s to %s because player-to-ai is disabled.",
                    sender.getName(), bot.getName());
            return;
        }

        String rawMessage = parsed.message();
        String formatMethod = aiConfig.getChatFormatMethod() != null ? aiConfig.getChatFormatMethod().trim() : "normal";
        boolean customFormat = "custom".equalsIgnoreCase(formatMethod);

        if (customFormat) {
            event.setCancelled(true);
            String outgoingFormatted = formatOutgoingPm(aiConfig.getPmOutgoingFormat(), bot.getName(), rawMessage);
            sender.sendMessage(outgoingFormatted);
        } else if (!parsed.targetName().equalsIgnoreCase(bot.getName())) {
            // Re-target "/msg @FozmineBot hi" to "/msg FozmineBot hi" so Essentials/vanilla resolves the recipient natively.
            event.setMessage(rewriteCommandTarget(event.getMessage(), parsed.targetName(), bot.getName()));
        }

        DebugLogger.log(plugin.getLogger(), "PrivateMessageListener: Intercepted PM from %s to %s (Help=%b, Format=%s): '%s'",
                sender.getName(), bot.getName(), isHelpMode, customFormat ? "custom" : "normal", rawMessage);

        aiProcessor.processPlayerToAiChatAsync(sender, bot, rawMessage, isHelpMode, true);
    }

    private boolean isBotSender(Player sender) {
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(sender.getUniqueId()))
                || sender.hasMetadata("NPC")
                || (plugin.getFakePlayerManager() != null && plugin.getFakePlayerManager().isBotOnline(sender.getName()));
    }

    /**
     * Strips an optional leading tag prefix (such as "@") when addressing the configured AI Help Bot
     * via PM (e.g., {@code /msg @FozmineBot hi}) without touching vanilla entity selectors ({@code @a}, {@code @p}).
     */
    static String resolveTargetName(String rawTarget, String helpBotName, String tagPrefix) {
        if (rawTarget == null) return "";
        String trimmed = rawTarget.trim();
        if (helpBotName == null || helpBotName.isBlank()) {
            return trimmed;
        }
        if (tagPrefix != null && !tagPrefix.isEmpty()
                && trimmed.regionMatches(true, 0, tagPrefix, 0, tagPrefix.length())) {
            String stripped = trimmed.substring(tagPrefix.length());
            if (stripped.equalsIgnoreCase(helpBotName)) {
                return stripped;
            }
        }
        if (trimmed.startsWith("@")) {
            String stripped = trimmed.substring(1);
            if (stripped.equalsIgnoreCase(helpBotName)) {
                return stripped;
            }
        }
        return trimmed;
    }

    static String rewriteCommandTarget(String rawCommandLine, String originalTarget, String replacementTarget) {
        if (rawCommandLine == null || originalTarget == null || originalTarget.isEmpty() || replacementTarget == null) {
            return rawCommandLine;
        }
        int pos = 0;
        int len = rawCommandLine.length();
        while (pos < len && Character.isWhitespace(rawCommandLine.charAt(pos))) {
            pos++;
        }
        while (pos < len && !Character.isWhitespace(rawCommandLine.charAt(pos))) {
            pos++;
        }
        int idx = rawCommandLine.indexOf(originalTarget, pos);
        if (idx == -1) return rawCommandLine;
        return rawCommandLine.substring(0, idx) + replacementTarget + rawCommandLine.substring(idx + originalTarget.length());
    }

    static ParsedPmCommand parsePmCommand(String rawCommandLine) {
        if (rawCommandLine == null) return null;
        String trimmed = rawCommandLine.trim();
        if (!trimmed.startsWith("/")) return null;

        int firstSpace = findFirstWhitespace(trimmed);
        if (firstSpace == -1) return null;

        String cmdToken = trimmed.substring(1, firstSpace).toLowerCase(Locale.ROOT);
        int colonIdx = cmdToken.indexOf(':');
        if (colonIdx != -1 && colonIdx + 1 < cmdToken.length()) {
            cmdToken = cmdToken.substring(colonIdx + 1);
        }

        if (!PM_COMMANDS.contains(cmdToken)) {
            return null;
        }

        String body = trimmed.substring(firstSpace + 1).trim();
        int secondSpace = findFirstWhitespace(body);
        if (secondSpace == -1) {
            return null;
        }

        String targetName = body.substring(0, secondSpace).trim();
        String message = body.substring(secondSpace + 1).trim();
        if (targetName.isEmpty() || message.isEmpty()) {
            return null;
        }

        return new ParsedPmCommand(targetName, message);
    }

    static String formatOutgoingPm(String rawTemplate, String botName, String rawMessage) {
        String coloredTemplate = ColorUtils.colorize(rawTemplate != null ? rawTemplate : "&7[me -> {bot}] &f{message}");
        String safeBot = botName != null ? botName : "";
        String safeMessage = rawMessage != null ? rawMessage : "";

        Matcher matcher = PM_PLACEHOLDER_PATTERN.matcher(coloredTemplate);
        StringBuilder sb = new StringBuilder(coloredTemplate.length() + safeMessage.length());
        while (matcher.find()) {
            String token = matcher.group();
            String replacement = ("{bot}".equals(token) || "%fakeplayer_name%".equals(token))
                    ? safeBot
                    : safeMessage;
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static int findFirstWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
    }
}
