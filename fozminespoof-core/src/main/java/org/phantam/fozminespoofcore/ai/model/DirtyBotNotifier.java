package org.phantam.fozminespoofcore.ai.model;

import org.bukkit.entity.Player;

/**
 * Decoupling callback used by listeners or reflexes to mark a bot dirty for immediate re-evaluation.
 */
public interface DirtyBotNotifier {

    void markDirty(Player bot, String reason);
}
