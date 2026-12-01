package org.phantam.fozminespoofcore.chat.ai;

import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Immutable behavioral trait weights derived deterministically from a bot's assigned
 * personality archetype and speaking style.
 */
public record BehaviorTraitProfile(
        String personality,
        String speakingStyle,
        double combatWeight,
        double gatherWeight,
        double wanderWeight,
        double socializeWeight,
        double fleeWeight,
        double idleWeight,
        double chatFrequencyMultiplier
) {

    private static final List<String> CASUAL_KEYWORDS = List.of(
            "victim", "forgetter", "wood puncher", "dirt hut", "first night",
            "fall damage", "gets lost", "clutterer", "drowning", "crasher",
            "strander", "exploder", "toucher", "silverfish", "distracted",
            "abandoner", "dropper", "loser", "panic"
    );

    private static final List<String> COMBAT_KEYWORDS = List.of(
            "pvp", "fighter", "combat", "sword", "axe", "bow", "trident",
            "shield", "slayer", "challenger", "ender dragon", "wither",
            "raid", "pillager", "skeleton sniper", "zombie", "enderman",
            "wolf pack", "totem", "critical hit", "armor enchanter",
            "potion brewer for fights", "drowned", "charged creeper",
            "creeper avoider", "warden avoider", "phantom dodger"
    );

    private static final List<String> MINER_KEYWORDS = List.of(
            "miner", "mine", "ore", "diamond", "debris", "caver", "cave",
            "pickaxe", "torch", "netherite", "deepslate", "fortune",
            "silk touch", "geode", "bedrock", "lava-dodging", "lava bucket",
            "tnt mining"
    );

    private static final List<String> FARMER_KEYWORDS = List.of(
            "farmer", "farm", "harvester", "breeder", "crop", "potato",
            "carrot", "beetroot", "sugar cane", "cactus", "bamboo", "cocoa",
            "berry", "honey", "composter", "bone meal", "greenhouse",
            "horse breeder", "animal", "barn"
    );

    private static final List<String> REDSTONE_KEYWORDS = List.of(
            "redstone", "piston", "sorter", "automator", "flying machine",
            "hopper", "clock", "logic gate", "elevator", "secret door",
            "rail", "smelter", "observer", "comparator", "contraption",
            "compact design", "cobblestone", "storage system", "light system"
    );

    private static final List<String> BUILDER_KEYWORDS = List.of(
            "builder", "build", "architect", "designer", "decorator", "house",
            "castle", "cottage", "bridge", "monument maker", "pixel art",
            "terraform", "mansion constructor", "path maker", "roof",
            "landscaper", "tree designer", "gradient", "renovator",
            "island creator", "carver", "planner", "stone brick"
    );

    private static final List<String> EXPLORER_KEYWORDS = List.of(
            "explorer", "nomad", "wanderer", "biome", "village finder",
            "treasure", "shipwreck", "end explorer", "nether roof", "temple",
            "pyramid", "elytra", "climber", "boat travel", "ancient city",
            "mansion hunter", "monument conqueror", "world border",
            "spawn point distancer", "bastion", "igloo", "fortress",
            "raider", "ruins", "cartographer", "map drawer"
    );

    private static final List<String> COLLECTOR_KEYWORDS = List.of(
            "collector", "hoarder", "displayer", "beacon", "trophy",
            "armor stand", "banner", "terracotta", "axolotl", "stacker",
            "unique block", "glass", "goat horn", "heart of the sea",
            "sponge", "echo shard", "wool", "tropical fish", "music disc",
            "mob head", "hunter"
    );

    private static final List<String> TRADER_ROLEPLAY_KEYWORDS = List.of(
            "mayor", "tavern", "guard", "merchant", "trader", "scholar",
            "librarian", "blacksmith", "ranger", "pirate", "hermit",
            "healer", "stable", "wizard", "alchemist", "shopkeeper",
            "road builder", "landmark", "guide", "story teller",
            "resident", "neighbor"
    );

    public BehaviorTraitProfile {
        personality = (personality != null) ? personality.trim() : "";
        speakingStyle = (speakingStyle != null) ? speakingStyle.trim() : "";
        combatWeight = sanitizeWeight(combatWeight, 1.0);
        gatherWeight = sanitizeWeight(gatherWeight, 1.0);
        wanderWeight = sanitizeWeight(wanderWeight, 1.0);
        socializeWeight = sanitizeWeight(socializeWeight, 1.0);
        fleeWeight = sanitizeWeight(fleeWeight, 1.0);
        idleWeight = sanitizeWeight(idleWeight, 1.0);
        chatFrequencyMultiplier = sanitizeWeight(chatFrequencyMultiplier, 1.0);
    }

    /**
     * Returns an immutable neutral profile with all weights set to {@code 1.0}.
     */
    public static BehaviorTraitProfile neutral(String personality, String speakingStyle) {
        return new BehaviorTraitProfile(personality, speakingStyle, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0);
    }

    /**
     * Deterministically maps a personality archetype and speaking style into behavioral trait weights.
     */
    public static BehaviorTraitProfile fromArchetype(String personality, String speakingStyle) {
        String p = (personality != null) ? personality.trim() : "";
        String s = (speakingStyle != null) ? speakingStyle.trim() : "";
        String pLower = p.toLowerCase(Locale.ROOT);
        String sLower = s.toLowerCase(Locale.ROOT);

        double combat = 1.0;
        double gather = 1.0;
        double wander = 1.0;
        double socialize = 1.0;
        double flee = 1.0;
        double idle = 1.0;
        double chatFreq = 1.0;

        if (containsAny(pLower, CASUAL_KEYWORDS)) {
            combat = 0.70;
            gather = 0.90;
            wander = 1.35;
            socialize = 1.35;
            flee = 1.55;
            idle = 1.15;
            chatFreq = 1.20;
        } else if (containsAny(pLower, COMBAT_KEYWORDS)) {
            combat = 1.75;
            gather = 0.85;
            wander = 1.20;
            socialize = 0.95;
            flee = (pLower.contains("avoider") || pLower.contains("dodger") || pLower.contains("hit-and-run"))
                    ? 1.25 : 1.05;
            idle = 0.75;
            chatFreq = 1.05;
        } else if (containsAny(pLower, EXPLORER_KEYWORDS)) {
            combat = 1.05;
            gather = 0.95;
            wander = 1.75;
            socialize = 1.25;
            flee = 1.05;
            idle = 0.75;
            chatFreq = 1.10;
        } else if (containsAny(pLower, MINER_KEYWORDS)) {
            combat = 0.85;
            gather = 1.65;
            wander = 1.10;
            socialize = 0.85;
            flee = (pLower.contains("paranoid") || pLower.contains("lava") || pLower.contains("hates monsters"))
                    ? 1.25 : 1.10;
            idle = 0.90;
            chatFreq = 0.90;
        } else if (containsAny(pLower, FARMER_KEYWORDS)) {
            combat = 0.65;
            gather = 1.55;
            wander = 0.90;
            socialize = 1.05;
            flee = 1.10;
            idle = 1.20;
            chatFreq = 1.00;
        } else if (containsAny(pLower, REDSTONE_KEYWORDS)) {
            combat = 0.70;
            gather = 1.40;
            wander = 0.85;
            socialize = 0.95;
            flee = 1.05;
            idle = 1.25;
            chatFreq = 0.95;
        } else if (containsAny(pLower, BUILDER_KEYWORDS)) {
            combat = 0.70;
            gather = 1.45;
            wander = 0.95;
            socialize = 1.00;
            flee = 1.10;
            idle = 1.15;
            chatFreq = 1.00;
        } else if (containsAny(pLower, TRADER_ROLEPLAY_KEYWORDS)) {
            combat = (pLower.contains("guard") || pLower.contains("pirate") || pLower.contains("ranger"))
                    ? 1.25 : 0.85;
            gather = 1.25;
            wander = 1.05;
            socialize = 1.60;
            flee = 1.00;
            idle = 1.10;
            chatFreq = 1.25;
        } else if (containsAny(pLower, COLLECTOR_KEYWORDS)) {
            combat = 0.90;
            gather = 1.50;
            wander = 1.20;
            socialize = 1.25;
            flee = 1.05;
            idle = 0.95;
            chatFreq = 1.05;
        }

        if (sLower.contains("single word") || sLower.contains("extremely short")
                || sLower.contains("fragmented") || sLower.contains("punchy one-liners")) {
            chatFreq *= 0.85;
        } else if (sLower.contains("rhetorical") || sLower.contains("exclamation")
                || sLower.contains("chuckles") || sLower.contains("excited")
                || sLower.contains("filler") || sLower.contains("hype")) {
            chatFreq *= 1.15;
        }

        return new BehaviorTraitProfile(p, s, combat, gather, wander, socialize, flee, idle, chatFreq);
    }

    /**
     * Returns the trait weight corresponding to the given {@link StrategicState}.
     */
    public double getWeight(StrategicState state) {
        if (state == null) {
            return 1.0;
        }
        return switch (state) {
            case ATTACK -> combatWeight;
            case MINE, GATHER, BUILD -> gatherWeight;
            case WANDER, MOVE_TO, FOLLOW -> wanderWeight;
            case SOCIALIZE, CHAT -> socializeWeight;
            case FLEE -> fleeWeight;
            case IDLE, LOOK_AROUND, EAT -> idleWeight;
        };
    }

    /**
     * Expands these persona weights into an unmodifiable map keyed by every {@link StrategicState}.
     */
    public Map<StrategicState, Double> toBehaviorWeightsMap() {
        EnumMap<StrategicState, Double> map = new EnumMap<>(StrategicState.class);
        for (StrategicState state : StrategicState.values()) {
            map.put(state, getWeight(state));
        }
        return Collections.unmodifiableMap(map);
    }

    /**
     * Returns a new {@link BehaviorTraitProfile} combining baseline weights from {@code config}
     * with this persona's multipliers.
     */
    public BehaviorTraitProfile mergedWith(AiBehaviorConfig config) {
        if (config == null) {
            return this;
        }
        return new BehaviorTraitProfile(
                personality,
                speakingStyle,
                sanitizeWeight(config.getCombatWeight(), 1.0) * combatWeight,
                sanitizeWeight(config.getGatherWeight(), 1.0) * gatherWeight,
                sanitizeWeight(config.getWanderWeight(), 1.0) * wanderWeight,
                sanitizeWeight(config.getSocializeWeight(), 1.0) * socializeWeight,
                sanitizeWeight(config.getFleeWeight(), 1.0) * fleeWeight,
                sanitizeWeight(config.getIdleWeight(), 1.0) * idleWeight,
                chatFrequencyMultiplier
        );
    }

    private static boolean containsAny(String haystack, List<String> keywords) {
        for (String keyword : keywords) {
            if (haystack.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static double sanitizeWeight(double value, double fallback) {
        return (Double.isFinite(value) && value >= 0.0) ? value : fallback;
    }
}
