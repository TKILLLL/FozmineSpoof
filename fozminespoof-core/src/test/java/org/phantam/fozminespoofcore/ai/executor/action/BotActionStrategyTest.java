package org.phantam.fozminespoofcore.ai.executor.action;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.executor.BotActionExecutor;
import org.phantam.fozminespoofcore.ai.executor.BotMotionHumanizer;
import org.phantam.fozminespoofcore.ai.model.BatchDecisionResponse;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotActionStrategyTest {

    private AiBehaviorConfig config;
    private BotActionExecutor.BotWorldAdapter adapter;
    private BotActionExecutor executor;
    private World world;
    private Player bot;
    private Location botLoc;
    private ItemStack[] slots;
    private ItemStack offhand;
    private int heldSlot;

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.getMaxYawStepDegrees()).thenReturn(15.0);
        when(config.getMaxPitchStepDegrees()).thenReturn(10.0);
        when(config.getWalkSpeedBlocksPerTick()).thenReturn(0.215);
        when(config.getSprintSpeedBlocksPerTick()).thenReturn(0.28);
        when(config.isAllowBlockBreak()).thenReturn(true);
        when(config.isAllowCombatDamage()).thenReturn(true);
        when(config.isAllowChat()).thenReturn(true);
        when(config.isDelegateToChatEngine()).thenReturn(true);
        when(config.getMinGlobalChatGapSeconds()).thenReturn(0);
        when(config.getPerBotChatCooldownSeconds()).thenReturn(0);
        when(config.isAutoSelectWeapon()).thenReturn(true);
        when(config.isAutoSelectTool()).thenReturn(true);
        when(config.isAutoSelectFood()).thenReturn(true);
        when(config.isAutoEquipArmor()).thenReturn(true);
        when(config.isAutoEquipOffhandShield()).thenReturn(true);
        when(config.getArmorCheckIntervalTicks()).thenReturn(40);
        when(config.getMinSlotSwitchCooldownTicks()).thenReturn(0);
        when(config.isStayInsideLoadedChunks()).thenReturn(true);
        when(config.isAvoidBotworldGravity()).thenReturn(true);
        when(config.getActiveWorlds()).thenReturn(List.of());

        adapter = mock(BotActionExecutor.BotWorldAdapter.class);
        world = mock(World.class);
        when(world.getName()).thenReturn("world");

        bot = mock(Player.class);
        UUID botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("StrategyBot");

        slots = new ItemStack[36];
        offhand = null;
        heldSlot = 0;

        PlayerInventory inv = mock(PlayerInventory.class);
        when(inv.getHeldItemSlot()).thenAnswer(i -> heldSlot);
        doAnswer(i -> { heldSlot = i.getArgument(0); return null; }).when(inv).setHeldItemSlot(anyInt());
        when(inv.getItem(anyInt())).thenAnswer(i -> {
            int idx = i.getArgument(0);
            return (idx >= 0 && idx < slots.length) ? slots[idx] : null;
        });
        doAnswer(i -> {
            int idx = i.getArgument(0);
            if (idx >= 0 && idx < slots.length) slots[idx] = i.getArgument(1);
            return null;
        }).when(inv).setItem(anyInt(), any());
        when(inv.getItemInMainHand()).thenAnswer(i -> slots[heldSlot]);
        when(inv.getItemInOffHand()).thenAnswer(i -> offhand);
        doAnswer(i -> { offhand = i.getArgument(0); return null; }).when(inv).setItemInOffHand(any());
        when(bot.getInventory()).thenReturn(inv);

        botLoc = new Location(world, 8.0, 64.0, 8.0, 0.0f, 0.0f);
        when(adapter.isBotAliveAndOnline(bot)).thenReturn(true);
        when(adapter.getWorldName(bot)).thenReturn("world");
        when(adapter.getLocation(bot)).thenAnswer(i -> botLoc.clone());
        when(adapter.getVelocity(bot)).thenReturn(new Vector());
        when(adapter.getHealthRatio(bot)).thenReturn(1.0);
        when(adapter.getFoodLevel(bot)).thenReturn(12);
        when(adapter.isChunkLoaded(eq(world), anyInt(), anyInt())).thenReturn(true);
        when(adapter.hasSolidGroundBelow(any(Location.class))).thenReturn(true);
        when(adapter.isSolidBlock(any(World.class), anyInt(), eq(63), anyInt())).thenReturn(true);
        when(adapter.isPassableBlock(any(World.class), anyInt(), anyInt(), anyInt())).thenReturn(true);

        doAnswer(i -> {
            botLoc = ((Location) i.getArgument(1)).clone();
            return null;
        }).when(adapter).teleportAndRotate(eq(bot), any(Location.class));

        BotMotionHumanizer humanizer = new BotMotionHumanizer(config, null, null, new Random(1L));
        executor = new BotActionExecutor(config, humanizer, null, adapter, new Random(1L));
    }

    @Test
    @DisplayName("BotActionRegistry registers a dedicated action strategy for all 12 StrategicStates")
    void testRegistryCoversAllStrategicStates() {
        BotActionRegistry registry = executor.getActionRegistry();
        assertEquals(StrategicState.values().length, registry.getRegisteredActions().size());
        for (StrategicState state : StrategicState.values()) {
            BotAction action = registry.get(state);
            assertNotNull(action);
            assertEquals(state, action.state());
        }
        assertEquals(StrategicState.IDLE, registry.get(null).state());
    }

    @Test
    @DisplayName("EatAction cancels cleanly without spamming when inventory lacks safe food, and selects safe food when present")
    void testEatActionCancelsWhenNoSafeFoodAndSelectsBestWhenPresent() {
        // Only rotten flesh -> EatAction cancels cleanly on start without animation or consumption
        slots[0] = new ItemStack(Material.ROTTEN_FLESH, 3);
        executor.eat(bot);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
        executor.tickBot(bot);
        verify(adapter, never()).playEatAnimationTick(bot);
        verify(adapter, never()).tryConsumeHeldFood(bot);

        // Add golden carrot in slot 5 -> EatAction selects slot 5 and eats over 32 ticks
        slots[5] = new ItemStack(Material.GOLDEN_CARROT, 2);
        executor.eat(bot);
        assertEquals(StrategicState.EAT, executor.getCurrentStrategicState(bot.getUniqueId()));
        assertEquals(5, heldSlot);
        for (int i = 0; i < 32; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, times(1)).tryConsumeHeldFood(bot);
        assertTrue(executor.isActionCompleted(bot.getUniqueId()));
    }

    @Test
    @DisplayName("MineAction and AttackAction select matching tools and weapons via BotEquipmentManager")
    void testMineAndAttackSelectBestEquipment() {
        slots[0] = new ItemStack(Material.APPLE, 1);
        slots[1] = new ItemStack(Material.DIAMOND_PICKAXE, 1);
        slots[2] = new ItemStack(Material.IRON_SWORD, 1);
        slots[12] = new ItemStack(Material.DIAMOND_SWORD, 1);

        Block stone = mock(Block.class);
        when(stone.getType()).thenReturn(Material.STONE);
        when(stone.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 9.0));

        executor.mine(bot, stone);
        assertEquals(1, heldSlot, "MineAction should select DIAMOND_PICKAXE in slot 1 for STONE");

        Entity zombie = mock(Entity.class);
        when(zombie.isValid()).thenReturn(true);
        when(zombie.isDead()).thenReturn(false);
        when(zombie.getLocation()).thenReturn(new Location(world, 8.0, 64.0, 10.0));

        executor.attack(bot, zombie);
        assertEquals(Material.DIAMOND_SWORD, slots[heldSlot].getType(),
                "AttackAction should swap and equip best DIAMOND_SWORD from backpack");
        executor.tickBot(bot);
        verify(adapter, times(1)).attackEntity(bot, zombie, true);
    }

    @Test
    @DisplayName("ChatAction enforces chat delegate hook and global/per-bot cooldowns")
    void testChatActionDelegationAndCooldowns() {
        List<String> delegated = new ArrayList<>();
        executor.setBehaviorChatHandler((player, msg) -> delegated.add(player.getName() + ":" + msg));

        // 1. Delegated when delegateToChatEngine=true
        when(config.getMinGlobalChatGapSeconds()).thenReturn(60);
        when(config.getPerBotChatCooldownSeconds()).thenReturn(90);

        executor.chat(bot, "hi everyone");
        executor.tickBot(bot);
        assertEquals(List.of("StrategyBot:hi everyone"), delegated);
        verify(adapter, never()).sendChat(any(), any());

        // 2. Immediate second chat from same bot (or another bot within global gap) is throttled
        executor.chat(bot, "spam message");
        executor.tickBot(bot);
        assertEquals(1, delegated.size());

        Player bot2 = mock(Player.class);
        when(bot2.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot2.getName()).thenReturn("OtherBot");
        when(adapter.isBotAliveAndOnline(bot2)).thenReturn(true);
        when(adapter.getWorldName(bot2)).thenReturn("world");
        when(adapter.getLocation(bot2)).thenReturn(botLoc.clone());
        executor.chat(bot2, "blocked by global gap");
        executor.tickBot(bot2);
        assertEquals(1, delegated.size());

        // 3. With cooldown=0 and delegateToChatEngine=false, falls back to worldAdapter.sendChat
        when(config.getMinGlobalChatGapSeconds()).thenReturn(0);
        when(config.getPerBotChatCooldownSeconds()).thenReturn(0);
        when(config.isDelegateToChatEngine()).thenReturn(false);
        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(), StrategicState.CHAT,
                null, null, null, null, "fallback chat", 5, 0.5, "test"));
        executor.tickBot(bot);
        verify(adapter, times(1)).sendChat(bot, "fallback chat");
    }

    @Test
    @DisplayName("GatherAction shears target sheep and avoids 1-tick exit by scanning logs via findNearestBlock")
    void testGatherActionSheepShearingAndBlockHarvest() {
        // 1. Target SHEEP with SHEARS in inventory -> approaches/shears sheep and collects wool drops
        slots[3] = new ItemStack(Material.SHEARS, 1);
        Sheep sheep = mock(Sheep.class);
        when(sheep.getUniqueId()).thenReturn(UUID.randomUUID());
        when(sheep.isValid()).thenReturn(true);
        when(sheep.isDead()).thenReturn(false);
        when(sheep.isSheared()).thenReturn(false);
        when(sheep.isAdult()).thenReturn(true);
        when(sheep.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 8.0));
        when(adapter.findEntity(eq(bot), eq("@sheep"), anyDouble())).thenReturn(sheep);
        when(adapter.shearEntity(bot, sheep)).thenReturn(true);

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(), StrategicState.GATHER,
                null, null, null, "@sheep", null, 30, 0.9, "shear"));
        executor.tickBot(bot);

        verify(adapter).shearEntity(bot, sheep);
        verify(adapter).collectNearbyDrops(bot, 4.0);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // 2. GATHER with no coords/entity -> scans OAK_LOG via findNearestBlock (does NOT exit in 1 tick at botLoc)
        slots[3] = null;
        slots[1] = new ItemStack(Material.IRON_AXE, 1);
        Block oakLog = mock(Block.class);
        when(oakLog.getType()).thenReturn(Material.OAK_LOG);
        when(oakLog.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 8.0));
        when(adapter.findNearestBlock(eq(bot), anyInt(), anyInt(), any())).thenReturn(oakLog);

        executor.applyStrategicDecision(bot, new BatchDecisionResponse.BotCommand(
                bot.getUniqueId().toString(), StrategicState.GATHER,
                null, null, null, null, null, 0, 0.9, "chop"));
        assertEquals(StrategicState.GATHER, executor.getCurrentStrategicState(bot.getUniqueId()));

        executor.tickBot(bot);
        assertEquals(StrategicState.GATHER, executor.getCurrentStrategicState(bot.getUniqueId()),
                "GatherAction must not exit in 1 tick when harvesting a nearby log");

        for (int i = 0; i < GatherAction.DEFAULT_GATHER_MINE_TICKS; i++) {
            executor.tickBot(bot);
        }
        verify(adapter).breakBlock(bot, oakLog);
        verify(adapter, atLeast(2)).collectNearbyDrops(bot, 4.0);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
    }

    @Test
    @DisplayName("MineAction auto-scans nearby logs/stone/ores when target block is AIR or BEDROCK")
    void testMineActionAutoScansWhenTargetUnmineable() {
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        Block bedrock = mock(Block.class);
        when(bedrock.getType()).thenReturn(Material.BEDROCK);
        when(bedrock.getLocation()).thenReturn(new Location(world, 8.0, 64.0, 8.0));
        when(world.getBlockAt(any(Location.class))).thenReturn(bedrock);

        Block ironOre = mock(Block.class);
        when(ironOre.getType()).thenReturn(Material.IRON_ORE);
        when(ironOre.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 8.0));
        when(adapter.findNearestBlock(eq(bot), eq(10), eq(4), any())).thenReturn(ironOre);
        slots[0] = new ItemStack(Material.IRON_PICKAXE, 1);

        executor.mine(bot, bedrock);
        for (int i = 0; i < MineAction.DEFAULT_MINE_TICKS; i++) {
            executor.tickBot(bot);
        }
        verify(adapter, never()).breakBlock(bot, bedrock);
        verify(adapter).breakBlock(bot, ironOre);
        verify(adapter).collectNearbyDrops(bot, 4.0);
    }

    @Test
    @DisplayName("AttackAction stops immediately on Creative target, collects drops on kill, and handles cross-world /tphere safely")
    void testAttackActionCreativeAndCrossWorldGuards() {
        Player creativeTarget = mock(Player.class);
        when(creativeTarget.getUniqueId()).thenReturn(UUID.randomUUID());
        when(creativeTarget.isValid()).thenReturn(true);
        when(creativeTarget.isDead()).thenReturn(false);
        when(creativeTarget.getGameMode()).thenReturn(GameMode.CREATIVE);
        when(creativeTarget.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 8.0));

        executor.attack(bot, creativeTarget);
        executor.tickBot(bot);
        verify(adapter, never()).attackEntity(eq(bot), eq(creativeTarget), anyBoolean());
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // Cross-world /tphere safety on AttackAction, FollowAction, MoveToAction
        World nether = mock(World.class);
        when(nether.getName()).thenReturn("world_nether");
        Entity mob = mock(Entity.class);
        when(mob.isValid()).thenReturn(true);
        when(mob.isDead()).thenReturn(false);
        when(mob.getLocation()).thenReturn(new Location(world, 9.0, 64.0, 8.0));

        executor.attack(bot, mob);
        botLoc = new Location(nether, 0.0, 64.0, 0.0);
        assertDoesNotThrow(() -> executor.tickBot(bot));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        executor.moveTo(bot, new Location(world, 20.0, 64.0, 20.0));
        assertDoesNotThrow(() -> executor.tickBot(bot));
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));

        // Target dies after hit -> collects nearby drops
        botLoc = new Location(world, 8.0, 64.0, 8.0);
        executor.attack(bot, mob);
        doAnswer(inv -> {
            when(mob.isValid()).thenReturn(false);
            when(mob.isDead()).thenReturn(true);
            return null;
        }).when(adapter).attackEntity(eq(bot), eq(mob), anyBoolean());
        executor.tickBot(bot);
        verify(adapter).collectNearbyDrops(bot, 4.0);
        assertEquals(StrategicState.IDLE, executor.getCurrentStrategicState(bot.getUniqueId()));
    }
}
