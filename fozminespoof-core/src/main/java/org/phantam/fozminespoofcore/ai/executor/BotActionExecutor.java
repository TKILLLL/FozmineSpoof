package org.phantam.fozminespoofcore.ai.executor;

import org.bukkit.Effect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.DecisionApplier;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.config.ConfigManager;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * Tick-level strategic and physical action executor for fake players.
 * Implements {@link DecisionApplier} and delegates all Bukkit/Paper interactions through
 * {@link BotWorldAdapter} so behavior remains identical across all supported Minecraft versions
 * without touching NMS modules.
 */
public class BotActionExecutor implements DecisionApplier {

    static final int EAT_CADENCE_TICKS = 32;
    static final int DEFAULT_MINE_TICKS = 20;
    static final int ATTACK_COOLDOWN_TICKS = 12;
    static final double COMBAT_REACH_BLOCKS = 3.2;
    static final double MINE_REACH_BLOCKS = 4.5;
    static final double MOVE_ARRIVAL_RADIUS = 1.0;
    static final double FOLLOW_DISTANCE = 2.6;
    static final double FLEE_SAFE_DISTANCE = 16.0;
    static final int MAX_CHAT_LENGTH = 256;

    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    /**
     * Version-independent world/entity adapter isolating Bukkit API side-effects for cross-version safety and unit testing.
     */
    public interface BotWorldAdapter {

        Location getLocation(Player bot);

        void teleportAndRotate(Player bot, Location destination);

        void setRotation(Player bot, float yaw, float pitch);

        void setVelocity(Player bot, Vector velocity);

        Vector getVelocity(Player bot);

        void setSprinting(Player bot, boolean sprinting);

        void setSneaking(Player bot, boolean sneaking);

        void swingMainHand(Player bot);

        boolean isSolidBlock(World world, int x, int y, int z);

        boolean isPassableBlock(World world, int x, int y, int z);

        boolean isWater(World world, int x, int y, int z);

        boolean isHazardBlock(World world, int x, int y, int z);

        boolean hasSolidGroundBelow(Location loc);

        boolean breakBlock(Player bot, Block block);

        void playBlockHitEffect(Player bot, Block block);

        List<Entity> getNearbyEntities(Player bot, double radiusX, double radiusY, double radiusZ);

        Entity findEntity(Player bot, String targetIdentifier, double radius);

        void attackEntity(Player bot, Entity target, boolean applyDamage);

        boolean tryConsumeHeldFood(Player bot);

        void playEatAnimationTick(Player bot);

        void sendChat(Player bot, String message);

        boolean performCommand(Player bot, String commandWithoutLeadingSlash);

        boolean isBotAliveAndOnline(Player bot);

        String getWorldName(Player bot);

        double getHealthRatio(Player bot);

        int getFoodLevel(Player bot);
    }

    /**
     * Default Paper/Bukkit 1.19.4+ implementation of {@link BotWorldAdapter}.
     */
    public static class BukkitBotWorldAdapter implements BotWorldAdapter {

        @Override
        public Location getLocation(Player bot) {
            return bot != null ? bot.getLocation() : null;
        }

        @Override
        public void teleportAndRotate(Player bot, Location destination) {
            if (bot != null && destination != null) {
                bot.teleport(destination);
            }
        }

        @Override
        public void setRotation(Player bot, float yaw, float pitch) {
            if (bot != null) {
                bot.setRotation(yaw, pitch);
            }
        }

        @Override
        public void setVelocity(Player bot, Vector velocity) {
            if (bot != null && velocity != null) {
                bot.setVelocity(velocity);
            }
        }

        @Override
        public Vector getVelocity(Player bot) {
            return bot != null ? bot.getVelocity() : new Vector();
        }

        @Override
        public void setSprinting(Player bot, boolean sprinting) {
            if (bot != null) {
                bot.setSprinting(sprinting);
            }
        }

        @Override
        public void setSneaking(Player bot, boolean sneaking) {
            if (bot != null) {
                bot.setSneaking(sneaking);
            }
        }

        @Override
        public void swingMainHand(Player bot) {
            if (bot != null) {
                bot.swingMainHand();
            }
        }

        @Override
        public boolean isSolidBlock(World world, int x, int y, int z) {
            if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return false;
            }
            Material type = world.getBlockAt(x, y, z).getType();
            return type.isSolid();
        }

        @Override
        public boolean isPassableBlock(World world, int x, int y, int z) {
            if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return true;
            }
            Block block = world.getBlockAt(x, y, z);
            return block.isPassable() && !isHazardBlock(world, x, y, z);
        }

        @Override
        public boolean isWater(World world, int x, int y, int z) {
            if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return false;
            }
            Material type = world.getBlockAt(x, y, z).getType();
            return type == Material.WATER;
        }

        @Override
        public boolean isHazardBlock(World world, int x, int y, int z) {
            if (world == null || y < world.getMinHeight() || y >= world.getMaxHeight()) {
                return false;
            }
            Material type = world.getBlockAt(x, y, z).getType();
            return type == Material.LAVA
                    || type == Material.FIRE
                    || type == Material.SOUL_FIRE
                    || type == Material.MAGMA_BLOCK
                    || type == Material.CAMPFIRE
                    || type == Material.SOUL_CAMPFIRE
                    || type == Material.CACTUS
                    || type == Material.SWEET_BERRY_BUSH
                    || type == Material.WITHER_ROSE;
        }

        @Override
        public boolean hasSolidGroundBelow(Location loc) {
            if (loc == null || loc.getWorld() == null) {
                return false;
            }
            World world = loc.getWorld();
            int bx = loc.getBlockX();
            int bz = loc.getBlockZ();
            int startY = Math.min(world.getMaxHeight() - 1, loc.getBlockY());
            int minY = world.getMinHeight();
            for (int y = startY; y >= minY; y--) {
                Material type = world.getBlockAt(bx, y, bz).getType();
                if (type.isSolid()) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean breakBlock(Player bot, Block block) {
            if (bot == null || block == null) {
                return false;
            }
            bot.swingMainHand();
            return bot.breakBlock(block);
        }

        @Override
        public void playBlockHitEffect(Player bot, Block block) {
            if (bot == null || block == null) {
                return;
            }
            bot.swingMainHand();
            World world = block.getWorld();
            if (world != null) {
                world.playEffect(block.getLocation(), Effect.STEP_SOUND, block.getType());
            }
        }

        @Override
        public List<Entity> getNearbyEntities(Player bot, double radiusX, double radiusY, double radiusZ) {
            if (bot == null) {
                return List.of();
            }
            return bot.getNearbyEntities(radiusX, radiusY, radiusZ);
        }

        @Override
        public Entity findEntity(Player bot, String targetIdentifier, double radius) {
            if (bot == null || targetIdentifier == null || targetIdentifier.isBlank()) {
                return null;
            }
            String trimmed = targetIdentifier.trim();
            UUID parsedUuid = null;
            try {
                parsedUuid = UUID.fromString(trimmed);
            } catch (IllegalArgumentException ignored) {
            }

            Location origin = bot.getLocation();
            Entity best = null;
            double bestDistSq = Double.MAX_VALUE;
            for (Entity entity : bot.getNearbyEntities(radius, radius, radius)) {
                if (entity == null || entity.getUniqueId().equals(bot.getUniqueId())) {
                    continue;
                }
                if (parsedUuid != null && parsedUuid.equals(entity.getUniqueId())) {
                    return entity;
                }
                boolean nameMatch = trimmed.equalsIgnoreCase(entity.getName())
                        || trimmed.equalsIgnoreCase(entity.getType().name());
                if (nameMatch) {
                    double distSq = origin.distanceSquared(entity.getLocation());
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        best = entity;
                    }
                }
            }
            return best;
        }

        @Override
        public void attackEntity(Player bot, Entity target, boolean applyDamage) {
            if (bot == null || target == null) {
                return;
            }
            bot.swingMainHand();
            if (applyDamage && target.isValid()) {
                bot.attack(target);
            }
        }

        @Override
        public boolean tryConsumeHeldFood(Player bot) {
            if (bot == null) {
                return false;
            }
            ItemStack main = bot.getInventory().getItemInMainHand();
            boolean edible = main != null && main.getType().isEdible();
            if (edible && main.getAmount() > 0) {
                main.setAmount(main.getAmount() - 1);
            }
            int nextFood = Math.min(20, bot.getFoodLevel() + 6);
            bot.setFoodLevel(nextFood);
            bot.setSaturation(Math.min(20.0f, bot.getSaturation() + 4.0f));
            if (bot.getWorld() != null) {
                bot.getWorld().playSound(bot.getLocation(), Sound.ENTITY_PLAYER_BURP, 0.7f, 1.0f);
            }
            return edible;
        }

        @Override
        public void playEatAnimationTick(Player bot) {
            if (bot != null && bot.getWorld() != null) {
                bot.getWorld().playSound(bot.getLocation(), Sound.ENTITY_GENERIC_EAT, 0.5f, 1.0f);
            }
        }

        @Override
        public void sendChat(Player bot, String message) {
            if (bot != null && message != null && !message.isEmpty()) {
                bot.chat(message);
            }
        }

        @Override
        public boolean performCommand(Player bot, String commandWithoutLeadingSlash) {
            if (bot == null || commandWithoutLeadingSlash == null || commandWithoutLeadingSlash.isBlank()) {
                return false;
            }
            return bot.performCommand(commandWithoutLeadingSlash);
        }

        @Override
        public boolean isBotAliveAndOnline(Player bot) {
            return bot != null && bot.isOnline() && !bot.isDead();
        }

        @Override
        public String getWorldName(Player bot) {
            return (bot != null && bot.getWorld() != null) ? bot.getWorld().getName() : "";
        }

        @Override
        public double getHealthRatio(Player bot) {
            if (bot == null) {
                return 1.0;
            }
            AttributeInstance attr = bot.getAttribute(Attribute.GENERIC_MAX_HEALTH);
            double max = (attr != null && attr.getValue() > 0.0) ? attr.getValue() : 20.0;
            return Math.max(0.0, Math.min(1.0, bot.getHealth() / max));
        }

        @Override
        public int getFoodLevel(Player bot) {
            return bot != null ? bot.getFoodLevel() : 20;
        }
    }

    private final AiBehaviorConfig config;
    private final String botWorldName;
    private final BotMotionHumanizer motionHumanizer;
    private final BotWorldAdapter worldAdapter;
    private final Random injectedRandom;
    private final ConcurrentHashMap<UUID, BotExecutionState> botStates = new ConcurrentHashMap<>();

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer) {
        this(config,
                coreConfig != null ? coreConfig.getBotWorldName() : "botworld",
                motionHumanizer,
                new BukkitBotWorldAdapter(),
                null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             ConfigManager coreConfig,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter) {
        this(config,
                coreConfig != null ? coreConfig.getBotWorldName() : "botworld",
                motionHumanizer,
                worldAdapter,
                null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             String botWorldName,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter) {
        this(config, botWorldName, motionHumanizer, worldAdapter, null);
    }

    public BotActionExecutor(AiBehaviorConfig config,
                             String botWorldName,
                             BotMotionHumanizer motionHumanizer,
                             BotWorldAdapter worldAdapter,
                             Random random) {
        this.config = config;
        this.botWorldName = (botWorldName != null && !botWorldName.isBlank()) ? botWorldName.trim() : "botworld";
        this.motionHumanizer = (motionHumanizer != null)
                ? motionHumanizer
                : new BotMotionHumanizer(config, null, null, random);
        this.worldAdapter = (worldAdapter != null) ? worldAdapter : new BukkitBotWorldAdapter();
        this.injectedRandom = random;
    }

    public BotWorldAdapter getWorldAdapter() {
        return worldAdapter;
    }

    public BotMotionHumanizer getMotionHumanizer() {
        return motionHumanizer;
    }

    // --- Ready-made action primitives ---

    public void moveTo(Player bot, Location target) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.MOVE_TO, 0);
            state.targetLocation = target.clone();
            state.actionCompleted = false;
        }
    }

    public void attack(Player bot, Entity target) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.ATTACK, 0);
            state.targetEntity = target;
            state.actionCompleted = false;
        }
    }

    public void eat(Player bot) {
        if (bot == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.EAT, 0);
            state.eatTicksRemaining = EAT_CADENCE_TICKS;
            state.actionCompleted = false;
        }
    }

    public void mine(Player bot, Block block) {
        if (bot == null || block == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.MINE, 0);
            state.targetBlock = block;
            Location blockLoc = block.getLocation();
            state.targetLocation = blockLoc != null ? blockLoc.clone().add(0.5, 0.5, 0.5) : null;
            state.mineTicksRemaining = DEFAULT_MINE_TICKS;
            state.actionCompleted = false;
        }
    }

    public void flee(Player bot, Location threat) {
        if (bot == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        Location threatLoc = (threat != null) ? threat.clone() : botLoc;
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.FLEE, 0);
            state.threatLocation = threatLoc;
            state.targetLocation = computeFleeDestination(botLoc, threatLoc);
            state.actionCompleted = false;
        }
    }

    public void wander(Player bot) {
        if (bot == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.WANDER, 0);
            state.targetLocation = pickWanderDestination(botLoc);
            state.actionCompleted = false;
        }
    }

    public void chat(Player bot, String message) {
        if (bot == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.CHAT, 0);
            state.pendingChatMessage = message;
            state.actionCompleted = false;
        }
    }

    public void lookAt(Player bot, Location target) {
        if (bot == null || target == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.LOOK_AROUND, 0);
            state.targetLocation = target.clone();
            state.actionCompleted = false;
        }
    }

    public void cancelCurrentAction(Player bot) {
        if (bot == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(bot.getUniqueId());
        synchronized (state) {
            state.resetForAction(StrategicState.IDLE, 0);
            state.reflexState = ReflexState.NONE;
            state.actionCompleted = true;
        }
        worldAdapter.setSprinting(bot, false);
        worldAdapter.setSneaking(bot, false);
    }

    // --- DecisionApplier contract ---

    @Override
    public void applyStrategicDecision(Player bot, BatchDecisionResponse.BotCommand command) {
        if (bot == null || command == null) {
            return;
        }
        Location botLoc = worldAdapter.getLocation(bot);
        StrategicState targetState = command.state() != null ? command.state() : StrategicState.IDLE;
        int durationTicks = command.durationTicks();

        switch (targetState) {
            case IDLE -> cancelCurrentAction(bot);
            case MOVE_TO -> {
                Location dest = resolveTargetLocation(botLoc, command);
                moveTo(bot, dest);
                setMaxDuration(bot.getUniqueId(), durationTicks);
            }
            case WANDER -> {
                if (command.targetX() != null || command.targetZ() != null) {
                    Location dest = resolveTargetLocation(botLoc, command);
                    BotExecutionState state = getOrCreateState(bot.getUniqueId());
                    synchronized (state) {
                        state.resetForAction(StrategicState.WANDER, durationTicks);
                        state.targetLocation = dest;
                        state.actionCompleted = false;
                    }
                } else {
                    wander(bot);
                    setMaxDuration(bot.getUniqueId(), durationTicks);
                }
            }
            case MINE -> {
                Location targetLoc = resolveTargetLocation(botLoc, command);
                Block block = (targetLoc != null && targetLoc.getWorld() != null)
                        ? targetLoc.getWorld().getBlockAt(targetLoc)
                        : null;
                if (block != null) {
                    mine(bot, block);
                    setMaxDuration(bot.getUniqueId(), durationTicks);
                } else {
                    BotExecutionState state = getOrCreateState(bot.getUniqueId());
                    synchronized (state) {
                        state.resetForAction(StrategicState.MINE, durationTicks);
                        state.targetLocation = targetLoc;
                        state.mineTicksRemaining = durationTicks > 0 ? durationTicks : DEFAULT_MINE_TICKS;
                        state.actionCompleted = false;
                    }
                }
            }
            case GATHER -> {
                Location dest = resolveTargetLocation(botLoc, command);
                BotExecutionState state = getOrCreateState(bot.getUniqueId());
                synchronized (state) {
                    state.resetForAction(StrategicState.GATHER, durationTicks);
                    state.targetLocation = dest != null ? dest : pickWanderDestination(botLoc);
                    state.actionCompleted = false;
                }
            }
            case ATTACK -> {
                Entity target = resolveTargetEntity(bot, command);
                if (target != null) {
                    attack(bot, target);
                    setMaxDuration(bot.getUniqueId(), durationTicks);
                } else {
                    cancelCurrentAction(bot);
                }
            }
            case FLEE -> {
                Entity threatEntity = resolveTargetEntity(bot, command);
                Location threat = (threatEntity != null)
                        ? threatEntity.getLocation()
                        : resolveTargetLocation(botLoc, command);
                flee(bot, threat);
                setMaxDuration(bot.getUniqueId(), durationTicks);
            }
            case EAT -> {
                eat(bot);
                setMaxDuration(bot.getUniqueId(), durationTicks);
            }
            case CHAT -> {
                chat(bot, command.chatMessage());
                setMaxDuration(bot.getUniqueId(), durationTicks);
            }
            case LOOK_AROUND -> {
                Location lookTarget = (command.targetX() != null || command.targetY() != null || command.targetZ() != null)
                        ? resolveTargetLocation(botLoc, command)
                        : pickRandomLookLocation(botLoc);
                lookAt(bot, lookTarget);
                setMaxDuration(bot.getUniqueId(), durationTicks);
            }
            case FOLLOW -> {
                Entity target = resolveTargetEntity(bot, command);
                BotExecutionState state = getOrCreateState(bot.getUniqueId());
                synchronized (state) {
                    state.resetForAction(StrategicState.FOLLOW, durationTicks);
                    state.targetEntity = target;
                    state.targetLocation = (target != null) ? target.getLocation() : resolveTargetLocation(botLoc, command);
                    state.actionCompleted = (target == null && state.targetLocation == null);
                }
            }
            case SOCIALIZE -> {
                Entity target = resolveTargetEntity(bot, command);
                BotExecutionState state = getOrCreateState(bot.getUniqueId());
                synchronized (state) {
                    state.resetForAction(StrategicState.SOCIALIZE, durationTicks > 0 ? durationTicks : 40);
                    state.targetEntity = target;
                    state.targetLocation = (target != null) ? target.getLocation() : pickRandomLookLocation(botLoc);
                    state.pendingChatMessage = command.chatMessage();
                    state.actionCompleted = false;
                }
            }
        }
    }

    @Override
    public StrategicState getCurrentStrategicState(UUID botId) {
        if (botId == null) {
            return StrategicState.IDLE;
        }
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return StrategicState.IDLE;
        }
        synchronized (state) {
            return state.strategicState;
        }
    }

    @Override
    public ReflexState getCurrentReflexState(UUID botId) {
        if (botId == null) {
            return ReflexState.NONE;
        }
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return ReflexState.NONE;
        }
        synchronized (state) {
            return state.reflexState;
        }
    }

    @Override
    public boolean isActionCompleted(UUID botId) {
        if (botId == null) {
            return true;
        }
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return true;
        }
        synchronized (state) {
            return state.actionCompleted;
        }
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            botStates.remove(botId);
            motionHumanizer.removeBot(botId);
        }
    }

    public void clearAll() {
        botStates.clear();
        motionHumanizer.clear();
    }

    public void tickAll(Collection<? extends Player> bots) {
        if (bots == null || bots.isEmpty()) {
            return;
        }
        for (Player bot : bots) {
            if (bot != null) {
                tickBot(bot);
            }
        }
    }

    /**
     * Executes one server tick of physical movement, rotation, reflex modulation, and action progress for {@code bot}.
     */
    public void tickBot(Player bot) {
        if (bot == null || !worldAdapter.isBotAliveAndOnline(bot)) {
            return;
        }
        if (!isWorldActive(bot)) {
            return;
        }

        UUID botId = bot.getUniqueId();
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return;
        }

        Location currentLoc = worldAdapter.getLocation(bot);
        if (currentLoc == null) {
            return;
        }

        StrategicState strategicSnapshot;
        ReflexState reflexSnapshot;
        Location targetLocSnapshot;
        Location threatLocSnapshot;
        Entity targetEntitySnapshot;
        Block targetBlockSnapshot;
        String pendingChatSnapshot;
        boolean shouldComplete = false;
        int mineRemaining = 0;
        int eatRemaining = 0;
        int attackCooldown = 0;

        synchronized (state) {
            if (state.maxDurationTicks > 0 && state.elapsedTicks >= state.maxDurationTicks) {
                state.resetForAction(StrategicState.IDLE, 0);
                state.actionCompleted = true;
                worldAdapter.setSprinting(bot, false);
                return;
            }
            state.elapsedTicks++;
            if (state.attackCooldownTicks > 0) {
                state.attackCooldownTicks--;
            }

            strategicSnapshot = state.strategicState;
            reflexSnapshot = state.reflexState;
            targetLocSnapshot = state.targetLocation != null ? state.targetLocation.clone() : null;
            threatLocSnapshot = state.threatLocation != null ? state.threatLocation.clone() : null;
            targetEntitySnapshot = state.targetEntity;
            targetBlockSnapshot = state.targetBlock;
            pendingChatSnapshot = state.pendingChatMessage;
            mineRemaining = state.mineTicksRemaining;
            eatRemaining = state.eatTicksRemaining;
            attackCooldown = state.attackCooldownTicks;
        }

        ContextVector context = buildLightweightContext(bot, currentLoc);
        MotionClip.TickFrame frame = motionHumanizer.nextFrame(botId, context, strategicSnapshot);

        // Apply active reflex overrides first
        if (reflexSnapshot == ReflexState.UNSTUCK) {
            performUnstuckStep(bot, currentLoc, state);
            return;
        }
        if (reflexSnapshot == ReflexState.AVOID_HAZARD) {
            performHazardAvoidStep(bot, currentLoc, state);
            return;
        }
        if (reflexSnapshot == ReflexState.SWIMMING) {
            performSwimBuoyancy(bot, currentLoc);
            if (currentLoc.getWorld() != null) {
                currentLoc = currentLoc.clone().add(0.0, 0.12, 0.0);
            }
        }

        switch (strategicSnapshot) {
            case IDLE -> {
                worldAdapter.setSprinting(bot, false);
                if (Math.abs(frame.deltaYaw()) > 0.01f || Math.abs(frame.deltaPitch()) > 0.01f) {
                    float yaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + frame.deltaYaw());
                    float pitch = BotMotionHumanizer.clampPitch(currentLoc.getPitch() + frame.deltaPitch());
                    worldAdapter.setRotation(bot, yaw, pitch);
                }
                if (isInBotWorld(bot) && isAvoidBotworldGravity()) {
                    holdVoidWorldAltitude(bot);
                }
            }
            case LOOK_AROUND -> {
                worldAdapter.setSprinting(bot, false);
                Location lookTarget = targetLocSnapshot != null ? targetLocSnapshot : pickRandomLookLocation(currentLoc);
                Location rotated = motionHumanizer.smoothLookAt(currentLoc, lookTarget);
                if (rotated != null) {
                    worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
                    double yawErr = Math.abs(BotMotionHumanizer.shortestAngleDelta(rotated.getYaw(),
                            computeTargetYaw(currentLoc, lookTarget)));
                    synchronized (state) {
                        if (state.maxDurationTicks == 0 && yawErr < 2.5) {
                            state.actionCompleted = true;
                        }
                    }
                }
            }
            case CHAT -> {
                worldAdapter.setSprinting(bot, false);
                if (pendingChatSnapshot != null && !pendingChatSnapshot.isBlank()) {
                    executeChatOrCommand(bot, pendingChatSnapshot);
                }
                synchronized (state) {
                    state.pendingChatMessage = null;
                    state.resetForAction(StrategicState.IDLE, 0);
                    state.actionCompleted = true;
                }
            }
            case EAT -> {
                worldAdapter.setSprinting(bot, false);
                int nextEat = eatRemaining - 1;
                if (nextEat > 0) {
                    if (nextEat % 4 == 0) {
                        worldAdapter.playEatAnimationTick(bot);
                    }
                    synchronized (state) {
                        state.eatTicksRemaining = nextEat;
                    }
                } else {
                    worldAdapter.tryConsumeHeldFood(bot);
                    synchronized (state) {
                        state.eatTicksRemaining = 0;
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                }
            }
            case MINE -> {
                if (targetBlockSnapshot == null) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                    return;
                }
                Location blockCenter = targetLocSnapshot != null
                        ? targetLocSnapshot
                        : targetBlockSnapshot.getLocation().clone().add(0.5, 0.5, 0.5);
                Location rotated = motionHumanizer.smoothLookAt(currentLoc, blockCenter);
                if (rotated != null) {
                    worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
                }
                double distSq = horizontalOr3dDistSq(currentLoc, blockCenter);
                if (distSq > MINE_REACH_BLOCKS * MINE_REACH_BLOCKS) {
                    stepHorizontallyToward(bot, currentLoc, blockCenter, frame, reflexSnapshot, false);
                    return;
                }
                worldAdapter.setSprinting(bot, false);
                int nextMine = mineRemaining - 1;
                if (nextMine > 0) {
                    worldAdapter.playBlockHitEffect(bot, targetBlockSnapshot);
                    synchronized (state) {
                        state.mineTicksRemaining = nextMine;
                    }
                } else {
                    if (config != null && config.isAllowBlockBreak()) {
                        worldAdapter.breakBlock(bot, targetBlockSnapshot);
                    } else {
                        worldAdapter.playBlockHitEffect(bot, targetBlockSnapshot);
                    }
                    synchronized (state) {
                        state.mineTicksRemaining = 0;
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                }
            }
            case ATTACK -> {
                if (targetEntitySnapshot == null || !targetEntitySnapshot.isValid() || targetEntitySnapshot.isDead()) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                    worldAdapter.setSprinting(bot, false);
                    return;
                }
                Location targetLoc = targetEntitySnapshot.getLocation();
                Location aimPoint = targetLoc.clone().add(0.0, 1.0, 0.0);
                Location rotated = motionHumanizer.smoothLookAt(currentLoc, aimPoint);
                if (rotated != null) {
                    worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
                }

                double distSq = currentLoc.distanceSquared(targetLoc);
                if (distSq > COMBAT_REACH_BLOCKS * COMBAT_REACH_BLOCKS) {
                    stepHorizontallyToward(bot, currentLoc, targetLoc, frame, reflexSnapshot, true);
                } else {
                    applyCombatStrafe(bot, rotated != null ? rotated : currentLoc, frame, reflexSnapshot);
                    if (attackCooldown <= 0) {
                        boolean allowDamage = config == null || config.isAllowCombatDamage();
                        worldAdapter.attackEntity(bot, targetEntitySnapshot, allowDamage);
                        synchronized (state) {
                            state.attackCooldownTicks = ATTACK_COOLDOWN_TICKS;
                        }
                    }
                }
            }
            case FLEE -> {
                Location fleeTarget = targetLocSnapshot;
                if (threatLocSnapshot != null && currentLoc.distanceSquared(threatLocSnapshot) >= FLEE_SAFE_DISTANCE * FLEE_SAFE_DISTANCE) {
                    shouldComplete = true;
                }
                if (shouldComplete || fleeTarget == null) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.reflexState = ReflexState.NONE;
                        state.actionCompleted = true;
                    }
                    worldAdapter.setSprinting(bot, false);
                    return;
                }
                if (horizontalDistSq(currentLoc, fleeTarget) <= MOVE_ARRIVAL_RADIUS * MOVE_ARRIVAL_RADIUS) {
                    if (threatLocSnapshot != null) {
                        fleeTarget = computeFleeDestination(currentLoc, threatLocSnapshot);
                        synchronized (state) {
                            state.targetLocation = fleeTarget.clone();
                        }
                    }
                }
                stepHorizontallyToward(bot, currentLoc, fleeTarget, frame, reflexSnapshot, true);
            }
            case FOLLOW -> {
                Location followLoc = (targetEntitySnapshot != null && targetEntitySnapshot.isValid())
                        ? targetEntitySnapshot.getLocation()
                        : targetLocSnapshot;
                if (followLoc == null) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                    return;
                }
                double distSq = horizontalDistSq(currentLoc, followLoc);
                if (distSq > FOLLOW_DISTANCE * FOLLOW_DISTANCE) {
                    stepHorizontallyToward(bot, currentLoc, followLoc, frame, reflexSnapshot, distSq > 36.0);
                } else {
                    Location rotated = motionHumanizer.smoothLookAt(currentLoc, followLoc);
                    if (rotated != null) {
                        worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
                    }
                    worldAdapter.setSprinting(bot, false);
                }
            }
            case SOCIALIZE -> {
                if (pendingChatSnapshot != null && !pendingChatSnapshot.isBlank()) {
                    executeChatOrCommand(bot, pendingChatSnapshot);
                    synchronized (state) {
                        state.pendingChatMessage = null;
                    }
                }
                Location socialLoc = (targetEntitySnapshot != null && targetEntitySnapshot.isValid())
                        ? targetEntitySnapshot.getLocation()
                        : targetLocSnapshot;
                if (socialLoc != null) {
                    Location rotated = motionHumanizer.smoothLookAt(currentLoc, socialLoc);
                    if (rotated != null) {
                        worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
                    }
                }
                worldAdapter.setSprinting(bot, false);
            }
            case MOVE_TO, WANDER, GATHER -> {
                if (targetLocSnapshot == null) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                    return;
                }
                if (horizontalDistSq(currentLoc, targetLocSnapshot) <= MOVE_ARRIVAL_RADIUS * MOVE_ARRIVAL_RADIUS) {
                    synchronized (state) {
                        state.resetForAction(StrategicState.IDLE, 0);
                        state.actionCompleted = true;
                    }
                    worldAdapter.setSprinting(bot, false);
                    return;
                }
                stepHorizontallyToward(bot, currentLoc, targetLocSnapshot, frame, reflexSnapshot, frame.sprinting());
            }
        }
    }

    /**
     * Package-private hook used by {@link BotReflexMonitor} to update a bot's active {@link ReflexState}.
     */
    void setReflexState(UUID botId, ReflexState reflexState) {
        if (botId == null) {
            return;
        }
        BotExecutionState state = getOrCreateState(botId);
        synchronized (state) {
            state.reflexState = (reflexState != null) ? reflexState : ReflexState.NONE;
        }
    }

    /**
     * Package-private hook used by {@link BotReflexMonitor} to determine if the bot is trying to move.
     */
    boolean isTryingToMove(UUID botId) {
        if (botId == null) {
            return false;
        }
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            if (state.actionCompleted) {
                return false;
            }
            return switch (state.strategicState) {
                case MOVE_TO, WANDER, FLEE, GATHER -> true;
                case FOLLOW, ATTACK -> true;
                default -> false;
            };
        }
    }

    /**
     * Package-private hook used by {@link BotReflexMonitor} to determine if the bot is in a defensive state.
     */
    boolean isInDefensiveState(UUID botId) {
        if (botId == null) {
            return false;
        }
        BotExecutionState state = botStates.get(botId);
        if (state == null) {
            return false;
        }
        synchronized (state) {
            return state.strategicState == StrategicState.FLEE
                    || state.strategicState == StrategicState.EAT
                    || state.reflexState == ReflexState.AMBUSHED
                    || state.reflexState == ReflexState.LOW_HEALTH_RETREAT;
        }
    }

    /**
     * Package-private hook used by {@link BotReflexMonitor} to redirect a stuck wander/move target.
     */
    void resetMoveHeading(Player bot) {
        if (bot == null) {
            return;
        }
        Location loc = worldAdapter.getLocation(bot);
        BotExecutionState state = botStates.get(bot.getUniqueId());
        if (state == null || loc == null) {
            return;
        }
        synchronized (state) {
            if (state.strategicState == StrategicState.WANDER) {
                state.targetLocation = pickWanderDestination(loc);
            }
        }
    }

    boolean isInBotWorld(Player bot) {
        String worldName = worldAdapter.getWorldName(bot);
        return worldName != null && !worldName.isBlank() && worldName.equalsIgnoreCase(botWorldName);
    }

    boolean isAvoidBotworldGravity() {
        return config == null || config.isAvoidBotworldGravity();
    }

    private void stepHorizontallyToward(Player bot,
                                        Location currentLoc,
                                        Location targetLoc,
                                        MotionClip.TickFrame frame,
                                        ReflexState reflex,
                                        boolean sprint) {
        Location rotated = motionHumanizer.smoothLookAt(currentLoc, targetLoc);
        float yaw = rotated != null ? rotated.getYaw() : currentLoc.getYaw();
        float pitch = rotated != null ? rotated.getPitch() : currentLoc.getPitch();

        double dx = targetLoc.getX() - currentLoc.getX();
        double dz = targetLoc.getZ() - currentLoc.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist < 1e-4) {
            worldAdapter.setRotation(bot, yaw, pitch);
            worldAdapter.setSprinting(bot, false);
            return;
        }

        double baseSpeed = sprint
                ? (config != null ? config.getSprintSpeedBlocksPerTick() : 0.28)
                : (config != null ? config.getWalkSpeedBlocksPerTick() : 0.215);
        double stepDist = Math.min(dist, baseSpeed);
        double dirX = dx / dist;
        double dirZ = dz / dist;

        double nextX = currentLoc.getX() + dirX * stepDist;
        double nextZ = currentLoc.getZ() + dirZ * stepDist;
        double nextY = currentLoc.getY();

        World world = currentLoc.getWorld();
        boolean inBotWorld = isInBotWorld(bot);
        boolean voidGuard = isAvoidBotworldGravity();

        if (voidGuard && inBotWorld) {
            // In the void botworld, bots must never drop into the void: lock altitude safely
            holdVoidWorldAltitude(bot);
            Location safeStep = new Location(world, nextX, currentLoc.getY(), nextZ, yaw, pitch);
            worldAdapter.setSprinting(bot, sprint);
            worldAdapter.teleportAndRotate(bot, safeStep);
            return;
        }

        if (world != null) {
            int bx = (int) Math.floor(nextX);
            int by = (int) Math.floor(currentLoc.getY());
            int bz = (int) Math.floor(nextZ);

            // Check void guard over empty void columns in non-botworld worlds
            Location candidateFoot = new Location(world, nextX, nextY, nextZ, yaw, pitch);
            if (voidGuard && !worldAdapter.hasSolidGroundBelow(candidateFoot)) {
                worldAdapter.setRotation(bot, yaw, pitch);
                worldAdapter.setSprinting(bot, false);
                holdVoidWorldAltitude(bot);
                return;
            }

            // Avoid stepping directly into lava/fire hazards
            if (worldAdapter.isHazardBlock(world, bx, by, bz)
                    || worldAdapter.isHazardBlock(world, bx, by - 1, bz)) {
                worldAdapter.setRotation(bot, yaw, pitch);
                worldAdapter.setSprinting(bot, false);
                return;
            }

            // Handle 1-block step-up if foot level is blocked with 2-block headroom
            if (worldAdapter.isSolidBlock(world, bx, by, bz)) {
                if (worldAdapter.isPassableBlock(world, bx, by + 1, bz)
                        && worldAdapter.isPassableBlock(world, bx, by + 2, bz)) {
                    nextY = Math.floor(currentLoc.getY()) + 1.0;
                } else {
                    // Blocked by 2+ block wall
                    worldAdapter.setRotation(bot, yaw, pitch);
                    worldAdapter.setSprinting(bot, false);
                    return;
                }
            } else if (reflex == ReflexState.STEP_JUMP || frame.jumping()) {
                Vector vel = worldAdapter.getVelocity(bot);
                double upVy = Math.max(vel != null ? vel.getY() : 0.0, 0.38);
                worldAdapter.setVelocity(bot, new Vector(dirX * stepDist, upVy, dirZ * stepDist));
            }
        }

        worldAdapter.setSprinting(bot, sprint);
        Location dest = new Location(world, nextX, nextY, nextZ, yaw, pitch);
        worldAdapter.teleportAndRotate(bot, dest);
    }

    private void applyCombatStrafe(Player bot,
                                   Location orientedLoc,
                                   MotionClip.TickFrame frame,
                                   ReflexState reflex) {
        if (Math.abs(frame.strafeDelta()) < 1e-4f) {
            return;
        }
        double yawRad = Math.toRadians(orientedLoc.getYaw());
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);
        double nextX = orientedLoc.getX() + rightX * frame.strafeDelta();
        double nextZ = orientedLoc.getZ() + rightZ * frame.strafeDelta();
        Location candidate = new Location(orientedLoc.getWorld(), nextX, orientedLoc.getY(), nextZ,
                orientedLoc.getYaw(), orientedLoc.getPitch());

        if (isAvoidBotworldGravity() && !isInBotWorld(bot) && orientedLoc.getWorld() != null
                && !worldAdapter.hasSolidGroundBelow(candidate)) {
            return;
        }
        if (orientedLoc.getWorld() != null) {
            int bx = (int) Math.floor(nextX);
            int by = (int) Math.floor(orientedLoc.getY());
            int bz = (int) Math.floor(nextZ);
            if (worldAdapter.isSolidBlock(orientedLoc.getWorld(), bx, by, bz)
                    || worldAdapter.isHazardBlock(orientedLoc.getWorld(), bx, by, bz)) {
                return;
            }
        }
        worldAdapter.teleportAndRotate(bot, candidate);
    }

    private void performSwimBuoyancy(Player bot, Location currentLoc) {
        Vector vel = worldAdapter.getVelocity(bot);
        double vx = vel != null ? vel.getX() : 0.0;
        double vz = vel != null ? vel.getZ() : 0.0;
        worldAdapter.setVelocity(bot, new Vector(vx, 0.20, vz));
        if (currentLoc.getWorld() != null) {
            Location buoyant = currentLoc.clone().add(0.0, 0.12, 0.0);
            worldAdapter.teleportAndRotate(bot, buoyant);
        }
    }

    private void performHazardAvoidStep(Player bot, Location currentLoc, BotExecutionState state) {
        float newYaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + 135.0);
        double rad = Math.toRadians(newYaw);
        double step = 0.215;
        double nextX = currentLoc.getX() - Math.sin(rad) * step;
        double nextZ = currentLoc.getZ() + Math.cos(rad) * step;
        Location safe = new Location(currentLoc.getWorld(), nextX, currentLoc.getY(), nextZ,
                newYaw, currentLoc.getPitch());
        worldAdapter.setRotation(bot, newYaw, currentLoc.getPitch());
        boolean safeGround = isInBotWorld(bot) || currentLoc.getWorld() == null
                || worldAdapter.hasSolidGroundBelow(safe);
        if (!isAvoidBotworldGravity() || safeGround) {
            if (currentLoc.getWorld() == null || !worldAdapter.isHazardBlock(currentLoc.getWorld(),
                    (int) Math.floor(nextX), (int) Math.floor(currentLoc.getY()), (int) Math.floor(nextZ))) {
                worldAdapter.teleportAndRotate(bot, safe);
            }
        }
        synchronized (state) {
            state.reflexState = ReflexState.NONE;
        }
    }

    private void performUnstuckStep(Player bot, Location currentLoc, BotExecutionState state) {
        double turnDeg = random().nextBoolean() ? 105.0 : -105.0;
        float newYaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + turnDeg);
        double yawRad = Math.toRadians(newYaw);
        double sideX = Math.cos(yawRad) * 0.28;
        double sideZ = Math.sin(yawRad) * 0.28;

        worldAdapter.setVelocity(bot, new Vector(sideX, 0.42, sideZ));
        Location candidate = new Location(currentLoc.getWorld(),
                currentLoc.getX() + sideX,
                currentLoc.getY(),
                currentLoc.getZ() + sideZ,
                newYaw,
                currentLoc.getPitch());

        boolean canStep = !isAvoidBotworldGravity() || isInBotWorld(bot)
                || currentLoc.getWorld() == null
                || worldAdapter.hasSolidGroundBelow(candidate);
        if (canStep) {
            worldAdapter.teleportAndRotate(bot, candidate);
        } else {
            worldAdapter.setRotation(bot, newYaw, currentLoc.getPitch());
        }
        resetMoveHeading(bot);
        synchronized (state) {
            state.reflexState = ReflexState.NONE;
        }
    }

    private void holdVoidWorldAltitude(Player bot) {
        Vector vel = worldAdapter.getVelocity(bot);
        if (vel != null && vel.getY() < 0.0) {
            worldAdapter.setVelocity(bot, new Vector(vel.getX(), 0.0, vel.getZ()));
        }
    }

    void executeChatOrCommand(Player bot, String rawMessage) {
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
        if (allowChat) {
            worldAdapter.sendChat(bot, sanitized);
        }
    }

    static boolean isCommandAllowed(String command, List<String> allowedCommands) {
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

    static String sanitizeText(String raw) {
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

    private boolean isWorldActive(Player bot) {
        if (config == null) {
            return true;
        }
        List<String> activeWorlds = config.getActiveWorlds();
        if (activeWorlds == null || activeWorlds.isEmpty()) {
            return true;
        }
        String worldName = worldAdapter.getWorldName(bot);
        for (String allowed : activeWorlds) {
            if (allowed != null && allowed.equalsIgnoreCase(worldName)) {
                return true;
            }
        }
        return false;
    }

    private Location resolveTargetLocation(Location origin, BatchDecisionResponse.BotCommand cmd) {
        if (origin == null) {
            return null;
        }
        double x = cmd.targetX() != null ? cmd.targetX() : origin.getX();
        double y = cmd.targetY() != null ? cmd.targetY() : origin.getY();
        double z = cmd.targetZ() != null ? cmd.targetZ() : origin.getZ();
        return new Location(origin.getWorld(), x, y, z, origin.getYaw(), origin.getPitch());
    }

    private Entity resolveTargetEntity(Player bot, BatchDecisionResponse.BotCommand cmd) {
        if (cmd.targetEntity() != null) {
            return worldAdapter.findEntity(bot, cmd.targetEntity(), 24.0);
        }
        return null;
    }

    private Location computeFleeDestination(Location botLoc, Location threatLoc) {
        if (botLoc == null) {
            return null;
        }
        double dx = (threatLoc != null) ? botLoc.getX() - threatLoc.getX() : 0.0;
        double dz = (threatLoc != null) ? botLoc.getZ() - threatLoc.getZ() : 0.0;
        double len = Math.hypot(dx, dz);
        if (len < 1e-4) {
            double yawRad = Math.toRadians(botLoc.getYaw() + 180.0);
            dx = -Math.sin(yawRad);
            dz = Math.cos(yawRad);
            len = 1.0;
        }
        return new Location(
                botLoc.getWorld(),
                botLoc.getX() + (dx / len) * FLEE_SAFE_DISTANCE,
                botLoc.getY(),
                botLoc.getZ() + (dz / len) * FLEE_SAFE_DISTANCE
        );
    }

    private Location pickWanderDestination(Location botLoc) {
        if (botLoc == null) {
            return null;
        }
        Random rng = random();
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dist = 4.0 + rng.nextDouble() * 8.0;
        return new Location(
                botLoc.getWorld(),
                botLoc.getX() + Math.cos(angle) * dist,
                botLoc.getY(),
                botLoc.getZ() + Math.sin(angle) * dist
        );
    }

    private Location pickRandomLookLocation(Location botLoc) {
        if (botLoc == null) {
            return null;
        }
        Random rng = random();
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dy = (rng.nextDouble() - 0.5) * 3.0;
        return new Location(
                botLoc.getWorld(),
                botLoc.getX() + Math.cos(angle) * 6.0,
                botLoc.getY() + dy,
                botLoc.getZ() + Math.sin(angle) * 6.0
        );
    }

    private ContextVector buildLightweightContext(Player bot, Location loc) {
        double healthRatio = worldAdapter.getHealthRatio(bot);
        double foodRatio = Math.max(0.0, Math.min(1.0, worldAdapter.getFoodLevel(bot) / 20.0));
        double frontBlocked = 0.0;
        if (loc.getWorld() != null) {
            double rad = Math.toRadians(loc.getYaw());
            int ax = (int) Math.floor(loc.getX() - Math.sin(rad));
            int ay = (int) Math.floor(loc.getY());
            int az = (int) Math.floor(loc.getZ() + Math.cos(rad));
            if (worldAdapter.isSolidBlock(loc.getWorld(), ax, ay, az)) {
                frontBlocked = 1.0;
            }
        }
        return new ContextVector(healthRatio, foodRatio, 1.0, 0.0, frontBlocked, 0.0);
    }

    private void setMaxDuration(UUID botId, int durationTicks) {
        if (durationTicks <= 0) {
            return;
        }
        BotExecutionState state = botStates.get(botId);
        if (state != null) {
            synchronized (state) {
                state.maxDurationTicks = durationTicks;
            }
        }
    }

    private BotExecutionState getOrCreateState(UUID botId) {
        return botStates.computeIfAbsent(Objects.requireNonNull(botId, "botId"), ignored -> new BotExecutionState());
    }

    private Random random() {
        return (injectedRandom != null) ? injectedRandom : ThreadLocalRandom.current();
    }

    private static double horizontalDistSq(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    private static double horizontalOr3dDistSq(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private static double computeTargetYaw(Location from, Location to) {
        double dx = to.getX() - from.getX();
        double dz = to.getZ() - from.getZ();
        return BotMotionHumanizer.normalizeYaw(Math.toDegrees(Math.atan2(-dx, dz)));
    }

    private static final class BotExecutionState {
        StrategicState strategicState = StrategicState.IDLE;
        ReflexState reflexState = ReflexState.NONE;
        Location targetLocation;
        Location threatLocation;
        Entity targetEntity;
        Block targetBlock;
        String pendingChatMessage;
        int elapsedTicks = 0;
        int maxDurationTicks = 0;
        int eatTicksRemaining = 0;
        int mineTicksRemaining = 0;
        int attackCooldownTicks = 0;
        boolean actionCompleted = true;

        void resetForAction(StrategicState nextState, int maxDurationTicks) {
            this.strategicState = nextState;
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
            this.actionCompleted = (nextState == StrategicState.IDLE);
        }
    }
}
