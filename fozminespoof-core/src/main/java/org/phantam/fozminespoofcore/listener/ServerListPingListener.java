package org.phantam.fozminespoofcore.listener;

import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;

/**
 * Safely registers the Paper server list ping listener only when Paper's API is present.
 * Contains zero Paper imports so Spigot/CraftBukkit servers never fail with {@link NoClassDefFoundError}.
 */
public final class ServerListPingListener {

    private static final String PAPER_PING_EVENT_CLASS =
            "com.destroystokyo.paper.event.server.PaperServerListPingEvent";

    private ServerListPingListener() {
        throw new UnsupportedOperationException("Utility class");
    }

    public static void registerIfSupported(FozmineSpoofCore plugin) {
        if (plugin == null) {
            return;
        }
        try {
            Class.forName(PAPER_PING_EVENT_CLASS);
            PaperServerListPingListener.register(plugin);
            DebugLogger.log(plugin.getLogger(), "ServerListPingListener: Registered Paper server list ping listener.");
        } catch (ClassNotFoundException | NoClassDefFoundError e) {
            DebugLogger.log(plugin.getLogger(),
                    "ServerListPingListener: PaperServerListPingEvent unavailable (non-Paper server); skipping Paper ping hook.");
        }
    }
}
