package org.phantam.fozminespoofcore.tasks;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.ai.ServerContextTracker;
import org.phantam.fozminespoofcore.config.AiConfig;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/**
 * Periodically broadcasts realistic Vanilla death messages and milestone advancements.
 */
public class DeathAdvancementSimulator extends BukkitRunnable {

    private final FozmineSpoofCore plugin;
    private final BotSelector botSelector;

    private static final List<String> DEATH_TEMPLATES = List.of(
            "&f%player% fell from a high place",
            "&f%player% was slain by Zombie",
            "&f%player% was shot by Skeleton",
            "&f%player% tried to swim in lava",
            "&f%player% was blown up by Creeper",
            "&f%player% suffocated in a wall",
            "&f%player% drowned",
            "&f%player% hit the ground too hard",
            "&f%player% was killed by [Intentional Game Design]",
            "&f%player% experienced kinetic energy"
    );

    private static final List<String> ADVANCEMENTS = List.of(
            "Diamonds!",
            "We Need to Go Deeper",
            "Suit Up",
            "Stone Age",
            "Acquire Hardware",
            "Monster Hunter",
            "Into Fire",
            "Return to Sender",
            "Cover Me in Debris",
            "Eye Spy"
    );

    public DeathAdvancementSimulator(FozmineSpoofCore plugin, BotSelector botSelector) {
        this.plugin = plugin;
        this.botSelector = botSelector;
    }

    @Override
    public void run() {
        if (!plugin.isEnabled() || plugin.getConfigManager() == null || plugin.getFakePlayerManager() == null) {
            return;
        }

        ChatConfig chatConfig = plugin.getConfigManager().getChatConfig();
        if (chatConfig == null || !chatConfig.isEnabled()) {
            return;
        }

        int realPlayers = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player != null && !plugin.getFakePlayerManager().isBotOnline(player.getName())) {
                realPlayers++;
            }
        }
        if (realPlayers < chatConfig.getMinRealPlayers()) {
            return;
        }

        AiConfig aiConfig = plugin.getAiConfig();
        String helpBotName = (aiConfig != null && aiConfig.isEnabled() && aiConfig.isAiHelpEnabled() && aiConfig.getAiHelpBotName() != null)
                ? aiConfig.getAiHelpBotName()
                : "";

        List<Player> bots = botSelector.selectRandomBots(5).stream()
                .filter(b -> helpBotName.isEmpty() || !b.getName().equalsIgnoreCase(helpBotName))
                .collect(Collectors.toList());
        if (bots.isEmpty()) return;

        Player selectedBot = bots.get(0);
        int roll = ThreadLocalRandom.current().nextInt(100);

        // 60% chance for Advancement, 40% for Death
        if (roll < 60) {
            String adv = ADVANCEMENTS.get(ThreadLocalRandom.current().nextInt(ADVANCEMENTS.size()));
            String message = ColorUtils.colorize("&e" + selectedBot.getName() + " has made the advancement &a[" + adv + "]");
            Bukkit.broadcastMessage(message);
            recordServerEvent(selectedBot.getName() + " earned [" + adv + "]");
            DebugLogger.log(plugin.getLogger(), "Simulator: Broadcasted advancement for %s: %s", selectedBot.getName(), adv);
        } else {
            String template = DEATH_TEMPLATES.get(ThreadLocalRandom.current().nextInt(DEATH_TEMPLATES.size()));
            String rawDeath = template.replace("%player%", selectedBot.getName());
            String message = ColorUtils.colorize(rawDeath);
            Bukkit.broadcastMessage(message);
            String plainDeath = rawDeath.startsWith("&f") ? rawDeath.substring(2) : rawDeath;
            recordServerEvent(plainDeath);
            DebugLogger.log(plugin.getLogger(), "Simulator: Broadcasted simulated death for %s", selectedBot.getName());
        }
    }

    private void recordServerEvent(String summary) {
        ServerContextTracker tracker = plugin.getServerContextTracker();
        if (tracker != null && summary != null && !summary.isBlank()) {
            tracker.recordEvent(summary);
        }
    }
}