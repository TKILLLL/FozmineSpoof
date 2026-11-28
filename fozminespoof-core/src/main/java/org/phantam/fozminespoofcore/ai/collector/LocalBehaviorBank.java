package org.phantam.fozminespoofcore.ai.collector;

import org.phantam.fozminespoofcore.ai.config.AiBehaviorConfig;
import org.phantam.fozminespoofcore.ai.model.BehaviorBankView;
import org.phantam.fozminespoofcore.ai.model.BehaviorSummarySnapshot;
import org.phantam.fozminespoofcore.ai.model.ContextVector;
import org.phantam.fozminespoofcore.ai.model.MotionClip;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe fixed-capacity ring buffer storing recorded {@link MotionClip} samples,
 * rolling human behavior statistics, Euclidean k-NN lookup, and atomic binary disk persistence.
 */
public class LocalBehaviorBank implements BehaviorBankView {

    public static final String DATA_FILE_NAME = "learned_data.bin";

    private static final byte[] MAGIC_BYTES = new byte[]{'F', 'Z', 'M', 'B'};
    private static final int FORMAT_VERSION = 1;

    private static final int MAX_OBSERVATION_WINDOW = 500;
    private static final int MAX_TRACKED_COMMANDS = 256;
    private static final int MAX_SERIALIZED_RECORDS = 100_000;
    private static final double WEIGHT_EPSILON = 1e-4;
    private static final double SPRINT_SPEED_REFERENCE = 0.28;

    private final int capacity;
    private final Path storageFile;
    private final int maxChatSamplesPerBatch;
    private final int maxCommandSamplesPerBatch;
    private final int maxChatHistory;
    private final Logger logger;

    private final ReadWriteLock lock = new ReentrantReadWriteLock();
    private final MotionClip[] ring;
    private int writeIndex = 0;
    private int count = 0;
    private int newSamplesSinceLastLearn = 0;
    private boolean dirty = false;

    private final ArrayDeque<Integer> eatFoodLevels = new ArrayDeque<>(MAX_OBSERVATION_WINDOW);
    private final ArrayDeque<Double> retreatHealthRatios = new ArrayDeque<>(MAX_OBSERVATION_WINDOW);
    private final Map<String, Integer> commandCounts = new LinkedHashMap<>();
    private final ArrayDeque<String> recentChatSnippets;

    /**
     * Creates a behavior bank backed by {@link AiBehaviorConfig} and attempts to load existing persisted data.
     */
    public LocalBehaviorBank(AiBehaviorConfig config, Logger logger) {
        this(
                Objects.requireNonNull(config, "config").getBankCapacity(),
                config.resolveDataDirectory().resolve(DATA_FILE_NAME),
                config.getMaxChatSamplesPerBatch(),
                config.getMaxCommandSamplesPerBatch(),
                logger
        );
    }

    /**
     * Package-private constructor allowing custom ring capacities and storage paths for unit tests.
     */
    LocalBehaviorBank(int capacity,
                      Path storageFile,
                      int maxChatSamplesPerBatch,
                      int maxCommandSamplesPerBatch,
                      Logger logger) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Bank capacity must be >= 1, got " + capacity);
        }
        this.capacity = capacity;
        this.storageFile = Objects.requireNonNull(storageFile, "storageFile");
        this.maxChatSamplesPerBatch = Math.max(0, maxChatSamplesPerBatch);
        this.maxCommandSamplesPerBatch = Math.max(0, maxCommandSamplesPerBatch);
        this.maxChatHistory = Math.max(100, this.maxChatSamplesPerBatch * 2);
        this.logger = (logger != null) ? logger : Logger.getLogger(LocalBehaviorBank.class.getName());
        this.ring = new MotionClip[capacity];
        this.recentChatSnippets = new ArrayDeque<>(this.maxChatHistory);
        loadFromDisk();
    }

    public int getCapacity() {
        return capacity;
    }

    public Path getStorageFile() {
        return storageFile;
    }

    public boolean isDirty() {
        lock.readLock().lock();
        try {
            return dirty;
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Appends a single {@link MotionClip} to the ring buffer, evicting the oldest entry if full.
     */
    public void addClip(MotionClip clip) {
        if (clip == null) {
            return;
        }
        lock.writeLock().lock();
        try {
            appendClipLocked(clip);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Appends a batch of {@link MotionClip} entries under a single write lock acquisition.
     */
    public void addClips(Collection<MotionClip> clips) {
        if (clips == null || clips.isEmpty()) {
            return;
        }
        lock.writeLock().lock();
        try {
            for (MotionClip clip : clips) {
                if (clip != null) {
                    appendClipLocked(clip);
                }
            }
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void appendClipLocked(MotionClip clip) {
        ring[writeIndex] = clip;
        writeIndex = (writeIndex + 1) % capacity;
        if (count < capacity) {
            count++;
        }
        newSamplesSinceLastLearn++;
        dirty = true;
    }

    /**
     * Records a player food level observed when consuming an edible item.
     */
    public void recordEatObservation(int foodLevel) {
        int clamped = Math.max(0, Math.min(20, foodLevel));
        lock.writeLock().lock();
        try {
            while (eatFoodLevels.size() >= MAX_OBSERVATION_WINDOW) {
                eatFoodLevels.pollFirst();
            }
            eatFoodLevels.addLast(clamped);
            dirty = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Records a player's health ratio {@code [0.0, 1.0]} observed during a low-HP retreat.
     */
    public void recordRetreatObservation(double healthRatio) {
        if (!Double.isFinite(healthRatio)) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(1.0, healthRatio));
        lock.writeLock().lock();
        try {
            while (retreatHealthRatios.size() >= MAX_OBSERVATION_WINDOW) {
                retreatHealthRatios.pollFirst();
            }
            retreatHealthRatios.addLast(clamped);
            dirty = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Records one occurrence of a sanitized safe command (e.g. {@code "/spawn"}).
     */
    public void recordCommand(String command) {
        if (command == null || command.isBlank()) {
            return;
        }
        String normalized = command.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 64) {
            normalized = normalized.substring(0, 64);
        }
        lock.writeLock().lock();
        try {
            recordCommandLocked(normalized, 1);
            dirty = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void recordCommandLocked(String normalized, int delta) {
        if (delta <= 0) {
            return;
        }
        Integer existing = commandCounts.get(normalized);
        if (existing != null) {
            commandCounts.put(normalized, existing + delta);
            return;
        }
        if (commandCounts.size() >= MAX_TRACKED_COMMANDS) {
            // Evict the lowest-frequency (oldest tie-break) entry to keep the frequency map bounded.
            String evictKey = null;
            int minFreq = Integer.MAX_VALUE;
            for (Map.Entry<String, Integer> entry : commandCounts.entrySet()) {
                if (entry.getValue() < minFreq) {
                    minFreq = entry.getValue();
                    evictKey = entry.getKey();
                }
            }
            if (evictKey != null) {
                commandCounts.remove(evictKey);
            }
        }
        commandCounts.put(normalized, delta);
    }

    /**
     * Appends a sanitized chat snippet to the bounded recent chat buffer.
     */
    public void recordChatSnippet(String snippet) {
        if (snippet == null || snippet.isBlank()) {
            return;
        }
        String cleaned = snippet.trim();
        if (cleaned.length() > 140) {
            cleaned = cleaned.substring(0, 140);
        }
        lock.writeLock().lock();
        try {
            while (recentChatSnippets.size() >= maxChatHistory) {
                recentChatSnippets.pollFirst();
            }
            recentChatSnippets.addLast(cleaned);
            dirty = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<MotionClip> findNearest(ContextVector query, int k, String preferredActionTag) {
        if (query == null || k <= 0) {
            return List.of();
        }
        String tagFilter = (preferredActionTag != null && !preferredActionTag.isBlank())
                ? preferredActionTag.trim()
                : null;

        lock.readLock().lock();
        try {
            if (count == 0) {
                return List.of();
            }

            // Max-heap by squared distance so the farthest candidate in the top-k sits at peek() for O(1) eviction.
            PriorityQueue<ScoredClip> maxHeap = new PriorityQueue<>(k + 1,
                    Comparator.comparingDouble(ScoredClip::distanceSq)
                            .reversed()
                            .thenComparingInt(ScoredClip::order));

            int start = oldestIndexLocked();
            for (int i = 0; i < count; i++) {
                MotionClip clip = ring[(start + i) % capacity];
                if (clip == null) {
                    continue;
                }
                if (tagFilter != null && !clip.getActionTag().equalsIgnoreCase(tagFilter)) {
                    continue;
                }
                double distSq = query.distanceSquaredTo(clip.getContext());
                ScoredClip candidate = new ScoredClip(clip, distSq, i);
                if (maxHeap.size() < k) {
                    maxHeap.offer(candidate);
                } else if (maxHeap.peek() != null && distSq < maxHeap.peek().distanceSq()) {
                    maxHeap.poll();
                    maxHeap.offer(candidate);
                }
            }

            if (maxHeap.isEmpty()) {
                return List.of();
            }

            List<ScoredClip> sorted = new ArrayList<>(maxHeap);
            sorted.sort(Comparator.comparingDouble(ScoredClip::distanceSq)
                    .thenComparingInt(ScoredClip::order));

            List<MotionClip> result = new ArrayList<>(sorted.size());
            for (ScoredClip scored : sorted) {
                result.add(scored.clip());
            }
            return List.copyOf(result);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public Optional<MotionClip> sampleNearestWeighted(ContextVector query, int k, String preferredActionTag, Random random) {
        List<MotionClip> nearest = findNearest(query, k, preferredActionTag);
        if (nearest.isEmpty()) {
            return Optional.empty();
        }
        if (nearest.size() == 1) {
            return Optional.of(nearest.get(0));
        }

        double[] weights = new double[nearest.size()];
        double totalWeight = 0.0;
        for (int i = 0; i < nearest.size(); i++) {
            double dist = query.distanceTo(nearest.get(i).getContext());
            double w = 1.0 / (dist + WEIGHT_EPSILON);
            weights[i] = w;
            totalWeight += w;
        }

        Random rng = (random != null) ? random : ThreadLocalRandom.current();
        double target = rng.nextDouble() * totalWeight;
        double cumulative = 0.0;
        for (int i = 0; i < nearest.size(); i++) {
            cumulative += weights[i];
            if (target <= cumulative) {
                return Optional.of(nearest.get(i));
            }
        }
        return Optional.of(nearest.get(nearest.size() - 1));
    }

    @Override
    public BehaviorSummarySnapshot snapshotSummary() {
        lock.readLock().lock();
        try {
            Map<String, Integer> actionCounts = new HashMap<>();
            int movingClips = 0;
            int sprintJumpClips = 0;
            double combatStrafeSum = 0.0;
            int combatClips = 0;
            int idleFrames = 0;
            int idleLookFrames = 0;

            int start = oldestIndexLocked();
            for (int i = 0; i < count; i++) {
                MotionClip clip = ring[(start + i) % capacity];
                if (clip == null) {
                    continue;
                }
                String tag = clip.getActionTag();
                actionCounts.merge(tag, 1, Integer::sum);

                List<MotionClip.TickFrame> frames = clip.getFrames();
                if (frames.isEmpty()) {
                    continue;
                }

                boolean hasMove = false;
                boolean hasSprintJump = false;
                double clipStrafeSum = 0.0;
                boolean combatClip = isCombatTag(tag);
                boolean idleClip = isIdleTag(tag);

                for (MotionClip.TickFrame frame : frames) {
                    if (frame.sprinting()
                            || Math.abs(frame.forwardDelta()) > 1e-4f
                            || Math.abs(frame.strafeDelta()) > 1e-4f) {
                        hasMove = true;
                    }
                    if (frame.sprinting() && frame.jumping()) {
                        hasSprintJump = true;
                    }
                    if (combatClip) {
                        clipStrafeSum += Math.min(1.0, Math.abs(frame.strafeDelta()) / SPRINT_SPEED_REFERENCE);
                    }
                    if (idleClip) {
                        idleFrames++;
                        if (Math.abs(frame.deltaYaw()) > 0.5f || Math.abs(frame.deltaPitch()) > 0.5f) {
                            idleLookFrames++;
                        }
                    }
                }

                if (hasMove) {
                    movingClips++;
                    if (hasSprintJump) {
                        sprintJumpClips++;
                    }
                }
                if (combatClip) {
                    combatClips++;
                    combatStrafeSum += (clipStrafeSum / frames.size());
                }
            }

            double sprintJumpRate = (movingClips > 0) ? ((double) sprintJumpClips / movingClips) : 0.0;
            double combatStrafeIntensity = (combatClips > 0) ? (combatStrafeSum / combatClips) : 0.0;
            double idleLookFrequency = (idleFrames > 0) ? ((double) idleLookFrames / idleFrames) : 0.0;

            double avgEatFood = 0.0;
            if (!eatFoodLevels.isEmpty()) {
                long sum = 0L;
                for (int lvl : eatFoodLevels) {
                    sum += lvl;
                }
                avgEatFood = (double) sum / eatFoodLevels.size();
            }

            double avgRetreatRatio = 0.0;
            if (!retreatHealthRatios.isEmpty()) {
                double sum = 0.0;
                for (double r : retreatHealthRatios) {
                    sum += r;
                }
                avgRetreatRatio = sum / retreatHealthRatios.size();
            }

            Map<String, Integer> topCommands = buildTopCommandsLocked();
            List<String> recentChats = buildRecentChatsLocked();

            return new BehaviorSummarySnapshot(
                    count,
                    newSamplesSinceLastLearn,
                    sprintJumpRate,
                    combatStrafeIntensity,
                    idleLookFrequency,
                    avgEatFood,
                    eatFoodLevels.size(),
                    avgRetreatRatio,
                    retreatHealthRatios.size(),
                    actionCounts,
                    topCommands,
                    recentChats
            );
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public int size() {
        lock.readLock().lock();
        try {
            return count;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public int getNewSamplesSinceLastLearn() {
        lock.readLock().lock();
        try {
            return newSamplesSinceLastLearn;
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public void markProfileLearned() {
        lock.writeLock().lock();
        try {
            newSamplesSinceLastLearn = 0;
            dirty = true;
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Atomically writes the current ring buffer and statistics to {@link #getStorageFile()}.
     *
     * @return {@code true} if persistence succeeded
     */
    public boolean saveAtomically() {
        return saveAtomically(this.storageFile);
    }

    /**
     * Atomically writes the current ring buffer and statistics to {@code targetFile} via a sibling {@code .tmp} file.
     *
     * @return {@code true} if persistence succeeded
     */
    public boolean saveAtomically(Path targetFile) {
        Objects.requireNonNull(targetFile, "targetFile");

        final List<MotionClip> clipsSnapshot;
        final int newSamplesSnapshot;
        final List<Integer> eatSnapshot;
        final List<Double> retreatSnapshot;
        final List<Map.Entry<String, Integer>> cmdSnapshot;
        final List<String> chatSnapshot;

        lock.readLock().lock();
        try {
            clipsSnapshot = snapshotOrderedClipsLocked();
            newSamplesSnapshot = newSamplesSinceLastLearn;
            eatSnapshot = new ArrayList<>(eatFoodLevels);
            retreatSnapshot = new ArrayList<>(retreatHealthRatios);
            cmdSnapshot = new ArrayList<>(commandCounts.entrySet());
            chatSnapshot = new ArrayList<>(recentChatSnippets);
        } finally {
            lock.readLock().unlock();
        }

        Path absTarget = targetFile.toAbsolutePath();
        Path parent = absTarget.getParent();
        Path tempFile = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String baseName = absTarget.getFileName() != null ? absTarget.getFileName().toString() : DATA_FILE_NAME;
            tempFile = Files.createTempFile(parent, baseName + ".", ".tmp");

            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tempFile)))) {
                out.write(MAGIC_BYTES);
                out.writeInt(FORMAT_VERSION);
                out.writeInt(newSamplesSnapshot);

                out.writeInt(clipsSnapshot.size());
                for (MotionClip clip : clipsSnapshot) {
                    clip.writeTo(out);
                }

                out.writeInt(eatSnapshot.size());
                for (int lvl : eatSnapshot) {
                    out.writeInt(lvl);
                }

                out.writeInt(retreatSnapshot.size());
                for (double ratio : retreatSnapshot) {
                    out.writeDouble(ratio);
                }

                out.writeInt(cmdSnapshot.size());
                for (Map.Entry<String, Integer> entry : cmdSnapshot) {
                    out.writeUTF(entry.getKey());
                    out.writeInt(entry.getValue());
                }

                out.writeInt(chatSnapshot.size());
                for (String chat : chatSnapshot) {
                    out.writeUTF(chat);
                }
                out.flush();
            }

            try {
                Files.move(tempFile, absTarget, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, absTarget, StandardCopyOption.REPLACE_EXISTING);
            }

            lock.writeLock().lock();
            try {
                dirty = false;
            } finally {
                lock.writeLock().unlock();
            }
            return true;
        } catch (IOException e) {
            logger.log(Level.WARNING, "[LocalBehaviorBank] Failed to save behavior bank to " + absTarget + ": " + e.getMessage(), e);
            return false;
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    /**
     * Loads persisted clips and statistics from {@link #getStorageFile()}, resetting cleanly on corruption.
     *
     * @return {@code true} if an existing file was loaded cleanly, {@code false} if absent or corrupt
     */
    public boolean loadFromDisk() {
        return loadFromDisk(this.storageFile);
    }

    /**
     * Loads persisted clips and statistics from {@code sourceFile}, resetting cleanly with a warning on corruption.
     */
    public boolean loadFromDisk(Path sourceFile) {
        if (sourceFile == null || !Files.exists(sourceFile)) {
            return false;
        }

        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(sourceFile)))) {
            byte[] magic = in.readNBytes(MAGIC_BYTES.length);
            if (!Arrays.equals(magic, MAGIC_BYTES)) {
                throw new IOException("Invalid magic header");
            }
            int version = in.readInt();
            if (version != FORMAT_VERSION) {
                throw new IOException("Unsupported format version: " + version);
            }

            int loadedNewSamples = Math.max(0, in.readInt());

            int clipCount = validateCount(in.readInt(), "clipCount");
            List<MotionClip> loadedClips = new ArrayList<>(Math.min(clipCount, capacity));
            for (int i = 0; i < clipCount; i++) {
                loadedClips.add(MotionClip.readFrom(in));
            }

            int eatCount = validateCount(in.readInt(), "eatCount");
            List<Integer> loadedEats = new ArrayList<>(Math.min(eatCount, MAX_OBSERVATION_WINDOW));
            for (int i = 0; i < eatCount; i++) {
                loadedEats.add(Math.max(0, Math.min(20, in.readInt())));
            }

            int retreatCount = validateCount(in.readInt(), "retreatCount");
            List<Double> loadedRetreats = new ArrayList<>(Math.min(retreatCount, MAX_OBSERVATION_WINDOW));
            for (int i = 0; i < retreatCount; i++) {
                double ratio = in.readDouble();
                if (Double.isFinite(ratio)) {
                    loadedRetreats.add(Math.max(0.0, Math.min(1.0, ratio)));
                }
            }

            int cmdCount = validateCount(in.readInt(), "cmdCount");
            Map<String, Integer> loadedCmds = new LinkedHashMap<>();
            for (int i = 0; i < cmdCount; i++) {
                String cmd = in.readUTF();
                int freq = in.readInt();
                if (cmd != null && !cmd.isBlank() && freq > 0) {
                    loadedCmds.put(cmd.trim().toLowerCase(Locale.ROOT), freq);
                }
            }

            int chatCount = validateCount(in.readInt(), "chatCount");
            List<String> loadedChats = new ArrayList<>(Math.min(chatCount, maxChatHistory));
            for (int i = 0; i < chatCount; i++) {
                String msg = in.readUTF();
                if (msg != null && !msg.isBlank()) {
                    loadedChats.add(msg);
                }
            }

            lock.writeLock().lock();
            try {
                resetLocked();
                int startClip = Math.max(0, loadedClips.size() - capacity);
                for (int i = startClip; i < loadedClips.size(); i++) {
                    MotionClip clip = loadedClips.get(i);
                    if (clip != null) {
                        ring[writeIndex] = clip;
                        writeIndex = (writeIndex + 1) % capacity;
                        if (count < capacity) {
                            count++;
                        }
                    }
                }
                newSamplesSinceLastLearn = loadedNewSamples;

                int startEat = Math.max(0, loadedEats.size() - MAX_OBSERVATION_WINDOW);
                for (int i = startEat; i < loadedEats.size(); i++) {
                    eatFoodLevels.addLast(loadedEats.get(i));
                }

                int startRetreat = Math.max(0, loadedRetreats.size() - MAX_OBSERVATION_WINDOW);
                for (int i = startRetreat; i < loadedRetreats.size(); i++) {
                    retreatHealthRatios.addLast(loadedRetreats.get(i));
                }

                for (Map.Entry<String, Integer> entry : loadedCmds.entrySet()) {
                    recordCommandLocked(entry.getKey(), entry.getValue());
                }

                int startChat = Math.max(0, loadedChats.size() - maxChatHistory);
                for (int i = startChat; i < loadedChats.size(); i++) {
                    recentChatSnippets.addLast(loadedChats.get(i));
                }

                dirty = false;
            } finally {
                lock.writeLock().unlock();
            }
            return true;
        } catch (EOFException e) {
            logger.warning("[LocalBehaviorBank] Truncated behavior bank file at " + sourceFile + "; resetting cleanly.");
            resetCleanly();
            return false;
        } catch (IOException e) {
            logger.warning("[LocalBehaviorBank] Corrupt behavior bank file at " + sourceFile + " (" + e.getMessage() + "); resetting cleanly.");
            resetCleanly();
            return false;
        }
    }

    /**
     * Clears all stored clips and statistics.
     */
    public void resetCleanly() {
        lock.writeLock().lock();
        try {
            resetLocked();
            dirty = false;
        } finally {
            lock.writeLock().unlock();
        }
    }

    private void resetLocked() {
        Arrays.fill(ring, null);
        writeIndex = 0;
        count = 0;
        newSamplesSinceLastLearn = 0;
        eatFoodLevels.clear();
        retreatHealthRatios.clear();
        commandCounts.clear();
        recentChatSnippets.clear();
    }

    private int oldestIndexLocked() {
        return (count < capacity) ? 0 : writeIndex;
    }

    private List<MotionClip> snapshotOrderedClipsLocked() {
        List<MotionClip> clips = new ArrayList<>(count);
        int start = oldestIndexLocked();
        for (int i = 0; i < count; i++) {
            MotionClip clip = ring[(start + i) % capacity];
            if (clip != null) {
                clips.add(clip);
            }
        }
        return clips;
    }

    private Map<String, Integer> buildTopCommandsLocked() {
        if (commandCounts.isEmpty() || maxCommandSamplesPerBatch <= 0) {
            return Map.of();
        }
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(commandCounts.entrySet());
        entries.sort(Map.Entry.<String, Integer>comparingByValue().reversed()
                .thenComparing(Map.Entry.comparingByKey()));
        int limit = Math.min(maxCommandSamplesPerBatch, entries.size());
        Map<String, Integer> top = new LinkedHashMap<>(limit);
        for (int i = 0; i < limit; i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            top.put(entry.getKey(), entry.getValue());
        }
        return Collections.unmodifiableMap(top);
    }

    private List<String> buildRecentChatsLocked() {
        if (recentChatSnippets.isEmpty() || maxChatSamplesPerBatch <= 0) {
            return List.of();
        }
        List<String> all = new ArrayList<>(recentChatSnippets);
        int start = Math.max(0, all.size() - maxChatSamplesPerBatch);
        return List.copyOf(all.subList(start, all.size()));
    }

    private static int validateCount(int value, String fieldName) throws IOException {
        if (value < 0 || value > MAX_SERIALIZED_RECORDS) {
            throw new IOException("Invalid " + fieldName + ": " + value);
        }
        return value;
    }

    private static boolean isCombatTag(String tag) {
        if (tag == null) {
            return false;
        }
        String upper = tag.toUpperCase(Locale.ROOT);
        return "ATTACK".equals(upper) || upper.startsWith("COMBAT");
    }

    private static boolean isIdleTag(String tag) {
        if (tag == null) {
            return false;
        }
        String upper = tag.toUpperCase(Locale.ROOT);
        return "IDLE".equals(upper) || "LOOK_AROUND".equals(upper);
    }

    private record ScoredClip(MotionClip clip, double distanceSq, int order) {}
}
