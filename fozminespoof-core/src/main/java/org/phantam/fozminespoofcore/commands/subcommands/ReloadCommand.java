package org.phantam.fozminespoofcore.commands.subcommands;

import org.bukkit.command.CommandSender;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.world.VoidWorldFactory;

import java.util.Collections;
import java.util.List;

public class ReloadCommand implements SubCommand {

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

        sender.sendMessage(config.getMessages().getOnlyMessage("system.prefix") + "§eReloading system configuration...");

        try {
            // 1. Reload config.yml & messages.yml
            config.reloadAllConfigs();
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

            if (plugin.getAiConfig() != null) {
                plugin.getAiConfig().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI config reloaded");
            }

            if (plugin.getAiPersonalityManager() != null) {
                plugin.getAiPersonalityManager().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: AI personality manager reloaded");
            }

            // 4. Restart Chat Scheduler with updated config
            if (plugin.getChatScheduler() != null) {
                plugin.getChatScheduler().stop();
                plugin.getChatScheduler().start(config.getChatConfig());
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: chat scheduler restarted");
            }

            // 5. Reload Fake Player System & apply updated hide-in-tab packets via NMS bridge
            if (plugin.getFakePlayerManager() != null) {
                plugin.getFakePlayerManager().reloadSystem();
                if (plugin.getBridge() != null) {
                    plugin.getBridge().sendKeepAlivePackets(config.isHideInTab());
                }
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: fake player system reloaded");
            }

            // 6. Reload Lifecycle Manager & reconcile AI helper bot
            if (plugin.getBotLifecycleManager() != null) {
                plugin.getBotLifecycleManager().reload();
                DebugLogger.log(plugin.getLogger(), "ReloadCommand: lifecycle manager reloaded");
            }

            if (plugin.getAiHelperBotManager() != null) {
                plugin.getAiHelperBotManager().updateHelperBot();
            }

            // 7. Synchronize ProxySyncTask state with updated config
            plugin.syncProxyTaskState();

            sender.sendMessage(config.getMessages().getMessage("system.reload-success"));
            DebugLogger.log(plugin.getLogger(), "ReloadCommand: reload completed successfully");

        } catch (Exception e) {
            sender.sendMessage(config.getMessages().getOnlyMessage("system.prefix") +
                    "§cA critical error occurred during reload. Check console.");
            plugin.getLogger().severe("Error executing reload command:");
            e.printStackTrace();
            DebugLogger.log(plugin.getLogger(), "ReloadCommand: critical error: %s", e.getMessage());
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        return Collections.emptyList();
    }
}
