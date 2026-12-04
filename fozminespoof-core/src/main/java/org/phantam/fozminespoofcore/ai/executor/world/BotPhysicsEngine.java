package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.action.BotExecutionContext;
import org.phantam.fozminespoofcore.ai.model.MotionClip;
import org.phantam.fozminespoofcore.ai.model.ReflexState;

import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Logger;

/**
 * Encapsulates bot movement stepping, void-world/solid-ground safety, swimming buoyancy,
 * step-jumping, hazard avoidance, unstuck maneuvers, smooth look rotation, and strict loaded-chunk guards.
 */
public class BotPhysicsEngine {

    public static final double FLEE_SAFE_DISTANCE = 16.0;
    private static final double PLAYER_HALF_WIDTH = 0.3;
    private static final int MAX_WANDER_CHUNK_PROBES = 8;
    private static final double[][] SUFFOCATION_ESCAPE_DIRECTIONS = buildNormalizedDirections();
    private static final double[] SUFFOCATION_ESCAPE_DISTANCES = {1.0, 1.5};

    private final AiBehaviorConfig config;
    private final BotWorldAdapter worldAdapter;
    private final BotMotionHumanizer motionHumanizer;
    private final String botWorldName;
    private final Random injectedRandom;
    private final Logger logger;

    public BotPhysicsEngine(AiBehaviorConfig config,
                            BotWorldAdapter worldAdapter,
                            BotMotionHumanizer motionHumanizer,
                            String botWorldName,
                            Random random,
                            Logger logger) {
        this.config = config;
        this.worldAdapter = Objects.requireNonNull(worldAdapter, "worldAdapter");
        this.motionHumanizer = Objects.requireNonNull(motionHumanizer, "motionHumanizer");
        this.botWorldName = (botWorldName != null && !botWorldName.isBlank()) ? botWorldName.trim() : "botworld";
        this.injectedRandom = random;
        this.logger = logger != null ? logger : Logger.getLogger(BotPhysicsEngine.class.getName());
    }

    /**
     * Returns {@code true} when {@code world} is null, chunk staying is explicitly disabled,
     * or the destination block column's chunk is already loaded.
     */
    public boolean isDestinationChunkLoaded(World world, double x, double z) {
        if (world == null) {
            return true;
        }
        if (!shouldStayInsideLoadedChunks()) {
            return true;
        }
        int chunkX = ((int) Math.floor(x)) >> 4;
        int chunkZ = ((int) Math.floor(z)) >> 4;
        return worldAdapter.isChunkLoaded(world, chunkX, chunkZ);
    }

    public boolean isBlockChunkLoaded(World world, int blockX, int blockZ) {
        if (world == null || !shouldStayInsideLoadedChunks()) {
            return true;
        }
        return worldAdapter.isChunkLoaded(world, blockX >> 4, blockZ >> 4);
    }

    public boolean shouldStayInsideLoadedChunks() {
        return config == null || config.isStayInsideLoadedChunks();
    }

    public boolean isInBotWorld(Player bot) {
        String worldName = worldAdapter.getWorldName(bot);
        return worldName != null && !worldName.isBlank() && worldName.equalsIgnoreCase(botWorldName);
    }

    private boolean isBotWorld(World world) {
        if (world == null) {
            return false;
        }
        String worldName = world.getName();
        return worldName != null && !worldName.isBlank() && worldName.equalsIgnoreCase(botWorldName);
    }

    public boolean isAvoidBotworldGravity() {
        return config == null || config.isAvoidBotworldGravity();
    }

    /**
     * Checks whether a player-sized hitbox ({@code x ± 0.3}, {@code z ± 0.3}) has loaded, passable,
     * non-hazardous space at both {@code feetY = floor(y)} and {@code headY = floor(y) + 1}.
     */
    public boolean canStandAt(World world, double x, double y, double z) {
        if (world == null) {
            return true;
        }
        int feetY = (int) Math.floor(y);
        int headY = feetY + 1;
        int minBx = (int) Math.floor(x - PLAYER_HALF_WIDTH);
        int maxBx = (int) Math.floor(x + PLAYER_HALF_WIDTH);
        int minBz = (int) Math.floor(z - PLAYER_HALF_WIDTH);
        int maxBz = (int) Math.floor(z + PLAYER_HALF_WIDTH);

        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                if (!isBlockChunkLoaded(world, bx, bz)) {
                    return false;
                }
                if (!worldAdapter.isPassableBlock(world, bx, feetY, bz)
                        || worldAdapter.isHazardBlock(world, bx, feetY, bz)) {
                    return false;
                }
                if (!worldAdapter.isPassableBlock(world, bx, headY, bz)
                        || worldAdapter.isHazardBlock(world, bx, headY, bz)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * When the bot is currently suffocating ({@link #canStandAt} fails at {@code currentLoc}),
     * probes {@code y + 1}, {@code y + 2}, and 8 surrounding offsets (distance 1.0–1.5, loaded chunks only)
     * for a safe standing position. Returns {@code null} when already clear or no escape is found.
     */
    public Location findSuffocationEscape(World world, Location currentLoc) {
        if (world == null || currentLoc == null) {
            return null;
        }
        if (canStandAt(world, currentLoc.getX(), currentLoc.getY(), currentLoc.getZ())) {
            return null;
        }
        boolean requireGround = isAvoidBotworldGravity() && !isBotWorld(world);
        double baseX = currentLoc.getX();
        double baseY = Math.floor(currentLoc.getY());
        double baseZ = currentLoc.getZ();
        float yaw = currentLoc.getYaw();
        float pitch = currentLoc.getPitch();

        Location up1 = validateEscapeCandidate(world, baseX, baseY + 1.0, baseZ, yaw, pitch, requireGround);
        if (up1 != null) {
            return up1;
        }
        Location up2 = validateEscapeCandidate(world, baseX, baseY + 2.0, baseZ, yaw, pitch, requireGround);
        if (up2 != null) {
            return up2;
        }

        double[] yLevels = {baseY, baseY + 1.0};
        for (double cy : yLevels) {
            for (double dist : SUFFOCATION_ESCAPE_DISTANCES) {
                for (double[] dir : SUFFOCATION_ESCAPE_DIRECTIONS) {
                    double cx = baseX + dir[0] * dist;
                    double cz = baseZ + dir[1] * dist;
                    Location candidate = validateEscapeCandidate(world, cx, cy, cz, yaw, pitch, requireGround);
                    if (candidate != null) {
                        return candidate;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Smoothly rotates {@code bot} toward {@code targetLoc} and returns the rotated {@link Location}.
     */
    public Location smoothLookAt(Player bot, Location currentLoc, Location targetLoc) {
        if (currentLoc != null && targetLoc != null
                && currentLoc.getWorld() != null && targetLoc.getWorld() != null
                && !Objects.equals(currentLoc.getWorld(), targetLoc.getWorld())) {
            return currentLoc;
        }
        Location rotated = motionHumanizer.smoothLookAt(currentLoc, targetLoc);
        if (rotated != null && bot != null) {
            worldAdapter.setRotation(bot, rotated.getYaw(), rotated.getPitch());
        }
        return rotated;
    }

    /**
     * Simulates per-tick real-player vertical gravity, water drag, ceiling clearance, ground collision
     * snapping, and Minecraft fall damage for fake players in active survival worlds.
     */
    public Location tickVerticalPhysics(Player bot, Location currentLoc, BotExecutionContext.BotState state) {
        if (bot == null || currentLoc == null || currentLoc.getWorld() == null || state == null) {
            return currentLoc;
        }
        if (isAvoidBotworldGravity() && isInBotWorld(bot)) {
            return currentLoc;
        }
        World world = currentLoc.getWorld();
        double x = currentLoc.getX();
        double currentY = currentLoc.getY();
        double z = currentLoc.getZ();
        if (!isDestinationChunkLoaded(world, x, z)) {
            return currentLoc;
        }

        boolean groundBeneath = hasSolidFootCorner(world, x, (int) Math.floor(currentY - 0.05), z);
        Vector adapterVel = worldAdapter.getVelocity(bot);
        double vx = adapterVel != null ? adapterVel.getX() : 0.0;
        double vz = adapterVel != null ? adapterVel.getZ() : 0.0;

        double vy;
        boolean wasOnGround;
        synchronized (state) {
            if (state.onGround && groundBeneath && state.verticalVelocity <= 0.0) {
                state.verticalVelocity = 0.0;
                state.fallDistance = 0.0;
                if (adapterVel != null && adapterVel.getY() > 0.08) {
                    state.verticalVelocity = adapterVel.getY();
                    state.onGround = false;
                } else {
                    return currentLoc;
                }
            } else {
                if (state.onGround && adapterVel != null && adapterVel.getY() > 0.08) {
                    state.verticalVelocity = adapterVel.getY();
                }
                if (!groundBeneath) {
                    state.onGround = false;
                }
            }
            vy = state.verticalVelocity;
            wasOnGround = state.onGround;
        }

        if (wasOnGround && vy <= 0.0) {
            return currentLoc;
        }

        int feetBx = (int) Math.floor(x);
        int feetBy = (int) Math.floor(currentY);
        int feetBz = (int) Math.floor(z);
        boolean inWaterAtFeet = isBlockChunkLoaded(world, feetBx, feetBz)
                && worldAdapter.isWater(world, feetBx, feetBy, feetBz);

        if (inWaterAtFeet) {
            vy = Math.max(-0.12, vy - 0.02);
        } else {
            vy = Math.max(-3.92, (vy - 0.08) * 0.98);
        }

        if (vy > 0.0) {
            double nextY = currentY + vy;
            Double ceilingTop = findCeilingHitY(world, x, currentY, nextY, z);
            if (ceilingTop != null) {
                nextY = Math.max(currentY, ceilingTop - 1.8);
                vy = 0.0;
            }
            synchronized (state) {
                if (inWaterAtFeet) {
                    state.fallDistance = 0.0;
                }
                state.verticalVelocity = vy;
                state.onGround = false;
            }
            Location nextLoc = new Location(world, x, nextY, z, currentLoc.getYaw(), currentLoc.getPitch());
            worldAdapter.teleportAndRotate(bot, nextLoc);
            worldAdapter.setVelocity(bot, new Vector(vx, vy, vz));
            return nextLoc;
        }

        double rawNextY = currentY + vy;
        Double groundY = findGroundHitY(world, x, currentY, rawNextY, z);
        if (groundY != null) {
            double nextY = groundY;
            boolean softLanding = inWaterAtFeet || isSoftLanding(world, x, nextY, z);
            double totalFall;
            synchronized (state) {
                if (softLanding) {
                    state.fallDistance = 0.0;
                } else {
                    state.fallDistance += Math.max(0.0, currentY - nextY);
                }
                totalFall = state.fallDistance;
                state.onGround = true;
                state.verticalVelocity = 0.0;
                state.fallDistance = 0.0;
            }

            boolean godMode = config != null && config.isGodMode();
            boolean enableFallDamage = config == null || config.isEnableFallDamage();
            if (totalFall > 3.0 && !godMode && enableFallDamage && !softLanding) {
                worldAdapter.applyFallDamage(bot, totalFall - 3.0);
            }

            Location landed = new Location(world, x, nextY, z, currentLoc.getYaw(), currentLoc.getPitch());
            worldAdapter.teleportAndRotate(bot, landed);
            worldAdapter.setVelocity(bot, new Vector(vx, 0.0, vz));
            return landed;
        }

        boolean nextInWater = inWaterAtFeet || isWaterAtFootCorner(world, x, (int) Math.floor(rawNextY), z);
        synchronized (state) {
            if (nextInWater) {
                state.fallDistance = 0.0;
            } else {
                state.fallDistance += Math.max(0.0, currentY - rawNextY);
            }
            state.verticalVelocity = vy;
            state.onGround = false;
        }
        Location falling = new Location(world, x, rawNextY, z, currentLoc.getYaw(), currentLoc.getPitch());
        worldAdapter.teleportAndRotate(bot, falling);
        worldAdapter.setVelocity(bot, new Vector(vx, vy, vz));
        return falling;
    }

    /**
     * Advances {@code bot} horizontally toward {@code targetLoc} while enforcing loaded-chunk boundaries,
     * void-world altitude safety, safe ledge drops, hazard avoidance, and 1-block step-up / jumping.
     */
    public boolean stepHorizontallyToward(Player bot,
                                          Location currentLoc,
                                          Location targetLoc,
                                          MotionClip.TickFrame frame,
                                          ReflexState reflex,
                                          boolean sprint) {
        if (bot == null || currentLoc == null || targetLoc == null) {
            return false;
        }
        if (currentLoc.getWorld() != null && targetLoc.getWorld() != null
                && !Objects.equals(currentLoc.getWorld(), targetLoc.getWorld())) {
            worldAdapter.setSprinting(bot, false);
            return false;
        }
        Location rotated = motionHumanizer.smoothLookAt(currentLoc, targetLoc);
        float yaw = rotated != null ? rotated.getYaw() : currentLoc.getYaw();
        float pitch = rotated != null ? rotated.getPitch() : currentLoc.getPitch();

        double dx = targetLoc.getX() - currentLoc.getX();
        double dz = targetLoc.getZ() - currentLoc.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist < 1e-4) {
            worldAdapter.setRotation(bot, yaw, pitch);
            worldAdapter.setSprinting(bot, false);
            return false;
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
        if (!isDestinationChunkLoaded(world, nextX, nextZ)) {
            worldAdapter.setRotation(bot, yaw, pitch);
            worldAdapter.setSprinting(bot, false);
            AiDebugTracer.trace(AiDebugTracer.Category.WORLD, logger,
                    "Blocked step into unloaded chunk (%d,%d) for bot",
                    ((int) Math.floor(nextX)) >> 4, ((int) Math.floor(nextZ)) >> 4);
            return false;
        }

        boolean inBotWorld = isInBotWorld(bot);
        boolean voidGuard = isAvoidBotworldGravity();

        if (voidGuard && inBotWorld) {
            if (world != null && !canStandAt(world, nextX, currentLoc.getY(), nextZ)) {
                worldAdapter.setRotation(bot, yaw, pitch);
                worldAdapter.setSprinting(bot, false);
                return false;
            }
            holdVoidWorldAltitude(bot);
            Location safeStep = new Location(world, nextX, currentLoc.getY(), nextZ, yaw, pitch);
            worldAdapter.setSprinting(bot, sprint);
            worldAdapter.teleportAndRotate(bot, safeStep);
            return true;
        }

        if (world != null) {
            int curBx = (int) Math.floor(currentLoc.getX());
            int curBz = (int) Math.floor(currentLoc.getZ());
            int bx = (int) Math.floor(nextX);
            int by = (int) Math.floor(currentLoc.getY());
            int bz = (int) Math.floor(nextZ);

            Location candidateFoot = new Location(world, nextX, nextY, nextZ, yaw, pitch);
            if (voidGuard && !worldAdapter.hasSolidGroundBelow(candidateFoot) && !hasWaterLandingBelow(world, bx, by, bz)) {
                worldAdapter.setRotation(bot, yaw, pitch);
                worldAdapter.setSprinting(bot, false);
                return false;
            }

            if (worldAdapter.isHazardBlock(world, bx, by, bz)
                    || worldAdapter.isHazardBlock(world, bx, by - 1, bz)
                    || hasHazardFootCorner(world, nextX, by, nextZ)
                    || hasHazardFootCorner(world, nextX, by - 1, nextZ)) {
                worldAdapter.setRotation(bot, yaw, pitch);
                worldAdapter.setSprinting(bot, false);
                return false;
            }

            boolean centerSolid = worldAdapter.isSolidBlock(world, bx, by, bz);
            if (centerSolid || !canStandAt(world, nextX, nextY, nextZ)) {
                double stepUpY = Math.floor(currentLoc.getY()) + 1.0;
                boolean canStepUp = (centerSolid || hasSolidFootCorner(world, nextX, by, nextZ))
                        && !worldAdapter.isSolidBlock(world, curBx, by + 2, curBz)
                        && canStandAt(world, nextX, stepUpY, nextZ);
                if (canStepUp) {
                    nextY = stepUpY;
                } else {
                    worldAdapter.setRotation(bot, yaw, pitch);
                    worldAdapter.setSprinting(bot, false);
                    return false;
                }
            } else {
                if (hasUnsafeCliffDrop(world, curBx, curBz, bx, by, bz)) {
                    worldAdapter.setRotation(bot, yaw, pitch);
                    worldAdapter.setSprinting(bot, false);
                    return false;
                }
                if (reflex == ReflexState.STEP_JUMP || (frame != null && frame.jumping())) {
                    Vector vel = worldAdapter.getVelocity(bot);
                    double upVy = Math.max(vel != null ? vel.getY() : 0.0, 0.38);
                    worldAdapter.setVelocity(bot, new Vector(dirX * stepDist, upVy, dirZ * stepDist));
                }
            }
        }

        worldAdapter.setSprinting(bot, sprint);
        Location dest = new Location(world, nextX, nextY, nextZ, yaw, pitch);
        worldAdapter.teleportAndRotate(bot, dest);
        return true;
    }

    /**
     * Applies lateral combat strafe movement while checking loaded-chunk, void, solid, and hazard guards.
     */
    public void applyCombatStrafe(Player bot, Location orientedLoc, MotionClip.TickFrame frame) {
        if (bot == null || orientedLoc == null || frame == null || Math.abs(frame.strafeDelta()) < 1e-4f) {
            return;
        }
        double yawRad = Math.toRadians(orientedLoc.getYaw());
        double rightX = Math.cos(yawRad);
        double rightZ = Math.sin(yawRad);
        double nextX = orientedLoc.getX() + rightX * frame.strafeDelta();
        double nextZ = orientedLoc.getZ() + rightZ * frame.strafeDelta();
        World world = orientedLoc.getWorld();

        if (!isDestinationChunkLoaded(world, nextX, nextZ)) {
            return;
        }

        Location candidate = new Location(world, nextX, orientedLoc.getY(), nextZ,
                orientedLoc.getYaw(), orientedLoc.getPitch());

        if (isAvoidBotworldGravity() && !isInBotWorld(bot) && world != null
                && !worldAdapter.hasSolidGroundBelow(candidate)) {
            return;
        }
        if (world != null) {
            int bx = (int) Math.floor(nextX);
            int by = (int) Math.floor(orientedLoc.getY());
            int bz = (int) Math.floor(nextZ);
            if (worldAdapter.isSolidBlock(world, bx, by, bz)
                    || worldAdapter.isHazardBlock(world, bx, by, bz)
                    || !canStandAt(world, nextX, orientedLoc.getY(), nextZ)) {
                return;
            }
        }
        worldAdapter.teleportAndRotate(bot, candidate);
    }

    public void performSwimBuoyancy(Player bot, Location currentLoc) {
        if (bot == null || currentLoc == null) {
            return;
        }
        Vector vel = worldAdapter.getVelocity(bot);
        double vx = vel != null ? vel.getX() : 0.0;
        double vz = vel != null ? vel.getZ() : 0.0;
        worldAdapter.setVelocity(bot, new Vector(vx, 0.20, vz));
        if (currentLoc.getWorld() != null) {
            Location buoyant = currentLoc.clone().add(0.0, 0.12, 0.0);
            worldAdapter.teleportAndRotate(bot, buoyant);
        }
    }

    public void performHazardAvoidStep(Player bot, Location currentLoc) {
        if (bot == null || currentLoc == null) {
            return;
        }
        float newYaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + 135.0);
        double rad = Math.toRadians(newYaw);
        double step = 0.215;
        double nextX = currentLoc.getX() - Math.sin(rad) * step;
        double nextZ = currentLoc.getZ() + Math.cos(rad) * step;
        World world = currentLoc.getWorld();
        Location safe = new Location(world, nextX, currentLoc.getY(), nextZ, newYaw, currentLoc.getPitch());
        worldAdapter.setRotation(bot, newYaw, currentLoc.getPitch());

        if (!isDestinationChunkLoaded(world, nextX, nextZ)) {
            return;
        }

        boolean safeGround = isInBotWorld(bot) || world == null || worldAdapter.hasSolidGroundBelow(safe);
        if (!isAvoidBotworldGravity() || safeGround) {
            if (world == null || (!worldAdapter.isHazardBlock(world,
                    (int) Math.floor(nextX), (int) Math.floor(currentLoc.getY()), (int) Math.floor(nextZ))
                    && canStandAt(world, nextX, currentLoc.getY(), nextZ))) {
                worldAdapter.teleportAndRotate(bot, safe);
            }
        }
    }

    public void performUnstuckStep(Player bot, Location currentLoc) {
        if (bot == null || currentLoc == null) {
            return;
        }
        double turnDeg = random().nextBoolean() ? 105.0 : -105.0;
        float newYaw = BotMotionHumanizer.normalizeYaw(currentLoc.getYaw() + turnDeg);
        double yawRad = Math.toRadians(newYaw);
        double sideX = Math.cos(yawRad) * 0.28;
        double sideZ = Math.sin(yawRad) * 0.28;

        worldAdapter.setVelocity(bot, new Vector(sideX, 0.42, sideZ));
        World world = currentLoc.getWorld();
        if (world != null && !canStandAt(world, currentLoc.getX(), currentLoc.getY(), currentLoc.getZ())) {
            Location escape = findSuffocationEscape(world, currentLoc);
            if (escape != null) {
                escape.setYaw(newYaw);
                escape.setPitch(currentLoc.getPitch());
                worldAdapter.teleportAndRotate(bot, escape);
                return;
            }
        }

        double nextX = currentLoc.getX() + sideX;
        double nextZ = currentLoc.getZ() + sideZ;
        Location candidate = new Location(world, nextX, currentLoc.getY(), nextZ, newYaw, currentLoc.getPitch());

        if (!isDestinationChunkLoaded(world, nextX, nextZ)) {
            worldAdapter.setRotation(bot, newYaw, currentLoc.getPitch());
            return;
        }

        boolean canStep = (!isAvoidBotworldGravity() || isInBotWorld(bot)
                || world == null || worldAdapter.hasSolidGroundBelow(candidate))
                && canStandAt(world, nextX, currentLoc.getY(), nextZ);
        if (canStep) {
            worldAdapter.teleportAndRotate(bot, candidate);
        } else {
            worldAdapter.setRotation(bot, newYaw, currentLoc.getPitch());
        }
    }

    public void holdVoidWorldAltitude(Player bot) {
        if (bot == null) {
            return;
        }
        Vector vel = worldAdapter.getVelocity(bot);
        if (vel != null && vel.getY() < 0.0) {
            worldAdapter.setVelocity(bot, new Vector(vel.getX(), 0.0, vel.getZ()));
        }
    }

    public Location computeFleeDestination(Location botLoc, Location threatLoc) {
        if (botLoc == null) {
            return null;
        }
        boolean sameWorldThreat = threatLoc != null
                && (botLoc.getWorld() == null || threatLoc.getWorld() == null
                || Objects.equals(botLoc.getWorld(), threatLoc.getWorld()));
        double dx = sameWorldThreat ? botLoc.getX() - threatLoc.getX() : 0.0;
        double dz = sameWorldThreat ? botLoc.getZ() - threatLoc.getZ() : 0.0;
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

    public Location pickWanderDestination(Location botLoc) {
        if (botLoc == null) {
            return null;
        }
        Random rng = random();
        World world = botLoc.getWorld();
        for (int attempt = 0; attempt < MAX_WANDER_CHUNK_PROBES; attempt++) {
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double dist = 4.0 + rng.nextDouble() * 8.0;
            double destX = botLoc.getX() + Math.cos(angle) * dist;
            double destZ = botLoc.getZ() + Math.sin(angle) * dist;
            if (isDestinationChunkLoaded(world, destX, destZ)) {
                return new Location(world, destX, botLoc.getY(), destZ);
            }
        }
        double angle = rng.nextDouble() * Math.PI * 2.0;
        double dist = 4.0 + rng.nextDouble() * 8.0;
        return new Location(
                world,
                botLoc.getX() + Math.cos(angle) * dist,
                botLoc.getY(),
                botLoc.getZ() + Math.sin(angle) * dist
        );
    }

    public Location pickRandomLookLocation(Location botLoc) {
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

    private Location validateEscapeCandidate(World world,
                                             double x,
                                             double y,
                                             double z,
                                             float yaw,
                                             float pitch,
                                             boolean requireGround) {
        if (!isDestinationChunkLoaded(world, x, z)) {
            return null;
        }
        if (!canStandAt(world, x, y, z)) {
            return null;
        }
        Location candidate = new Location(world, x, y, z, yaw, pitch);
        if (requireGround && !worldAdapter.hasSolidGroundBelow(candidate)) {
            return null;
        }
        return candidate;
    }

    private Double findCeilingHitY(World world, double x, double currentY, double nextY, double z) {
        int minHeadY = (int) Math.floor(currentY + 1.8);
        int maxHeadY = Math.floor(nextY + 1.8) > minHeadY
                ? (int) Math.floor(nextY + 1.8)
                : Math.max(minHeadY, (int) Math.floor(currentY + 2.0));
        for (int cy = minHeadY; cy <= maxHeadY; cy++) {
            if (hasSolidFootCorner(world, x, cy, z) && (cy - 1.8) <= nextY + 0.05) {
                return (double) cy;
            }
        }
        return null;
    }

    private Double findGroundHitY(World world, double x, double currentY, double rawNextY, double z) {
        int startBlockY = (int) Math.floor(currentY - 1e-6);
        int endBlockY = (int) Math.floor(rawNextY - 1e-6);
        for (int by = startBlockY; by >= endBlockY; by--) {
            double topY = by + 1.0;
            if (topY > currentY + 0.05) {
                continue;
            }
            if (hasSolidFootCorner(world, x, by, z)) {
                return topY;
            }
        }
        return null;
    }

    private boolean isSoftLanding(World world, double x, double groundY, double z) {
        int feetY = (int) Math.floor(groundY);
        int blockBelowY = feetY - 1;
        int minBx = (int) Math.floor(x - PLAYER_HALF_WIDTH);
        int maxBx = (int) Math.floor(x + PLAYER_HALF_WIDTH);
        int minBz = (int) Math.floor(z - PLAYER_HALF_WIDTH);
        int maxBz = (int) Math.floor(z + PLAYER_HALF_WIDTH);
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                if (!isBlockChunkLoaded(world, bx, bz)) {
                    continue;
                }
                if (worldAdapter.isWater(world, bx, feetY, bz)
                        || worldAdapter.isWater(world, bx, blockBelowY, bz)
                        || isFallMitigatingMaterial(worldAdapter.getBlockType(world, bx, feetY, bz))
                        || isFallMitigatingMaterial(worldAdapter.getBlockType(world, bx, blockBelowY, bz))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isFallMitigatingMaterial(Material mat) {
        return mat == Material.WATER
                || mat == Material.HAY_BLOCK
                || mat == Material.SLIME_BLOCK
                || mat == Material.COBWEB;
    }

    private boolean isWaterAtFootCorner(World world, double x, int y, double z) {
        int minBx = (int) Math.floor(x - PLAYER_HALF_WIDTH);
        int maxBx = (int) Math.floor(x + PLAYER_HALF_WIDTH);
        int minBz = (int) Math.floor(z - PLAYER_HALF_WIDTH);
        int maxBz = (int) Math.floor(z + PLAYER_HALF_WIDTH);
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                if (isBlockChunkLoaded(world, bx, bz) && worldAdapter.isWater(world, bx, y, bz)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean hasWaterLandingBelow(World world, int bx, int by, int bz) {
        if (!isBlockChunkLoaded(world, bx, bz)) {
            return false;
        }
        for (int d = 0; d <= 16; d++) {
            int checkY = by - d;
            if (worldAdapter.isWater(world, bx, checkY, bz)) {
                return true;
            }
            if (d > 0 && worldAdapter.isSolidBlock(world, bx, checkY, bz)) {
                return false;
            }
        }
        return false;
    }

    private boolean hasUnsafeCliffDrop(World world, int curBx, int curBz, int bx, int by, int bz) {
        if (!isBlockChunkLoaded(world, bx, bz)) {
            return false;
        }
        // Safe if solid or water exists at current level or within 4-block drop (d = 1..5 -> up to 4 blocks down)
        for (int d = 1; d <= 5; d++) {
            int checkY = by - d;
            if (worldAdapter.isSolidBlock(world, bx, checkY, bz)
                    || worldAdapter.isWater(world, bx, checkY, bz)) {
                return false;
            }
        }
        // Deeper than 4 blocks: allow only if water landing exists above solid floor
        for (int d = 6; d <= 16; d++) {
            int checkY = by - d;
            if (worldAdapter.isWater(world, bx, checkY, bz)) {
                return false;
            }
            if (worldAdapter.isSolidBlock(world, bx, checkY, bz)) {
                return true;
            }
        }
        // If current column had solid ground right under feet, a >16-block chasm without water is unsafe
        return isBlockChunkLoaded(world, curBx, curBz)
                && worldAdapter.isSolidBlock(world, curBx, by - 1, curBz);
    }

    private boolean hasSolidFootCorner(World world, double x, int y, double z) {
        return anyFootCorner(world, x, y, z, false);
    }

    private boolean hasHazardFootCorner(World world, double x, int y, double z) {
        return anyFootCorner(world, x, y, z, true);
    }

    private boolean anyFootCorner(World world, double x, int y, double z, boolean checkHazard) {
        int minBx = (int) Math.floor(x - PLAYER_HALF_WIDTH);
        int maxBx = (int) Math.floor(x + PLAYER_HALF_WIDTH);
        int minBz = (int) Math.floor(z - PLAYER_HALF_WIDTH);
        int maxBz = (int) Math.floor(z + PLAYER_HALF_WIDTH);
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                if (!isBlockChunkLoaded(world, bx, bz)) {
                    continue;
                }
                boolean matched = checkHazard
                        ? worldAdapter.isHazardBlock(world, bx, y, bz)
                        : worldAdapter.isSolidBlock(world, bx, y, bz);
                if (matched) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double[][] buildNormalizedDirections() {
        double diag = 1.0 / Math.sqrt(2.0);
        return new double[][]{
                {1.0, 0.0},
                {-1.0, 0.0},
                {0.0, 1.0},
                {0.0, -1.0},
                {diag, diag},
                {diag, -diag},
                {-diag, diag},
                {-diag, -diag}
        };
    }

    private Random random() {
        return (injectedRandom != null) ? injectedRandom : ThreadLocalRandom.current();
    }
}
