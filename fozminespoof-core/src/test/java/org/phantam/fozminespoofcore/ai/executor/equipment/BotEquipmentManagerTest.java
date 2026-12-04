package org.phantam.fozminespoofcore.ai.executor.equipment;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BotEquipmentManagerTest {

    private AiBehaviorConfig config;
    private BotEquipmentManager manager;
    private Player bot;
    private UUID botId;
    private InMemoryInventory inv;

    private static final class InMemoryInventory {
        final ItemStack[] slots = new ItemStack[36];
        final ItemStack[] armor = new ItemStack[4]; // 0=boots,1=leggings,2=chest,3=helmet
        ItemStack offhand;
        int heldSlot = 0;

        PlayerInventory asMock() {
            PlayerInventory mockInv = mock(PlayerInventory.class);
            when(mockInv.getHeldItemSlot()).thenAnswer(i -> heldSlot);
            doAnswer(i -> {
                heldSlot = i.getArgument(0);
                return null;
            }).when(mockInv).setHeldItemSlot(anyInt());

            when(mockInv.getItem(anyInt())).thenAnswer(i -> {
                int idx = i.getArgument(0);
                return (idx >= 0 && idx < slots.length) ? slots[idx] : null;
            });
            doAnswer(i -> {
                int idx = i.getArgument(0);
                ItemStack item = i.getArgument(1);
                if (idx >= 0 && idx < slots.length) {
                    slots[idx] = item;
                }
                return null;
            }).when(mockInv).setItem(anyInt(), any());

            when(mockInv.getItemInMainHand()).thenAnswer(i -> slots[heldSlot]);
            when(mockInv.getItemInOffHand()).thenAnswer(i -> offhand);
            doAnswer(i -> {
                offhand = i.getArgument(0);
                return null;
            }).when(mockInv).setItemInOffHand(any());

            when(mockInv.getHelmet()).thenAnswer(i -> armor[3]);
            when(mockInv.getChestplate()).thenAnswer(i -> armor[2]);
            when(mockInv.getLeggings()).thenAnswer(i -> armor[1]);
            when(mockInv.getBoots()).thenAnswer(i -> armor[0]);
            doAnswer(i -> { armor[3] = i.getArgument(0); return null; }).when(mockInv).setHelmet(any());
            doAnswer(i -> { armor[2] = i.getArgument(0); return null; }).when(mockInv).setChestplate(any());
            doAnswer(i -> { armor[1] = i.getArgument(0); return null; }).when(mockInv).setLeggings(any());
            doAnswer(i -> { armor[0] = i.getArgument(0); return null; }).when(mockInv).setBoots(any());
            return mockInv;
        }

        int totalNonNullItems() {
            int count = 0;
            for (ItemStack s : slots) if (s != null && !s.getType().isAir()) count++;
            for (ItemStack s : armor) if (s != null && !s.getType().isAir()) count++;
            if (offhand != null && !offhand.getType().isAir()) count++;
            return count;
        }
    }

    @BeforeEach
    void setUp() {
        config = mock(AiBehaviorConfig.class);
        when(config.isAutoEquipArmor()).thenReturn(true);
        when(config.isAutoEquipOffhandShield()).thenReturn(true);
        when(config.isAutoSelectWeapon()).thenReturn(true);
        when(config.isAutoSelectTool()).thenReturn(true);
        when(config.isAutoSelectFood()).thenReturn(true);
        when(config.getArmorCheckIntervalTicks()).thenReturn(40);
        when(config.getMinSlotSwitchCooldownTicks()).thenReturn(10);

        manager = new BotEquipmentManager(config, Logger.getLogger("BotEquipmentManagerTest"));
        bot = mock(Player.class);
        botId = UUID.randomUUID();
        when(bot.getUniqueId()).thenReturn(botId);
        when(bot.getName()).thenReturn("EquipBot");
        inv = new InMemoryInventory();
        PlayerInventory mockInv = inv.asMock();
        when(bot.getInventory()).thenReturn(mockInv);
    }

    @Test
    @DisplayName("NEVER creates or spawns items on an empty inventory")
    void testZeroStarterKitNeverSpawnsItems() {
        assertFalse(manager.selectBestWeapon(bot));
        assertFalse(manager.selectBestToolForBlock(bot, Material.STONE));
        assertFalse(manager.selectBestSafeFood(bot));
        assertFalse(manager.equipBestArmorAndOffhand(bot));
        assertEquals(0, inv.totalNonNullItems(), "Empty inventory must remain completely empty");
        assertEquals("weapon=NONE, armor=0/4, offhand=NONE", manager.summarizeEquipped(botId));
    }

    @Test
    @DisplayName("selectBestWeapon swaps weapon from backpack to hotbar and enforces slot-switch cooldown")
    void testSelectBestWeaponAndCooldown() {
        inv.slots[0] = new ItemStack(Material.DIRT, 16);
        inv.slots[20] = new ItemStack(Material.DIAMOND_SWORD, 1);
        inv.slots[3] = new ItemStack(Material.WOODEN_SWORD, 1);

        // First call moves DIAMOND_SWORD from slot 20 into empty hotbar slot 1 and selects slot 1
        assertTrue(manager.selectBestWeapon(bot));
        assertEquals(Material.DIAMOND_SWORD, inv.slots[inv.heldSlot].getType());
        assertEquals(1, inv.heldSlot);
        assertNull(inv.slots[20]);

        // Put a NETHERITE_SWORD in slot 4; immediate switch is throttled by cooldown (10 ticks)
        inv.slots[4] = new ItemStack(Material.NETHERITE_SWORD, 1);
        assertFalse(manager.selectBestWeapon(bot));
        assertEquals(1, inv.heldSlot);

        // Advance 10 ticks -> cooldown expires and Netherite Sword is selected
        for (int i = 0; i < 10; i++) {
            manager.onTick(botId);
        }
        assertTrue(manager.selectBestWeapon(bot));
        assertEquals(4, inv.heldSlot);
        assertEquals(Material.NETHERITE_SWORD, inv.slots[inv.heldSlot].getType());

        // Disabled config prevents switching
        when(config.isAutoSelectWeapon()).thenReturn(false);
        assertFalse(manager.selectBestWeapon(bot));
    }

    @Test
    @DisplayName("selectBestToolForBlock matches block type and skips wrong tools")
    void testSelectBestToolForBlock() {
        inv.slots[0] = new ItemStack(Material.IRON_PICKAXE, 1);
        inv.slots[1] = new ItemStack(Material.DIAMOND_AXE, 1);
        inv.slots[2] = new ItemStack(Material.IRON_SHOVEL, 1);

        assertTrue(manager.selectBestToolForBlock(bot, Material.STONE));
        assertEquals(0, inv.heldSlot);

        for (int i = 0; i < 10; i++) manager.onTick(botId);
        assertTrue(manager.selectBestToolForBlock(bot, Material.OAK_LOG));
        assertEquals(1, inv.heldSlot);

        for (int i = 0; i < 10; i++) manager.onTick(botId);
        assertTrue(manager.selectBestToolForBlock(bot, Material.SAND));
        assertEquals(2, inv.heldSlot);

        // Wrong tools only -> returns false and does not swap
        inv.slots[0] = new ItemStack(Material.DIRT, 1);
        inv.slots[1] = new ItemStack(Material.DIAMOND_AXE, 1);
        inv.slots[2] = null;
        inv.heldSlot = 0;
        for (int i = 0; i < 10; i++) manager.onTick(botId);
        assertFalse(manager.selectBestToolForBlock(bot, Material.STONE));
        assertEquals(0, inv.heldSlot);
    }

    @Test
    @DisplayName("selectBestSafeFood prefers offhand if safe, skips unsafe foods, and swaps best safe food")
    void testSelectBestSafeFood() {
        // Only unsafe foods -> returns false cleanly
        inv.slots[0] = new ItemStack(Material.ROTTEN_FLESH, 4);
        inv.slots[1] = new ItemStack(Material.SPIDER_EYE, 2);
        assertFalse(manager.selectBestSafeFood(bot));
        assertFalse(manager.hasSafeFood(bot));

        // Add safe foods -> prefers COOKED_BEEF over APPLE
        inv.slots[2] = new ItemStack(Material.APPLE, 3);
        inv.slots[15] = new ItemStack(Material.COOKED_BEEF, 5);
        assertTrue(manager.hasSafeFood(bot));
        assertTrue(manager.selectBestSafeFood(bot));
        assertEquals(Material.COOKED_BEEF, inv.slots[inv.heldSlot].getType());

        // Safe food in offhand -> returns true immediately without switching main hand
        inv.heldSlot = 0;
        inv.offhand = new ItemStack(Material.BREAD, 2);
        assertTrue(manager.selectBestSafeFood(bot));
        assertEquals(0, inv.heldSlot);
    }

    @Test
    @DisplayName("equipBestArmorAndOffhand upgrades armor, prioritizes Totem > Shield, and throttles checks")
    void testEquipBestArmorAndOffhandAndSummary() {
        inv.armor[3] = new ItemStack(Material.LEATHER_HELMET, 1);
        inv.slots[10] = new ItemStack(Material.IRON_HELMET, 1);
        inv.slots[11] = new ItemStack(Material.DIAMOND_CHESTPLATE, 1);
        inv.slots[12] = new ItemStack(Material.IRON_LEGGINGS, 1);
        inv.slots[13] = new ItemStack(Material.SHIELD, 1);
        inv.slots[0] = new ItemStack(Material.IRON_SWORD, 1);

        assertTrue(manager.equipBestArmorAndOffhand(bot));
        assertEquals(Material.IRON_HELMET, inv.armor[3].getType());
        assertEquals(Material.LEATHER_HELMET, inv.slots[10].getType(), "Displaced weaker helmet moves to inventory");
        assertEquals(Material.DIAMOND_CHESTPLATE, inv.armor[2].getType());
        assertEquals(Material.IRON_LEGGINGS, inv.armor[1].getType());
        assertEquals(Material.SHIELD, inv.offhand.getType());
        assertEquals("weapon=IRON_SWORD, armor=3/4, offhand=SHIELD", manager.summarizeEquipped(botId));

        // Put Totem in inventory; throttled before 40 ticks
        inv.slots[14] = new ItemStack(Material.TOTEM_OF_UNDYING, 1);
        assertFalse(manager.equipBestArmorAndOffhand(bot));
        assertEquals(Material.SHIELD, inv.offhand.getType());

        // Advance 40 ticks -> equips Totem and moves Shield back to slot 14
        for (int i = 0; i < 40; i++) manager.onTick(botId);
        assertTrue(manager.equipBestArmorAndOffhand(bot));
        assertEquals(Material.TOTEM_OF_UNDYING, inv.offhand.getType());
        assertEquals(Material.SHIELD, inv.slots[14].getType());
        assertEquals("weapon=IRON_SWORD, armor=3/4, offhand=TOTEM_OF_UNDYING", manager.summarizeEquipped(bot));

        manager.removeBot(botId);
        assertEquals("weapon=NONE, armor=0/4, offhand=NONE", manager.summarizeEquipped(botId));
    }

    @Test
    @DisplayName("hasShears and selectShears detect and equip SHEARS from backpack without creating items")
    void testHasAndSelectShears() {
        assertFalse(manager.hasShears(bot));
        assertFalse(manager.selectShears(bot));
        assertEquals(0, inv.totalNonNullItems());

        inv.slots[18] = new ItemStack(Material.SHEARS, 1);
        assertTrue(manager.hasShears(bot));
        assertTrue(manager.selectShears(bot));
        assertEquals(Material.SHEARS, inv.slots[inv.heldSlot].getType());
        assertNull(inv.slots[18]);
    }
}
