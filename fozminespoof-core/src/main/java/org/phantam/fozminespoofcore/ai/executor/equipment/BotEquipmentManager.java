package org.phantam.fozminespoofcore.ai.executor.equipment;

import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.debug.AiDebugTracer;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;
import java.util.logging.Logger;

/**
 * Manages automatic weapon, tool, food, armor, and offhand equipment selection strictly from items
 * already present in each bot's {@link PlayerInventory}. Never spawns or grants items.
 */
public class BotEquipmentManager {

    private static final int HOTBAR_SLOTS = 9;
    private static final int STORAGE_SLOTS = 36;
    private static final int DEFAULT_ARMOR_CHECK_INTERVAL_TICKS = 40;
    private static final int DEFAULT_SLOT_SWITCH_COOLDOWN_TICKS = 10;
    private static final String EMPTY_SUMMARY = "weapon=NONE, armor=0/4, offhand=NONE";

    private final AiBehaviorConfig config;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, BotEquipState> states = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> summaries = new ConcurrentHashMap<>();

    public BotEquipmentManager(AiBehaviorConfig config, Logger logger) {
        this.config = config;
        this.logger = logger != null ? logger : Logger.getLogger(BotEquipmentManager.class.getName());
    }

    /**
     * Advances the per-bot equipment tick counter for cooldown and interval throttling.
     */
    public void onTick(UUID botId) {
        if (botId == null) {
            return;
        }
        BotEquipState state = stateFor(botId);
        synchronized (state) {
            state.currentTick++;
        }
    }

    /**
     * Selects the highest-scoring melee weapon from the bot's existing inventory into the active hotbar slot,
     * respecting {@link AiBehaviorConfig#isAutoSelectWeapon()} and {@link AiBehaviorConfig#getMinSlotSwitchCooldownTicks()}.
     */
    public boolean selectBestWeapon(Player bot) {
        if (bot == null || (config != null && !config.isAutoSelectWeapon())) {
            return false;
        }
        return selectBestHotbarItem(bot, EquipmentScorer::scoreWeapon, "weapon");
    }

    /**
     * Selects the highest-scoring tool for {@code targetBlock} from the bot's existing inventory into the
     * active hotbar slot, respecting {@link AiBehaviorConfig#isAutoSelectTool()} and swap cooldown.
     */
    public boolean selectBestToolForBlock(Player bot, Material targetBlock) {
        if (bot == null || (config != null && !config.isAutoSelectTool())) {
            return false;
        }
        return selectBestHotbarItem(bot, item -> EquipmentScorer.scoreToolForBlock(item, targetBlock),
                targetBlock != null ? "tool(" + targetBlock.name() + ")" : "tool");
    }

    /**
     * Ensures safe edible food is ready in offhand or main hand without consuming or creating items,
     * respecting {@link AiBehaviorConfig#isAutoSelectFood()}. Returns {@code false} if no safe food is available.
     */
    public boolean selectBestSafeFood(Player bot) {
        if (bot == null || (config != null && !config.isAutoSelectFood())) {
            return false;
        }
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return false;
        }

        ItemStack offhand = safeOffhand(inv);
        if (EquipmentScorer.scoreFood(offhand) > 0.0) {
            refreshSummary(bot, inv);
            return true;
        }

        boolean selected = selectBestHotbarItem(bot, EquipmentScorer::scoreFood, "food");
        if (!selected && !hasSafeFood(bot)) {
            AiDebugTracer.trace(AiDebugTracer.Category.EQUIP, logger,
                    "Bot %s has no safe food available in inventory", safeBotName(bot));
        }
        return selected;
    }

    /**
     * Returns {@code true} if the bot currently holds or carries {@link Material#SHEARS}.
     */
    public boolean hasShears(Player bot) {
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return false;
        }
        if (EquipmentScorer.isShears(safeOffhand(inv))) {
            return true;
        }
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack item = safeGetItem(inv, slot);
            if (EquipmentScorer.isShears(item)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Selects {@link Material#SHEARS} from the bot's existing inventory into the active hotbar slot,
     * respecting {@link AiBehaviorConfig#isAutoSelectTool()} and swap cooldown.
     */
    public boolean selectShears(Player bot) {
        if (bot == null || (config != null && !config.isAutoSelectTool())) {
            return false;
        }
        return selectBestHotbarItem(bot,
                item -> EquipmentScorer.isShears(item)
                        ? EquipmentScorer.scoreToolForBlock(item, Material.WHITE_WOOL)
                        : 0.0,
                "shears");
    }

    /**
     * Returns {@code true} if the bot currently holds or carries at least one safe edible item.
     */
    public boolean hasSafeFood(Player bot) {
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return false;
        }
        if (EquipmentScorer.scoreFood(safeOffhand(inv)) > 0.0) {
            return true;
        }
        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack item = safeGetItem(inv, slot);
            if (EquipmentScorer.scoreFood(item) > 0.0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Periodically checks armor slots and offhand (throttled by {@link AiBehaviorConfig#getArmorCheckIntervalTicks()}),
     * equipping strictly better armor pieces and {@code TOTEM_OF_UNDYING}/{@code SHIELD} from inventory.
     */
    public boolean equipBestArmorAndOffhand(Player bot) {
        if (bot == null) {
            return false;
        }
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return false;
        }

        BotEquipState state = stateFor(bot.getUniqueId());
        int checkInterval = config != null
                ? Math.max(1, config.getArmorCheckIntervalTicks())
                : DEFAULT_ARMOR_CHECK_INTERVAL_TICKS;

        synchronized (state) {
            if (state.currentTick - state.lastArmorCheckTick < checkInterval) {
                return false;
            }
            state.lastArmorCheckTick = state.currentTick;
        }

        boolean changed = false;
        if (config == null || config.isAutoEquipArmor()) {
            for (EquipmentScorer.ArmorSlot slot : EquipmentScorer.ArmorSlot.values()) {
                if (equipBestArmorForSlot(bot, inv, slot)) {
                    changed = true;
                }
            }
        }
        if (config == null || config.isAutoEquipOffhandShield()) {
            if (equipBestOffhandItem(bot, inv)) {
                changed = true;
            }
        }
        refreshSummary(bot, inv);
        return changed;
    }

    /**
     * Returns the latest cached equipment summary for {@code botId}, e.g. {@code weapon=IRON_SWORD, armor=3/4, offhand=SHIELD}.
     */
    public String summarizeEquipped(UUID botId) {
        if (botId == null) {
            return EMPTY_SUMMARY;
        }
        return summaries.getOrDefault(botId, EMPTY_SUMMARY);
    }

    /**
     * Computes and caches a concise equipment summary directly from {@code bot}'s inventory/equipment.
     */
    public String summarizeEquipped(Player bot) {
        if (bot == null) {
            return EMPTY_SUMMARY;
        }
        PlayerInventory inv = safeInventory(bot);
        if (inv != null) {
            return refreshSummary(bot, inv);
        }
        try {
            EntityEquipment eq = bot.getEquipment();
            if (eq != null) {
                ItemStack main = eq.getItemInMainHand();
                ItemStack offhand = eq.getItemInOffHand();
                ItemStack[] armor = eq.getArmorContents();
                int worn = 0;
                if (armor != null) {
                    for (ItemStack piece : armor) {
                        if (EquipmentScorer.isPresent(piece)) {
                            worn++;
                        }
                    }
                }
                String summary = formatSummary(main, worn, offhand);
                if (bot.getUniqueId() != null) {
                    summaries.put(bot.getUniqueId(), summary);
                }
                return summary;
            }
        } catch (Throwable ignored) {
        }
        return summarizeEquipped(bot.getUniqueId());
    }

    public void removeBot(UUID botId) {
        if (botId != null) {
            states.remove(botId);
            summaries.remove(botId);
        }
    }

    public void clearAll() {
        states.clear();
        summaries.clear();
    }

    private boolean selectBestHotbarItem(Player bot, ToDoubleFunction<ItemStack> scorer, String kindLabel) {
        PlayerInventory inv = safeInventory(bot);
        if (inv == null) {
            return false;
        }

        int heldSlot = clampHotbarSlot(inv.getHeldItemSlot());
        int bestSlot = -1;
        double bestScore = 0.0;
        ItemStack bestItem = null;

        for (int slot = 0; slot < STORAGE_SLOTS; slot++) {
            ItemStack candidate = safeGetItem(inv, slot);
            if (!EquipmentScorer.isPresent(candidate)) {
                continue;
            }
            double score = scorer.applyAsDouble(candidate);
            if (score <= 0.0) {
                continue;
            }
            if (isBetterCandidate(score, slot, bestScore, bestSlot, heldSlot)) {
                bestScore = score;
                bestSlot = slot;
                bestItem = candidate;
            }
        }

        if (bestSlot < 0 || bestItem == null) {
            return false;
        }

        if (bestSlot == heldSlot) {
            refreshSummary(bot, inv);
            return true;
        }

        BotEquipState state = stateFor(bot.getUniqueId());
        int cooldown = config != null
                ? Math.max(0, config.getMinSlotSwitchCooldownTicks())
                : DEFAULT_SLOT_SWITCH_COOLDOWN_TICKS;

        synchronized (state) {
            if (state.currentTick - state.lastSlotSwitchTick < cooldown) {
                return false;
            }
            state.lastSlotSwitchTick = state.currentTick;
        }

        if (bestSlot < HOTBAR_SLOTS) {
            inv.setHeldItemSlot(bestSlot);
            AiDebugTracer.trace(AiDebugTracer.Category.EQUIP, logger,
                    "Bot %s selected %s %s in hotbar slot %d (score=%.1f)",
                    safeBotName(bot), kindLabel, bestItem.getType().name(), bestSlot, bestScore);
        } else {
            int targetHotbar = chooseTargetHotbarSlot(inv, heldSlot);
            ItemStack displaced = safeGetItem(inv, targetHotbar);
            inv.setItem(targetHotbar, bestItem);
            inv.setItem(bestSlot, displaced);
            if (heldSlot != targetHotbar) {
                inv.setHeldItemSlot(targetHotbar);
            }
            AiDebugTracer.trace(AiDebugTracer.Category.EQUIP, logger,
                    "Bot %s swapped %s %s from slot %d -> hotbar %d (score=%.1f)",
                    safeBotName(bot), kindLabel, bestItem.getType().name(), bestSlot, targetHotbar, bestScore);
        }

        refreshSummary(bot, inv);
        return true;
    }

    private boolean equipBestArmorForSlot(Player bot, PlayerInventory inv, EquipmentScorer.ArmorSlot slot) {
        ItemStack current = getWornArmor(inv, slot);
        double currentScore = EquipmentScorer.scoreArmorPiece(current, slot);

        int bestInvSlot = -1;
        double bestScore = currentScore;
        ItemStack bestItem = null;

        for (int i = 0; i < STORAGE_SLOTS; i++) {
            ItemStack candidate = safeGetItem(inv, i);
            double score = EquipmentScorer.scoreArmorPiece(candidate, slot);
            if (score > bestScore) {
                bestScore = score;
                bestInvSlot = i;
                bestItem = candidate;
            }
        }

        if (bestInvSlot < 0 || bestItem == null) {
            return false;
        }

        setWornArmor(inv, slot, bestItem);
        inv.setItem(bestInvSlot, EquipmentScorer.isPresent(current) ? current : null);

        AiDebugTracer.trace(AiDebugTracer.Category.EQUIP, logger,
                "Bot %s equipped %s %s from slot %d (score=%.1f -> %.1f)",
                safeBotName(bot), slot.name(), bestItem.getType().name(), bestInvSlot, currentScore, bestScore);
        return true;
    }

    private boolean equipBestOffhandItem(Player bot, PlayerInventory inv) {
        ItemStack currentOffhand = safeOffhand(inv);
        double currentScore = EquipmentScorer.scoreOffhandItem(currentOffhand);

        int bestInvSlot = -1;
        double bestScore = currentScore;
        ItemStack bestItem = null;

        for (int i = 0; i < STORAGE_SLOTS; i++) {
            ItemStack candidate = safeGetItem(inv, i);
            double score = EquipmentScorer.scoreOffhandItem(candidate);
            if (score > bestScore) {
                bestScore = score;
                bestInvSlot = i;
                bestItem = candidate;
            }
        }

        if (bestInvSlot < 0 || bestItem == null) {
            return false;
        }

        inv.setItemInOffHand(bestItem);
        inv.setItem(bestInvSlot, EquipmentScorer.isPresent(currentOffhand) ? currentOffhand : null);

        AiDebugTracer.trace(AiDebugTracer.Category.EQUIP, logger,
                "Bot %s equipped offhand %s from slot %d (score=%.1f -> %.1f)",
                safeBotName(bot), bestItem.getType().name(), bestInvSlot, currentScore, bestScore);
        return true;
    }

    private static boolean isBetterCandidate(double score,
                                             int slot,
                                             double bestScore,
                                             int bestSlot,
                                             int heldSlot) {
        if (bestSlot < 0 || score > bestScore + 1e-6) {
            return true;
        }
        if (Math.abs(score - bestScore) <= 1e-6) {
            if (slot == heldSlot) {
                return true;
            }
            if (bestSlot != heldSlot && slot < HOTBAR_SLOTS && bestSlot >= HOTBAR_SLOTS) {
                return true;
            }
        }
        return false;
    }

    private static int chooseTargetHotbarSlot(PlayerInventory inv, int heldSlot) {
        if (!EquipmentScorer.isPresent(safeGetItem(inv, heldSlot))) {
            return heldSlot;
        }
        for (int i = 0; i < HOTBAR_SLOTS; i++) {
            if (!EquipmentScorer.isPresent(safeGetItem(inv, i))) {
                return i;
            }
        }
        return heldSlot;
    }

    private String refreshSummary(Player bot, PlayerInventory inv) {
        ItemStack main = safeMainHand(inv);
        ItemStack offhand = safeOffhand(inv);
        int worn = 0;
        for (EquipmentScorer.ArmorSlot slot : EquipmentScorer.ArmorSlot.values()) {
            if (EquipmentScorer.isPresent(getWornArmor(inv, slot))) {
                worn++;
            }
        }
        String summary = formatSummary(main, worn, offhand);
        if (bot.getUniqueId() != null) {
            summaries.put(bot.getUniqueId(), summary);
        }
        return summary;
    }

    private static String formatSummary(ItemStack main, int wornArmorCount, ItemStack offhand) {
        String weaponLabel = EquipmentScorer.isPresent(main) ? main.getType().name() : "NONE";
        String offhandLabel = EquipmentScorer.isPresent(offhand) ? offhand.getType().name() : "NONE";
        return "weapon=" + weaponLabel + ", armor=" + wornArmorCount + "/4, offhand=" + offhandLabel;
    }

    private static ItemStack getWornArmor(PlayerInventory inv, EquipmentScorer.ArmorSlot slot) {
        return switch (slot) {
            case HELMET -> inv.getHelmet();
            case CHESTPLATE -> inv.getChestplate();
            case LEGGINGS -> inv.getLeggings();
            case BOOTS -> inv.getBoots();
        };
    }

    private static void setWornArmor(PlayerInventory inv, EquipmentScorer.ArmorSlot slot, ItemStack item) {
        switch (slot) {
            case HELMET -> inv.setHelmet(item);
            case CHESTPLATE -> inv.setChestplate(item);
            case LEGGINGS -> inv.setLeggings(item);
            case BOOTS -> inv.setBoots(item);
        }
    }

    private static PlayerInventory safeInventory(Player bot) {
        try {
            return bot.getInventory();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ItemStack safeGetItem(PlayerInventory inv, int slot) {
        try {
            return inv.getItem(slot);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ItemStack safeMainHand(PlayerInventory inv) {
        try {
            ItemStack main = inv.getItemInMainHand();
            if (EquipmentScorer.isPresent(main)) {
                return main;
            }
        } catch (Throwable ignored) {
        }
        return safeGetItem(inv, clampHotbarSlot(inv.getHeldItemSlot()));
    }

    private static ItemStack safeOffhand(PlayerInventory inv) {
        try {
            return inv.getItemInOffHand();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int clampHotbarSlot(int slot) {
        return (slot >= 0 && slot < HOTBAR_SLOTS) ? slot : 0;
    }

    private static String safeBotName(Player bot) {
        try {
            String name = bot.getName();
            return (name != null && !name.isBlank()) ? name : String.valueOf(bot.getUniqueId());
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private BotEquipState stateFor(UUID botId) {
        UUID key = botId != null ? botId : new UUID(0L, 0L);
        return states.computeIfAbsent(key, ignored -> new BotEquipState());
    }

    private static final class BotEquipState {
        long currentTick = 0L;
        long lastArmorCheckTick = -10_000L;
        long lastSlotSwitchTick = -10_000L;
    }
}
