# 🏗️ FozmineSpoof Architecture Documentation

Welcome to the internal architecture guide for **FozmineSpoof**. This document explains the high-level design, threading model, data flow, lifecycle management, and multi-version NMS bridge implementation.

---

## 📌 1. High-Level Overview

FozmineSpoof is designed around a **Performance-First Architecture**. It maintains high server TPS by completely isolating NPC entity processing from standard Minecraft player ticking routines.

```text
+-----------------------------------------------------------------------+
|                           Minecraft Server                            |
+-----------------------------------------------------------------------+
                                    |
            +-----------------------+-----------------------+
            |                                               |
  [ Real Player Events ]                         [ Proxy Network Sync ]
            |                                               |
            v                                               v
+-----------------------------------------------------------------------+
|                     FozmineSpoof Core Subsystems                      |
|                                                                       |
| +--------------------+   +-------------------+   +--------------+     |
| | FakePlayerManager  |   |  BotLifecycleMgr  |   | Chat Engine  |     |
| | (RAM Cache O(1))   |   |  (Auto-Scaling)   |   | (AI / Config)|     |
| +--------------------+   +-------------------+   +--------------+     |
+-----------------------------------------------------------------------+
            |                                               |
            v                                               v
+------------------------------+   +------------------------------------+
|  Database Layer (HikariCP)   |   | Versioned NMS Bridge Abstraction   |
|  (MySQL / SQLite WAL Mode)   |   | (:fozminespoof-v*)                 |
+------------------------------+   +------------------------------------+
```

---

## 🧩 2. Module Breakdown

| Module | Responsibility |
| :--- | :--- |
| `:fozminespoof-api` | Public interfaces (`FozminespoofApi`, `IFakePlayerDatabase`, `IBotAction`, `FakePlayerData`, `FozmineSpoofProvider`). Pure API with zero NMS dependencies. |
| `:fozminespoof-core` | Core business logic, commands, AI chat engine, lifecycle management, database layer, configuration managers, and event listeners. |
| `:fozminespoof-v1_19_4` | NMS bridge implementation for Minecraft 1.19.4. |
| `:fozminespoof-v1_20_1` | NMS bridge implementation for Minecraft 1.20 and 1.20.1. |
| `:fozminespoof-v1_20_2` | NMS bridge implementation for Minecraft 1.20.2. |
| `:fozminespoof-v1_20_4` | NMS bridge implementation for Minecraft 1.20.3 and 1.20.4. |
| `:fozminespoof-v1_20_6` | NMS bridge implementation for Minecraft 1.20.5 and 1.20.6. |
| `:fozminespoof-v1_21_1` | NMS bridge implementation for Minecraft 1.21 and 1.21.1. |
| `:fozminespoof-v1_21_4` | NMS bridge implementation for Minecraft 1.21.2, 1.21.3, and 1.21.4. |
| `:fozminespoof-v1_21_11` | NMS bridge implementation for Minecraft 1.21.11. |
| `:fozminespoof-v26_1_1` | Next-generation NMS bridge implementation for Minecraft 26.1.1. |
| `:fozminespoof-v26_2` | Next-generation NMS bridge implementation for Minecraft 26.2. |

---

## ⚡ 3. Threading & Performance Model

1. **Zero-Tick NPC Entities (`FakeServerPlayer`):**
   * Overrides `ServerPlayer#tick()` to bypass hunger, potion, AI pathfinding, and movement ticks.
   * Completely eliminates CPU overhead per bot.

2. **RAM Caching & Registry (`FakePlayerRegistry`):**
   * All active bot entities and data are held in a single thread-safe `ConcurrentHashMap` mapping bot names (case-insensitive) to immutable `(FakePlayerData, Player)` entries.
   * Prevents torn reads and guarantees **O(1)** lookup without disk I/O.

3. **Asynchronous I/O Pipeline:**
   * **Database:** Dedicated single-thread daemon workers (`FozmineSpoof-MySQL-Writer` / `FozmineSpoof-SQLite-Worker`) handle all writes asynchronously. SQLite runs with `WAL` mode and `timeout = 10000` to prevent concurrency lockouts.
   * **AI Engine & Translation:** LLM completions (OpenAI, Gemini, Ollama) and translation queries run via asynchronous `CompletableFuture` HTTP clients without stalling the server tick.
   * **Main Thread Safety:** Entity spawning, despawning, and Bukkit event dispatching always run on the server's main thread.

---

## 🔄 4. Lifecycle Management

1. **Startup (`onEnable`):**
   * Detects server version via `NMSBridgeLoader` and instantiates the matching NMS bridge.
   * Initializes database managers, connection pools, and table schemas.
   * Loads configurations into immutable memory snapshots.
   * Pre-loads bot data from the database into RAM cache.
   * Schedules recurring tasks: `KeepAliveTask`, `PingJitterTask`, `ProxySyncTask`, `ChatTickerTask`, and `DeathAdvancementSimulator`.
   * Automatically heals active bot states: bots marked active in the database are spawned onto the main thread with staggered cadence.

2. **Shutdown (`onDisable`):**
   * Cancels all scheduled Bukkit tasks.
   * Shuts down `BotLifecycleManager` (cancelling pending delayed spawns and queues).
   * Despawns all online bot entities cleanly and resets rank attachments and ping jitter entries.
   * Shuts down `SkinManager` HTTP executor and flushes caches.
   * Drains pending database writes and closes connection pools.
   * Unregisters API provider instance.

---

## 🔌 5. Developer API Hooking

External plugins can interact with FozmineSpoof via `FozmineSpoofProvider`:

```java
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.phantam.fozminespoofapi.FozmineSpoofProvider;
import org.phantam.fozminespoofapi.FozminespoofApi;
import java.util.UUID;

public class MyPluginHook {

    public void spawnBotExample(String botName, UUID uuid, Location location) {
        if (FozmineSpoofProvider.isRegistered()) {
            FozminespoofApi api = FozmineSpoofProvider.get();

            // Spawn fake player entity
            Player fakePlayer = api.spawnPlayer(botName, uuid, location, false);

            // Broadcast NMS-level chat
            api.broadcastNMSChat(fakePlayer, "&aHello everyone!");
        }
    }
}
```
