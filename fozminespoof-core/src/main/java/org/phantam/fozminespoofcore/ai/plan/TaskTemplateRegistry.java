package org.phantam.fozminespoofcore.ai.plan;

import org.phantam.fozminespoofcore.ai.model.StrategicState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Registry of rich workflow {@link TaskTemplate}s and exception-handling policies for every active {@link GoalType}.
 */
public final class TaskTemplateRegistry {

    private static final Map<GoalType, TaskTemplate> TEMPLATES;

    static {
        EnumMap<GoalType, TaskTemplate> map = new EnumMap<>(GoalType.class);

        map.put(GoalType.HUNT_PLAYER, new TaskTemplate(
                "hunt_player",
                GoalType.HUNT_PLAYER,
                List.of(
                        new TaskStepSpec("locate_player", StrategicState.MOVE_TO, TaskTargetKind.HOSTILE_PLAYER,
                                240, 420, 0, false, "track target player"),
                        new TaskStepSpec("engage_player", StrategicState.ATTACK, TaskTargetKind.HOSTILE_PLAYER,
                                320, 600, 0, false, "duel hostile player"),
                        new TaskStepSpec("scan_after_duel", StrategicState.LOOK_AROUND, TaskTargetKind.NONE,
                                160, 260, 0, true, "scan surroundings after duel")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 100,
                                "target invulnerable; switch to explore"),
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME, GoalType.NONE, 120,
                                "counter-attack rival player"),
                        new TaskExceptionRule(TaskExceptionTrigger.TARGET_LOST_OR_INVALID,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 0,
                                "target player lost; switch to patrol"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                                "no hostile player nearby; advance"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 0,
                                "pvp blocked by config; patrol instead")
                ),
                1300
        ));

        map.put(GoalType.GATHER_WOOL, new TaskTemplate(
                "gather_wool",
                GoalType.GATHER_WOOL,
                List.of(
                        new TaskStepSpec("scout_sheep", StrategicState.WANDER, TaskTargetKind.SHEEP,
                                220, 400, 0, false, "search pasture for sheep"),
                        new TaskStepSpec("harvest_wool", StrategicState.GATHER, TaskTargetKind.SHEEP,
                                340, 600, 3, false, "shear or collect wool from sheep"),
                        new TaskStepSpec("collect_wool_drops", StrategicState.LOOK_AROUND, TaskTargetKind.SHEEP,
                                160, 260, 0, true, "check for dropped wool")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, GoalType.NONE, 100,
                                "evade player while gathering wool"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                                "no sheep found; explore new chunk"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.ABORT_TASK_CLEANLY, GoalType.NONE, 0,
                                "wool gathering blocked by config")
                ),
                1250
        ));

        map.put(GoalType.HARVEST_ANIMALS, new TaskTemplate(
                "harvest_animals",
                GoalType.HARVEST_ANIMALS,
                List.of(
                        new TaskStepSpec("find_livestock", StrategicState.WANDER, TaskTargetKind.PASSIVE_ANIMAL,
                                220, 400, 0, false, "locate nearby farm animals"),
                        new TaskStepSpec("hunt_livestock", StrategicState.ATTACK, TaskTargetKind.PASSIVE_ANIMAL,
                                300, 540, 3, false, "hunt animal for meat and leather"),
                        new TaskStepSpec("gather_meat_drops", StrategicState.GATHER, TaskTargetKind.PASSIVE_ANIMAL,
                                200, 340, 2, true, "collect dropped meat and hides")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_SAFE_FOOD,
                                TaskExceptionAction.CONTINUE_CURRENT_STEP, GoalType.NONE, 0,
                                "already hunting animals for food"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.FORAGE_FOOD, 0,
                                "no livestock found; forage crops"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 0,
                                "combat disabled; patrol area")
                ),
                1250
        ));

        map.put(GoalType.GATHER_RESOURCES, new TaskTemplate(
                "gather_resources",
                GoalType.GATHER_RESOURCES,
                List.of(
                        new TaskStepSpec("scout_trees", StrategicState.WANDER, TaskTargetKind.WOOD_LOG,
                                220, 380, 0, false, "scout nearby woodland for trees"),
                        new TaskStepSpec("chop_wood", StrategicState.GATHER, TaskTargetKind.WOOD_LOG,
                                360, 620, 4, false, "chop wood logs"),
                        new TaskStepSpec("collect_log_drops", StrategicState.LOOK_AROUND, TaskTargetKind.WOOD_LOG,
                                160, 260, 0, true, "scan for fallen wood drops")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                                "no trees found; explore for timber"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                                "block breaking blocked; explore instead")
                ),
                1300
        ));

        map.put(GoalType.MINE_ORES, new TaskTemplate(
                "mine_ores",
                GoalType.MINE_ORES,
                List.of(
                        new TaskStepSpec("find_stone_vein", StrategicState.MOVE_TO, TaskTargetKind.STONE_OR_ORE,
                                220, 400, 0, false, "move toward exposed stone or ore"),
                        new TaskStepSpec("mine_stone_ore", StrategicState.MINE, TaskTargetKind.STONE_OR_ORE,
                                360, 640, 6, false, "mine stone and surface ores"),
                        new TaskStepSpec("collect_ore_drops", StrategicState.GATHER, TaskTargetKind.STONE_OR_ORE,
                                180, 300, 0, true, "collect mined cobblestone and ores")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.GATHER_RESOURCES, 0,
                                "no stone or ore found; gather wood"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                                "mining disabled; explore terrain")
                ),
                1400
        ));

        map.put(GoalType.HUNT_MOBS, new TaskTemplate(
                "hunt_mobs",
                GoalType.HUNT_MOBS,
                List.of(
                        new TaskStepSpec("sweep_for_mobs", StrategicState.WANDER, TaskTargetKind.HOSTILE_MOB,
                                220, 400, 0, false, "sweep perimeter for hostile mobs"),
                        new TaskStepSpec("slay_hostile_mob", StrategicState.ATTACK, TaskTargetKind.HOSTILE_MOB,
                                320, 560, 1, false, "attack nearby hostile mob"),
                        new TaskStepSpec("inspect_mob_drops", StrategicState.LOOK_AROUND, TaskTargetKind.HOSTILE_MOB,
                                180, 280, 0, true, "check area for mob drops")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 100,
                                "invulnerable attacker; switch to patrol"),
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME, GoalType.NONE, 120,
                                "defend against player ambush"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 0,
                                "no hostile mobs nearby; patrol"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.PATROL_AREA, 0,
                                "combat disabled; patrol area")
                ),
                1250
        ));

        map.put(GoalType.FORAGE_FOOD, new TaskTemplate(
                "forage_food",
                GoalType.FORAGE_FOOD,
                List.of(
                        new TaskStepSpec("search_edible_source", StrategicState.WANDER, TaskTargetKind.EDIBLE_SOURCE,
                                240, 420, 0, false, "search for crops or berry bushes"),
                        new TaskStepSpec("harvest_food", StrategicState.GATHER, TaskTargetKind.EDIBLE_SOURCE,
                                300, 520, 2, false, "gather edible food items"),
                        new TaskStepSpec("eat_foraged_food", StrategicState.EAT, TaskTargetKind.EDIBLE_SOURCE,
                                180, 300, 0, true, "eat gathered food safely")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.LOW_HEALTH,
                                TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME, GoalType.EXPLORE, 120,
                                "retreat while injured during foraging"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_SAFE_FOOD,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.HARVEST_ANIMALS, 0,
                                "no crops found; hunt passive animals"),
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, GoalType.NONE, 100,
                                "flee player ambush while foraging"),
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_MOB,
                                TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, GoalType.NONE, 80,
                                "evade mob while foraging"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.HARVEST_ANIMALS, 0,
                                "no edible plants nearby; hunt animals")
                ),
                1200
        ));

        map.put(GoalType.PATROL_AREA, new TaskTemplate(
                "patrol_area",
                GoalType.PATROL_AREA,
                List.of(
                        new TaskStepSpec("patrol_perimeter_1", StrategicState.MOVE_TO, TaskTargetKind.WAYPOINT,
                                260, 440, 0, false, "patrol perimeter leg 1"),
                        new TaskStepSpec("watch_horizon", StrategicState.LOOK_AROUND, TaskTargetKind.WAYPOINT,
                                200, 320, 0, false, "scan perimeter for threats"),
                        new TaskStepSpec("patrol_perimeter_2", StrategicState.WANDER, TaskTargetKind.WAYPOINT,
                                260, 440, 0, true, "sweep outer patrol route")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME, GoalType.NONE, 120,
                                "engage intruder during patrol"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                                "advance patrol leg")
                ),
                1200
        ));

        map.put(GoalType.EXPLORE, new TaskTemplate(
                "explore",
                GoalType.EXPLORE,
                List.of(
                        new TaskStepSpec("roam_outward", StrategicState.WANDER, TaskTargetKind.WAYPOINT,
                                280, 480, 0, false, "explore surrounding terrain"),
                        new TaskStepSpec("survey_biome", StrategicState.LOOK_AROUND, TaskTargetKind.WAYPOINT,
                                200, 320, 0, false, "survey nearby landmarks"),
                        new TaskStepSpec("collect_surface_materials", StrategicState.GATHER, TaskTargetKind.WOOD_LOG,
                                240, 400, 1, true, "pick up loose surface materials")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                                "continue exploration route")
                ),
                1200
        ));

        map.put(GoalType.SOCIAL_FOLLOW, new TaskTemplate(
                "social_follow",
                GoalType.SOCIAL_FOLLOW,
                List.of(
                        new TaskStepSpec("approach_companion", StrategicState.FOLLOW, TaskTargetKind.NAMED_OR_NEAREST_PLAYER,
                                300, 520, 0, false, "follow nearby or named player"),
                        new TaskStepSpec("socialize_companion", StrategicState.SOCIALIZE, TaskTargetKind.NAMED_OR_NEAREST_PLAYER,
                                240, 380, 0, false, "hang out and converse with player"),
                        new TaskStepSpec("keep_watch", StrategicState.LOOK_AROUND, TaskTargetKind.NAMED_OR_NEAREST_PLAYER,
                                180, 300, 0, true, "keep watch alongside player")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                                TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, GoalType.NONE, 100,
                                "evade hostile player"),
                        new TaskExceptionRule(TaskExceptionTrigger.TARGET_LOST_OR_INVALID,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                                "companion unavailable; explore area"),
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                                "skip optional step")
                ),
                1150
        ));

        map.put(GoalType.BUILD_SHELTER, new TaskTemplate(
                "build_shelter",
                GoalType.BUILD_SHELTER,
                List.of(
                        new TaskStepSpec("gather_shelter_wood", StrategicState.GATHER, TaskTargetKind.WOOD_LOG,
                                260, 480, 4, true, "gather wood for starter shelter"),
                        new TaskStepSpec("mine_shelter_stone", StrategicState.MINE, TaskTargetKind.STONE_OR_ORE,
                                240, 440, 4, true, "mine stone for shelter foundation"),
                        new TaskStepSpec("build_shelter_structure", StrategicState.BUILD, TaskTargetKind.BLUEPRINT_VOXEL,
                                420, 900, 0, false, "build survival shelter"),
                        new TaskStepSpec("inspect_shelter", StrategicState.LOOK_AROUND, TaskTargetKind.NONE,
                                140, 220, 0, true, "inspect finished shelter")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.GATHER_RESOURCES, 0,
                                "missing shelter blocks; gather resources"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.GATHER_RESOURCES, 0,
                                "building blocked by config; gather resources")
                ),
                2200
        ));

        map.put(GoalType.BUILD_HOUSE, new TaskTemplate(
                "build_house",
                GoalType.BUILD_HOUSE,
                List.of(
                        new TaskStepSpec("gather_house_timber", StrategicState.GATHER, TaskTargetKind.WOOD_LOG,
                                300, 560, 8, true, "gather timber for wooden house"),
                        new TaskStepSpec("mine_house_stone", StrategicState.MINE, TaskTargetKind.STONE_OR_ORE,
                                260, 500, 6, true, "quarry stone for house foundation"),
                        new TaskStepSpec("build_house_structure", StrategicState.BUILD, TaskTargetKind.BLUEPRINT_VOXEL,
                                540, 1200, 0, false, "build wooden cabin house"),
                        new TaskStepSpec("inspect_house", StrategicState.LOOK_AROUND, TaskTargetKind.NONE,
                                160, 240, 0, true, "inspect finished house")
                ),
                buildRules(
                        new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.GATHER_RESOURCES, 0,
                                "missing house blocks; gather resources"),
                        new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                                TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.GATHER_RESOURCES, 0,
                                "building blocked by config; gather resources")
                ),
                2800
        ));

        TEMPLATES = Collections.unmodifiableMap(map);
    }

    private TaskTemplateRegistry() {
    }

    /**
     * Returns the {@link TaskTemplate} for {@code goalType}, or {@code null} for {@code null}/{@link GoalType#NONE}.
     */
    public static TaskTemplate forGoal(GoalType goalType) {
        return forGoal(goalType, null);
    }

    /**
     * Returns the {@link TaskTemplate} for {@code goalType} and optional {@code variantId},
     * or {@code null} for {@code null}/{@link GoalType#NONE}.
     */
    public static TaskTemplate forGoal(GoalType goalType, String variantId) {
        if (goalType == null || goalType == GoalType.NONE) {
            return null;
        }
        return TEMPLATES.get(goalType);
    }

    public static boolean hasTemplate(GoalType goalType) {
        return forGoal(goalType) != null;
    }

    public static Map<GoalType, TaskTemplate> allTemplates() {
        return TEMPLATES;
    }

    private static List<TaskExceptionRule> buildRules(TaskExceptionRule... overrides) {
        EnumMap<TaskExceptionTrigger, TaskExceptionRule> merged = new EnumMap<>(TaskExceptionTrigger.class);
        // Default baseline survival rules for every active task
        merged.put(TaskExceptionTrigger.LOW_HEALTH,
                new TaskExceptionRule(TaskExceptionTrigger.LOW_HEALTH,
                        TaskExceptionAction.FLEE_AND_EAT_THEN_RESUME, GoalType.FORAGE_FOOD, 120,
                        "retreat and eat when low health"));
        merged.put(TaskExceptionTrigger.HUNGRY_WITH_FOOD,
                new TaskExceptionRule(TaskExceptionTrigger.HUNGRY_WITH_FOOD,
                        TaskExceptionAction.EAT_IN_PLACE_THEN_RESUME, GoalType.NONE, 40,
                        "eat carried food"));
        merged.put(TaskExceptionTrigger.NO_SAFE_FOOD,
                new TaskExceptionRule(TaskExceptionTrigger.NO_SAFE_FOOD,
                        TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.FORAGE_FOOD, 0,
                        "out of safe food; forage"));
        merged.put(TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                new TaskExceptionRule(TaskExceptionTrigger.ATTACKED_BY_INVULNERABLE,
                        TaskExceptionAction.DISENGAGE_FLEE_THEN_RESUME, GoalType.NONE, 120,
                        "disengage from invulnerable attacker"));
        merged.put(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_PLAYER,
                        TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME, GoalType.NONE, 100,
                        "defend against player ambush"));
        merged.put(TaskExceptionTrigger.AMBUSHED_BY_MOB,
                new TaskExceptionRule(TaskExceptionTrigger.AMBUSHED_BY_MOB,
                        TaskExceptionAction.COUNTER_ATTACK_THEN_RESUME, GoalType.NONE, 100,
                        "clear ambushing hostile mob"));
        merged.put(TaskExceptionTrigger.TARGET_LOST_OR_INVALID,
                new TaskExceptionRule(TaskExceptionTrigger.TARGET_LOST_OR_INVALID,
                        TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                        "target lost; advance step"));
        merged.put(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                new TaskExceptionRule(TaskExceptionTrigger.NO_RESOURCE_FOUND,
                        TaskExceptionAction.SWITCH_FALLBACK_GOAL, GoalType.EXPLORE, 0,
                        "no matching resource found; explore"));
        merged.put(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                new TaskExceptionRule(TaskExceptionTrigger.CONFIG_PERMISSION_BLOCKED,
                        TaskExceptionAction.ABORT_TASK_CLEANLY, GoalType.NONE, 0,
                        "action disabled by config"));
        merged.put(TaskExceptionTrigger.STEP_STALLED,
                new TaskExceptionRule(TaskExceptionTrigger.STEP_STALLED,
                        TaskExceptionAction.SKIP_TO_NEXT_STEP, GoalType.NONE, 0,
                        "step stalled; advance or finish"));
        merged.put(TaskExceptionTrigger.COLLABORATOR_ASSISTED,
                new TaskExceptionRule(TaskExceptionTrigger.COLLABORATOR_ASSISTED,
                        TaskExceptionAction.CONTINUE_CURRENT_STEP, GoalType.NONE, 0,
                        "collaborator assisted progress"));

        if (overrides != null) {
            for (TaskExceptionRule rule : overrides) {
                if (rule != null) {
                    merged.put(rule.trigger(), rule);
                }
            }
        }
        return List.copyOf(new ArrayList<>(merged.values()));
    }
}
