package org.phantam.fozminespoofcore.ai.perception;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.model.ContextVector;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotPerceptionServiceTest {

    @Test
    @DisplayName("Classifies entities into PLAYER, HOSTILE, LIVING, NONE and held items accurately")
    void testEntityAndHeldItemClassification() {
        Player player = mock(Player.class);
        Zombie zombie = mock(Zombie.class);
        Cow cow = mock(Cow.class);

        assertEquals(BotPerceptionService.EntityCategory.PLAYER, BotPerceptionService.classifyEntity(player));
        assertEquals(BotPerceptionService.EntityCategory.HOSTILE, BotPerceptionService.classifyEntity(zombie));
        assertEquals(BotPerceptionService.EntityCategory.LIVING, BotPerceptionService.classifyEntity(cow));
        assertEquals(BotPerceptionService.EntityCategory.NONE, BotPerceptionService.classifyEntity(null));

        assertEquals(1.0, BotPerceptionService.classifyEntityType(player), 1e-6);
        assertEquals(0.5, BotPerceptionService.classifyEntityType(zombie), 1e-6);
        assertEquals(0.5, BotPerceptionService.classifyEntityType(cow), 1e-6);
        assertEquals(0.0, BotPerceptionService.classifyEntityType(null), 1e-6);

        assertEquals(ContextVector.HeldItemCategory.WEAPON, BotPerceptionService.classifyHeldItem(Material.DIAMOND_SWORD));
        assertEquals(ContextVector.HeldItemCategory.TOOL, BotPerceptionService.classifyHeldItem(Material.IRON_PICKAXE));
        assertEquals(ContextVector.HeldItemCategory.FOOD, BotPerceptionService.classifyHeldItem(Material.COOKED_BEEF));
        assertEquals(ContextVector.HeldItemCategory.EMPTY, BotPerceptionService.classifyHeldItem(Material.AIR));
        assertEquals(ContextVector.HeldItemCategory.EMPTY, BotPerceptionService.classifyHeldItem(null));
    }

    @Test
    @DisplayName("isFrontBlocked and resolveBiomeName NEVER touch blocks/biomes in unloaded chunks")
    void testLoadedChunkOnlySafety() {
        World world = mock(World.class);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);

        Location loc = mock(Location.class);
        when(loc.getWorld()).thenReturn(world);
        when(loc.getDirection()).thenReturn(new Vector(1.0, 0.0, 0.0));
        when(loc.clone()).thenReturn(loc);
        when(loc.add(anyDouble(), anyDouble(), anyDouble())).thenReturn(loc);
        when(loc.getBlockX()).thenReturn(64);
        when(loc.getBlockZ()).thenReturn(64);

        assertFalse(BotPerceptionService.isFrontBlocked(loc));
        assertEquals("PLAINS", BotPerceptionService.resolveBiomeName(world, loc));
        verify(world, never()).getBlockAt(any(Location.class));
        verify(world, never()).getBiome(any(Location.class));

        // When chunk IS loaded, solid front block and biome are read
        when(world.isChunkLoaded(4, 4)).thenReturn(true);
        Block solidBlock = mock(Block.class);
        when(solidBlock.getType()).thenReturn(Material.STONE);
        when(world.getBlockAt(any(Location.class))).thenReturn(solidBlock);
        when(world.getBiome(loc)).thenReturn(Biome.FOREST);

        assertTrue(BotPerceptionService.isFrontBlocked(loc));
        assertEquals("FOREST", BotPerceptionService.resolveBiomeName(world, loc));
    }

    @Test
    @DisplayName("scanNearestEntity ignores spectators/dead mobs and describeEnvironment summarizes live state")
    void testScanNearestEntityAndDescribeEnvironment() {
        World world = mock(World.class);
        when(world.getName()).thenReturn("survival");
        when(world.getTime()).thenReturn(14_000L); // Night
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);

        Location botLoc = new Location(world, 10, 64, 10);
        Location specLoc = new Location(world, 11, 64, 10);
        Location zombieLoc = new Location(world, 14, 64, 10);

        Player bot = mock(Player.class);
        when(bot.getLocation()).thenReturn(botLoc);
        when(bot.getWorld()).thenReturn(world);
        when(bot.getHealth()).thenReturn(16.0);
        when(bot.getFoodLevel()).thenReturn(14);

        PlayerInventory inv = mock(PlayerInventory.class);
        ItemStack sword = mock(ItemStack.class);
        when(sword.getType()).thenReturn(Material.IRON_SWORD);
        when(inv.getItemInMainHand()).thenReturn(sword);
        when(bot.getInventory()).thenReturn(inv);

        EntityEquipment eq = mock(EntityEquipment.class);
        ItemStack shield = mock(ItemStack.class);
        when(shield.getType()).thenReturn(Material.SHIELD);
        ItemStack helmet = mock(ItemStack.class);
        when(helmet.getType()).thenReturn(Material.IRON_HELMET);
        when(eq.getItemInOffHand()).thenReturn(shield);
        when(eq.getArmorContents()).thenReturn(new ItemStack[]{helmet, null, null, null});
        when(bot.getEquipment()).thenReturn(eq);

        Player spectator = mock(Player.class);
        when(spectator.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(spectator.getLocation()).thenReturn(specLoc);

        Zombie zombie = mock(Zombie.class);
        when(zombie.isDead()).thenReturn(false);
        when(zombie.getLocation()).thenReturn(zombieLoc);
        when(zombie.getName()).thenReturn("Zombie");

        when(bot.getNearbyEntities(anyDouble(), anyDouble(), anyDouble())).thenReturn(List.of(spectator, zombie));

        BotPerceptionService.NearestEntityInfo nearest = BotPerceptionService.scanNearestEntity(bot, 16.0, 8.0);
        assertEquals(BotPerceptionService.EntityCategory.HOSTILE, nearest.category());
        assertEquals("Zombie", nearest.entityName());
        assertEquals(4.0, nearest.distanceBlocks(), 1e-6);

        String equipmentSummary = BotPerceptionService.summarizeEquipment(bot);
        assertTrue(equipmentSummary.contains("hand=IRON_SWORD"));
        assertTrue(equipmentSummary.contains("offhand=SHIELD"));
        assertTrue(equipmentSummary.contains("armor=IRON_HELMET"));

        String env = BotPerceptionService.describeEnvironment(bot);
        assertTrue(env.contains("World: survival"));
        assertTrue(env.contains("Time: Night"));
        assertTrue(env.contains("HP: 16/20"));
        assertTrue(env.contains("Food: 14/20"));
        assertTrue(env.contains("Holding: IRON_SWORD"));
        assertTrue(env.contains("Zombie (4.0m, HOSTILE)"));
    }
}
