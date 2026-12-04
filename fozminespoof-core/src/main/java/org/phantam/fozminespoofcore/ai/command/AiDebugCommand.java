package org.phantam.fozminespoofcore.ai.command;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.AiBehaviorManager;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.ServerBehaviorProfile;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.perception.BotPerceptionService;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.BotTaskInstance;
import org.phantam.fozminespoofcore.ai.world.BotSurvivalLifecycleHandler;
import org.phantam.fozminespoofcore.ai.world.BotWorldDistributor;
import org.phantam.fozminespoofcore.ai.world.StaggeredWorldPlacementQueue;
import org.phantam.fozminespoofcore.chat.ai.AiPersonalityManager;
import org.phantam.fozminespoofcore.chat.ai.AiTrafficController;
import org.phantam.fozminespoofcore.chat.ai.BehaviorTraitProfile;
import org.phantam.fozminespoofcore.commands.subcommands.SubCommand;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.config.MessageManager;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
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

        ConfigManager cm = plugin.getConfigManager();
        ChatConfig chatConfig = (cm != null) ? cm.getChatConfig() : null;
        String translationTarget = (chatConfig != null) ? chatConfig.getTranslationTarget() : "auto";
        String fallbackLang = (chatConfig != null) ? chatConfig.getFallbackLanguage() : "en";

        BotWorldDistributor distributor = manager.getWorldDistributor();
        StaggeredWorldPlacementQueue placementQueue = manager.getPlacementQueue();
        List<String> eligibleWorlds = (distributor != null) ? distributor.getEligibleWorldNames() : cfg.getActiveWorlds();
        int pendingPlacement = (placementQueue != null) ? placementQueue.getPendingCount() : 0;
        long placedCount = (placementQueue != null) ? placementQueue.getPlacedCount() : 0L;
        long pausedTps = (placementQueue != null) ? placementQueue.getPausedByTpsCount() : 0L;
        long deferredCount = (placementQueue != null) ? placementQueue.getDeferredCount() : 0L;

        AiTrafficController traffic = plugin.getAiTrafficController();
        String trafficSummary = (traffic != null)
                ? String.format(Locale.ROOT, "inFlight=%d, queued=%d, inBackoff=%s, backoffMs=%d",
                        traffic.getInFlightCount(), traffic.getPendingQueueSize(),
                        traffic.isInGlobalBackoff(), traffic.getBackoffRemainingMs())
                : "unavailable";

        String modelName = cfg.getEffectiveModel();
        String modelSuffix = (modelName != null && !modelName.isBlank()) ? ", model=" + modelName : "";

        sender.sendMessage(prefix + "§6AI Behavior Status:");
        sender.sendMessage(" §7• Runtime Enabled: " + (active ? "§aON" : "§cOFF")
                + " §8(source=" + cfg.getActiveSourceName() + ", config=" + cfg.isEnabled()
                + ", started=" + manager.isStarted() + ", debug=" + (AiDebugTracer.isEnabled() ? "ON" : "OFF") + ")");
        sender.sendMessage(" §7• API Provider: §b" + cfg.getEffectiveProvider()
                + " §8(" + "keyConfigured=" + cfg.hasConfiguredApiKey() + modelSuffix + ")");
        sender.sendMessage(" §7• Language: §btarget=" + translationTarget
                + " §8(fallback=" + fallbackLang + ")");
        sender.sendMessage(" §7• Survival & Worlds: §b" + (cfg.isGodMode() ? "GOD" : "MORTAL")
                + " §8(eligibleWorlds=" + eligibleWorlds + ")");
        sender.sendMessage(" §7• Placement Queue: §bpending=" + pendingPlacement
                + ", placed=" + placedCount + " §8(pausedByTps=" + pausedTps + ", deferred=" + deferredCount + ")");
        sender.sendMessage(" §7• Active Online Bots: §b" + manager.getOnlineActiveBots().size());
        sender.sendMessage(" §7• Behavior Bank: §b" + manager.getBank().size() + " clips"
                + " §8(newSinceLearn=" + manager.getBank().getNewSamplesSinceLastLearn() + ")");
        sender.sendMessage(" §7• Dirty Queue Size: §b" + manager.getDispatcher().getPendingDirtyCount());
        sender.sendMessage(" §7• Gamemode Style: §b" + style
                + " §8(profileSamples=" + (profile != null ? profile.getSampleCount() : 0) + ")");
        sender.sendMessage(" §7• Shared Traffic Limiter: §b" + trafficSummary);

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
        manager.getLearner().triggerLearnNowAsync().whenComplete((profile, err) -> runReplyOnMainThread(() -> {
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
        }));
    }

    private void handleDispatch(CommandSender sender, String prefix, AiBehaviorManager manager) {
        sender.sendMessage(prefix + "§eTriggering immediate multi-bot AI batch dispatch...");
        manager.getDispatcher().dispatchNowAsync().whenComplete((response, err) -> runReplyOnMainThread(() -> {
            if (err != null) {
                sender.sendMessage(prefix + "§cBatch dispatch failed: " + err.getMessage());
                return;
            }
            int count = response != null ? response.decisions().size() : 0;
            sender.sendMessage(prefix + "§aBatch dispatch completed: §b" + count + " decision(s) applied.");
        }));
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
        UUID botId = bot.getUniqueId();
        BotActionExecutor executor = manager.getExecutor();
        StrategicState strategic = executor != null ? executor.getCurrentStrategicState(botId) : StrategicState.IDLE;
        ReflexState reflex = executor != null ? executor.getCurrentReflexState(botId) : ReflexState.NONE;
        boolean completed = executor == null || executor.isActionCompleted(botId);
        boolean onGround = executor != null && executor.isBotOnGround(botId);
        double vy = executor != null ? executor.getBotVerticalVelocity(botId) : 0.0;
        boolean airborne = executor != null && executor.isBotAirborne(botId);
        ContextVector ctx = manager.buildBotContext(bot);

        Location loc = safeLocation(bot);
        World world = loc != null ? loc.getWorld() : safeWorld(bot);
        String worldName = (world != null && world.getName() != null) ? world.getName() : "unknown";
        String coords = (loc != null)
                ? String.format(Locale.ROOT, "%.1f, %.1f, %.1f", loc.getX(), loc.getY(), loc.getZ())
                : "unknown";

        boolean mortal = manager.isMortalMode(botId);
        double health = safeHealth(bot);
        double maxHealth = BotPerceptionService.resolveMaxHealth(bot);
        int food = safeFood(bot);

        BotEquipmentManager equipManager = manager.getEquipmentManager();
        String equipmentSummary = (equipManager != null)
                ? equipManager.summarizeEquipped(bot)
                : BotPerceptionService.summarizeEquipment(bot);

        String personaLine = "unassigned";
        AiPersonalityManager pm = plugin.getAiPersonalityManager();
        if (pm != null) {
            AiPersonalityManager.BotProfile persona = pm.getProfile(botId, bot.getName());
            BehaviorTraitProfile traits = pm.getBehaviorTraitProfile(botId, bot.getName());
            if (persona != null && traits != null) {
                personaLine = String.format(Locale.ROOT,
                        "%s §8(style=%s, combat=%.2f, gather=%.2f, wander=%.2f, socialize=%.2f, flee=%.2f, chatFreq=%.2f)",
                        persona.personality(), persona.speakingStyle(),
                        traits.combatWeight(), traits.gatherWeight(), traits.wanderWeight(),
                        traits.socializeWeight(), traits.fleeWeight(), traits.chatFrequencyMultiplier());
            }
        }

        sender.sendMessage(prefix + "§6Bot AI State for §b" + bot.getName() + "§6:");
        sender.sendMessage(" §7• World & Coords: §b" + worldName + " §8(" + coords + ")"
                + " §7| Mode: §b" + (mortal ? "MORTAL" : "GOD"));
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• Health & Food: §b%.1f/%.1f HP §8| §b%d/20 food",
                health, maxHealth, food));
        sender.sendMessage(" §7• StrategicState: §b" + strategic + " §8(completed=" + completed + ")");
        sender.sendMessage(" §7• ReflexState: §b" + reflex);
        sender.sendMessage(String.format(Locale.ROOT,
                " §7• Physics: §bonGround=%s, vy=%.3f, airborne=%s",
                onGround, vy, airborne));

        BotPlanController planController = manager.getPlanController();
        if (planController != null) {
            BotGoalPlan activeGoal = planController.getActiveGoal(botId);
            BotGoalPlan displayGoal = (activeGoal != null) ? activeGoal : planController.getSuspendedGoal(botId);
            String goalLine = "none";
            if (displayGoal != null) {
                int totalBlocks = displayGoal.totalBlockCount();
                int completedBlocks = Math.max(0, totalBlocks - displayGoal.remainingBlockCount());
                String blueprintId = displayGoal.getBlueprint() != null ? displayGoal.getBlueprint().getId() : "none";
                goalLine = String.format(Locale.ROOT,
                        "%s (phase=%s, blueprint=%s, progress=%d/%d, collab=%d%s)",
                        displayGoal.getGoalType().name(),
                        displayGoal.getPhase().name(),
                        blueprintId,
                        completedBlocks,
                        totalBlocks,
                        displayGoal.getCollaboratorBlocksDetected(),
                        displayGoal.isSuspended() ? ", suspended" : "");
            }
            int queuedSteps = planController.getQueuedStepCount(botId);
            BotTaskInstance activeTask = planController.getActiveTask(botId);
            BotTaskInstance displayTask = (activeTask != null) ? activeTask : planController.getSuspendedTask(botId);
            String taskLine = "none";
            if (displayTask != null) {
                taskLine = displayTask.getTemplate().templateId() + " [" + displayTask.toCompactSummary() + "]";
            }
            String memoryLog = planController.formatMemoryForPrompt(botId);
            String memoryDisplay = (memoryLog != null && !memoryLog.isBlank()) ? memoryLog : "empty";
            sender.sendMessage(" §7• Plan Goal: §b" + goalLine);
            sender.sendMessage(" §7• Active Task: §b" + taskLine);
            sender.sendMessage(" §7• Queued Steps: §b" + queuedSteps);
            sender.sendMessage(" §7• Action Memory: §f" + memoryDisplay);
        }

        sender.sendMessage(" §7• Persona & Traits: §b" + personaLine);
        sender.sendMessage(" §7• Equipment: §b" + equipmentSummary);
        if (ctx != null) {
            sender.sendMessage(String.format(Locale.ROOT,
                    " §7• ContextVector: §fhealth=%.2f, food=%.2f, entityDist=%.2f, entityType=%.2f, frontBlocked=%.0f, held=%.2f",
                    ctx.getHealthRatio(), ctx.getFoodRatio(), ctx.getNearestEntityDist(),
                    ctx.getNearestEntityType(), ctx.getFrontBlocked(), ctx.getHeldItemCategory()));
        }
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
        if (manager.isExcludedHelperBot(bot)) {
            sender.sendMessage(prefix + "§cBot '§e" + bot.getName() + "§c' is the excluded AI helper bot and cannot be summoned into survival.");
            return;
        }
        BotSurvivalLifecycleHandler lifecycle = manager.getSurvivalLifecycleHandler();
        if (isBotDeadSafe(bot) || (lifecycle != null && lifecycle.isRespawnPending(bot.getUniqueId()))) {
            sender.sendMessage(prefix + "§cBot '§e" + bot.getName() + "§c' is currently dead or awaiting respawn.");
            return;
        }
        StaggeredWorldPlacementQueue placementQueue = manager.getPlacementQueue();
        if (placementQueue != null) {
            placementQueue.cancel(bot.getUniqueId());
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
        sender.sendMessage(prefix + "§aReloaded " + cfg.getActiveSourceName() + " §8(enabled=" + manager.isRuntimeEnabled()
                + ", provider=" + cfg.getEffectiveProvider() + ")");
        for (String warning : cfg.collectDiagnostics()) {
            sender.sendMessage(prefix + "§e⚠ " + warning);
        }
    }

    private void handleSave(CommandSender sender, String prefix, AiBehaviorManager manager) {
        sender.sendMessage(prefix + "§eSaving behavior bank and server profile to disk...");
        manager.saveAllAsync().whenComplete((ok, err) -> runReplyOnMainThread(() -> {
            if (err != null) {
                sender.sendMessage(prefix + "§cSave failed: " + err.getMessage());
            } else if (Boolean.TRUE.equals(ok)) {
                sender.sendMessage(prefix + "§aSaved behavior bank and server profile to disk.");
            } else {
                sender.sendMessage(prefix + "§eSave completed with warnings; check console log.");
            }
        }));
    }

    private void runReplyOnMainThread(Runnable replyTask) {
        if (replyTask == null) {
            return;
        }
        if (plugin.isEnabled() && Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
            try {
                Bukkit.getScheduler().runTask(plugin, replyTask);
                return;
            } catch (Throwable ignored) {
            }
        }
        replyTask.run();
    }

    private static boolean isBotDeadSafe(Player bot) {
        try {
            return bot.isDead();
        } catch (Throwable ignored) {
            return false;
        }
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

    private static Location safeLocation(Player bot) {
        try {
            return bot.getLocation();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static World safeWorld(Player bot) {
        try {
            return bot.getWorld();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double safeHealth(Player bot) {
        try {
            return bot.getHealth();
        } catch (Throwable ignored) {
            return 20.0;
        }
    }

    private static int safeFood(Player bot) {
        try {
            return bot.getFoodLevel();
        } catch (Throwable ignored) {
            return 20;
        }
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
