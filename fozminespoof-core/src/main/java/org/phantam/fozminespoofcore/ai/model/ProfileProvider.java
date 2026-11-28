package org.phantam.fozminespoofcore.ai.model;

/**
 * Decoupling interface supplying the active {@link ServerBehaviorProfile}.
 */
public interface ProfileProvider {

    ServerBehaviorProfile getCurrentProfile();
}
