package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.perception.BotPerceptionService;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Passively observes real human players via Bukkit listeners and a lightweight tick sampler,
 * delegating validation to {@link BehaviorNoiseFilter}, motion windowing to {@link MotionFrameRecorder},
 * environmental perception to {@link BotPerceptionService}, and storage to {@link LocalBehaviorBank}.
 */
public class PlayerBehaviorCollector implements Listener {

    static final double MAX_ENTITY_SCAN_RADIUS = 16.0;
    static final double RETREAT_HEALTH_THRESHOLD = MotionFrameRecorder.RETREAT_HEALTH_THRESHOLD;
    static final long ACTION_SIGNAL_WINDOW_MS = MotionFrameRecorder.ACTION_SIGNAL_WINDOW_MS;
    static final double TELEPORT_DISTANCE_THRESHOLD_SQ = BehaviorNoiseFilter.DEFAULT_TELEPORT_DISTANCE_THRESHOLD_SQ;

    private static final int MAX_PENDING_QUEUE_SIZE = 4096;
    private static final int MAX_CHAT_SNIPPET_LENGTH = 140;
    static final int COMMIT_TRACE_MIN_OBSERVATIONS = 25;
    static final long COMMIT_TRACE_INTERVAL_MS = 30_000L;
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern SECTION_COLOR_PATTERN = Pattern.compile("(?i)\\u00A7[0-9a-fk-orx]");

    private static final Set<String> SENSITIVE_COMMANDS = Set.of(
            "login", "l",
            "register", "reg",
            "changepassword", "changepass", "cp",
            "auth", "2fa", "unregister",
            "msg", "tell", "w", "r", "whisper",
            "mail", "email",
            "pm", "m", "emsg", "epm", "etell", "ewhisper", "er"
    );

    private static final Set<String> IGNORED_ADMIN_COMMANDS = Set.of(
            "fp", "spoof", "fozminespoof", "sp",
            "tp", "teleport",
            "gmc", "gms", "gma", "gmsp", "gamemode",
            "invsee", "endersee", "enchant", "give", "i", "item",
            "op", "deop", "ban", "tempban", "unban", "pardon", "kick", "mute",
            "reload", "rl", "stop", "restart",
            "spark", "timings", "lp", "luckperms", "pex", "debug",
            "kill", "summon", "setblock", "fill", "we", "worldedit",
            "vanish", "v", "fly", "god", "heal", "feed"
    );

    private final FozmineSpoofCore plugin;
    private final AiBehaviorConfig config;
    private final LocalBehaviorBank bank;
    private final Logger logger;
    private final LongSupplier clockMillis;
    private final BehaviorNoiseFilter noiseFilter;
    private final MotionFrameRecorder motionRecorder;

    private final ConcurrentLinkedQueue<PendingObservation> pendingObservations = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean flushInFlight = new AtomicBoolean(false);
    private final Object commitTraceLock = new Object();
    private int pendingTraceObservations = 0;
    private int pendingTraceClips = 0;
    private int pendingTraceEat = 0;
    private int pendingTraceRetreat = 0;
    private int pendingTraceCommands = 0;
    private int pendingTraceChats = 0;
    private long lastCommitTraceMs = Long.MIN_VALUE;

    private volatile BukkitTask samplerTask;
    private volatile BukkitTask drainTask;
    private volatile BukkitTask flushTask;

    public PlayerBehaviorCollector(FozmineSpoofCore plugin, AiBehaviorConfig config, LocalBehaviorBank bank) {
        this(
                plugin,
                config,
                bank,
                plugin != null ? plugin.getLogger() : Logger.getLogger(PlayerBehaviorCollector.class.getName()),
                System::currentTimeMillis
        );
    }

    PlayerBehaviorCollector(FozmineSpoofCore plugin,
                            AiBehaviorConfig config,
                            LocalBehaviorBank bank,
                            Logger logger,
                            LongSupplier clockMillis) {
        this(
                plugin,
                config,
                bank,
                logger,
                clockMillis,
                new BehaviorNoiseFilter(TELEPORT_DISTANCE_THRESHOLD_SQ),
                new MotionFrameRecorder()
        );
    }

    PlayerBehaviorCollector(FozmineSpoofCore plugin,
                            AiBehaviorConfig config,
                            LocalBehaviorBank bank,
                            Logger logger,
                            LongSupplier clockMillis,
                            BehaviorNoiseFilter noiseFilter,
                            MotionFrameRecorder motionRecorder) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.bank = Objects.requireNonNull(bank, "bank");
        this.logger = (logger != null) ? logger : Logger.getLogger(PlayerBehaviorCollector.class.getName());
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
        this.noiseFilter = Objects.requireNonNull(noiseFilter, "noiseFilter");
        this.motionRecorder = Objects.requireNonNull(motionRecorder, "motionRecorder");
    }

    /**
     * Registers event listeners and starts main-thread sampling, async drain, and periodic disk flush tasks.
     */
    public void start() {
        stop();
        if (!config.isEnabled() || !config.isCollectorEnabled()) {
            return;
        }
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }

        running.set(true);
        Bukkit.getPluginManager().registerEvents(this, plugin);

        long sampleInterval = Math.max(1L, config.getSampleIntervalTicks());
        samplerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::sampleOnlinePlayers, sampleInterval, sampleInterval);
        drainTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::drainPendingToBank, 20L, 20L);

        long flushTicks = Math.max(20L, config.getFlushIntervalSeconds() * 20L);
        flushTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flushIfDirty, flushTicks, flushTicks);

        AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                "Collector started (sampleIntervalTicks=%d, clipTicks=%d, flushIntervalSec=%d)",
                sampleInterval, config.getMotionClipTicks(), config.getFlushIntervalSeconds());
    }

    /**
     * Stops all scheduled tasks, unregisters listeners, and clears per-player tracking state.
     */
    public void stop() {
        boolean wasRunning = running.getAndSet(false);
        cancelTask(samplerTask);
        samplerTask = null;
        cancelTask(drainTask);
        drainTask = null;
        cancelTask(flushTask);
        flushTask = null;

        if (plugin != null) {
            try {
                HandlerList.unregisterAll(this);
            } catch (Exception ignored) {
            }
        }
        motionRecorder.clear();
        noiseFilter.clear();
        synchronized (commitTraceLock) {
            pendingTraceObservations = 0;
            pendingTraceClips = 0;
            pendingTraceEat = 0;
            pendingTraceRetreat = 0;
            pendingTraceCommands = 0;
            pendingTraceChats = 0;
            lastCommitTraceMs = Long.MIN_VALUE;
        }
        if (wasRunning) {
            AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger, "Collector stopped");
        }
    }

    /**
     * Drains queued observations and triggers an asynchronous atomic flush to disk.
     */
    public CompletableFuture<Boolean> flushAsync() {
        if (!flushInFlight.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(false);
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                int drained = drainPendingToBank();
                boolean saved = bank.saveAtomically();
                AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                        "Async bank flush completed (drained=%d, saved=%s, bankSize=%d)",
                        drained, saved, bank.size());
                future.complete(saved);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            } finally {
                flushInFlight.set(false);
            }
        };

        if (plugin != null && plugin.isEnabled()) {
            try {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
                return future;
            } catch (Exception ignored) {
                // Fall back to common/async execution if Bukkit scheduler is unavailable
            }
        }
        CompletableFuture.runAsync(task);
        return future;
    }

    /**
     * Stops sampling, drains all queued observations into the bank, and performs a blocking atomic save on shutdown.
     */
    public void flushBlockingOnShutdown() {
        stop();
        long deadline = System.currentTimeMillis() + 2000L;
        boolean acquired = flushInFlight.compareAndSet(false, true);
        while (!acquired && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
            acquired = flushInFlight.compareAndSet(false, true);
        }
        try {
            int drained = drainPendingToBank();
            boolean saved = bank.saveAtomically();
            AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                    "Shutdown bank flush completed (drained=%d, saved=%s, bankSize=%d)",
                    drained, saved, bank.size());
        } finally {
            if (acquired) {
                flushInFlight.set(false);
            }
        }
    }

    // --- Event Listeners ---

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player)) {
            return;
        }
        motionRecorder.recordMove(player, event.getFrom(), event.getTo(), clockMillis.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player)) {
            return;
        }
        long now = clockMillis.getAsLong();
        Action action = event.getAction();
        if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
            motionRecorder.recordLeftClick(player, now);
        } else if (action == Action.RIGHT_CLICK_BLOCK) {
            motionRecorder.recordRightClick(player, now);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!isCollecting()) {
            return;
        }
        long now = clockMillis.getAsLong();

        if (event.getDamager() instanceof Player attacker && !shouldSkipRealtimeEvent(attacker)) {
            motionRecorder.recordAttack(attacker, now);
        }

        if (event.getEntity() instanceof Player victim && !shouldSkipRealtimeEvent(victim)) {
            motionRecorder.recordDamaged(victim, now);

            double maxHealth = BotPerceptionService.resolveMaxHealth(victim);
            double remainingHealth = Math.max(0.0, victim.getHealth() - event.getFinalDamage());
            double ratio = (maxHealth > 0.0) ? (remainingHealth / maxHealth) : 1.0;
            if (ratio <= RETREAT_HEALTH_THRESHOLD) {
                enqueueObservation(PendingObservation.retreat(ratio));
                AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                        "Captured retreat observation for %s (healthRatio=%.2f)",
                        safePlayerName(victim), ratio);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerItemConsume(PlayerItemConsumeEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player)) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || !item.getType().isEdible()) {
            return;
        }
        long now = clockMillis.getAsLong();
        motionRecorder.recordEat(player, now);
        int foodLevel = player.getFoodLevel();
        enqueueObservation(PendingObservation.eat(foodLevel));
        AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                "Captured eat observation for %s (food=%d)",
                safePlayerName(player), foodLevel);
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAsyncPlayerChat(AsyncPlayerChatEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player sender = event.getPlayer();
        if (sender == null) {
            return;
        }
        // Thread-safe bot/NPC checks ONLY; never touch Bukkit world/entity state on the async chat thread!
        UUID uuid = sender.getUniqueId();
        if (noiseFilter.isBotSenderThreadSafe(uuid, sender.getName(), getBridge(), getFakePlayerManager())) {
            return;
        }
        String sanitized = sanitizeChatSnippet(event.getMessage());
        if (!sanitized.isEmpty()) {
            enqueueObservation(PendingObservation.chat(sanitized));
            AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                    "Captured human chat snippet from %s: %s",
                    safePlayerName(sender), AiDebugTracer.truncate(sanitized, 60));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player)) {
            return;
        }
        motionRecorder.recordMine(player, clockMillis.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player) || isOpPlayer(player)) {
            return;
        }
        String safeCommand = filterAndNormalizeCommand(event.getMessage());
        if (safeCommand != null) {
            motionRecorder.recordCommandActivity(player, clockMillis.getAsLong());
            enqueueObservation(PendingObservation.command(safeCommand));
            AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                    "Captured command %s from %s", safeCommand, safePlayerName(player));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            UUID uuid = player.getUniqueId();
            motionRecorder.removePlayer(uuid);
            noiseFilter.unmarkKnownNpc(uuid);
        }
    }

    // --- Main-thread Sampling & Async Drain ---

    void sampleOnlinePlayers() {
        if (!isCollecting()) {
            return;
        }
        Collection<? extends Player> players = Bukkit.getOnlinePlayers();
        if (players == null || players.isEmpty()) {
            return;
        }

        long now = clockMillis.getAsLong();
        int sampleInterval = Math.max(1, config.getSampleIntervalTicks());
        int clipTicks = config.getMotionClipTicks();
        long afkThresholdMs = config.getAfkThresholdMs();
        int maxPingMs = config.getMaxPingMs();
        FozminespoofApi bridge = getBridge();
        FakePlayerManager fpm = getFakePlayerManager();

        for (Player player : players) {
            BehaviorNoiseFilter.SkipReason candidateSkip =
                    noiseFilter.validateSampleCandidate(player, bridge, fpm, maxPingMs);
            if (candidateSkip != BehaviorNoiseFilter.SkipReason.NONE) {
                if (player != null && player.getUniqueId() != null) {
                    motionRecorder.removePlayer(player.getUniqueId());
                }
                noiseFilter.recordSkipAndTrace(candidateSkip, safePlayerName(player), now, logger);
                continue;
            }

            MotionFrameRecorder.SampleResult outcome = motionRecorder.samplePlayer(
                    player,
                    player.getLocation(),
                    sampleInterval,
                    clipTicks,
                    afkThresholdMs,
                    now,
                    noiseFilter,
                    () -> sampleContextVector(player)
            );

            if (outcome.skipReason() != BehaviorNoiseFilter.SkipReason.NONE) {
                noiseFilter.recordSkipAndTrace(outcome.skipReason(), safePlayerName(player), now, logger);
            }
            if (outcome.completedClip() != null) {
                enqueueObservation(PendingObservation.clip(outcome.completedClip()));
            }
        }
    }

    /**
     * Drains all pending observations from the lock-free queue into {@link LocalBehaviorBank}.
     */
    public int drainPendingToBank() {
        List<MotionClip> clipBatch = new ArrayList<>();
        int processed = 0;
        int eatCount = 0;
        int retreatCount = 0;
        int commandCount = 0;
        int chatCount = 0;
        PendingObservation obs;
        while ((obs = pendingObservations.poll()) != null) {
            processed++;
            switch (obs.type) {
                case CLIP -> {
                    if (obs.clip != null) {
                        clipBatch.add(obs.clip);
                    }
                }
                case EAT -> {
                    bank.recordEatObservation(obs.intVal);
                    eatCount++;
                }
                case RETREAT -> {
                    bank.recordRetreatObservation(obs.doubleVal);
                    retreatCount++;
                }
                case COMMAND -> {
                    bank.recordCommand(obs.textVal);
                    commandCount++;
                }
                case CHAT -> {
                    bank.recordChatSnippet(obs.textVal);
                    chatCount++;
                }
            }
        }
        if (!clipBatch.isEmpty()) {
            bank.addClips(clipBatch);
        }
        long now = clockMillis.getAsLong();
        int logTotal = 0;
        int logClips = 0;
        int logEat = 0;
        int logRetreat = 0;
        int logCmd = 0;
        int logChat = 0;
        boolean emitCommitTrace = false;
        synchronized (commitTraceLock) {
            if (processed > 0) {
                if (lastCommitTraceMs == Long.MIN_VALUE) {
                    lastCommitTraceMs = now;
                }
                pendingTraceObservations += processed;
                pendingTraceClips += clipBatch.size();
                pendingTraceEat += eatCount;
                pendingTraceRetreat += retreatCount;
                pendingTraceCommands += commandCount;
                pendingTraceChats += chatCount;
            }
            if (pendingTraceObservations > 0
                    && (pendingTraceObservations >= COMMIT_TRACE_MIN_OBSERVATIONS
                    || (lastCommitTraceMs != Long.MIN_VALUE && (now - lastCommitTraceMs) >= COMMIT_TRACE_INTERVAL_MS))) {
                logTotal = pendingTraceObservations;
                logClips = pendingTraceClips;
                logEat = pendingTraceEat;
                logRetreat = pendingTraceRetreat;
                logCmd = pendingTraceCommands;
                logChat = pendingTraceChats;
                pendingTraceObservations = 0;
                pendingTraceClips = 0;
                pendingTraceEat = 0;
                pendingTraceRetreat = 0;
                pendingTraceCommands = 0;
                pendingTraceChats = 0;
                lastCommitTraceMs = now;
                emitCommitTrace = true;
            }
        }
        if (emitCommitTrace) {
            AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                    "Committed %d observations to bank (clips=%d, eat=%d, retreat=%d, cmd=%d, chat=%d, bankSize=%d)",
                    logTotal, logClips, logEat, logRetreat, logCmd, logChat, bank.size());
        }
        return processed;
    }

    private void flushIfDirty() {
        if (!flushInFlight.compareAndSet(false, true)) {
            return;
        }
        try {
            drainPendingToBank();
            if (bank.isDirty()) {
                boolean saved = bank.saveAtomically();
                AiDebugTracer.trace(AiDebugTracer.Category.COLLECT, logger,
                        "Periodic bank flush completed (saved=%s, bankSize=%d)", saved, bank.size());
            }
        } finally {
            flushInFlight.set(false);
        }
    }

    // --- Pure Helper Methods (exposed / delegated for backwards compatibility & unit testing) ---

    public BehaviorNoiseFilter getNoiseFilter() {
        return noiseFilter;
    }

    public MotionFrameRecorder getMotionRecorder() {
        return motionRecorder;
    }

    /**
     * Returns {@code true} if the player is a FozmineSpoof fake player or an external NPC plugin entity.
     */
    public boolean isBotOrNpc(Player player) {
        return isBotOrNpc(player, getBridge(), getFakePlayerManager());
    }

    /**
     * Pure helper checking whether a {@link Player} belongs to FozmineSpoof or carries {@code "NPC"} metadata.
     */
    public static boolean isBotOrNpc(Player player, FozminespoofApi bridge, FakePlayerManager fakePlayerManager) {
        return BehaviorNoiseFilter.isBotOrNpc(player, bridge, fakePlayerManager);
    }

    public static boolean isAllowedGameMode(GameMode gameMode) {
        return BehaviorNoiseFilter.isAllowedGameMode(gameMode);
    }

    public static boolean isAcceptablePing(int pingMs, int maxPingMs) {
        return BehaviorNoiseFilter.isAcceptablePing(pingMs, maxPingMs);
    }

    public static boolean isAfk(double deltaX, double deltaZ, float deltaYaw, long inactiveDurationMs, long afkThresholdMs) {
        return BehaviorNoiseFilter.isAfk(deltaX, deltaZ, deltaYaw, inactiveDurationMs, afkThresholdMs);
    }

    public static boolean shouldSkipSample(boolean isBotOrNpc,
                                           GameMode gameMode,
                                           int pingMs,
                                           int maxPingMs,
                                           boolean isAfk) {
        return BehaviorNoiseFilter.shouldSkipSample(isBotOrNpc, gameMode, pingMs, maxPingMs, isAfk);
    }

    /**
     * Returns {@code true} if the raw command string matches a sensitive auth, password, or private-message command.
     */
    public static boolean isSensitiveCommand(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return false;
        }
        String trimmed = rawMessage.trim();
        if (!trimmed.startsWith("/")) {
            return false;
        }
        String base = extractCommandLabel(trimmed);
        return base != null && SENSITIVE_COMMANDS.contains(base);
    }

    /**
     * Returns {@code true} if the raw command string matches an excluded sensitive, admin, moderation,
     * or debug command.
     */
    public static boolean isIgnoredCommand(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return false;
        }
        String trimmed = rawMessage.trim();
        if (!trimmed.startsWith("/")) {
            return false;
        }
        String base = extractCommandLabel(trimmed);
        return base != null && isExcludedCommandLabel(base);
    }

    /**
     * Filters out sensitive auth/PM and admin/moderation/debug commands and strips arguments, returning
     * the normalized base command (e.g. {@code "/spawn"}) or {@code null} if excluded or invalid.
     */
    public static String filterAndNormalizeCommand(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) {
            return null;
        }
        String trimmed = rawMessage.trim();
        if (!trimmed.startsWith("/")) {
            return null;
        }
        String label = extractCommandLabel(trimmed);
        if (label == null || label.isEmpty() || isExcludedCommandLabel(label)) {
            return null;
        }
        return "/" + label;
    }

    private static boolean isExcludedCommandLabel(String label) {
        return label.startsWith("/")
                || SENSITIVE_COMMANDS.contains(label)
                || IGNORED_ADMIN_COMMANDS.contains(label);
    }

    private static boolean isOpPlayer(Player player) {
        if (player == null) {
            return false;
        }
        try {
            return player.isOp();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String extractCommandLabel(String trimmedCommand) {
        int spaceIdx = trimmedCommand.indexOf(' ');
        String token = (spaceIdx > 0 ? trimmedCommand.substring(1, spaceIdx) : trimmedCommand.substring(1))
                .trim()
                .toLowerCase(Locale.ROOT);
        if (token.isEmpty()) {
            return null;
        }
        int colonIdx = token.lastIndexOf(':');
        if (colonIdx >= 0 && colonIdx + 1 < token.length()) {
            token = token.substring(colonIdx + 1);
        }
        return token;
    }

    /**
     * Strips Minecraft color codes and control characters and caps length for safe LLM prompt inclusion.
     */
    public static String sanitizeChatSnippet(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String stripped = SECTION_COLOR_PATTERN.matcher(raw).replaceAll("");
        stripped = CONTROL_CHARS_PATTERN.matcher(stripped).replaceAll(" ");
        stripped = MULTI_SPACE_PATTERN.matcher(stripped).replaceAll(" ").trim();
        if (stripped.length() > MAX_CHAT_SNIPPET_LENGTH) {
            stripped = stripped.substring(0, MAX_CHAT_SNIPPET_LENGTH).trim();
        }
        return stripped;
    }

    /**
     * Projects world displacement and look deltas into a player-centric {@link MotionClip.TickFrame}.
     */
    public static MotionClip.TickFrame projectTickFrame(double deltaX,
                                                        double deltaZ,
                                                        double deltaY,
                                                        float prevYaw,
                                                        float currYaw,
                                                        float prevPitch,
                                                        float currPitch,
                                                        int ticksElapsed,
                                                        boolean jumping,
                                                        boolean sprinting,
                                                        boolean sneaking,
                                                        boolean swinging) {
        return MotionFrameRecorder.projectTickFrame(
                deltaX, deltaZ, deltaY,
                prevYaw, currYaw, prevPitch, currPitch,
                ticksElapsed, jumping, sprinting, sneaking, swinging
        );
    }

    /**
     * Builds a normalized 6D {@link ContextVector} from raw player state metrics.
     */
    public static ContextVector buildContextVector(double health,
                                                     double maxHealth,
                                                     int foodLevel,
                                                     double nearestEntityDistanceBlocks,
                                                     double maxEntityRangeBlocks,
                                                     double nearestEntityType,
                                                     boolean frontBlocked,
                                                     Material heldMaterial) {
        return BotPerceptionService.buildContextVector(
                health,
                maxHealth,
                foodLevel,
                nearestEntityDistanceBlocks,
                maxEntityRangeBlocks,
                nearestEntityType,
                frontBlocked,
                heldMaterial
        );
    }

    /**
     * Maps a Bukkit {@link Material} to its {@link ContextVector.HeldItemCategory}.
     */
    public static ContextVector.HeldItemCategory classifyHeldItem(Material material) {
        return BotPerceptionService.classifyHeldItem(material);
    }

    /**
     * Encodes nearby entity type into {@code ContextVector} scale: {@code 1.0}=Player, {@code 0.5}=Mob, {@code 0.0}=None.
     */
    public static double classifyEntityType(Entity entity) {
        return BotPerceptionService.classifyEntityType(entity);
    }

    public static double classifyEntityType(boolean isPlayer, boolean isLivingMob) {
        return BotPerceptionService.classifyEntityType(isPlayer, isLivingMob);
    }

    static float wrapDegrees(float degrees) {
        return MotionFrameRecorder.wrapDegrees(degrees);
    }

    // --- Internal Helpers ---

    private boolean isCollecting() {
        return config.isEnabled() && config.isCollectorEnabled();
    }

    private FozminespoofApi getBridge() {
        return (plugin != null) ? plugin.getBridge() : null;
    }

    private FakePlayerManager getFakePlayerManager() {
        return (plugin != null) ? plugin.getFakePlayerManager() : null;
    }

    private boolean shouldSkipRealtimeEvent(Player player) {
        BehaviorNoiseFilter.SkipReason skip = noiseFilter.validateRealtimeEvent(
                player, getBridge(), getFakePlayerManager(), config.getMaxPingMs());
        return skip != BehaviorNoiseFilter.SkipReason.NONE;
    }

    private void enqueueObservation(PendingObservation observation) {
        if (pendingObservations.size() >= MAX_PENDING_QUEUE_SIZE) {
            pendingObservations.poll();
        }
        pendingObservations.offer(observation);
    }

    private ContextVector sampleContextVector(Player player) {
        return BotPerceptionService.buildContextVector(player, MAX_ENTITY_SCAN_RADIUS, MAX_ENTITY_SCAN_RADIUS);
    }

    private static String safePlayerName(Player player) {
        if (player == null) {
            return "<null>";
        }
        try {
            String name = player.getName();
            return (name != null && !name.isBlank()) ? name : "<unnamed>";
        } catch (Throwable ignored) {
            return "<unknown>";
        }
    }

    private static void cancelTask(BukkitTask task) {
        if (task != null) {
            try {
                task.cancel();
            } catch (Exception ignored) {
            }
        }
    }

    private enum ObservationType {
        CLIP, EAT, RETREAT, COMMAND, CHAT
    }

    private static final class PendingObservation {
        final ObservationType type;
        final MotionClip clip;
        final int intVal;
        final double doubleVal;
        final String textVal;

        private PendingObservation(ObservationType type, MotionClip clip, int intVal, double doubleVal, String textVal) {
            this.type = type;
            this.clip = clip;
            this.intVal = intVal;
            this.doubleVal = doubleVal;
            this.textVal = textVal;
        }

        static PendingObservation clip(MotionClip clip) {
            return new PendingObservation(ObservationType.CLIP, clip, 0, 0.0, null);
        }

        static PendingObservation eat(int foodLevel) {
            return new PendingObservation(ObservationType.EAT, null, foodLevel, 0.0, null);
        }

        static PendingObservation retreat(double healthRatio) {
            return new PendingObservation(ObservationType.RETREAT, null, 0, healthRatio, null);
        }

        static PendingObservation command(String cmd) {
            return new PendingObservation(ObservationType.COMMAND, null, 0, 0.0, cmd);
        }

        static PendingObservation chat(String text) {
            return new PendingObservation(ObservationType.CHAT, null, 0, 0.0, text);
        }
    }
}
