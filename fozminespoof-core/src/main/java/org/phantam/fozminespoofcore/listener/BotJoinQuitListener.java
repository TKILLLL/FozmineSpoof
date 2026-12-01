package org.phantam.fozminespoofcore.listener;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.ChatConfig;

/**
 * Handles join/quit lifecycle hooks for fake players and real players.
 * Runs at HIGHEST priority to reliably suppress vanilla/plugin join and quit broadcasts when configured,
 * feeds join/quit events into {@link ServerContextTracker}, and identifies bots via the NMS bridge
 * (which is populated before PlayerList.placeNewPlayer fires PlayerJoinEvent).
 */
public class BotJoinQuitListener implements Listener {

    private final FozmineSpoofCore plugin;

    public BotJoinQuitListener(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (player == null) return;
        String name = player.getName();

        if (isBot(player)) {
            boolean skinUpdating = plugin.getBridge() != null
                    && plugin.getBridge().isSkinUpdating(player.getUniqueId());
            boolean enable = plugin.getConfigManager().isJoinLeaveMessageEnable();
            String format = plugin.getConfigManager().getJoinLeaveFormat();

            if (skinUpdating || !enable || "custom".equalsIgnoreCase(format)) {
                event.setJoinMessage(null);
            }

            if (skinUpdating) {
                return;
            }

            recordContextEvent(name + " joined");

            ChatConfig chatConfig = plugin.getConfigManager().getChatConfig();
            boolean chatAiActive = chatConfig != null && chatConfig.isEnabled() && "ai".equalsIgnoreCase(chatConfig.getMode());
            boolean behaviorAiActive = plugin.getAiBehaviorManager() != null
                    && plugin.getAiBehaviorManager().isRuntimeEnabled();
            boolean excludedHelper = plugin.getAiBehaviorManager() != null
                    && plugin.getAiBehaviorManager().isExcludedHelperBot(player);
            if (!excludedHelper && (chatAiActive || behaviorAiActive) && plugin.getAiPersonalityManager() != null) {
                plugin.getAiPersonalityManager().assignProfile(player.getUniqueId(), name);
            }
            if (behaviorAiActive && !excludedHelper) {
                plugin.getAiBehaviorManager().onBotSpawn(player);
            }

            if (plugin.getJoinChatProcessor() != null && isChatNormalMode(chatConfig)) {
                plugin.getJoinChatProcessor().handleBotSessionJoin(player);
            }
        } else {
            recordContextEvent(name + " joined");

            boolean isBotName = plugin.getFakePlayerManager() != null
                    && plugin.getFakePlayerManager().getBotData(name) != null;

            if (isBotName && plugin.getConfigManager().isRankWeightEnabled() && plugin.getRankWeightManager() != null) {
                plugin.getRankWeightManager().resetRank(player.getUniqueId(), player);
            }

            if (plugin.getJoinChatProcessor() != null && isChatNormalMode(plugin.getConfigManager().getChatConfig())) {
                plugin.getJoinChatProcessor().handleRealPlayerJoin(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBotQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player == null) return;

        if (isBot(player)) {
            boolean skinUpdating = plugin.getBridge() != null
                    && plugin.getBridge().isSkinUpdating(player.getUniqueId());
            boolean enable = plugin.getConfigManager().isJoinLeaveMessageEnable();
            String format = plugin.getConfigManager().getJoinLeaveFormat();

            if (skinUpdating || !enable || "custom".equalsIgnoreCase(format)) {
                event.setQuitMessage(null);
            }

            if (skinUpdating) {
                return;
            }

            recordContextEvent(player.getName() + " left");

            if (plugin.getAiPersonalityManager() != null) {
                plugin.getAiPersonalityManager().removeProfile(player.getUniqueId());
                plugin.getAiPersonalityManager().removeProfile(player.getName());
            }

            if (plugin.getJoinChatProcessor() != null) {
                plugin.getJoinChatProcessor().handleBotQuit(player);
            }

            if (plugin.getAiBehaviorManager() != null) {
                plugin.getAiBehaviorManager().onBotDespawn(player.getUniqueId());
            }

            // Internal despawns unregister from FakePlayerManager before firing PlayerQuitEvent,
            // so isBotOnline(name) is true here ONLY for genuine external quits while the plugin is enabled.
            if (plugin.isEnabled()
                    && plugin.getFakePlayerManager() != null
                    && plugin.getFakePlayerManager().isBotOnline(player.getName())) {
                plugin.getFakePlayerManager().handleExternalQuit(player.getName());
            }
        } else {
            recordContextEvent(player.getName() + " left");

            if (plugin.getJoinChatProcessor() != null) {
                plugin.getJoinChatProcessor().pruneExpiredCooldowns();
            }
        }
    }

    private void recordContextEvent(String summary) {
        ServerContextTracker contextTracker = plugin.getServerContextTracker();
        if (contextTracker != null && summary != null && !summary.isBlank()) {
            contextTracker.recordEvent(summary);
        }
    }

    private boolean isBot(Player player) {
        if (player == null) return false;
        boolean bridgeKnown = plugin.getBridge() != null && plugin.getBridge().isFakePlayer(player.getUniqueId());
        boolean managerKnown = plugin.getFakePlayerManager() != null && plugin.getFakePlayerManager().isBotOnline(player.getName());
        return bridgeKnown || managerKnown;
    }

    private boolean isChatNormalMode(ChatConfig chatConfig) {
        return chatConfig != null && chatConfig.isEnabled() && !"ai".equalsIgnoreCase(chatConfig.getMode());
    }
}
