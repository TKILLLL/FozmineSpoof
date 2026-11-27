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
            "msg", "tell", "w", "whisper", "pm", "m", "emsg", "etell", "ewhisper", "t"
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
        if (!plugin.isEnabled() || aiConfig == null || !aiConfig.isEnabled()) {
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

        Player bot = plugin.getFakePlayerManager().getOnlineBotEntity(parsed.targetName());
        if (bot == null || !bot.isOnline() || !plugin.getFakePlayerManager().isBotOnline(bot.getName())) {
            return;
        }

        String helpBotName = aiConfig.getAiHelpBotName();
        boolean isHelpMode = aiConfig.isAiHelpEnabled()
                && helpBotName != null
                && !helpBotName.isBlank()
                && bot.getName().equalsIgnoreCase(helpBotName);

        if (!isHelpMode && !aiConfig.isPlayerToAiEnabled()) {
            return;
        }

        String rawMessage = parsed.message();

        if ("custom".equalsIgnoreCase(aiConfig.getChatFormatMethod())) {
            event.setCancelled(true);
            String outgoingFormatted = formatOutgoingPm(aiConfig.getPmOutgoingFormat(), bot.getName(), rawMessage);
            sender.sendMessage(outgoingFormatted);
        }

        DebugLogger.log(plugin.getLogger(), "PrivateMessageListener: Intercepted PM from %s to %s: '%s'",
                sender.getName(), bot.getName(), rawMessage);

        aiProcessor.processPlayerToAiChatAsync(sender, bot, rawMessage, isHelpMode, true);
    }

    private boolean isBotSender(Player sender) {
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(sender.getUniqueId()))
                || sender.hasMetadata("NPC")
                || plugin.getFakePlayerManager().isBotOnline(sender.getName());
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
