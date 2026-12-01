package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.world.BotPhysicsEngine;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.plan.StructureBlueprint;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Strategic {@link StrategicState#BUILD} action executing 4-phase survival structure construction
 * ({@code PLANNING -> SURVEYING -> GATHERING -> BUILDING}) via {@link BotPlanController}.
 * Falls back to {@link MoveToAction} when no {@link BotPlanController} is attached.
 */
public class BuildAction implements BotAction {

    public static final double BUILD_REACH_BLOCKS = 4.5;
    public static final int GATHER_MINE_TICKS = 4;
    private static final int MAX_RESOURCE_SCAN_RADIUS = 16;

    @Override
    public StrategicState state() {
        return StrategicState.BUILD;
    }

    @Override
    public boolean onTick(BotExecutionContext context) {
        if (context == null || context.getConfig() == null || !context.getConfig().isAllowBlockPlace()) {
            return false;
        }
        BotPlanController planController = context.getPlanController();
        if (planController == null) {
            return MoveToAction.stepTowardTarget(context, MoveToAction.ARRIVAL_RADIUS);
        }

        AiBehaviorConfig config = context.getConfig();
        Player bot = context.getBot();
        UUID botId = context.getBotId();
        BotGoalPlan plan = planController.getActiveGoal(botId);
        if (plan == null) {
            if (!config.isAllowBuilding()) {
                return false;
            }
            plan = planController.startGoal(botId, GoalType.BUILD_SHELTER, null);
            if (plan == null) {
                return false;
            }
        }

        BotGoalPlan.Phase phase = plan.getPhase();
        if (phase == BotGoalPlan.Phase.COMPLETED) {
            planController.completeOrClearGoal(botId);
            return false;
        }
        if (phase == BotGoalPlan.Phase.FAILED) {
            return false;
        }

        Location currentLoc = context.getCurrentLocation();
        if (currentLoc == null || currentLoc.getWorld() == null) {
            return false;
        }

        return switch (phase) {
            case PLANNING -> handlePlanningPhase(context, planController, plan, currentLoc);
            case SURVEYING -> handleSurveyingPhase(context, planController, plan, currentLoc);
            case GATHERING -> handleGatheringPhase(context, planController, plan, currentLoc);
            case BUILDING -> handleBuildingPhase(context, planController, plan, currentLoc);
            case COMPLETED, FAILED -> false;
        };
    }

    @Override
    public void onStop(BotExecutionContext context) {
        if (context != null && context.getWorldAdapter() != null) {
            context.getWorldAdapter().setSprinting(context.getBot(), false);
        }
    }

    private boolean handlePlanningPhase(BotExecutionContext context,
                                        BotPlanController planController,
                                        BotGoalPlan plan,
                                        Location currentLoc) {
        World world = currentLoc.getWorld();
        int[] anchor = findSafeAnchor(context, plan, currentLoc);
        plan.setAnchor(world.getName(), anchor[0], anchor[1], anchor[2]);
        planController.recordActionOutcome(
                context.getBotId(),
                "BUILD_PLAN",
                plan.getBlueprint().getId() + "@(" + anchor[0] + "," + anchor[1] + "," + anchor[2] + ")",
                "ok"
        );
        plan.setPhase(BotGoalPlan.Phase.SURVEYING);
        return true;
    }

    private boolean handleSurveyingPhase(BotExecutionContext context,
                                         BotPlanController planController,
                                         BotGoalPlan plan,
                                         Location currentLoc) {
        if (!plan.isAnchorSet()) {
            ensureFallbackAnchor(plan, currentLoc);
        }
        Player bot = context.getBot();
        AiBehaviorConfig config = context.getConfig();
        craftNeededPlanks(bot, context.getWorldAdapter(), config, plan.remainingBlockCount());

        Map<StructureBlueprint.MaterialRole, Integer> deficits = computeDeficits(bot, plan);
        plan.setDeficitCounts(deficits);
        if (deficits.isEmpty()) {
            plan.setPhase(BotGoalPlan.Phase.BUILDING);
            planController.recordActionOutcome(
                    context.getBotId(), "BUILD_SURVEY", "ready:" + plan.remainingBlockCount(), "ok");
        } else {
            plan.setPhase(BotGoalPlan.Phase.GATHERING);
            int totalDeficit = deficits.values().stream().mapToInt(Integer::intValue).sum();
            planController.recordActionOutcome(
                    context.getBotId(), "BUILD_SURVEY", "deficit:" + totalDeficit, "need_resources");
        }
        return true;
    }

    private boolean handleGatheringPhase(BotExecutionContext context,
                                         BotPlanController planController,
                                         BotGoalPlan plan,
                                         Location currentLoc) {
        Player bot = context.getBot();
        UUID botId = context.getBotId();
        AiBehaviorConfig config = context.getConfig();
        BotWorldAdapter worldAdapter = context.getWorldAdapter();
        BotPhysicsEngine physicsEngine = context.getPhysicsEngine();

        craftNeededPlanks(bot, worldAdapter, config, plan.remainingBlockCount());
        Map<StructureBlueprint.MaterialRole, Integer> deficits = computeDeficits(bot, plan);
        plan.setDeficitCounts(deficits);
        if (deficits.isEmpty()) {
            context.setTargetBlock(null);
            context.setMineTicksRemaining(0);
            plan.setPhase(BotGoalPlan.Phase.BUILDING);
            planController.recordActionOutcome(botId, "BUILD_GATHER", "satisfied", "ok");
            return true;
        }

        if (!config.isAllowBlockBreak()) {
            context.setTargetBlock(null);
            if (countUsableBuildBlocks(bot) > 0) {
                plan.setPhase(BotGoalPlan.Phase.BUILDING);
                planController.recordActionOutcome(botId, "BUILD_GATHER", "block_break_disabled_partial", "ok");
                return true;
            }
            planController.recordActionOutcome(botId, "BUILD_GATHER", "block_break_disabled", "skipped");
            plan.setPhase(BotGoalPlan.Phase.FAILED);
            return false;
        }

        World world = currentLoc.getWorld();
        Block targetBlock = resolveValidGatherTarget(context, plan, currentLoc);
        if (targetBlock == null) {
            targetBlock = findNearestGatherableBlock(context, plan, currentLoc);
            context.setTargetBlock(targetBlock);
            context.setMineTicksRemaining(0);
        }

        if (targetBlock == null) {
            worldAdapter.collectNearbyDrops(bot, 3.5);
            craftNeededPlanks(bot, worldAdapter, config, plan.remainingBlockCount());
            if (countUsableBuildBlocks(bot) > 0) {
                plan.setPhase(BotGoalPlan.Phase.BUILDING);
                planController.recordActionOutcome(botId, "BUILD_GATHER", "partial_resources", "ok");
                return true;
            }
            planController.recordActionOutcome(botId, "BUILD_GATHER", "no_resources", "failed");
            plan.setPhase(BotGoalPlan.Phase.FAILED);
            return false;
        }

        Material blockMat = worldAdapter.getBlockType(world, targetBlock.getX(), targetBlock.getY(), targetBlock.getZ());
        if (blockMat == null) {
            blockMat = targetBlock.getType();
        }
        context.getEquipmentManager().selectBestToolForBlock(bot, blockMat);

        Location blockCenter = new Location(world,
                targetBlock.getX() + 0.5, targetBlock.getY() + 0.5, targetBlock.getZ() + 0.5);
        physicsEngine.smoothLookAt(bot, currentLoc, blockCenter);

        if (BotExecutionContext.distSq3d(currentLoc, blockCenter) > BUILD_REACH_BLOCKS * BUILD_REACH_BLOCKS) {
            physicsEngine.stepHorizontallyToward(
                    bot, currentLoc, blockCenter, context.getTickFrame(), context.getReflexState(), false);
            return true;
        }

        worldAdapter.setSprinting(bot, false);
        int mineRemaining = context.getMineTicksRemaining();
        if (mineRemaining <= 0) {
            context.setMineTicksRemaining(GATHER_MINE_TICKS);
            worldAdapter.playBlockHitEffect(bot, targetBlock);
            return true;
        }

        int nextMine = mineRemaining - 1;
        if (nextMine > 0) {
            context.setMineTicksRemaining(nextMine);
            worldAdapter.playBlockHitEffect(bot, targetBlock);
            return true;
        }

        context.setMineTicksRemaining(0);
        worldAdapter.breakBlock(bot, targetBlock);
        worldAdapter.collectNearbyDrops(bot, 3.5);
        context.setTargetBlock(null);

        craftNeededPlanks(bot, worldAdapter, config, plan.remainingBlockCount());
        Map<StructureBlueprint.MaterialRole, Integer> postDeficits = computeDeficits(bot, plan);
        plan.setDeficitCounts(postDeficits);
        if (postDeficits.isEmpty()) {
            plan.setPhase(BotGoalPlan.Phase.BUILDING);
            planController.recordActionOutcome(botId, "BUILD_GATHER", "ready", "ok");
        }
        return true;
    }

    private boolean handleBuildingPhase(BotExecutionContext context,
                                        BotPlanController planController,
                                        BotGoalPlan plan,
                                        Location currentLoc) {
        if (!plan.isAnchorSet()) {
            ensureFallbackAnchor(plan, currentLoc);
        }

        Player bot = context.getBot();
        UUID botId = context.getBotId();
        World world = currentLoc.getWorld();
        AiBehaviorConfig config = context.getConfig();
        BotWorldAdapter worldAdapter = context.getWorldAdapter();
        BotPhysicsEngine physicsEngine = context.getPhysicsEngine();

        int idx = plan.nextPendingIndex();
        while (idx >= 0) {
            StructureBlueprint.BlockRequirement req = plan.getBlueprint().blocks().get(idx);
            int wx = plan.getAnchorX() + req.dx();
            int wy = plan.getAnchorY() + req.dy();
            int wz = plan.getAnchorZ() + req.dz();
            if (!physicsEngine.isBlockChunkLoaded(world, wx, wz)) {
                return false;
            }
            Material existing = worldAdapter.getBlockType(world, wx, wy, wz);
            if (existing != null && req.role().isAcceptableForBuild(existing)) {
                plan.markBlockCompleted(idx, true);
                planController.recordActionOutcome(botId, "COLLAB_BUILD", existing.name(), "ok");
                idx = plan.nextPendingIndex();
                continue;
            }
            break;
        }

        if (idx < 0 || plan.remainingBlockCount() == 0) {
            plan.setPhase(BotGoalPlan.Phase.COMPLETED);
            planController.recordActionOutcome(botId, "BUILD", plan.getBlueprint().getId(), "completed");
            planController.completeOrClearGoal(botId);
            return false;
        }

        StructureBlueprint.BlockRequirement req = plan.getBlueprint().blocks().get(idx);
        int wx = plan.getAnchorX() + req.dx();
        int wy = plan.getAnchorY() + req.dy();
        int wz = plan.getAnchorZ() + req.dz();

        Location blockCenter = new Location(world, wx + 0.5, wy + 0.5, wz + 0.5);
        physicsEngine.smoothLookAt(bot, currentLoc, blockCenter);

        if (BotExecutionContext.distSq3d(currentLoc, blockCenter) > BUILD_REACH_BLOCKS * BUILD_REACH_BLOCKS) {
            physicsEngine.stepHorizontallyToward(
                    bot, currentLoc, blockCenter, context.getTickFrame(), context.getReflexState(), false);
            return true;
        }

        worldAdapter.setSprinting(bot, false);
        int cooldown = context.getBuildPlaceCooldownTicks();
        if (cooldown > 0) {
            context.setBuildPlaceCooldownTicks(cooldown - 1);
            return true;
        }

        PlayerInventory inv = safeInventory(bot);
        int slot = req.role().findMatchingInventorySlot(inv);
        if (slot < 0 && config.isAllowSurvivalCrafting()) {
            worldAdapter.craftPlanksFromLogs(bot, plan.remainingBlockCount());
            slot = req.role().findMatchingInventorySlot(inv);
        }

        if (slot < 0) {
            Map<StructureBlueprint.MaterialRole, Integer> deficits = computeDeficits(bot, plan);
            plan.setDeficitCounts(deficits);
            if (config.isAllowBlockBreak() && findNearestGatherableBlock(context, plan, currentLoc) != null) {
                plan.setPhase(BotGoalPlan.Phase.GATHERING);
                planController.recordActionOutcome(botId, "BUILD", "need_more_resources", "gathering");
                return true;
            }
            planController.recordActionOutcome(botId, "BUILD", "out_of_materials", "failed");
            plan.setPhase(BotGoalPlan.Phase.FAILED);
            return false;
        }

        ItemStack stack = (inv != null) ? inv.getItem(slot) : null;
        Material mat = (stack != null) ? stack.getType() : null;
        if (mat == null || mat.isAir()) {
            return false;
        }
        if (slot < 9 && inv != null) {
            inv.setHeldItemSlot(slot);
        }

        int intervalReset = Math.max(0, config.getBuildPlaceIntervalTicks() - 1);
        boolean placed = worldAdapter.placeBlock(bot, wx, wy, wz, mat);
        if (placed) {
            plan.markBlockCompleted(idx, false);
            context.setBuildPlaceCooldownTicks(intervalReset);
            int done = plan.totalBlockCount() - plan.remainingBlockCount();
            if (plan.remainingBlockCount() == 0 || done == 1 || done % 8 == 0) {
                planController.recordActionOutcome(
                        botId, "BUILD", plan.getBlueprint().getId() + ":" + done + "/" + plan.totalBlockCount(), "ok");
            }
        } else {
            Material existing = worldAdapter.getBlockType(world, wx, wy, wz);
            if (existing != null && !existing.isAir() && !req.role().isAcceptableForBuild(existing)) {
                if (config.isAllowBlockBreak()) {
                    Block obstruction = world.getBlockAt(wx, wy, wz);
                    if (obstruction != null) {
                        worldAdapter.breakBlock(bot, obstruction);
                    }
                } else {
                    planController.recordActionOutcome(botId, "BUILD", "obstructed:" + existing.name(), "failed");
                    plan.setPhase(BotGoalPlan.Phase.FAILED);
                    return false;
                }
            }
            context.setBuildPlaceCooldownTicks(intervalReset);
        }

        if (plan.remainingBlockCount() == 0) {
            plan.setPhase(BotGoalPlan.Phase.COMPLETED);
            planController.recordActionOutcome(botId, "BUILD", plan.getBlueprint().getId(), "completed");
            planController.completeOrClearGoal(botId);
            return false;
        }
        return true;
    }

    private int[] findSafeAnchor(BotExecutionContext context, BotGoalPlan plan, Location currentLoc) {
        World world = currentLoc.getWorld();
        Location preferred = context.getTargetLocation();
        Location origin = (preferred != null && world.equals(preferred.getWorld())
                && BotExecutionContext.horizontalDistSq(currentLoc, preferred) <= 16.0 * 16.0)
                ? preferred
                : currentLoc;

        int baseX = (int) Math.floor(origin.getX());
        int baseY = (int) Math.floor(origin.getY());
        int baseZ = (int) Math.floor(origin.getZ());

        int[][] offsets = {
                {0, 0}, {3, 0}, {-3, 0}, {0, 3}, {0, -3},
                {4, 4}, {-4, 4}, {4, -4}, {-4, -4}
        };
        StructureBlueprint bp = plan.getBlueprint();
        BotPhysicsEngine physics = context.getPhysicsEngine();
        BotWorldAdapter adapter = context.getWorldAdapter();

        for (int[] off : offsets) {
            int cx = baseX + off[0];
            int cz = baseZ + off[1];
            if (isFlatOpenFootprint(world, physics, adapter, bp, cx, baseY, cz)) {
                return new int[]{cx, baseY, cz};
            }
        }
        return new int[]{
                (int) Math.floor(currentLoc.getX()),
                (int) Math.floor(currentLoc.getY()),
                (int) Math.floor(currentLoc.getZ())
        };
    }

    private static boolean isFlatOpenFootprint(World world,
                                               BotPhysicsEngine physics,
                                               BotWorldAdapter adapter,
                                               StructureBlueprint bp,
                                               int ax,
                                               int ay,
                                               int az) {
        for (int dx = bp.getMinDx(); dx <= bp.getMaxDx(); dx++) {
            for (int dz = bp.getMinDz(); dz <= bp.getMaxDz(); dz++) {
                int wx = ax + dx;
                int wz = az + dz;
                if (!physics.isBlockChunkLoaded(world, wx, wz)) {
                    return false;
                }
                if (!adapter.isSolidBlock(world, wx, ay - 1, wz)) {
                    return false;
                }
                if (!adapter.isPassableBlock(world, wx, ay, wz)
                        || !adapter.isPassableBlock(world, wx, ay + 1, wz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void ensureFallbackAnchor(BotGoalPlan plan, Location currentLoc) {
        World world = currentLoc.getWorld();
        plan.setAnchor(
                world != null ? world.getName() : "",
                (int) Math.floor(currentLoc.getX()),
                (int) Math.floor(currentLoc.getY()),
                (int) Math.floor(currentLoc.getZ())
        );
    }

    private static void craftNeededPlanks(Player bot,
                                          BotWorldAdapter worldAdapter,
                                          AiBehaviorConfig config,
                                          int remainingBlocks) {
        if (config == null || !config.isAllowSurvivalCrafting() || remainingBlocks <= 0) {
            return;
        }
        int nonLogUsable = countNonLogUsableBuildBlocks(bot);
        if (nonLogUsable < remainingBlocks) {
            worldAdapter.craftPlanksFromLogs(bot, remainingBlocks - nonLogUsable);
        }
    }

    static Map<StructureBlueprint.MaterialRole, Integer> computeDeficits(Player bot, BotGoalPlan plan) {
        Map<StructureBlueprint.MaterialRole, Integer> deficits = new EnumMap<>(StructureBlueprint.MaterialRole.class);
        Map<Material, Integer> available = snapshotBuildInventory(bot);

        for (int i = 0; i < plan.totalBlockCount(); i++) {
            if (plan.isIndexCompleted(i)) {
                continue;
            }
            StructureBlueprint.MaterialRole role = plan.getBlueprint().blocks().get(i).role();
            Material consumed = takeMatchingMaterial(available, role, true);
            if (consumed == null) {
                consumed = takeMatchingMaterial(available, role, false);
            }
            if (consumed == null) {
                deficits.merge(role, 1, Integer::sum);
            }
        }
        return deficits;
    }

    private static Material takeMatchingMaterial(Map<Material, Integer> available,
                                                 StructureBlueprint.MaterialRole role,
                                                 boolean exactMatchOnly) {
        for (Map.Entry<Material, Integer> entry : available.entrySet()) {
            int count = entry.getValue();
            if (count <= 0) {
                continue;
            }
            Material mat = entry.getKey();
            boolean ok = exactMatchOnly ? role.matches(mat) : role.isAcceptableForBuild(mat);
            if (ok) {
                entry.setValue(count - 1);
                return mat;
            }
        }
        return null;
    }

    private static Map<Material, Integer> snapshotBuildInventory(Player bot) {
        Map<Material, Integer> counts = new LinkedHashMap<>();
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return counts;
        }
        int limit = inv.getSize() > 0 ? Math.min(36, inv.getSize()) : 36;
        for (int slot = 0; slot < limit; slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            Material mat = stack.getType();
            if (StructureBlueprint.MaterialRole.WALL.isAcceptableForBuild(mat)) {
                counts.merge(mat, stack.getAmount(), Integer::sum);
            }
        }
        return counts;
    }

    private static int countUsableBuildBlocks(Player bot) {
        int total = 0;
        for (int count : snapshotBuildInventory(bot).values()) {
            total += count;
        }
        return total;
    }

    private static int countNonLogUsableBuildBlocks(Player bot) {
        int total = 0;
        for (Map.Entry<Material, Integer> entry : snapshotBuildInventory(bot).entrySet()) {
            if (!isLogMaterial(entry.getKey())) {
                total += entry.getValue();
            }
        }
        return total;
    }

    private Block resolveValidGatherTarget(BotExecutionContext context, BotGoalPlan plan, Location currentLoc) {
        Block current = context.getTargetBlock();
        if (current == null || currentLoc.getWorld() == null) {
            return null;
        }
        World world = currentLoc.getWorld();
        int bx = current.getX();
        int by = current.getY();
        int bz = current.getZ();
        if (!context.getPhysicsEngine().isBlockChunkLoaded(world, bx, bz)) {
            return null;
        }
        if (plan.containsWorldBlock(world.getName(), bx, by, bz)) {
            return null;
        }
        Material mat = context.getWorldAdapter().getBlockType(world, bx, by, bz);
        if (mat == null || !isGatherableMaterial(mat)) {
            return null;
        }
        double maxDist = MAX_RESOURCE_SCAN_RADIUS + 4.0;
        if (BotExecutionContext.horizontalDistSq(currentLoc, new Location(world, bx + 0.5, by, bz + 0.5))
                > maxDist * maxDist) {
            return null;
        }
        return current;
    }

    private Block findNearestGatherableBlock(BotExecutionContext context, BotGoalPlan plan, Location currentLoc) {
        World world = currentLoc.getWorld();
        if (world == null) {
            return null;
        }
        int radius = Math.min(context.getConfig().getResourceScanRadius(), MAX_RESOURCE_SCAN_RADIUS);
        int botX = (int) Math.floor(currentLoc.getX());
        int botY = (int) Math.floor(currentLoc.getY());
        int botZ = (int) Math.floor(currentLoc.getZ());

        BotPhysicsEngine physics = context.getPhysicsEngine();
        BotWorldAdapter adapter = context.getWorldAdapter();
        String worldName = world.getName();

        Block bestBlock = null;
        double bestScore = Double.MAX_VALUE;

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int wx = botX + dx;
                int wz = botZ + dz;
                if (!physics.isBlockChunkLoaded(world, wx, wz)) {
                    continue;
                }
                for (int dy = -2; dy <= 6; dy++) {
                    int wy = botY + dy;
                    if (plan.containsWorldBlock(worldName, wx, wy, wz)) {
                        continue;
                    }
                    // Avoid digging directly underneath the bot's own feet
                    if (dx == 0 && dz == 0 && dy < 0) {
                        continue;
                    }
                    Material mat = adapter.getBlockType(world, wx, wy, wz);
                    if (!isGatherableMaterial(mat)) {
                        continue;
                    }
                    Block candidate = world.getBlockAt(wx, wy, wz);
                    if (candidate == null) {
                        continue;
                    }
                    double distSq = (dx * dx) + (dy * dy) + (dz * dz);
                    // Prefer logs slightly since 1 log = 4 planks
                    double score = isLogMaterial(mat) ? distSq * 0.6 : distSq;
                    if (score < bestScore) {
                        bestScore = score;
                        bestBlock = candidate;
                    }
                }
            }
        }
        return bestBlock;
    }

    static boolean isGatherableMaterial(Material mat) {
        if (mat == null || !mat.isBlock() || mat.isAir()) {
            return false;
        }
        if (isLogMaterial(mat)) {
            return true;
        }
        String name = mat.name();
        if (name.endsWith("_PLANKS")) {
            return true;
        }
        return mat == Material.COBBLESTONE
                || mat == Material.STONE
                || mat == Material.DEEPSLATE
                || mat == Material.COBBLED_DEEPSLATE
                || mat == Material.DIRT
                || mat == Material.GRASS_BLOCK
                || mat == Material.COARSE_DIRT
                || mat == Material.SAND
                || mat == Material.SANDSTONE
                || mat == Material.RED_SANDSTONE
                || mat == Material.ANDESITE
                || mat == Material.DIORITE
                || mat == Material.GRANITE
                || mat == Material.TERRACOTTA
                || mat == Material.BRICKS;
    }

    private static boolean isLogMaterial(Material mat) {
        if (mat == null) {
            return false;
        }
        String name = mat.name();
        return name.endsWith("_LOG")
                || name.endsWith("_WOOD")
                || name.endsWith("_STEM")
                || name.endsWith("_HYPHAE");
    }

    private static PlayerInventory safeInventory(Player bot) {
        if (bot == null) {
            return null;
        }
        try {
            return bot.getInventory();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
