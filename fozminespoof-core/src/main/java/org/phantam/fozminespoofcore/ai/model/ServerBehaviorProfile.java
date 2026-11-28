package org.phantam.fozminespoofcore.ai.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Learned server-wide player behavior profile serialized using snake_case JSON fields.
 */
public final class ServerBehaviorProfile {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private static final String DEFAULT_GAMEMODE_STYLE = "SURVIVAL";
    private static final double DEFAULT_SPRINT_JUMP_PROBABILITY = 0.35;
    private static final double DEFAULT_RETREAT_HEALTH_THRESHOLD = 0.25;
    private static final int DEFAULT_EAT_FOOD_THRESHOLD = 14;
    private static final double DEFAULT_AVG_COMBAT_STRAFE_INTENSITY = 0.40;
    private static final double DEFAULT_IDLE_LOOK_FREQUENCY = 0.30;
    private static final String DEFAULT_CHAT_TONE_SUMMARY = "casual friendly survival gamer";

    @SerializedName("detected_gamemode_style")
    private final String detectedGamemodeStyle;

    @SerializedName("sprint_jump_probability")
    private final double sprintJumpProbability;

    @SerializedName("retreat_health_threshold")
    private final double retreatHealthThreshold;

    @SerializedName("eat_food_threshold")
    private final int eatFoodThreshold;

    @SerializedName("avg_combat_strafe_intensity")
    private final double avgCombatStrafeIntensity;

    @SerializedName("idle_look_frequency")
    private final double idleLookFrequency;

    @SerializedName("common_commands")
    private final List<String> commonCommands;

    @SerializedName("chat_tone_summary")
    private final String chatToneSummary;

    @SerializedName("sample_count")
    private final int sampleCount;

    @SuppressWarnings("unused")
    private ServerBehaviorProfile() {
        this.detectedGamemodeStyle = DEFAULT_GAMEMODE_STYLE;
        this.sprintJumpProbability = DEFAULT_SPRINT_JUMP_PROBABILITY;
        this.retreatHealthThreshold = DEFAULT_RETREAT_HEALTH_THRESHOLD;
        this.eatFoodThreshold = DEFAULT_EAT_FOOD_THRESHOLD;
        this.avgCombatStrafeIntensity = DEFAULT_AVG_COMBAT_STRAFE_INTENSITY;
        this.idleLookFrequency = DEFAULT_IDLE_LOOK_FREQUENCY;
        this.commonCommands = List.of();
        this.chatToneSummary = DEFAULT_CHAT_TONE_SUMMARY;
        this.sampleCount = 0;
    }

    public ServerBehaviorProfile(String detectedGamemodeStyle,
                                 double sprintJumpProbability,
                                 double retreatHealthThreshold,
                                 int eatFoodThreshold,
                                 double avgCombatStrafeIntensity,
                                 double idleLookFrequency,
                                 List<String> commonCommands,
                                 String chatToneSummary,
                                 int sampleCount) {
        this.detectedGamemodeStyle = nonBlankOrDefault(detectedGamemodeStyle, DEFAULT_GAMEMODE_STYLE);
        this.sprintJumpProbability = clampUnit(sprintJumpProbability, DEFAULT_SPRINT_JUMP_PROBABILITY);
        this.retreatHealthThreshold = clampUnit(retreatHealthThreshold, DEFAULT_RETREAT_HEALTH_THRESHOLD);
        this.eatFoodThreshold = Math.max(1, Math.min(20, eatFoodThreshold));
        this.avgCombatStrafeIntensity = clampUnit(avgCombatStrafeIntensity, DEFAULT_AVG_COMBAT_STRAFE_INTENSITY);
        this.idleLookFrequency = clampUnit(idleLookFrequency, DEFAULT_IDLE_LOOK_FREQUENCY);
        this.commonCommands = sanitizeCommands(commonCommands);
        this.chatToneSummary = nonBlankOrDefault(chatToneSummary, DEFAULT_CHAT_TONE_SUMMARY);
        this.sampleCount = Math.max(0, sampleCount);
    }

    public static ServerBehaviorProfile coldStartDefault() {
        return new ServerBehaviorProfile(
                DEFAULT_GAMEMODE_STYLE,
                DEFAULT_SPRINT_JUMP_PROBABILITY,
                DEFAULT_RETREAT_HEALTH_THRESHOLD,
                DEFAULT_EAT_FOOD_THRESHOLD,
                DEFAULT_AVG_COMBAT_STRAFE_INTENSITY,
                DEFAULT_IDLE_LOOK_FREQUENCY,
                List.of(),
                DEFAULT_CHAT_TONE_SUMMARY,
                0
        );
    }

    public ServerBehaviorProfile validated() {
        return new ServerBehaviorProfile(
                detectedGamemodeStyle,
                sprintJumpProbability,
                retreatHealthThreshold,
                eatFoodThreshold,
                avgCombatStrafeIntensity,
                idleLookFrequency,
                commonCommands,
                chatToneSummary,
                sampleCount
        );
    }

    /**
     * Smoothly merges an incoming learned profile update into this baseline profile.
     */
    public ServerBehaviorProfile mergeWith(ServerBehaviorProfile incoming, int totalObservedSamples) {
        ServerBehaviorProfile base = this.validated();
        if (incoming == null) {
            int mergedSamples = Math.max(base.sampleCount, Math.max(0, totalObservedSamples));
            return new ServerBehaviorProfile(
                    base.detectedGamemodeStyle,
                    base.sprintJumpProbability,
                    base.retreatHealthThreshold,
                    base.eatFoodThreshold,
                    base.avgCombatStrafeIntensity,
                    base.idleLookFrequency,
                    base.commonCommands,
                    base.chatToneSummary,
                    mergedSamples
            );
        }

        ServerBehaviorProfile next = incoming.validated();
        int targetSamples = Math.max(base.sampleCount,
                Math.max(0, totalObservedSamples > 0 ? totalObservedSamples : next.sampleCount));

        double alpha;
        if (base.sampleCount == 0 || targetSamples == 0) {
            alpha = 1.0;
        } else {
            int delta = Math.max(1, targetSamples - base.sampleCount);
            alpha = Math.max(0.15, Math.min(0.65, (double) delta / Math.max(1, targetSamples)));
        }

        double mergedSprintJump = lerp(base.sprintJumpProbability, next.sprintJumpProbability, alpha);
        double mergedRetreat = lerp(base.retreatHealthThreshold, next.retreatHealthThreshold, alpha);
        int mergedEat = (int) Math.round(lerp(base.eatFoodThreshold, next.eatFoodThreshold, alpha));
        double mergedStrafe = lerp(base.avgCombatStrafeIntensity, next.avgCombatStrafeIntensity, alpha);
        double mergedIdleLook = lerp(base.idleLookFrequency, next.idleLookFrequency, alpha);

        Set<String> mergedCmds = new LinkedHashSet<>();
        mergedCmds.addAll(next.commonCommands);
        mergedCmds.addAll(base.commonCommands);
        List<String> cmdList = new ArrayList<>(mergedCmds);
        if (cmdList.size() > 20) {
            cmdList = cmdList.subList(0, 20);
        }

        return new ServerBehaviorProfile(
                next.detectedGamemodeStyle,
                mergedSprintJump,
                mergedRetreat,
                mergedEat,
                mergedStrafe,
                mergedIdleLook,
                cmdList,
                next.chatToneSummary,
                targetSamples
        );
    }

    public String toJson() {
        return GSON.toJson(validated());
    }

    public static ServerBehaviorProfile fromJson(String json) {
        if (json == null || json.isBlank()) {
            return coldStartDefault();
        }
        ServerBehaviorProfile parsed = GSON.fromJson(json, ServerBehaviorProfile.class);
        return parsed != null ? parsed.validated() : coldStartDefault();
    }

    /**
     * Loads a profile from disk, returning {@link #coldStartDefault()} if the file is missing or unreadable.
     */
    public static ServerBehaviorProfile loadFromFile(Path path) {
        if (path == null || !Files.exists(path)) {
            return coldStartDefault();
        }
        try {
            String content = Files.readString(path, StandardCharsets.UTF_8);
            return fromJson(content);
        } catch (IOException | JsonParseException e) {
            return coldStartDefault();
        }
    }

    /**
     * Atomically writes this validated profile as UTF-8 JSON via a temporary sibling file.
     */
    public void saveAtomically(Path path) throws IOException {
        Objects.requireNonNull(path, "path");
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String fileName = path.getFileName() != null ? path.getFileName().toString() : "profile.json";
        Path tempFile = Files.createTempFile(parent, fileName, ".tmp");
        try {
            Files.writeString(tempFile, toJson(), StandardCharsets.UTF_8);
            try {
                Files.move(tempFile, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    private static double clampUnit(double value, double fallback) {
        if (!Double.isFinite(value)) {
            return fallback;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private static double lerp(double a, double b, double alpha) {
        return a + (b - a) * alpha;
    }

    private static String nonBlankOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static List<String> sanitizeCommands(List<String> commands) {
        if (commands == null || commands.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String cmd : commands) {
            if (cmd != null && !cmd.isBlank()) {
                unique.add(cmd.trim());
            }
        }
        return List.copyOf(unique);
    }

    public String getDetectedGamemodeStyle() { return detectedGamemodeStyle; }
    public double getSprintJumpProbability() { return sprintJumpProbability; }
    public double getRetreatHealthThreshold() { return retreatHealthThreshold; }
    public int getEatFoodThreshold() { return eatFoodThreshold; }
    public double getAvgCombatStrafeIntensity() { return avgCombatStrafeIntensity; }
    public double getIdleLookFrequency() { return idleLookFrequency; }
    public List<String> getCommonCommands() { return commonCommands; }
    public String getChatToneSummary() { return chatToneSummary; }
    public int getSampleCount() { return sampleCount; }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof ServerBehaviorProfile other)) return false;
        return Double.compare(sprintJumpProbability, other.sprintJumpProbability) == 0
                && Double.compare(retreatHealthThreshold, other.retreatHealthThreshold) == 0
                && eatFoodThreshold == other.eatFoodThreshold
                && Double.compare(avgCombatStrafeIntensity, other.avgCombatStrafeIntensity) == 0
                && Double.compare(idleLookFrequency, other.idleLookFrequency) == 0
                && sampleCount == other.sampleCount
                && Objects.equals(detectedGamemodeStyle, other.detectedGamemodeStyle)
                && Objects.equals(commonCommands, other.commonCommands)
                && Objects.equals(chatToneSummary, other.chatToneSummary);
    }

    @Override
    public int hashCode() {
        return Objects.hash(detectedGamemodeStyle, sprintJumpProbability, retreatHealthThreshold,
                eatFoodThreshold, avgCombatStrafeIntensity, idleLookFrequency,
                commonCommands, chatToneSummary, sampleCount);
    }

    @Override
    public String toString() {
        return "ServerBehaviorProfile{" +
                "detectedGamemodeStyle='" + detectedGamemodeStyle + '\'' +
                ", sprintJumpProbability=" + sprintJumpProbability +
                ", retreatHealthThreshold=" + retreatHealthThreshold +
                ", eatFoodThreshold=" + eatFoodThreshold +
                ", avgCombatStrafeIntensity=" + avgCombatStrafeIntensity +
                ", idleLookFrequency=" + idleLookFrequency +
                ", commonCommands=" + commonCommands +
                ", chatToneSummary='" + chatToneSummary + '\'' +
                ", sampleCount=" + sampleCount +
                '}';
    }
}
