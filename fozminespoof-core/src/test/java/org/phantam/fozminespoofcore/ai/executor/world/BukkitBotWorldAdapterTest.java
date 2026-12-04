package org.phantam.fozminespoofcore.ai.executor.world;

import org.bukkit.DyeColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BukkitBotWorldAdapterTest {

    private BukkitBotWorldAdapter adapter;
    private World world;
    private World otherWorld;
    private Player bot;
    private Location botLoc;
    private ItemStack[] slots;
    private ItemStack offhand;
    private int heldSlot;
    private PlayerInventory inv;

    @BeforeEach
    void setUp() {
        adapter = new BukkitBotWorldAdapter();
        world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);

        otherWorld = mock(World.class);
        when(otherWorld.getName()).thenReturn("world_nether");

        bot = mock(Player.class);
        when(bot.getUniqueId()).thenReturn(UUID.randomUUID());
        when(bot.getName()).thenReturn("AdapterBot");
        when(bot.getWorld()).thenReturn(world);
        botLoc = new Location(world, 0.5, 64.0, 0.5);
        when(bot.getLocation()).thenAnswer(i -> botLoc.clone());

        slots = new ItemStack[36];
        offhand = null;
        heldSlot = 0;

        inv = mock(PlayerInventory.class);
        when(inv.getSize()).thenReturn(36);
        when(inv.getHeldItemSlot()).thenAnswer(i -> heldSlot);
        doAnswer(i -> {
            heldSlot = i.getArgument(0);
            return null;
        }).when(inv).setHeldItemSlot(anyInt());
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
        when(inv.getItemInMainHand()).thenAnswer(i -> slots[heldSlot]);
        doAnswer(i -> {
            slots[heldSlot] = i.getArgument(0);
            return null;
        }).when(inv).setItemInMainHand(any());
        when(inv.getItemInOffHand()).thenAnswer(i -> offhand);
        doAnswer(i -> {
            offhand = i.getArgument(0);
            return null;
        }).when(inv).setItemInOffHand(any());

        when(bot.getInventory()).thenReturn(inv);
    }

    @Test
    @DisplayName("tryConsumeHeldFood does nothing when not holding safe food, and heals +2.0 HP when eating real food")
    void testTryConsumeHeldFoodFixAndHeal() {
        AttributeInstance maxHpAttr = mock(AttributeInstance.class);
        when(maxHpAttr.getValue()).thenReturn(20.0);
        when(bot.getAttribute(Attribute.GENERIC_MAX_HEALTH)).thenReturn(maxHpAttr);
        when(bot.getFoodLevel()).thenReturn(10);
        when(bot.getSaturation()).thenReturn(2.0f);
        when(bot.getHealth()).thenReturn(4.0);

        // 1. Holding STONE (inedible) -> returns false and touches nothing
        slots[0] = new ItemStack(Material.STONE, 5);
        assertFalse(adapter.tryConsumeHeldFood(bot));
        verify(bot, never()).setFoodLevel(anyInt());
        verify(bot, never()).setSaturation(anyFloat());
        verify(bot, never()).setHealth(anyDouble());
        verify(world, never()).playSound(any(Location.class), eq(Sound.ENTITY_PLAYER_BURP), anyFloat(), anyFloat());

        // 2. Holding COOKED_BEEF -> decrements 1, adds food/saturation, heals +2.0 HP, plays burp
        ItemStack beef = new ItemStack(Material.COOKED_BEEF, 2);
        slots[0] = beef;
        assertTrue(adapter.tryConsumeHeldFood(bot));
        assertEquals(1, beef.getAmount());
        verify(bot).setFoodLevel(16);
        verify(bot).setSaturation(6.0f);
        verify(bot).setHealth(6.0);
        verify(world).playSound(any(Location.class), eq(Sound.ENTITY_PLAYER_BURP), anyFloat(), anyFloat());

        // 3. Health near max clamps to maxHealth (19.0 + 2.0 -> 20.0)
        when(bot.getHealth()).thenReturn(19.0);
        assertTrue(adapter.tryConsumeHeldFood(bot));
        verify(bot).setHealth(20.0);
        assertNull(slots[0], "Consuming final food item should clear the hand slot");
    }

    @Test
    @DisplayName("shearEntity requires SHEARS, drops 1..3 matching wool, damages/breaks shears, and gives zero free wool")
    void testShearEntityDurabilityAndZeroFreeWool() {
        Sheep blueSheep = mock(Sheep.class);
        when(blueSheep.getUniqueId()).thenReturn(UUID.randomUUID());
        when(blueSheep.isValid()).thenReturn(true);
        when(blueSheep.isDead()).thenReturn(false);
        when(blueSheep.isSheared()).thenReturn(false);
        when(blueSheep.isAdult()).thenReturn(true);
        when(blueSheep.getColor()).thenReturn(DyeColor.BLUE);
        Location sheepLoc = new Location(world, 2.0, 64.0, 0.0);
        when(blueSheep.getLocation()).thenReturn(sheepLoc);
        when(blueSheep.getWorld()).thenReturn(world);

        // No shears in inventory -> false, zero drops
        assertFalse(adapter.shearEntity(bot, blueSheep));
        verify(blueSheep, never()).setSheared(true);
        verify(world, never()).dropItemNaturally(any(), any());

        // Non-sheep -> false
        Cow cow = mock(Cow.class);
        when(cow.isValid()).thenReturn(true);
        assertFalse(adapter.shearEntity(bot, cow));

        // Add shears with Damageable meta in backpack slot 12 (damage 0 -> 1)
        ItemStack shears = mock(ItemStack.class);
        when(shears.getType()).thenReturn(Material.SHEARS);
        when(shears.getAmount()).thenReturn(1);
        Damageable meta = mock(Damageable.class);
        when(meta.getDamage()).thenReturn(0);
        when(shears.getItemMeta()).thenReturn(meta);
        slots[12] = shears;

        assertTrue(adapter.shearEntity(bot, blueSheep));
        assertSame(shears, slots[0], "Shears should be selected into held hotbar slot");
        verify(blueSheep).setSheared(true);
        verify(meta).setDamage(1);
        verify(shears).setItemMeta(meta);
        verify(bot).swingMainHand();
        verify(world).playSound(sheepLoc, Sound.ENTITY_SHEEP_SHEAR, 1.0f, 1.0f);
        verify(world).dropItemNaturally(eq(sheepLoc), argThat(drop ->
                drop.getType() == Material.BLUE_WOOL && drop.getAmount() >= 1 && drop.getAmount() <= 3));

        // Last durability point -> breaks and removes shears
        Sheep whiteSheep = mock(Sheep.class);
        when(whiteSheep.isValid()).thenReturn(true);
        when(whiteSheep.isDead()).thenReturn(false);
        when(whiteSheep.isSheared()).thenReturn(false);
        when(whiteSheep.isAdult()).thenReturn(true);
        when(whiteSheep.getColor()).thenReturn(null);
        when(whiteSheep.getLocation()).thenReturn(sheepLoc);
        when(whiteSheep.getWorld()).thenReturn(world);
        when(meta.getDamage()).thenReturn(Material.SHEARS.getMaxDurability() - 1);

        assertTrue(adapter.shearEntity(bot, whiteSheep));
        assertNull(slots[0], "Broken shears must be removed from inventory");
        verify(world).dropItemNaturally(eq(sheepLoc), argThat(drop ->
                drop.getType() == Material.WHITE_WOOL && drop.getAmount() >= 1 && drop.getAmount() <= 3));
    }

    @Test
    @DisplayName("findNearestBlock scans only loaded chunks outward and returns nearest matching block")
    void testFindNearestBlockRespectsLoadedChunks() {
        // Only chunk (0, 0) is loaded; chunk (1, 0) is unloaded
        when(world.isChunkLoaded(anyInt(), anyInt())).thenAnswer(inv -> {
            int cx = inv.getArgument(0);
            int cz = inv.getArgument(1);
            return cx == 0 && cz == 0;
        });

        Block airBlock = mock(Block.class);
        when(airBlock.getType()).thenReturn(Material.AIR);

        Block nearLog = mock(Block.class);
        when(nearLog.getType()).thenReturn(Material.OAK_LOG);
        when(nearLog.getLocation()).thenReturn(new Location(world, 3, 64, 0));

        Block unloadedLog = mock(Block.class);
        when(unloadedLog.getType()).thenReturn(Material.OAK_LOG);

        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(inv -> {
            int x = inv.getArgument(0);
            int y = inv.getArgument(1);
            int z = inv.getArgument(2);
            if (x == 3 && y == 64 && z == 0) return nearLog;
            if (x == 17 && y == 64 && z == 0) return unloadedLog;
            return airBlock;
        });

        Block found = adapter.findNearestBlock(bot, 20, 2, mat -> mat == Material.OAK_LOG);
        assertSame(nearLog, found);
        // Never touched unloaded chunk (1, 0) e.g. x=17
        verify(world, never()).getBlockAt(eq(17), anyInt(), anyInt());
    }

    @Test
    @DisplayName("findEntity guards cross-world, dead entities, Creative/Spectator players, and supports category selectors")
    void testFindEntitySelectorsAndCrossWorldSafety() {
        Player creativePlayer = mock(Player.class);
        when(creativePlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(creativePlayer.getName()).thenReturn("Admin");
        when(creativePlayer.getType()).thenReturn(EntityType.PLAYER);
        when(creativePlayer.isOnline()).thenReturn(true);
        when(creativePlayer.isValid()).thenReturn(true);
        when(creativePlayer.isDead()).thenReturn(false);
        when(creativePlayer.getGameMode()).thenReturn(GameMode.CREATIVE);
        when(creativePlayer.getLocation()).thenReturn(new Location(world, 1.0, 64.0, 0.0));

        Player spectatorPlayer = mock(Player.class);
        when(spectatorPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(spectatorPlayer.getName()).thenReturn("Spec");
        when(spectatorPlayer.getType()).thenReturn(EntityType.PLAYER);
        when(spectatorPlayer.isOnline()).thenReturn(true);
        when(spectatorPlayer.isValid()).thenReturn(true);
        when(spectatorPlayer.isDead()).thenReturn(false);
        when(spectatorPlayer.getGameMode()).thenReturn(GameMode.SPECTATOR);
        when(spectatorPlayer.getLocation()).thenReturn(new Location(world, 2.0, 64.0, 0.0));

        Player survivalPlayer = mock(Player.class);
        when(survivalPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(survivalPlayer.getName()).thenReturn("Mortal");
        when(survivalPlayer.getType()).thenReturn(EntityType.PLAYER);
        when(survivalPlayer.isOnline()).thenReturn(true);
        when(survivalPlayer.isValid()).thenReturn(true);
        when(survivalPlayer.isDead()).thenReturn(false);
        when(survivalPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(survivalPlayer.isInvulnerable()).thenReturn(false);
        when(survivalPlayer.getLocation()).thenReturn(new Location(world, 6.0, 64.0, 0.0));

        Player crossWorldPlayer = mock(Player.class);
        when(crossWorldPlayer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(crossWorldPlayer.getName()).thenReturn("NetherGuy");
        when(crossWorldPlayer.isOnline()).thenReturn(true);
        when(crossWorldPlayer.isValid()).thenReturn(true);
        when(crossWorldPlayer.isDead()).thenReturn(false);
        when(crossWorldPlayer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(crossWorldPlayer.getLocation()).thenReturn(new Location(otherWorld, 1.0, 64.0, 0.0));

        Sheep shearedSheep = mock(Sheep.class);
        when(shearedSheep.getUniqueId()).thenReturn(UUID.randomUUID());
        when(shearedSheep.isValid()).thenReturn(true);
        when(shearedSheep.isDead()).thenReturn(false);
        when(shearedSheep.isSheared()).thenReturn(true);
        when(shearedSheep.isAdult()).thenReturn(true);
        when(shearedSheep.getLocation()).thenReturn(new Location(world, 1.0, 64.0, 0.0));

        Sheep unshearedSheep = mock(Sheep.class);
        when(unshearedSheep.getUniqueId()).thenReturn(UUID.randomUUID());
        when(unshearedSheep.isValid()).thenReturn(true);
        when(unshearedSheep.isDead()).thenReturn(false);
        when(unshearedSheep.isSheared()).thenReturn(false);
        when(unshearedSheep.isAdult()).thenReturn(true);
        when(unshearedSheep.getLocation()).thenReturn(new Location(world, 8.0, 64.0, 0.0));

        Chicken chicken = mock(Chicken.class);
        when(chicken.getUniqueId()).thenReturn(UUID.randomUUID());
        when(chicken.isValid()).thenReturn(true);
        when(chicken.isDead()).thenReturn(false);
        when(chicken.getLocation()).thenReturn(new Location(world, 3.0, 64.0, 0.0));

        Slime slime = mock(Slime.class);
        when(slime.getUniqueId()).thenReturn(UUID.randomUUID());
        when(slime.isValid()).thenReturn(true);
        when(slime.isDead()).thenReturn(false);
        when(slime.getLocation()).thenReturn(new Location(world, 4.0, 64.0, 0.0));

        Zombie deadZombie = mock(Zombie.class);
        when(deadZombie.getUniqueId()).thenReturn(UUID.randomUUID());
        when(deadZombie.isValid()).thenReturn(false);
        when(deadZombie.isDead()).thenReturn(true);
        when(deadZombie.getLocation()).thenReturn(new Location(world, 1.5, 64.0, 0.0));

        when(bot.getNearbyEntities(20.0, 20.0, 20.0)).thenReturn(List.of(
                creativePlayer, spectatorPlayer, crossWorldPlayer, survivalPlayer,
                shearedSheep, unshearedSheep, chicken, slime, deadZombie));

        assertSame(survivalPlayer, adapter.findEntity(bot, "@mortal_player", 20.0));
        assertSame(survivalPlayer, adapter.findEntity(bot, "@player", 20.0));
        assertSame(unshearedSheep, adapter.findEntity(bot, "@sheep", 20.0),
                "Should prefer unsheared adult sheep even if sheared sheep is closer");
        assertSame(unshearedSheep, adapter.findEntity(bot, "SHEEP", 20.0));
        assertSame(slime, adapter.findEntity(bot, "@hostile", 20.0));
        assertSame(shearedSheep, adapter.findEntity(bot, "@animal", 20.0));
        assertNull(adapter.findEntity(bot, "NetherGuy", 20.0),
                "Cross-world entity must be excluded without throwing IllegalArgumentException");
        assertNull(adapter.findEntity(bot, "ZOMBIE", 20.0),
                "Dead/invalid entity must be excluded");
    }
}
