package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.executor.world.BotWorldAdapter;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.StrategicState;
import org.phantam.fozminespoofcore.ai.plan.BotGoalPlan;
import org.phantam.fozminespoofcore.ai.plan.BotPlanController;
import org.phantam.fozminespoofcore.ai.plan.GoalType;
import org.phantam.fozminespoofcore.ai.plan.StructureBlueprint;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotBuildActionTest {

    private AiBehaviorConfig config;
    private BotWorldAdapter realHelperAdapter;
    private BotActionExecutor.BotWorldAdapter adapter;
    private BotPlanController planController;
    private BotActionExecutor executor;
    private World world;
    private Player bot;
    private Location botLoc;
    private ItemStack[] slots;
    private int heldSlot;
    private Map<String, Material> worldBlocks;

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.isAllowBuilding()).thenReturn(true);
        when(config.isAllowBlockPlace()).thenReturn(true);
        when(config.isAllowBlockBreak()).thenReturn(true);
        when(config.isAllowSurvivalCrafting()).thenReturn(true);
        when(config.getBuildPlaceIntervalTicks()).thenReturn(1);
        when(config.getResourceScanRadius()).thenReturn(12);
        when(config.getMemoryLogSize()).thenReturn(20);
        when(config.getMaxYawStepDegrees()).thenReturn(30.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(20.0);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.3);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.4);
        when(config.isStayInsideLoadedChunks()).thenReturn(true);
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.isAutoSelectTool()).thenReturn(true);
        when(config.getActiveWorlds()).thenReturn(List.of());

        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);

        worldBlocks = new HashMap<>();
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
            int x = inv.getArgument(0);
            int y = inv.getArgument(1);
            int z = inv.getArgument(2);
            Block b = mock(Block.class);
            when(b.getX()).thenReturn(x);
            when(b.getY()).thenReturn(y);
            when(b.getZ()).thenReturn(z);
            when(b.getWorld()).thenReturn(world);
            when(b.getLocation()).thenReturn(new Location(world, x, y, z));
            when(b.getType()).thenAnswer(t -> worldBlocks.getOrDefault(key(x, y, z),
                    y <= 63 ? Material.STONE : Material.AIR));
            return b;
        });

        bot = mock(Player.class);
        UUID botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("BuilderBot");
        when(bot.getWorld()).thenReturn(world);

        slots = new ItemStack[36];
        heldSlot = 0;
        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getSize()).thenReturn(36);
        when(inv.getHeldItemSlot()).thenAnswer(i -> heldSlot);
        doAnswer(i -> { heldSlot = i.getArgument(0); return null; }).when(inv).setHeldItemSlot(anyInt());
        when(inv.getItem(anyInt())).thenAnswer(i -> {
            int s = i.getArgument(0);
            return (s >= 0 && s < slots.length) ? slots[s] : null;
        });
        doAnswer(i -> {
            int s = i.getArgument(0);
            if (s >= 0 && s < slots.length) {
                slots[s] = i.getArgument(1);
            }
            return null;
        }).when(inv).setItem(anyInt(), any());
        when(inv.getStorageContents()).thenAnswer(i -> slots);
        when(inv.addItem(any(ItemStack[].class))).thenAnswer(i -> {
            Object raw = i.getArguments()[0];
            ItemStack[] items = (raw instanceof ItemStack[] arr) ? arr : new ItemStack[]{(ItemStack) raw};
            Map<Integer, ItemStack> overflow = new HashMap<>();
            for (int idx = 0; idx < items.length; idx++) {
                ItemStack added = items[idx];
                if (added == null || added.getType().isAir()) continue;
                int remaining = added.getAmount();
                for (int s = 0; s < slots.length && remaining > 0; s++) {
                    if (slots[s] != null && slots[s].getType() == added.getType()
                            && slots[s].getAmount() < slots[s].getType().getMaxStackSize()) {
                        int room = slots[s].getType().getMaxStackSize() - slots[s].getAmount();
                        int take = Math.min(room, remaining);
                        slots[s].setAmount(slots[s].getAmount() + take);
                        remaining -= take;
                    }
                }
                for (int s = 0; s < slots.length && remaining > 0; s++) {
                    if (slots[s] == null) {
                        slots[s] = new ItemStack(added.getType(), remaining);
                        remaining = 0;
                    }
                }
                if (remaining > 0) {
                    overflow.put(idx, new ItemStack(added.getType(), remaining));
                }
            }
            return overflow;
        });
        when(bot.getInventory()).thenReturn(inv);

        botLoc = new Location(world, 0.5, 64.0, 0.5, 0.0f, 0.0f);
        when(bot.getLocation()).thenAnswer(i -> botLoc.clone());

        realHelperAdapter = new BotWorldAdapter() {
            @Override public Location getLocation(Player p) { return botLoc.clone(); }
            @Override public void teleportAndRotate(Player p, Location d) { botLoc = d.clone(); }
            @Override public void setRotation(Player p, float y, float pitch) { botLoc.setYaw(y); botLoc.setPitch(pitch); }
            @Override public void setVelocity(Player p, Vector v) {}
            @Override public Vector getVelocity(Player p) { return new Vector(); }
            @Override public void setSprinting(Player p, boolean s) {}
            @Override public void setSneaking(Player p, boolean s) {}
            @Override public void swingMainHand(Player p) {}
            @Override public boolean isSolidBlock(World w, int x, int y, int z) {
                Material m = getBlockType(w, x, y, z);
                return m != null && m.isSolid();
            }
            @Override public boolean isPassableBlock(World w, int x, int y, int z) {
                Material m = getBlockType(w, x, y, z);
                return m == null || m.isAir();
            }
            @Override public boolean isWater(World w, int x, int y, int z) {
                return getBlockType(w, x, y, z) == Material.WATER;
            }
            @Override public boolean isHazardBlock(World w, int x, int y, int z) { return false; }
            @Override public boolean hasSolidGroundBelow(Location loc) { return true; }
            @Override public boolean breakBlock(Player p, Block block) { return true; }
            @Override public void playBlockHitEffect(Player p, Block block) {}
            @Override public List<org.bukkit.entity.Entity> getNearbyEntities(Player p, double rx, double ry, double rz) { return List.of(); }
            @Override public org.bukkit.entity.Entity findEntity(Player p, String id, double r) { return null; }
            @Override public void attackEntity(Player p, org.bukkit.entity.Entity t, boolean d) {}
            @Override public boolean tryConsumeHeldFood(Player p) { return false; }
            @Override public void playEatAnimationTick(Player p) {}
            @Override public void sendChat(Player p, String msg) {}
            @Override public boolean performCommand(Player p, String cmd) { return false; }
            @Override public boolean isBotAliveAndOnline(Player p) { return true; }
            @Override public String getWorldName(Player p) { return "world"; }
            @Override public double getHealthRatio(Player p) { return 1.0; }
            @Override public int getFoodLevel(Player p) { return 20; }
        };

        adapter = spy(new BotActionExecutor.BotWorldAdapter() {
            @Override public Location getLocation(Player p) { return realHelperAdapter.getLocation(p); }
            @Override public void teleportAndRotate(Player p, Location d) { realHelperAdapter.teleportAndRotate(p, d); }
            @Override public void setRotation(Player p, float y, float pitch) { realHelperAdapter.setRotation(p, y, pitch); }
            @Override public void setVelocity(Player p, Vector v) { realHelperAdapter.setVelocity(p, v); }
            @Override public Vector getVelocity(Player p) { return realHelperAdapter.getVelocity(p); }
            @Override public void setSprinting(Player p, boolean s) { realHelperAdapter.setSprinting(p, s); }
            @Override public void setSneaking(Player p, boolean s) { realHelperAdapter.setSneaking(p, s); }
            @Override public void swingMainHand(Player p) { realHelperAdapter.swingMainHand(p); }
            @Override public boolean isChunkLoaded(World w, int cx, int cz) { return true; }
            @Override public boolean isSolidBlock(World w, int x, int y, int z) { return realHelperAdapter.isSolidBlock(w, x, y, z); }
            @Override public boolean isPassableBlock(World w, int x, int y, int z) { return realHelperAdapter.isPassableBlock(w, x, y, z); }
            @Override public boolean isWater(World w, int x, int y, int z) { return realHelperAdapter.isWater(w, x, y, z); }
            @Override public boolean isHazardBlock(World w, int x, int y, int z) { return realHelperAdapter.isHazardBlock(w, x, y, z); }
            @Override public boolean hasSolidGroundBelow(Location loc) { return realHelperAdapter.hasSolidGroundBelow(loc); }
            @Override public boolean breakBlock(Player p, Block block) {
                Material old = worldBlocks.getOrDefault(key(block.getX(), block.getY(), block.getZ()), Material.STONE);
                if (old.isAir()) return false;
                worldBlocks.put(key(block.getX(), block.getY(), block.getZ()), Material.AIR);
                p.getInventory().addItem(new ItemStack(old, 1));
                return true;
            }
            @Override public void playBlockHitEffect(Player p, Block block) {}
            @Override public List<org.bukkit.entity.Entity> getNearbyEntities(Player p, double rx, double ry, double rz) { return List.of(); }
            @Override public org.bukkit.entity.Entity findEntity(Player p, String id, double r) { return null; }
            @Override public void attackEntity(Player p, org.bukkit.entity.Entity t, boolean d) {}
            @Override public boolean tryConsumeHeldFood(Player p) { return false; }
            @Override public void playEatAnimationTick(Player p) {}
            @Override public void sendChat(Player p, String msg) {}
            @Override public boolean performCommand(Player p, String cmd) { return false; }
            @Override public boolean isBotAliveAndOnline(Player p) { return true; }
            @Override public String getWorldName(Player p) { return "world"; }
            @Override public double getHealthRatio(Player p) { return 1.0; }
            @Override public int getFoodLevel(Player p) { return 20; }
            @Override public Material getBlockType(World w, int x, int y, int z) {
                return worldBlocks.getOrDefault(key(x, y, z), y <= 63 ? Material.STONE : Material.AIR);
            }
            @Override public boolean placeBlock(Player p, int x, int y, int z, Material material) {
                // Strictly consume from inventory (zero free items)
                PlayerInventory inv = p.getInventory();
                int found = -1;
                for (int s = 0; s < 36; s++) {
                    ItemStack st = inv.getItem(s);
                    if (st != null && st.getType() == material && st.getAmount() > 0) {
                        found = s;
                        break;
                    }
                }
                if (found < 0) return false;
                ItemStack st = inv.getItem(found);
                if (st.getAmount() <= 1) inv.setItem(found, null);
                else st.setAmount(st.getAmount() - 1);
                worldBlocks.put(key(x, y, z), material);
                return true;
            }
        });

        planController = new BotPlanController(config);
        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        executor = new BotActionExecutor(config, "botworld", humanizer, adapter, new Random(1L));
        executor.setPlanController(planController);
    }

    @Test
    @DisplayName("Executes all 4 build phases: PLANNING -> SURVEYING -> GATHERING -> BUILDING -> COMPLETED using gathered logs crafted 1:4")
    void testFourPhaseGatherCraftAndBuildLifecycle() {
        // Place 10 OAK_LOG blocks nearby at (3, 64..67, 0) and (4, 64..69, 0) outside tiny_shelter 3x3 bounds
        for (int y = 64; y <= 67; y++) {
            worldBlocks.put(key(3, y, 0), Material.OAK_LOG);
        }
        for (int y = 64; y <= 69; y++) {
            worldBlocks.put(key(4, y, 0), Material.OAK_LOG);
        }

        UUID botId = bot.getUniqueId();
        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                botId.toString(), StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 0, 0.9, "shelter",
                List.of(), "BUILD_SHELTER", "tiny_shelter"));

        BotGoalPlan plan = planController.getActiveGoal(botId);
        assertNotNull(plan);
        assertEquals(BotGoalPlan.Phase.PLANNING, plan.getPhase());

        // Tick 1: PLANNING -> SURVEYING
        executor.tickBot(bot);
        assertTrue(plan.isAnchorSet());
        assertEquals(BotGoalPlan.Phase.SURVEYING, plan.getPhase());

        // Tick 2: SURVEYING -> GATHERING (0 inventory -> deficit > 0)
        executor.tickBot(bot);
        assertEquals(BotGoalPlan.Phase.GATHERING, plan.getPhase());
        assertFalse(plan.getDeficitCounts().isEmpty());

        boolean sawBuilding = false;
        for (int tick = 0; tick < 200; tick++) {
            executor.tickBot(bot);
            if (plan.getPhase() == BotGoalPlan.Phase.BUILDING) {
                sawBuilding = true;
            }
            if (plan.getPhase() == BotGoalPlan.Phase.COMPLETED) {
                break;
            }
        }

        assertTrue(sawBuilding, "Must transition from GATHERING -> BUILDING after crafting gathered logs to planks");
        assertEquals(BotGoalPlan.Phase.COMPLETED, plan.getPhase());
        assertEquals(0, plan.remainingBlockCount());
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(botId));
        verify(adapter, atLeast(8)).breakBlock(eq(bot), any(Block.class));
        verify(adapter, atLeast(1)).craftPlanksFromLogs(eq(bot), anyInt());
    }

    @Test
    @DisplayName("SURVEYING crafts owned logs into planks and BUILDING skips collaborator pre-placed blocks")
    void testCraftFromOwnLogsAndCollaboratorBlockSkipping() {
        // Bot owns 10 OAK_LOG (crafts to 40 OAK_PLANKS, enough for tiny_shelter's 39 blocks)
        slots[0] = new ItemStack(Material.OAK_LOG, 10);

        UUID botId = bot.getUniqueId();
        BotGoalPlan plan = planController.startGoal(botId, GoalType.BUILD_SHELTER, "tiny_shelter");
        plan.setAnchor("world", 0, 64, 0);
        plan.setPhase(BotGoalPlan.Phase.SURVEYING);

        // Pre-place 3 floor blocks by a collaborating player
        StructureBlueprint bp = plan.getBlueprint();
        for (int i = 0; i < 3; i++) {
            StructureBlueprint.BlockRequirement req = bp.blocks().get(i);
            worldBlocks.put(key(req.dx(), 64 + req.dy(), req.dz()), Material.COBBLESTONE);
        }

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                botId.toString(), StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 0, 0.9, "build",
                List.of(), "BUILD_SHELTER", "tiny_shelter"));

        // Tick 1: SURVEYING crafts logs -> planks and moves directly to BUILDING
        executor.tickBot(bot);
        assertEquals(BotGoalPlan.Phase.BUILDING, plan.getPhase());
        verify(adapter, never()).breakBlock(any(), any());

        // Tick 2: BUILDING detects all 3 pre-placed collaborator blocks and places block index 3
        executor.tickBot(bot);
        assertEquals(3, plan.getCollaboratorBlocksDetected());
        assertTrue(plan.isIndexCompleted(0));
        assertTrue(plan.isIndexCompleted(1));
        assertTrue(plan.isIndexCompleted(2));
        assertTrue(plan.isIndexCompleted(3));
        assertTrue(planController.formatMemoryForPrompt(botId).contains("COLLAB_BUILD(COBBLESTONE)->ok"));
    }

    @Test
    @DisplayName("allowBlockPlace=false and allowBlockBreak=false safety guards prevent hanging or free items")
    void testSafetyFlagsPreventFreeItemsAndInfiniteStall() {
        UUID botId = bot.getUniqueId();

        // 1. allowBlockPlace=false stops BUILD immediately
        when(config.isAllowBlockPlace()).thenReturn(false);
        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                botId.toString(), StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 0, 0.9, "blocked",
                List.of(), "BUILD_SHELTER", "tiny_shelter"));
        executor.tickBot(bot);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(botId));
        verify(adapter, never()).placeBlock(any(), anyInt(), anyInt(), anyInt(), any());

        // 2. allowBlockPlace=true, allowBlockBreak=false, empty inventory -> GATHERING fails cleanly instead of hanging
        when(config.isAllowBlockPlace()).thenReturn(true);
        when(config.isAllowBlockBreak()).thenReturn(false);
        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                botId.toString(), StrategicState.BUILD, 0.0, 64.0, 0.0, null, null, 0, 0.9, "no-break",
                List.of(), "BUILD_SHELTER", "tiny_shelter"));
        BotGoalPlan plan = planController.getActiveGoal(botId);
        assertNotNull(plan);
        for (int i = 0; i < 6; i++) {
            executor.tickBot(bot);
        }
        assertEquals(BotGoalPlan.Phase.FAILED, plan.getPhase());
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(botId));
        verify(adapter, never()).breakBlock(any(), any());
        verify(adapter, never()).placeBlock(any(), anyInt(), anyInt(), anyInt(), any());
    }
}
