package org.phantam.fozminespoofcore.ai.collector;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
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
import org.bukkit.util.Vector;
import org.phantam.fozminespoofapi.FozminespoofApi;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Passively observes real human players via Bukkit listeners and a lightweight tick sampler,
 * projects movement into {@link MotionClip} windows, and drains observations off the main thread
 * into {@link LocalBehaviorBank}.
 */
public class PlayerBehaviorCollector implements Listener {

    static final double MAX_ENTITY_SCAN_RADIUS = 16.0;
    static final double RETREAT_HEALTH_THRESHOLD = 0.35;
    static final long ACTION_SIGNAL_WINDOW_MS = 1500L;
    static final double TELEPORT_DISTANCE_THRESHOLD_SQ = 64.0;

    private static final int MAX_PENDING_QUEUE_SIZE = 4096;
    private static final int MAX_CHAT_SNIPPET_LENGTH = 140;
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

    private final FozmineSpoofCore plugin;
    private final AiBehaviorConfig config;
    private final LocalBehaviorBank bank;
    private final Logger logger;
    private final LongSupplier clockMillis;

    private final Map<UUID, PlayerTrackingState> trackingStates = new ConcurrentHashMap<>();
    private final Set<UUID> knownNpcPlayers = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<PendingObservation> pendingObservations = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean flushInFlight = new AtomicBoolean(false);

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
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.bank = Objects.requireNonNull(bank, "bank");
        this.logger = (logger != null) ? logger : Logger.getLogger(PlayerBehaviorCollector.class.getName());
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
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
    }

    /**
     * Stops all scheduled tasks, unregisters listeners, and clears per-player tracking state.
     */
    public void stop() {
        running.set(false);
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
        trackingStates.clear();
        knownNpcPlayers.clear();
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
                drainPendingToBank();
                boolean saved = bank.saveAtomically();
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
        drainPendingToBank();
        bank.saveAtomically();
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
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        long now = clockMillis.getAsLong();
        PlayerTrackingState state = getOrCreateState(player, now);

        if (from.getWorld() != null && to.getWorld() != null && !from.getWorld().equals(to.getWorld())) {
            state.resetPosition(to, now);
            return;
        }

        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        float dYaw = wrapDegrees(to.getYaw() - from.getYaw());

        if (dx != 0.0 || dz != 0.0 || dYaw != 0.0f) {
            state.lastActivityMs = now;
        }
        if (dy > 0.08 && !player.isOnGround()) {
            state.jumpedSinceLastSample = true;
        }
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
        PlayerTrackingState state = getOrCreateState(player, now);
        state.lastActivityMs = now;

        Action action = event.getAction();
        if (action == Action.LEFT_CLICK_AIR || action == Action.LEFT_CLICK_BLOCK) {
            state.swungSinceLastSample = true;
        } else if (action == Action.RIGHT_CLICK_BLOCK) {
            state.lastGatherMs = now;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (!isCollecting()) {
            return;
        }
        long now = clockMillis.getAsLong();

        if (event.getDamager() instanceof Player attacker && !shouldSkipRealtimeEvent(attacker)) {
            PlayerTrackingState state = getOrCreateState(attacker, now);
            state.lastActivityMs = now;
            state.lastAttackMs = now;
            state.swungSinceLastSample = true;
        }

        if (event.getEntity() instanceof Player victim && !shouldSkipRealtimeEvent(victim)) {
            PlayerTrackingState state = getOrCreateState(victim, now);
            state.lastActivityMs = now;
            state.lastDamagedMs = now;

            double maxHealth = resolveMaxHealth(victim);
            double remainingHealth = Math.max(0.0, victim.getHealth() - event.getFinalDamage());
            double ratio = (maxHealth > 0.0) ? (remainingHealth / maxHealth) : 1.0;
            if (ratio <= RETREAT_HEALTH_THRESHOLD) {
                enqueueObservation(PendingObservation.retreat(ratio));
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
        PlayerTrackingState state = getOrCreateState(player, now);
        state.lastActivityMs = now;
        state.lastEatMs = now;
        enqueueObservation(PendingObservation.eat(player.getFoodLevel()));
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
        if (knownNpcPlayers.contains(uuid) || isBotSenderThreadSafe(uuid, sender.getName())) {
            return;
        }
        String sanitized = sanitizeChatSnippet(event.getMessage());
        if (!sanitized.isEmpty()) {
            enqueueObservation(PendingObservation.chat(sanitized));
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
        long now = clockMillis.getAsLong();
        PlayerTrackingState state = getOrCreateState(player, now);
        state.lastActivityMs = now;
        state.lastMineMs = now;
        state.swungSinceLastSample = true;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        if (!isCollecting()) {
            return;
        }
        Player player = event.getPlayer();
        if (shouldSkipRealtimeEvent(player)) {
            return;
        }
        String safeCommand = filterAndNormalizeCommand(event.getMessage());
        if (safeCommand != null) {
            long now = clockMillis.getAsLong();
            PlayerTrackingState state = getOrCreateState(player, now);
            state.lastActivityMs = now;
            enqueueObservation(PendingObservation.command(safeCommand));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            UUID uuid = player.getUniqueId();
            trackingStates.remove(uuid);
            knownNpcPlayers.remove(uuid);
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
        int targetFrames = Math.max(1, config.getMotionClipTicks() / sampleInterval);
        long afkThresholdMs = config.getAfkThresholdMs();
        int maxPingMs = config.getMaxPingMs();

        for (Player player : players) {
            if (player == null || !player.isOnline()) {
                continue;
            }
            if (isBotOrNpc(player)) {
                knownNpcPlayers.add(player.getUniqueId());
                trackingStates.remove(player.getUniqueId());
                continue;
            }
            knownNpcPlayers.remove(player.getUniqueId());

            if (!isAllowedGameMode(player.getGameMode()) || !isAcceptablePing(player.getPing(), maxPingMs)) {
                trackingStates.remove(player.getUniqueId());
                continue;
            }

            Location loc = player.getLocation();
            PlayerTrackingState state = trackingStates.get(player.getUniqueId());
            if (state == null) {
                trackingStates.put(player.getUniqueId(), new PlayerTrackingState(loc, now));
                continue;
            }

            if (state.world == null || loc.getWorld() == null || !state.world.equals(loc.getWorld())) {
                state.resetPosition(loc, now);
                continue;
            }

            double deltaX = loc.getX() - state.x;
            double deltaY = loc.getY() - state.y;
            double deltaZ = loc.getZ() - state.z;
            if ((deltaX * deltaX + deltaY * deltaY + deltaZ * deltaZ) > TELEPORT_DISTANCE_THRESHOLD_SQ) {
                state.resetPosition(loc, now);
                continue;
            }

            float deltaYaw = wrapDegrees(loc.getYaw() - state.yaw);
            if (deltaX != 0.0 || deltaZ != 0.0 || deltaYaw != 0.0f) {
                state.lastActivityMs = now;
            }

            long inactiveMs = Math.max(0L, now - state.lastActivityMs);
            if (isAfk(deltaX, deltaZ, deltaYaw, inactiveMs, afkThresholdMs)) {
                // Discard incomplete window while AFK so motionless ticks are not learned.
                state.frames.clear();
                state.jumpedSinceLastSample = false;
                state.swungSinceLastSample = false;
                state.x = loc.getX();
                state.y = loc.getY();
                state.z = loc.getZ();
                state.yaw = loc.getYaw();
                state.pitch = loc.getPitch();
                continue;
            }

            boolean jumping = state.jumpedSinceLastSample || (!player.isOnGround() && deltaY > 0.05);
            MotionClip.TickFrame frame = projectTickFrame(
                    deltaX,
                    deltaZ,
                    deltaY,
                    state.yaw,
                    loc.getYaw(),
                    state.pitch,
                    loc.getPitch(),
                    sampleInterval,
                    jumping,
                    player.isSprinting(),
                    player.isSneaking(),
                    state.swungSinceLastSample
            );

            state.x = loc.getX();
            state.y = loc.getY();
            state.z = loc.getZ();
            state.yaw = loc.getYaw();
            state.pitch = loc.getPitch();
            state.jumpedSinceLastSample = false;
            state.swungSinceLastSample = false;

            if (state.frames.isEmpty()) {
                state.windowStartContext = sampleContextVector(player);
            }
            state.frames.add(frame);

            if (state.frames.size() >= targetFrames) {
                ContextVector ctx = (state.windowStartContext != null)
                        ? state.windowStartContext
                        : sampleContextVector(player);
                String actionTag = resolveActionTag(state, ctx, now);
                MotionClip clip = new MotionClip(ctx, actionTag, now, state.frames);
                enqueueObservation(PendingObservation.clip(clip));
                state.frames.clear();
                state.windowStartContext = null;
            }
        }
    }

    /**
     * Drains all pending observations from the lock-free queue into {@link LocalBehaviorBank}.
     */
    public int drainPendingToBank() {
        List<MotionClip> clipBatch = new ArrayList<>();
        int processed = 0;
        PendingObservation obs;
        while ((obs = pendingObservations.poll()) != null) {
            processed++;
            switch (obs.type) {
                case CLIP -> {
                    if (obs.clip != null) {
                        clipBatch.add(obs.clip);
                    }
                }
                case EAT -> bank.recordEatObservation(obs.intVal);
                case RETREAT -> bank.recordRetreatObservation(obs.doubleVal);
                case COMMAND -> bank.recordCommand(obs.textVal);
                case CHAT -> bank.recordChatSnippet(obs.textVal);
            }
        }
        if (!clipBatch.isEmpty()) {
            bank.addClips(clipBatch);
        }
        return processed;
    }

    private void flushIfDirty() {
        drainPendingToBank();
        if (bank.isDirty()) {
            bank.saveAtomically();
        }
    }

    // --- Pure Helper Methods (exposed for thorough unit testing) ---

    /**
     * Returns {@code true} if the player is a FozmineSpoof fake player or an external NPC plugin entity.
     */
    public boolean isBotOrNpc(Player player) {
        FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
        FakePlayerManager fpm = (plugin != null) ? plugin.getFakePlayerManager() : null;
        return isBotOrNpc(player, bridge, fpm);
    }

    /**
     * Pure helper checking whether a {@link Player} belongs to FozmineSpoof or carries {@code "NPC"} metadata.
     */
    public static boolean isBotOrNpc(Player player, FozminespoofApi bridge, FakePlayerManager fakePlayerManager) {
        if (player == null) {
            return true;
        }
        UUID uuid = player.getUniqueId();
        if (bridge != null && uuid != null && bridge.isFakePlayer(uuid)) {
            return true;
        }
        String name = player.getName();
        if (fakePlayerManager != null && name != null && fakePlayerManager.isBotOnline(name)) {
            return true;
        }
        return player.hasMetadata("NPC");
    }

    private boolean isBotSenderThreadSafe(UUID uuid, String name) {
        FozminespoofApi bridge = (plugin != null) ? plugin.getBridge() : null;
        if (bridge != null && uuid != null && bridge.isFakePlayer(uuid)) {
            return true;
        }
        FakePlayerManager fpm = (plugin != null) ? plugin.getFakePlayerManager() : null;
        return fpm != null && name != null && fpm.isBotOnline(name);
    }

    public static boolean isAllowedGameMode(GameMode gameMode) {
        return gameMode == GameMode.SURVIVAL || gameMode == GameMode.ADVENTURE;
    }

    public static boolean isAcceptablePing(int pingMs, int maxPingMs) {
        return pingMs <= maxPingMs;
    }

    public static boolean isAfk(double deltaX, double deltaZ, float deltaYaw, long inactiveDurationMs, long afkThresholdMs) {
        return deltaX == 0.0
                && deltaZ == 0.0
                && deltaYaw == 0.0f
                && inactiveDurationMs > afkThresholdMs;
    }

    public static boolean shouldSkipSample(boolean isBotOrNpc,
                                           GameMode gameMode,
                                           int pingMs,
                                           int maxPingMs,
                                           boolean isAfk) {
        return isBotOrNpc
                || !isAllowedGameMode(gameMode)
                || !isAcceptablePing(pingMs, maxPingMs)
                || isAfk;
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
     * Filters out sensitive auth/PM commands and strips arguments, returning the normalized base command
     * (e.g. {@code "/spawn"}) or {@code null} if excluded or invalid.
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
        if (label == null || label.isEmpty() || SENSITIVE_COMMANDS.contains(label)) {
            return null;
        }
        return "/" + label;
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
        int safeTicks = Math.max(1, ticksElapsed);
        double yawRad = Math.toRadians(currYaw);
        double forwardX = -Math.sin(yawRad);
        double forwardZ = Math.cos(yawRad);
        double strafeX = Math.cos(yawRad);
        double strafeZ = Math.sin(yawRad);

        float forwardDelta = (float) ((deltaX * forwardX + deltaZ * forwardZ) / safeTicks);
        float strafeDelta = (float) ((deltaX * strafeX + deltaZ * strafeZ) / safeTicks);
        float dYaw = wrapDegrees(currYaw - prevYaw);
        float dPitch = currPitch - prevPitch;

        return new MotionClip.TickFrame(
                dYaw,
                dPitch,
                forwardDelta,
                strafeDelta,
                jumping,
                sprinting,
                sneaking,
                swinging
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
        double healthRatio = (Double.isFinite(health) && Double.isFinite(maxHealth) && maxHealth > 0.0)
                ? health / maxHealth
                : 0.0;
        double foodRatio = foodLevel / 20.0;
        double range = (Double.isFinite(maxEntityRangeBlocks) && maxEntityRangeBlocks > 0.0)
                ? maxEntityRangeBlocks
                : MAX_ENTITY_SCAN_RADIUS;
        double distNorm = (Double.isFinite(nearestEntityDistanceBlocks) && nearestEntityDistanceBlocks >= 0.0)
                ? Math.min(1.0, nearestEntityDistanceBlocks / range)
                : 1.0;

        return new ContextVector(
                healthRatio,
                foodRatio,
                distNorm,
                nearestEntityType,
                frontBlocked,
                classifyHeldItem(heldMaterial)
        );
    }

    /**
     * Maps a Bukkit {@link Material} to its {@link ContextVector.HeldItemCategory}.
     */
    public static ContextVector.HeldItemCategory classifyHeldItem(Material material) {
        if (material == null || material.isAir()) {
            return ContextVector.HeldItemCategory.EMPTY;
        }
        if (material.isEdible()) {
            return ContextVector.HeldItemCategory.FOOD;
        }
        String name = material.name();
        if (name.endsWith("_SWORD")
                || "BOW".equals(name)
                || "CROSSBOW".equals(name)
                || "TRIDENT".equals(name)) {
            return ContextVector.HeldItemCategory.WEAPON;
        }
        if (name.endsWith("_PICKAXE")
                || name.endsWith("_AXE")
                || name.endsWith("_SHOVEL")
                || name.endsWith("_HOE")
                || "SHEARS".equals(name)
                || "FISHING_ROD".equals(name)
                || "FLINT_AND_STEEL".equals(name)) {
            return ContextVector.HeldItemCategory.TOOL;
        }
        return ContextVector.HeldItemCategory.EMPTY;
    }

    /**
     * Encodes nearby entity type into {@code ContextVector} scale: {@code 1.0}=Player, {@code 0.5}=Mob, {@code 0.0}=None.
     */
    public static double classifyEntityType(Entity entity) {
        if (entity == null) {
            return 0.0;
        }
        return classifyEntityType(entity instanceof Player, entity instanceof LivingEntity);
    }

    public static double classifyEntityType(boolean isPlayer, boolean isLivingMob) {
        if (isPlayer) {
            return 1.0;
        }
        if (isLivingMob) {
            return 0.5;
        }
        return 0.0;
    }

    static float wrapDegrees(float degrees) {
        if (!Float.isFinite(degrees)) {
            return 0.0f;
        }
        float wrapped = degrees % 360.0f;
        if (wrapped >= 180.0f) {
            wrapped -= 360.0f;
        }
        if (wrapped < -180.0f) {
            wrapped += 360.0f;
        }
        return wrapped;
    }

    // --- Internal Helpers ---

    private boolean isCollecting() {
        return config.isEnabled() && config.isCollectorEnabled();
    }

    private boolean shouldSkipRealtimeEvent(Player player) {
        if (player == null) {
            return true;
        }
        if (isBotOrNpc(player)) {
            knownNpcPlayers.add(player.getUniqueId());
            return true;
        }
        knownNpcPlayers.remove(player.getUniqueId());
        return !isAllowedGameMode(player.getGameMode())
                || !isAcceptablePing(player.getPing(), config.getMaxPingMs());
    }

    private PlayerTrackingState getOrCreateState(Player player, long now) {
        return trackingStates.computeIfAbsent(player.getUniqueId(),
                id -> new PlayerTrackingState(player.getLocation(), now));
    }

    private void enqueueObservation(PendingObservation observation) {
        if (pendingObservations.size() >= MAX_PENDING_QUEUE_SIZE) {
            pendingObservations.poll();
        }
        pendingObservations.offer(observation);
    }

    private ContextVector sampleContextVector(Player player) {
        double maxHealth = resolveMaxHealth(player);
        double health = player.getHealth();
        int food = player.getFoodLevel();

        Location loc = player.getLocation();
        double nearestDist = MAX_ENTITY_SCAN_RADIUS;
        double nearestType = 0.0;

        List<Entity> nearby = player.getNearbyEntities(MAX_ENTITY_SCAN_RADIUS, MAX_ENTITY_SCAN_RADIUS, MAX_ENTITY_SCAN_RADIUS);
        if (nearby != null) {
            for (Entity entity : nearby) {
                if (entity == null || entity.equals(player) || !(entity instanceof LivingEntity living) || living.isDead()) {
                    continue;
                }
                if (entity instanceof Player other && other.getGameMode() == GameMode.SPECTATOR) {
                    continue;
                }
                double dist = entity.getLocation().distance(loc);
                if (dist < nearestDist) {
                    nearestDist = dist;
                    nearestType = classifyEntityType(entity);
                }
            }
        }

        boolean frontBlocked = isFrontBlocked(player, loc);
        ItemStack mainHand = player.getInventory() != null ? player.getInventory().getItemInMainHand() : null;
        Material heldMat = (mainHand != null) ? mainHand.getType() : Material.AIR;

        return buildContextVector(
                health,
                maxHealth,
                food,
                nearestDist,
                MAX_ENTITY_SCAN_RADIUS,
                nearestType,
                frontBlocked,
                heldMat
        );
    }

    private static double resolveMaxHealth(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        return (attr != null && attr.getValue() > 0.0) ? attr.getValue() : 20.0;
    }

    private static boolean isFrontBlocked(Player player, Location loc) {
        World world = loc.getWorld();
        if (world == null) {
            return false;
        }
        Vector dir = loc.getDirection().setY(0);
        if (dir.lengthSquared() < 1e-6) {
            return false;
        }
        dir.normalize();
        Location waistFront = loc.clone().add(dir.getX() * 0.9, 0.5, dir.getZ() * 0.9);
        Location eyeFront = loc.clone().add(dir.getX() * 0.9, 1.5, dir.getZ() * 0.9);
        if (!world.isChunkLoaded(waistFront.getBlockX() >> 4, waistFront.getBlockZ() >> 4)) {
            return false;
        }
        Block waistBlock = world.getBlockAt(waistFront);
        Block eyeBlock = world.getBlockAt(eyeFront);
        return (waistBlock != null && waistBlock.getType().isSolid())
                || (eyeBlock != null && eyeBlock.getType().isSolid());
    }

    private static String resolveActionTag(PlayerTrackingState state, ContextVector ctx, long now) {
        if ((now - state.lastEatMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "EAT";
        }
        if ((now - state.lastAttackMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "ATTACK";
        }
        if ((now - state.lastDamagedMs) <= ACTION_SIGNAL_WINDOW_MS && ctx.getHealthRatio() <= RETREAT_HEALTH_THRESHOLD) {
            return "FLEE";
        }
        if ((now - state.lastMineMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "MINE";
        }
        if ((now - state.lastGatherMs) <= ACTION_SIGNAL_WINDOW_MS) {
            return "GATHER";
        }

        boolean movedHorizontally = false;
        boolean rotatedHead = false;
        for (MotionClip.TickFrame frame : state.frames) {
            if (Math.abs(frame.forwardDelta()) > 0.01f || Math.abs(frame.strafeDelta()) > 0.01f || frame.sprinting()) {
                movedHorizontally = true;
            }
            if (Math.abs(frame.deltaYaw()) > 0.5f || Math.abs(frame.deltaPitch()) > 0.5f) {
                rotatedHead = true;
            }
        }
        if (movedHorizontally) {
            return "WANDER";
        }
        if (rotatedHead) {
            return "LOOK_AROUND";
        }
        return "IDLE";
    }

    private static void cancelTask(BukkitTask task) {
        if (task != null) {
            try {
                task.cancel();
            } catch (Exception ignored) {
            }
        }
    }

    private static final class PlayerTrackingState {
        World world;
        double x;
        double y;
        double z;
        float yaw;
        float pitch;
        long lastActivityMs;
        long lastAttackMs;
        long lastDamagedMs;
        long lastMineMs;
        long lastGatherMs;
        long lastEatMs;
        boolean jumpedSinceLastSample;
        boolean swungSinceLastSample;
        ContextVector windowStartContext;
        final List<MotionClip.TickFrame> frames = new ArrayList<>(16);

        PlayerTrackingState(Location loc, long now) {
            resetPosition(loc, now);
            this.lastActivityMs = now;
        }

        void resetPosition(Location loc, long now) {
            if (loc != null) {
                this.world = loc.getWorld();
                this.x = loc.getX();
                this.y = loc.getY();
                this.z = loc.getZ();
                this.yaw = loc.getYaw();
                this.pitch = loc.getPitch();
            }
            this.frames.clear();
            this.windowStartContext = null;
            this.jumpedSinceLastSample = false;
            this.swungSinceLastSample = false;
            this.lastActivityMs = now;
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
