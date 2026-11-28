package org.phantam.fozminespoofcore.ai.model;

import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * Read/query decoupling view over the recorded human motion clip bank.
 */
public interface BehaviorBankView {

    List<MotionClip> findNearest(ContextVector query, int k, String preferredActionTag);

    Optional<MotionClip> sampleNearestWeighted(ContextVector query, int k, String preferredActionTag, Random random);

    BehaviorSummarySnapshot snapshotSummary();

    int size();

    int getNewSamplesSinceLastLearn();

    void markProfileLearned();
}
