package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.equipment.BotEquipmentManager;
import org.phantam.fozminespoofcore.ai.executor.world.BotPhysicsEngine;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Per-bot execution context holding shared executor services, per-bot mutable state,
 * and shared chat cooldown/command allowlist enforcement.
 */
public class BotExecutionContext {

    public static final int MAX_CHAT_LENGTH = 256;
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    /**
     * Thread-safe shared chat rate limiter across all bots.
     */
    public static final class ChatCooldownTracker {
        private final LongSupplier clockMs;
        private final ConcurrentHashMap<UUID, Long> lastBotChatMs = new ConcurrentHashMap<>();
        private volatile long lastGlobalChatMs = 0L;

        public ChatCooldownTracker() {
            this(System::currentTimeMillis);
        }

        public ChatCooldownTracker(LongSupplier clockMs) {
            this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
        }

        public synchronized boolean tryAcquireChatSlot(UUID botId, AiBehaviorConfig config) {
            long now = clockMs.getAsLong();
            if (config != null) {
                long globalGapMs = Math.max(0, config.getMinGlobalChatGapSeconds()) * 1000L;
                if (globalGapMs > 0L && lastGlobalChatMs > 0L && (now - lastGlobalChatMs) < globalGapMs) {
                    return false;
                }
                long perBotGapMs = Math.max(0, config.getPerBotChatCooldownSeconds()) * 1000L;
                if (perBotGapMs > 0L && botId != null) {
                    Long lastBot = lastBotChatMs.get(botId);
                    if (lastBot != null && (now - lastBot) < perBotGapMs) {
                        return false;
                    }
                }
            }
            lastGlobalChatMs = now;
            if (botId != null) {
                lastBotChatMs.put(botId, now);
            }
            return true;
        }

        public void removeBot(UUID botId) {
            if (botId != null) {
                lastBotChatMs.remove(botId);
            }
        }

        public synchronized void clear() {
            lastBotChatMs.clear();
            lastGlobalChatMs = 0L;
        }
    }

    /**
     * Per-bot mutable action state guarded by synchronization on itself.
     */
    public static final class BotState {
        public StrategicState strategicState = StrategicState.IDLE;
        public ReflexState reflexState = ReflexState.NONE;
        public Location targetLocation;
        public Location threatLocation;
        public Entity targetEntity;
        public Block targetBlock;
        public String pendingChatMessage;
        public int elapsedTicks = 0;
        public int maxDurationTicks = 0;
        public int eatTicksRemaining = 0;
        public int mineTicksRemaining = 0;
        public int attackCooldownTicks = 0;
        public int buildPlaceCooldownTicks = 0;
        public double verticalVelocity = 0.0;
        public double fallDistance = 0.0;
        public boolean onGround = true;
        public boolean actionCompleted = true;
        public String lastSuspendReason = "";

        public void resetForAction(StrategicState nextState, int maxDurationTicks) {
            this.strategicState = nextState != null ? nextState : StrategicState.IDLE;
            this.targetLocation = null;
            this.threatLocation = null;
            this.targetEntity = null;
            this.targetBlock = null;
            this.pendingChatMessage = null;
            this.elapsedTicks = 0;
            this.maxDurationTicks = Math.max(0, maxDurationTicks);
            this.eatTicksRemaining = 0;
            this.mineTicksRemaining = 0;
            this.attackCooldownTicks = 0;
            this.buildPlaceCooldownTicks = 0;
            // Preserve verticalVelocity, fallDistance, and onGround across strategic action transitions.
            this.actionCompleted = (this.strategicState == StrategicState.IDLE);
        }
    }

    private final Player bot;
    private final BotState state;
    private final BotWorldAdapter worldAdapter;
    private final BotPhysicsEngine physicsEngine;
    private final BotEquipmentManager equipmentManager;
    private final BotMotionHumanizer motionHumanizer;
    private final AiBehaviorConfig config;
    private final BehaviorBankView behaviorBank;
    private final ChatCooldownTracker chatCooldowns;
    private final BiConsumer<Player, String> behaviorChatHandler;
    private final Logger logger;
    private final BotPlanController planController;

    private Location currentLocation;
    private MotionClip.TickFrame tickFrame;

    public BotExecutionContext(Player bot,
                               BotState state,
                               BotWorldAdapter worldAdapter,
                               BotPhysicsEngine physicsEngine,
                               BotEquipmentManager equipmentManager,
                               BotMotionHumanizer motionHumanizer,
                               AiBehaviorConfig config,
                               BehaviorBankView behaviorBank,
                               ChatCooldownTracker chatCooldowns,
                               BiConsumer<Player, String> behaviorChatHandler,
                               Logger logger) {
        this(bot, state, worldAdapter, physicsEngine, equipmentManager, motionHumanizer,
                config, behaviorBank, chatCooldowns, behaviorChatHandler, logger, null);
    }

    public BotExecutionContext(Player bot,
                               BotState state,
                               BotWorldAdapter worldAdapter,
                               BotPhysicsEngine physicsEngine,
                               BotEquipmentManager equipmentManager,
                               BotMotionHumanizer motionHumanizer,
                               AiBehaviorConfig config,
                               BehaviorBankView behaviorBank,
                               ChatCooldownTracker chatCooldowns,
                               BiConsumer<Player, String> behaviorChatHandler,
                               Logger logger,
                               BotPlanController planController) {
        this.bot = Objects.requireNonNull(bot, "bot");
        this.state = Objects.requireNonNull(state, "state");
        this.worldAdapter = Objects.requireNonNull(worldAdapter, "worldAdapter");
        this.physicsEngine = Objects.requireNonNull(physicsEngine, "physicsEngine");
        this.equipmentManager = Objects.requireNonNull(equipmentManager, "equipmentManager");
        this.motionHumanizer = Objects.requireNonNull(motionHumanizer, "motionHumanizer");
        this.config = config;
        this.behaviorBank = behaviorBank;
        this.chatCooldowns = chatCooldowns != null ? chatCooldowns : new ChatCooldownTracker();
        this.behaviorChatHandler = behaviorChatHandler;
        this.logger = logger != null ? logger : Logger.getLogger(BotExecutionContext.class.getName());
        this.planController = planController;
    }

    public Player getBot() { return bot; }
    public UUID getBotId() { return bot.getUniqueId(); }
    public BotState getState() { return state; }
    public BotWorldAdapter getWorldAdapter() { return worldAdapter; }
    public BotPhysicsEngine getPhysicsEngine() { return physicsEngine; }
    public BotEquipmentManager getEquipmentManager() { return equipmentManager; }
    public BotMotionHumanizer getMotionHumanizer() { return motionHumanizer; }
    public AiBehaviorConfig getConfig() { return config; }
    public BehaviorBankView getBehaviorBank() { return behaviorBank; }
    public Logger getLogger() { return logger; }
    public BotPlanController getPlanController() { return planController; }

    public Location getCurrentLocation() {
        return currentLocation != null ? currentLocation : worldAdapter.getLocation(bot);
    }

    public void setCurrentLocation(Location currentLocation) {
        this.currentLocation = currentLocation;
    }

    public MotionClip.TickFrame getTickFrame() {
        return tickFrame;
    }

    public void setTickFrame(MotionClip.TickFrame tickFrame) {
        this.tickFrame = tickFrame;
    }

    public ReflexState getReflexState() {
        synchronized (state) {
            return state.reflexState;
        }
    }

    public void setReflexState(ReflexState reflexState) {
        synchronized (state) {
            state.reflexState = reflexState != null ? reflexState : ReflexState.NONE;
        }
    }

    public Location getTargetLocation() {
        synchronized (state) {
            return state.targetLocation != null ? state.targetLocation.clone() : null;
        }
    }

    public void setTargetLocation(Location targetLocation) {
        synchronized (state) {
            state.targetLocation = targetLocation != null ? targetLocation.clone() : null;
        }
    }

    public Location getThreatLocation() {
        synchronized (state) {
            return state.threatLocation != null ? state.threatLocation.clone() : null;
        }
    }

    public Entity getTargetEntity() {
        synchronized (state) {
            return state.targetEntity;
        }
    }

    public void setTargetEntity(Entity targetEntity) {
        synchronized (state) {
            state.targetEntity = targetEntity;
        }
    }

    public Block getTargetBlock() {
        synchronized (state) {
            return state.targetBlock;
        }
    }

    public void setTargetBlock(Block targetBlock) {
        synchronized (state) {
            state.targetBlock = targetBlock;
        }
    }

    public String getPendingChatMessage() {
        synchronized (state) {
            return state.pendingChatMessage;
        }
    }

    public void clearPendingChatMessage() {
        synchronized (state) {
            state.pendingChatMessage = null;
        }
    }

    public int getMaxDurationTicks() {
        synchronized (state) {
            return state.maxDurationTicks;
        }
    }

    public int getElapsedTicks() {
        synchronized (state) {
            return state.elapsedTicks;
        }
    }

    public int getEatTicksRemaining() {
        synchronized (state) {
            return state.eatTicksRemaining;
        }
    }

    public void setEatTicksRemaining(int ticks) {
        synchronized (state) {
            state.eatTicksRemaining = Math.max(0, ticks);
        }
    }

    public int getMineTicksRemaining() {
        synchronized (state) {
            return state.mineTicksRemaining;
        }
    }

    public void setMineTicksRemaining(int ticks) {
        synchronized (state) {
            state.mineTicksRemaining = Math.max(0, ticks);
        }
    }

    public int getAttackCooldownTicks() {
        synchronized (state) {
            return state.attackCooldownTicks;
        }
    }

    public void setAttackCooldownTicks(int ticks) {
        synchronized (state) {
            state.attackCooldownTicks = Math.max(0, ticks);
        }
    }

    public int getBuildPlaceCooldownTicks() {
        synchronized (state) {
            return state.buildPlaceCooldownTicks;
        }
    }

    public void setBuildPlaceCooldownTicks(int ticks) {
        synchronized (state) {
            state.buildPlaceCooldownTicks = Math.max(0, ticks);
        }
    }

    public void markCancelled() {
        synchronized (state) {
            state.resetForAction(StrategicState.IDLE, 0);
            state.actionCompleted = true;
        }
        worldAdapter.setSprinting(bot, false);
    }

    /**
     * Executes sanitized chat or allowlisted command while enforcing chat flags and cooldowns.
     */
    public void executeChatOrCommand(String rawMessage) {
        String sanitized = sanitizeText(rawMessage);
        if (sanitized.isEmpty()) {
            return;
        }
        if (sanitized.startsWith("/")) {
            if (config == null || !config.isAllowCommands()) {
                return;
            }
            if (!isCommandAllowed(sanitized, config.getAllowedCommands())) {
                return;
            }
            String withoutSlash = sanitized.substring(1).trim();
            if (!withoutSlash.isEmpty()) {
                worldAdapter.performCommand(bot, withoutSlash);
            }
            return;
        }

        boolean allowChat = config == null || config.isAllowChat();
        if (!allowChat) {
            return;
        }
        if (!chatCooldowns.tryAcquireChatSlot(bot.getUniqueId(), config)) {
            return;
        }
        if (behaviorChatHandler != null && (config == null || config.isDelegateToChatEngine())) {
            behaviorChatHandler.accept(bot, sanitized);
        } else {
            worldAdapter.sendChat(bot, sanitized);
        }
    }

    public static boolean isCommandAllowed(String command, List<String> allowedCommands) {
        if (command == null || command.isBlank() || allowedCommands == null || allowedCommands.isEmpty()) {
            return false;
        }
        String normalizedCmd = command.trim().toLowerCase(Locale.ROOT);
        if (!normalizedCmd.startsWith("/")) {
            normalizedCmd = "/" + normalizedCmd;
        }
        int spaceIdx = normalizedCmd.indexOf(' ');
        String label = (spaceIdx >= 0) ? normalizedCmd.substring(0, spaceIdx) : normalizedCmd;

        for (String allowed : allowedCommands) {
            if (allowed == null || allowed.isBlank()) {
                continue;
            }
            String normAllowed = allowed.trim().toLowerCase(Locale.ROOT);
            if (!normAllowed.startsWith("/")) {
                normAllowed = "/" + normAllowed;
            }
            if (label.equals(normAllowed) || normalizedCmd.equals(normAllowed)
                    || normalizedCmd.startsWith(normAllowed + " ")) {
                return true;
            }
        }
        return false;
    }

    public static String sanitizeText(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = CONTROL_CHARS_PATTERN.matcher(raw).replaceAll(" ");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.length() > MAX_CHAT_LENGTH) {
            cleaned = cleaned.substring(0, MAX_CHAT_LENGTH).trim();
        }
        return cleaned;
    }

    public static boolean isSameWorld(Location a, Location b) {
        return a != null && b != null && Objects.equals(a.getWorld(), b.getWorld());
    }

    public static double horizontalDistSq(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    public static double distSq3d(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dy * dy + dz * dz;
    }
}
