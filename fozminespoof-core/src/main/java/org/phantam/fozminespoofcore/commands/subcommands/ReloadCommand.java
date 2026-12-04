package org.phantam.fozminespoofcore.commands.subcommands;

import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.world.VoidWorldFactory;

import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ReloadCommand implements SubCommand {

    private static final Pattern LEADING_COLOR_CODES_PATTERN = Pattern.compile(
            "^(?:(?i)\\u00A7x(?:\\u00A7[0-9a-f]){6}|(?i)\\u00A7[0-9a-fk-or])+"
    );
    private static final Pattern ANY_COLOR_CODE_PATTERN = Pattern.compile(
            "(?i)\\u00A7x(?:\\u00A7[0-9a-f]){6}|(?i)\\u00A7[0-9a-fk-or]"
    );

    private final FozmineSpoofCore plugin;

    public ReloadCommand(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "reload";
    }

    @Override
    public String getDescription() {
        return "Reload plugin configuration and bot system";
    }

    @Override
    public String getSyntax() {
        return "/spoof reload";
    }

    @Override
    public String getPermission() {
        return "fozminespoof.admin";
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        ConfigManager config = plugin.getConfigManager();
        DebugLogger.log(plugin.getLogger(), "ReloadCommand: executed by %s", sender.getName());

        String prefix = config.getMessages().getOnlyMessage("system.prefix");
        sender.sendMessage(prefix + "§eReloading system configuration...");

        try {
            // 1. Reload config.yml & messages.yml and sync DebugLogger immediately
            config.reloadAllConfigs();
            DebugLogger.setDebugEnabled(config.isDebug());
            prefix = config.getMessages().getOnlyMessage("system.prefix");
            DebugLogger.log(plugin.getLogger(), "ReloadCommand: config reloaded");

            // 2. Ensure bot void world exists
            VoidWorldFactory.createVoidWorld(plugin, config.getBotWorldName());

            // 3. Reload all chat & AI configs before restarting schedulers and lifecycle
            if (plugin.getMessageLoader() != null) {
                plugin.getMessageLoader().loadMessages();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: random messages reloaded");
            }

            if (plugin.getJoinMessageConfig() != null) {
                plugin.getJoinMessageConfig().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: join messages reloaded");
            }

            if (plugin.getInteractiveMessageConfig() != null) {
                plugin.getInteractiveMessageConfig().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: interactive messages reloaded");
            }

            if (plugin.getAiBehaviorConfig() != null) {
                plugin.getAiBehaviorConfig().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI behavior config reloaded");
            }

            if (plugin.getAiConfig() != null) {
                plugin.getAiConfig().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI config reloaded");
            }

            if (plugin.getAiPersonalityManager() != null) {
                plugin.getAiPersonalityManager().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI personality manager reloaded");
            }

            if (plugin.getAiTrafficController() != null) {
                plugin.getAiTrafficController().reset();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI traffic controller reset");
            }

            if (plugin.getAiChatProcessor() != null) {
                plugin.getAiChatProcessor().resetRuntimeState();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI chat runtime state reset");
            }

            if (plugin.getAiBehaviorManager() != null) {
                plugin.getAiBehaviorManager().applyReloadedConfig();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI behavior manager reloaded");
            }

            // 4. Restart Chat Scheduler with updated config
            if (plugin.getChatScheduler() != null) {
                plugin.getChatScheduler().stop();
                plugin.getChatScheduler().start(config.getChatConfig());
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: chat scheduler restarted");
            }

            // 5. Reload Fake Player System & reconcile AI helper bot strictly AFTER RAM cache refresh completes
            Runnable postCacheSync = () -> {
                if (plugin.getAiHelperBotManager() != null) {
                    plugin.getAiHelperBotManager().updateHelperBot();
                }
                if (plugin.getChatTabCompleteListener() != null) {
                    plugin.getChatTabCompleteListener().syncChatCompletionsForAllPlayers();
                }
            };

            if (plugin.getFakePlayerManager() != null) {
                plugin.getFakePlayerManager().reloadSystem(postCacheSync);
                if (plugin.getBridge() != null) {
                    plugin.getBridge().sendKeepAlivePackets(config.isHideInTab());
                }
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: fake player system reloaded");
            } else {
                postCacheSync.run();
            }

            // 6. Reload Lifecycle Manager
            if (plugin.getBotLifecycleManager() != null) {
                plugin.getBotLifecycleManager().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: lifecycle manager reloaded");
            }

            // 7. Synchronize ProxySyncTask state with updated config
            plugin.syncProxyTaskState();

            sender.sendMessage(normalizePrefixedMessage(config.getMessages().getMessage("system.reload-success"), prefix));
            reportChatStatusAndDiagnostics(sender, prefix, config.getChatConfig(), plugin.getAiConfig());
            AiDebugTracer.trace(AiDebugTracer.Category.CONFIG, plugin.getLogger(),
                    "Reload summary: debug=%s, chatMode=%s, provider=%s, model=%s, keyConfigured=%s, aiBehaviorEnabled=%s",
                    config.isDebug(),
                    config.getChatConfig() != null ? config.getChatConfig().getMode() : "normal",
                    plugin.getAiConfig() != null ? plugin.getAiConfig().getModelProvider() : "N/A",
                    plugin.getAiConfig() != null ? plugin.getAiConfig().getActiveModelName() : "N/A",
                    plugin.getAiConfig() != null && plugin.getAiConfig().hasConfiguredApiKey(),
                    plugin.getAiBehaviorManager() != null && plugin.getAiBehaviorManager().isRuntimeEnabled());
            DebugLogger.log(plugin.getLogger(), "ReloadCommand: reload completed successfully");

        } catch (Exception e) {
            sender.sendMessage(prefix + "§cA critical error occurred during reload. Check console.");
            plugin.getLogger().severe("Error executing reload command:");
            e.printStackTrace();
            DebugLogger.log(plugin.getLogger(), "ReloadCommand: critical error: %s", e.getMessage());
        }
    }

    private void reportChatStatusAndDiagnostics(CommandSender sender, String prefix, ChatConfig chatConfig, AiConfig aiConfig) {
        if (chatConfig == null || !chatConfig.isEnabled()) {
            sender.sendMessage(prefix + "§7Chat mode: §cDISABLED §8(chat-system.enable is false)");
        } else if (chatConfig.isAiMode() && aiConfig != null) {
            String helperInfo = (aiConfig.isAiHelpEnabled() && aiConfig.getAiHelpBotName() != null
                    && !aiConfig.getAiHelpBotName().isBlank())
                    ? "§8, Helper: §b" + aiConfig.getAiHelpBotName()
                    : "";
            sender.sendMessage(prefix + "§7Chat mode: §aAI §8(Provider: §b" + aiConfig.getModelProvider()
                    + "§8, Model: §b" + aiConfig.getActiveModelName() + helperInfo + "§8)");
        } else {
            sender.sendMessage(prefix + "§7Chat mode: §eNORMAL §8(set chat-system.mode: \"ai\" in config.yml to enable AI)");
        }

        if (aiConfig != null) {
            List<String> warnings = aiConfig.collectDiagnostics();
            for (String warning : warnings) {
                plugin.getLogger().warning("[AI] " + warning);
                if (!(sender instanceof ConsoleCommandSender)) {
                    sender.sendMessage(prefix + "§e⚠ " + warning);
                }
            }
        }

        AiBehaviorConfig behaviorConfig = plugin.getAiBehaviorConfig();
        if (behaviorConfig != null) {
            for (String warning : behaviorConfig.collectDiagnostics()) {
                plugin.getLogger().warning("[AI-Behavior] " + warning);
                if (!(sender instanceof ConsoleCommandSender)) {
                    sender.sendMessage(prefix + "§e⚠ " + warning);
                }
            }
        }
    }

    /**
     * Collapses a spurious leading space immediately after opening color codes when the prefix
     * already ends with whitespace (e.g. legacy messages.yml with "▸ &r" + "&#10B981 Configuration...").
     */
    public static String normalizePrefixedMessage(String message, String prefix) {
        if (message == null || prefix == null || prefix.isEmpty() || !message.startsWith(prefix)) {
            return message;
        }
        String visiblePrefix = ANY_COLOR_CODE_PATTERN.matcher(prefix).replaceAll("");
        if (visiblePrefix.isEmpty() || !Character.isWhitespace(visiblePrefix.charAt(visiblePrefix.length() - 1))) {
            return message;
        }
        String remainder = message.substring(prefix.length());
        Matcher matcher = LEADING_COLOR_CODES_PATTERN.matcher(remainder);
        int colorEnd = matcher.find() ? matcher.end() : 0;
        int spaceEnd = colorEnd;
        while (spaceEnd < remainder.length() && Character.isWhitespace(remainder.charAt(spaceEnd))) {
            spaceEnd++;
        }
        if (spaceEnd == colorEnd) {
            return message;
        }
        return prefix + remainder.substring(0, colorEnd) + remainder.substring(spaceEnd);
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        return Collections.emptyList();
    }
}
