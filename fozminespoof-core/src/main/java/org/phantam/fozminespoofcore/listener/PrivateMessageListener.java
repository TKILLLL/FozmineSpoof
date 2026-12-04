package org.phantam.fozminespoofcore.listener;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.chat.ai.AiChatProcessor;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Intercepts player-to-player direct messaging commands directed towards simulated AI fake players.
 */
public class PrivateMessageListener implements Listener {

    private static final Set<String> PM_COMMANDS = Set.of(
            "msg", "tell", "w", "whisper", "pm", "m", "emsg", "epm", "etell", "ewhisper", "t"
    );

    private static final Set<String> REPLY_COMMANDS = Set.of(
            "r", "reply", "er", "ereply"
    );

    private static final Set<String> VANILLA_SELECTORS = Set.of(
            "@a", "@p", "@e", "@r", "@s"
    );

    private static final Pattern PM_PLACEHOLDER_PATTERN = Pattern.compile(
            "\\{bot}|%fakeplayer_name%|\\{message}|%fakeplayer_message%"
    );

    private final FozmineSpoofCore plugin;
    private final AiConfig aiConfig;
    private final AiChatProcessor aiProcessor;
    private final ConcurrentHashMap<UUID, String> lastPmTargetByPlayer = new ConcurrentHashMap<>();

    record ParsedPmCommand(String targetName, String message) {}
    private record CommandSplit(String cmdToken, String remainder) {}

    public PrivateMessageListener(FozmineSpoofCore plugin, AiConfig aiConfig, AiChatProcessor aiProcessor) {
        this.plugin = plugin;
        this.aiConfig = aiConfig;
        this.aiProcessor = aiProcessor;
    }

    /**
     * Records the most recent bot PM partner for a player so {@code /r} and {@code /reply} can route back to that bot.
     */
    public void recordPmPartner(UUID playerUuid, String botName) {
        if (playerUuid == null || botName == null || botName.isBlank()) {
            return;
        }
        lastPmTargetByPlayer.put(playerUuid, botName.trim());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null && event.getPlayer() != null) {
            lastPmTargetByPlayer.remove(event.getPlayer().getUniqueId());
        }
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
        if (parsed != null) {
            handleDirectPmCommand(event, sender, parsed);
            return;
        }

        String replyMessage = parseReplyCommand(event.getMessage());
        if (replyMessage != null) {
            handleReplyCommand(event, sender, replyMessage);
        }
    }

    private void handleDirectPmCommand(PlayerCommandPreprocessEvent event, Player sender, ParsedPmCommand parsed) {
        String helpBotName = aiConfig.getAiHelpBotName();
        String tagPrefix = (aiConfig.getAiHelpTagPrefix() != null) ? aiConfig.getAiHelpTagPrefix() : "@";
        FakePlayerManager fpm = plugin.getFakePlayerManager();
        Predicate<String> isOnlineBotName = (fpm != null) ? name -> findOnlineBotFlexible(fpm, name) != null : null;
        String resolvedTarget = resolveTargetName(parsed.targetName(), helpBotName, tagPrefix, isOnlineBotName);

        if (!aiConfig.isEnabled()) {
            if (fpm != null && (findOnlineBotFlexible(fpm, resolvedTarget) != null
                    || isHelpBotTarget(resolvedTarget, helpBotName))) {
                DebugLogger.log(plugin.getLogger(),
                        "PrivateMessageListener: Ignored PM from %s to '%s' because chat-system.mode is not 'ai' (or chat-system is disabled).",
                        sender.getName(), resolvedTarget);
            }
            return;
        }

        if (fpm == null) {
            return;
        }

        if (isWildcardTarget(resolvedTarget)) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PM, plugin.getLogger(),
                    "Ignored wildcard PM target '%s' from %s.", parsed.targetName(), sender.getName());
            return;
        }

        boolean targetsHelpBot = isHelpBotTarget(resolvedTarget, helpBotName);
        if (!targetsHelpBot && Bukkit.getServer() != null) {
            Player exactReal = Bukkit.getPlayerExact(resolvedTarget);
            if (exactReal != null && exactReal.isOnline() && !isBotSender(exactReal)) {
                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PM, plugin.getLogger(),
                        "PM target '%s' matched exact online real player; skipping bot prefix match.",
                        resolvedTarget);
                clearPartnerIfRealPlayer(sender, resolvedTarget);
                return;
            }
        }
        Player bot = findOnlineBotFlexible(fpm, resolvedTarget);
        if (bot == null) {
            if (targetsHelpBot) {
                plugin.getLogger().warning("[PrivateMessageListener] Player " + sender.getName()
                        + " messaged AI Help Bot '" + helpBotName
                        + "', but the helper bot is not online.");
            } else {
                AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PM, plugin.getLogger(),
                        "No online bot matched PM target '%s' from %s (resolved='%s').",
                        parsed.targetName(), sender.getName(), resolvedTarget);
                clearPartnerIfRealPlayer(sender, resolvedTarget);
            }
            return;
        }

        boolean isHelpMode = isHelpBotTarget(bot.getName(), helpBotName);
        forwardPmToBot(event, sender, bot, parsed.message(), isHelpMode, parsed.targetName(), false);
    }

    private void handleReplyCommand(PlayerCommandPreprocessEvent event, Player sender, String replyMessage) {
        if (!aiConfig.isEnabled()) {
            return;
        }

        FakePlayerManager fpm = plugin.getFakePlayerManager();
        if (fpm == null) {
            return;
        }

        String partnerName = lastPmTargetByPlayer.get(sender.getUniqueId());
        if (partnerName == null || partnerName.isBlank()) {
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PM, plugin.getLogger(),
                    "Ignored reply command from %s (no tracked bot PM partner).", sender.getName());
            return;
        }

        Player bot = fpm.getOnlineBotEntity(partnerName);
        if (bot == null || !bot.isOnline() || !fpm.isBotOnline(bot.getName())) {
            lastPmTargetByPlayer.remove(sender.getUniqueId(), partnerName);
            AiDebugTracer.trace(AiDebugTracer.Category.CHAT_PM, plugin.getLogger(),
                    "Ignored reply command from %s (tracked bot partner '%s' is offline).",
                    sender.getName(), partnerName);
            return;
        }

        boolean isHelpMode = isHelpBotTarget(bot.getName(), aiConfig.getAiHelpBotName());
        forwardPmToBot(event, sender, bot, replyMessage, isHelpMode, null, true);
    }

    private void forwardPmToBot(PlayerCommandPreprocessEvent event, Player sender, Player bot,
                                String rawMessage, boolean isHelpMode, String originalTarget, boolean isReplyCommand) {
        if (!isHelpMode && !aiConfig.isPlayerToAiEnabled()) {
            DebugLogger.log(plugin.getLogger(),
                    "PrivateMessageListener: Ignored PM from %s to %s because player-to-ai is disabled.",
                    sender.getName(), bot.getName());
            return;
        }

        String formatMethod = aiConfig.getChatFormatMethod() != null ? aiConfig.getChatFormatMethod().trim() : "normal";
        boolean customFormat = "custom".equalsIgnoreCase(formatMethod);

        if (customFormat) {
            event.setCancelled(true);
            String outgoingFormatted = formatOutgoingPm(aiConfig.getPmOutgoingFormat(), bot.getName(), rawMessage);
            sender.sendMessage(outgoingFormatted);
        } else if (isReplyCommand) {
            event.setMessage("/msg " + bot.getName() + " " + rawMessage);
        } else if (originalTarget != null && !originalTarget.equalsIgnoreCase(bot.getName())) {
            // Re-target "/msg @BotName hi" or prefix "/msg Bo hi" to "/msg BotName hi" so Essentials/vanilla resolves natively.
            event.setMessage(rewriteCommandTarget(event.getMessage(), originalTarget, bot.getName()));
        }

        recordPmPartner(sender.getUniqueId(), bot.getName());
        DebugLogger.log(plugin.getLogger(),
                "PrivateMessageListener: Intercepted PM from %s to %s (Help=%b, Reply=%b, Format=%s): '%s'",
                sender.getName(), bot.getName(), isHelpMode, isReplyCommand, customFormat ? "custom" : "normal", rawMessage);

        aiProcessor.processPlayerToAiChatAsync(sender, bot, rawMessage, isHelpMode, true);
    }

    private boolean isHelpBotTarget(String targetName, String helpBotName) {
        return aiConfig.isAiHelpEnabled()
                && helpBotName != null
                && !helpBotName.isBlank()
                && targetName != null
                && targetName.equalsIgnoreCase(helpBotName);
    }

    private void clearPartnerIfRealPlayer(Player sender, String resolvedTarget) {
        if (resolvedTarget == null || resolvedTarget.isEmpty() || isVanillaSelector(resolvedTarget) || Bukkit.getServer() == null) {
            return;
        }
        Player realTarget = Bukkit.getPlayerExact(resolvedTarget);
        if (realTarget == null) {
            realTarget = Bukkit.getPlayer(resolvedTarget);
        }
        if (realTarget != null && !isBotSender(realTarget)) {
            lastPmTargetByPlayer.remove(sender.getUniqueId());
            lastPmTargetByPlayer.remove(realTarget.getUniqueId());
        }
    }

    private boolean isBotSender(Player sender) {
        return (plugin.getBridge() != null && plugin.getBridge().isFakePlayer(sender.getUniqueId()))
                || sender.hasMetadata("NPC")
                || (plugin.getFakePlayerManager() != null && plugin.getFakePlayerManager().isBotOnline(sender.getName()));
    }

    /**
     * Resolves an online bot entity by exact name first, then by unique {@code >= 2}-char prefix
     * against {@link FakePlayerManager#getOnlineBotsData()}, ignoring wildcards like {@code *}.
     */
    static Player findOnlineBotFlexible(FakePlayerManager fpm, String targetName) {
        if (fpm == null || targetName == null) {
            return null;
        }
        String trimmed = targetName.trim();
        if (trimmed.isEmpty() || isWildcardTarget(trimmed)) {
            return null;
        }

        Player exact = fpm.getOnlineBotEntity(trimmed);
        if (exact != null && exact.isOnline() && fpm.isBotOnline(exact.getName())) {
            return exact;
        }

        if (trimmed.length() < 2) {
            return null;
        }

        Collection<FakePlayerData> onlineBots = fpm.getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) {
            return null;
        }

        String prefixLower = trimmed.toLowerCase(Locale.ROOT);
        String uniqueMatchName = null;
        for (FakePlayerData data : onlineBots) {
            if (data == null || data.getName() == null || data.getName().isBlank()) {
                continue;
            }
            String candidateName = data.getName();
            if (candidateName.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                if (uniqueMatchName != null && !uniqueMatchName.equalsIgnoreCase(candidateName)) {
                    return null;
                }
                uniqueMatchName = candidateName;
            }
        }

        if (uniqueMatchName == null) {
            return null;
        }
        Player matched = fpm.getOnlineBotEntity(uniqueMatchName);
        return (matched != null && matched.isOnline() && fpm.isBotOnline(matched.getName())) ? matched : null;
    }

    private static boolean isWildcardTarget(String target) {
        return target != null && target.indexOf('*') >= 0;
    }

    private static boolean isVanillaSelector(String target) {
        return target != null && VANILLA_SELECTORS.contains(target.toLowerCase(Locale.ROOT));
    }

    /**
     * Strips an optional leading tag prefix (such as "@") when addressing the configured AI Help Bot
     * via PM (e.g., {@code /msg @FozmineBot hi}) without touching vanilla entity selectors ({@code @a}, {@code @p}).
     */
    static String resolveTargetName(String rawTarget, String helpBotName, String tagPrefix) {
        return resolveTargetName(rawTarget, helpBotName, tagPrefix, null);
    }

    /**
     * Strips an optional leading tag prefix or {@code @} when addressing the AI Help Bot or any online bot
     * matching {@code isOnlineBotName}, while never stripping vanilla selectors ({@code @a}, {@code @p}, {@code @e}, {@code @r}, {@code @s}).
     */
    static String resolveTargetName(String rawTarget, String helpBotName, String tagPrefix,
                                    Predicate<String> isOnlineBotName) {
        if (rawTarget == null) return "";
        String trimmed = rawTarget.trim();
        if (trimmed.isEmpty() || isVanillaSelector(trimmed)) {
            return trimmed;
        }
        if (tagPrefix != null && !tagPrefix.isEmpty()
                && trimmed.length() > tagPrefix.length()
                && trimmed.regionMatches(true, 0, tagPrefix, 0, tagPrefix.length())) {
            String stripped = trimmed.substring(tagPrefix.length());
            if (matchesKnownBot(stripped, helpBotName, isOnlineBotName)) {
                return stripped;
            }
        }
        if (trimmed.startsWith("@") && trimmed.length() > 1) {
            String stripped = trimmed.substring(1);
            if (matchesKnownBot(stripped, helpBotName, isOnlineBotName)) {
                return stripped;
            }
        }
        return trimmed;
    }

    private static boolean matchesKnownBot(String candidate, String helpBotName, Predicate<String> isOnlineBotName) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        if (helpBotName != null && !helpBotName.isBlank() && candidate.equalsIgnoreCase(helpBotName)) {
            return true;
        }
        return isOnlineBotName != null && isOnlineBotName.test(candidate);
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

    private static CommandSplit splitSlashCommand(String rawCommandLine) {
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

        String remainder = trimmed.substring(firstSpace + 1).trim();
        if (remainder.isEmpty()) return null;
        return new CommandSplit(cmdToken, remainder);
    }

    static ParsedPmCommand parsePmCommand(String rawCommandLine) {
        CommandSplit split = splitSlashCommand(rawCommandLine);
        if (split == null || !PM_COMMANDS.contains(split.cmdToken())) {
            return null;
        }

        int secondSpace = findFirstWhitespace(split.remainder());
        if (secondSpace == -1) {
            return null;
        }

        String targetName = split.remainder().substring(0, secondSpace).trim();
        String message = split.remainder().substring(secondSpace + 1).trim();
        if (targetName.isEmpty() || message.isEmpty()) {
            return null;
        }

        return new ParsedPmCommand(targetName, message);
    }

    static String parseReplyCommand(String rawCommandLine) {
        CommandSplit split = splitSlashCommand(rawCommandLine);
        if (split == null || !REPLY_COMMANDS.contains(split.cmdToken())) {
            return null;
        }
        return split.remainder();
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
