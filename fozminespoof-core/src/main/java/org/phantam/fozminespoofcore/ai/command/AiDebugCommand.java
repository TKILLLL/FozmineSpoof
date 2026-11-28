package org.phantam.fozminespoofcore.ai.command;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.AiBehaviorManager;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.commands.subcommands.SubCommand;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Administrative debug and control subcommand ({@code /spoof ai ...}) for the AI behavior engine.
 */
public class AiDebugCommand implements SubCommand {

    private static final List<String> SUB_ACTIONS = List.of(
            "status", "profile", "learn", "dispatch", "state", "summon", "toggle", "reload", "save"
    );

    private final FozmineSpoofCore plugin;

    public AiDebugCommand(FozmineSpoofCore plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public String getName() {
        return "ai";
    }

    @Override
    public String getDescription() {
        return "Inspect and control the AI behavior engine";
    }

    @Override
    public String getSyntax() {
        return "/spoof ai <status|profile|learn|dispatch|state|summon|toggle|reload|save>";
    }

    @Override
    public String getPermission() {
        return "fozminespoof.admin";
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        String prefix = resolvePrefix();
        AiBehaviorManager manager = plugin.getAiBehaviorManager();
        if (manager == null) {
            sender.sendMessage(prefix + "§cAI behavior engine is not initialized.");
            return;
        }

        if (args.length < 2) {
            sender.sendMessage(prefix + "§eUsage: §b" + getSyntax());
            return;
        }

        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "status" -> handleStatus(sender, prefix, manager);
            case "profile" -> handleProfile(sender, prefix, manager);
            case "learn" -> handleLearn(sender, prefix, manager);
            case "dispatch" -> handleDispatch(sender, prefix, manager);
            case "state" -> handleState(sender, prefix, manager, args);
            case "summon" -> handleSummon(sender, prefix, manager, args);
            case "toggle" -> handleToggle(sender, prefix, manager, args);
            case "reload" -> handleReload(sender, prefix, manager);
            case "save" -> handleSave(sender, prefix, manager);
            default -> sender.sendMessage(prefix + "§cUnknown AI action. Usage: §b" + getSyntax());
        }
    }

    private void handleStatus(CommandSender sender, String prefix, AiBehaviorManager manager) {
        AiBehaviorConfig cfg = manager.getConfig();
        ServerBehaviorProfile profile = manager.getLearner().getCurrentProfile();
        String style = profile != null ? profile.getDetectedGamemodeStyle() : "SURVIVAL";
        boolean active = manager.isRuntimeEnabled();

        sender.sendMessage(prefix + "§6AI Behavior Status:");
        sender.sendMessage(" §7• Runtime Enabled: " + (active ? "§aON" : "§cOFF")
                + " §8(config=" + cfg.isEnabled() + ", started=" + manager.isStarted() + ")");
        sender.sendMessage(" §7• Active Online Bots: §b" + manager.getOnlineActiveBots().size());
        sender.sendMessage(" §7• Behavior Bank: §b" + manager.getBank().size() + " clips"
                + " §8(newSinceLearn=" + manager.getBank().getNewSamplesSinceLastLearn() + ")");
        sender.sendMessage(" §7• Dirty Queue Size: §b" + manager.getDispatcher().getPendingDirtyCount());
        sender.sendMessage(" §7• Gamemode Style: §b" + style
                + " §8(profileSamples=" + (profile != null ? profile.getSampleCount() : 0) + ")");
        sender.sendMessage(" §7• API Provider: §b" + cfg.getEffectiveProvider()
                + " §8(keyConfigured=" + cfg.hasConfiguredApiKey() + ")");

        List<String> diagnostics = cfg.collectDiagnostics();
        if (diagnostics.isEmpty()) {
            sender.sendMessage(" §7• Diagnostics: §aOK (no warnings)");
        } else {
            for (String warning : diagnostics) {
                sender.sendMessage(" §e⚠ " + warning);
            }
        }
    }

    private void handleProfile(CommandSender sender, String prefix, AiBehaviorManager manager) {
        ServerBehaviorProfile profile = manager.getLearner().getCurrentProfile();
        if (profile == null) {
            profile = ServerBehaviorProfile.coldStartDefault();
        }
        sender.sendMessage(prefix + "§6Server Behavior Profile:");
        sender.sendMessage(" §7• detected_gamemode_style: §b" + profile.getDetectedGamemodeStyle());
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• sprint_jump_probability: §b%.3f §8| §7retreat_health_threshold: §b%.3f",
                profile.getSprintJumpProbability(), profile.getRetreatHealthThreshold()));
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• eat_food_threshold: §b%d §8| §7avg_combat_strafe_intensity: §b%.3f",
                profile.getEatFoodThreshold(), profile.getAvgCombatStrafeIntensity()));
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• idle_look_frequency: §b%.3f §8| §7sample_count: §b%d",
                profile.getIdleLookFrequency(), profile.getSampleCount()));
        sender.sendMessage(" §7• common_commands: §b" + profile.getCommonCommands());
        sender.sendMessage(" §7• chat_tone_summary: §b" + profile.getChatToneSummary());
    }

    private void handleLearn(CommandSender sender, String prefix, AiBehaviorManager manager) {
        sender.sendMessage(prefix + "§eTriggering asynchronous profile learning...");
        manager.getLearner().triggerLearnNowAsync().whenComplete((profile, err) -> {
            if (err != null) {
                sender.sendMessage(prefix + "§cProfile learning failed: " + err.getMessage());
                return;
            }
            if (profile != null) {
                sender.sendMessage(prefix + "§aProfile learned: §bstyle=" + profile.getDetectedGamemodeStyle()
                        + "§7, samples=§b" + profile.getSampleCount());
            } else {
                sender.sendMessage(prefix + "§eProfile learning completed with no changes.");
            }
        });
    }

    private void handleDispatch(CommandSender sender, String prefix, AiBehaviorManager manager) {
        sender.sendMessage(prefix + "§eTriggering immediate multi-bot AI batch dispatch...");
        manager.getDispatcher().dispatchNowAsync().whenComplete((response, err) -> {
            if (err != null) {
                sender.sendMessage(prefix + "§cBatch dispatch failed: " + err.getMessage());
                return;
            }
            int count = response != null ? response.decisions().size() : 0;
            sender.sendMessage(prefix + "§aBatch dispatch completed: §b" + count + " decision(s) applied.");
        });
    }

    private void handleState(CommandSender sender, String prefix, AiBehaviorManager manager, String[] args) {
        if (args.length < 3) {
            sender.sendMessage(prefix + "§cUsage: §b/spoof ai state <bot>");
            return;
        }
        Player bot = resolveOnlineBot(args[2]);
        if (bot == null) {
            sender.sendMessage(prefix + "§cBot '§e" + args[2] + "§c' is not currently online.");
            return;
        }
        StrategicState strategic = manager.getExecutor().getCurrentStrategicState(bot.getUniqueId());
        ReflexState reflex = manager.getExecutor().getCurrentReflexState(bot.getUniqueId());
        boolean completed = manager.getExecutor().isActionCompleted(bot.getUniqueId());
        ContextVector ctx = manager.buildBotContext(bot);

        sender.sendMessage(prefix + "§6Bot AI State for §b" + bot.getName() + "§6:");
        sender.sendMessage(" §7• StrategicState: §b" + strategic + " §8(completed=" + completed + ")");
        sender.sendMessage(" §7• ReflexState: §b" + reflex);
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• ContextVector: §fhealth=%.2f, food=%.2f, entityDist=%.2f, entityType=%.2f, frontBlocked=%.0f, held=%.2f",
                ctx.getHealthRatio(), ctx.getFoodRatio(), ctx.getNearestEntityDist(),
                ctx.getNearestEntityType(), ctx.getFrontBlocked(), ctx.getHeldItemCategory()));
    }

    private void handleSummon(CommandSender sender, String prefix, AiBehaviorManager manager, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(resolveOnlyPlayerMessage(prefix));
            return;
        }
        if (args.length < 3) {
            sender.sendMessage(prefix + "§cUsage: §b/spoof ai summon <bot>");
            return;
        }
        Player bot = resolveOnlineBot(args[2]);
        if (bot == null) {
            sender.sendMessage(prefix + "§cBot '§e" + args[2] + "§c' is not currently online.");
            return;
        }
        bot.teleport(player.getLocation());
        manager.getDispatcher().markDirty(bot, "SUMMONED");
        sender.sendMessage(prefix + "§aSummoned bot §b" + bot.getName() + "§a to your location.");
    }

    private void handleToggle(CommandSender sender, String prefix, AiBehaviorManager manager, String[] args) {
        boolean next;
        if (args.length >= 3) {
            String raw = args[2].toLowerCase(Locale.ROOT);
            if ("on".equals(raw) || "true".equals(raw) || "enable".equals(raw)) {
                next = true;
            } else if ("off".equals(raw) || "false".equals(raw) || "disable".equals(raw)) {
                next = false;
            } else {
                sender.sendMessage(prefix + "§cUsage: §b/spoof ai toggle [on|off]");
                return;
            }
        } else {
            next = !manager.isRuntimeEnabled();
        }
        manager.setRuntimeEnabled(next);
        sender.sendMessage(prefix + "§7AI behavior engine toggled " + (next ? "§aON" : "§cOFF") + "§7.");
    }

    private void handleReload(CommandSender sender, String prefix, AiBehaviorManager manager) {
        manager.reload();
        AiBehaviorConfig cfg = manager.getConfig();
        sender.sendMessage(prefix + "§aReloaded ai-behavior.yml §8(enabled=" + manager.isRuntimeEnabled()
                + ", provider=" + cfg.getEffectiveProvider() + ")");
        for (String warning : cfg.collectDiagnostics()) {
            sender.sendMessage(prefix + "§e⚠ " + warning);
        }
    }

    private void handleSave(CommandSender sender, String prefix, AiBehaviorManager manager) {
        sender.sendMessage(prefix + "§eSaving behavior bank and server profile to disk...");
        manager.saveAllAsync().whenComplete((ok, err) -> {
            if (err != null) {
                sender.sendMessage(prefix + "§cSave failed: " + err.getMessage());
            } else if (Boolean.TRUE.equals(ok)) {
                sender.sendMessage(prefix + "§aSaved behavior bank and server profile to disk.");
            } else {
                sender.sendMessage(prefix + "§eSave completed with warnings; check console log.");
            }
        });
    }

    private Player resolveOnlineBot(String name) {
        FakePlayerManager fpm = plugin.getFakePlayerManager();
        if (fpm == null || name == null || name.isBlank()) {
            return null;
        }
        Player bot = fpm.getOnlineBotEntity(name.trim());
        return (bot != null && bot.isOnline()) ? bot : null;
    }

    private String resolvePrefix() {
        ConfigManager cm = plugin.getConfigManager();
        MessageManager messages = (cm != null) ? cm.getMessages() : null;
        if (messages == null) {
            return "";
        }
        String prefix = messages.getOnlyMessage("system.prefix");
        return prefix != null ? prefix : "";
    }

    private String resolveOnlyPlayerMessage(String prefix) {
        ConfigManager cm = plugin.getConfigManager();
        MessageManager messages = (cm != null) ? cm.getMessages() : null;
        if (messages != null) {
            String msg = messages.getMessage("system.only-player");
            if (msg != null && !msg.startsWith("§cMissing")) {
                return msg;
            }
        }
        return prefix + "§cThis command can only be executed by in-game players!";
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 2) {
            String input = args[1].toLowerCase(Locale.ROOT);
            return SUB_ACTIONS.stream()
                    .filter(s -> s.startsWith(input))
                    .collect(Collectors.toList());
        }
        if (args.length == 3) {
            String action = args[1].toLowerCase(Locale.ROOT);
            String input = args[2].toLowerCase(Locale.ROOT);
            if ("toggle".equals(action)) {
                return List.of("on", "off").stream()
                        .filter(opt -> opt.startsWith(input))
                        .collect(Collectors.toList());
            }
            if ("state".equals(action) || "summon".equals(action)) {
                FakePlayerManager fpm = plugin.getFakePlayerManager();
                if (fpm == null) {
                    return Collections.emptyList();
                }
                Collection<FakePlayerData> online = fpm.getOnlineBotsData();
                if (online == null) {
                    return Collections.emptyList();
                }
                return online.stream()
                        .map(FakePlayerData::getName)
                        .filter(Objects::nonNull)
                        .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                        .collect(Collectors.toList());
            }
        }
        return Collections.emptyList();
    }
}
