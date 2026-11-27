package org.phantam.fozminespoofcore.commands.subcommands;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.MessageManager;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class SpawnCommand implements SubCommand {

    private final FozmineSpoofCore plugin;

    public SpawnCommand(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "spawn";
    }

    @Override
    public String getDescription() {
        return "Spawn a fake player or multiple bots";
    }

    @Override
    public String getSyntax() {
        return "/spoof spawn <name|*|number>";
    }

    @Override
    public String getPermission() {
        return "fozminespoof.admin";
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        MessageManager messages = plugin.getConfigManager().getMessages();

        if (args.length < 2) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cInvalid syntax! Use: " + getSyntax());
            return;
        }

        String input = args[1];
        DebugLogger.log(plugin.getLogger(), "SpawnCommand: input=%s by %s", input, sender.getName());

        if (input.equals("*")) {
            spawnBulk(sender, -1);
            return;
        }

        // Check for a matching registered bot name BEFORE interpreting numeric input as a bulk count
        FakePlayerData existingBot = plugin.getFakePlayerManager().getBotData(input);
        if (existingBot != null) {
            spawnSingle(sender, existingBot.getName());
            return;
        }

        int count = parseAmount(input);
        if (count > 0) {
            spawnBulk(sender, count);
            return;
        }

        spawnSingle(sender, input);
    }

    private void spawnSingle(CommandSender sender, String name) {
        MessageManager messages = plugin.getConfigManager().getMessages();
        DebugLogger.log(plugin.getLogger(), "SpawnCommand: spawning single bot %s", name);

        if (name.length() > 16) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cBot name cannot exceed 16 characters!");
            return;
        }

        int maxPlayers = Bukkit.getMaxPlayers();
        int onlinePlayers = Bukkit.getOnlinePlayers().size();
        if (onlinePlayers >= maxPlayers) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cServer is full! Cannot spawn more bots.");
            return;
        }

        FakePlayerData data = plugin.getFakePlayerManager().getBotData(name);
        if (data == null) {
            sender.sendMessage(messages.getMessage("bot.not-found").replace("%fakeplayer_name%", name));
            DebugLogger.log(plugin.getLogger(), "SpawnCommand: bot %s not in database", name);
            return;
        }

        String canonicalName = data.getName();
        if (plugin.getFakePlayerManager().isBotOnline(canonicalName)) {
            sender.sendMessage(messages.getMessage("bot.already-spawned").replace("%fakeplayer_name%", canonicalName));
            DebugLogger.log(plugin.getLogger(), "SpawnCommand: bot %s already online", canonicalName);
            return;
        }

        sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§eSpawning bot " + canonicalName + "...");

        plugin.getFakePlayerManager().spawnBotAsync(canonicalName, success -> {
            if (Boolean.TRUE.equals(success)) {
                sender.sendMessage(messages.getMessage("bot.spawn-success").replace("%fakeplayer_name%", canonicalName));
                DebugLogger.log(plugin.getLogger(), "SpawnCommand: bot %s spawned successfully", canonicalName);
            } else {
                sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cFailed to spawn " + canonicalName + ". Check console logs.");
                DebugLogger.log(plugin.getLogger(), "SpawnCommand: bot %s spawn failed", canonicalName);
            }
        });
    }

    private void spawnBulk(CommandSender sender, int limit) {
        MessageManager messages = plugin.getConfigManager().getMessages();

        int maxPlayers = Bukkit.getMaxPlayers();
        int currentOnline = Bukkit.getOnlinePlayers().size();
        int availableSlots = maxPlayers - currentOnline;

        if (availableSlots <= 0) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cServer is full (" + currentOnline + "/" + maxPlayers + ")! Cannot spawn bots.");
            return;
        }

        List<String> offline = plugin.getFakePlayerManager().getAllDatabaseBots().stream()
                .map(FakePlayerData::getName)
                .filter(Objects::nonNull)
                .filter(name -> name.length() <= 16)
                .filter(name -> !plugin.getFakePlayerManager().isBotOnline(name))
                .collect(Collectors.toList());

        DebugLogger.log(plugin.getLogger(), "SpawnCommand: bulk spawn requested=%d, offline bots=%d, availableSlots=%d", limit, offline.size(), availableSlots);

        if (offline.isEmpty()) {
            sender.sendMessage(messages.getMessage("bot.already-spawned").replace("%fakeplayer_name%", "All bots"));
            return;
        }

        int spawnTargetCount = offline.size();
        if (limit > 0) {
            spawnTargetCount = Math.min(limit, offline.size());
        }

        if (spawnTargetCount > availableSlots) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") +
                    "§eOnly §a" + availableSlots + " §eslot(s) remaining on the server (" + currentOnline + "/" + maxPlayers + "). Adjusting spawn amount to §a" + availableSlots + "§e.");
            spawnTargetCount = availableSlots;
        }

        Collections.shuffle(offline);
        List<String> finalQueueList = new ArrayList<>(offline.subList(0, spawnTargetCount));

        sender.sendMessage(messages.getOnlyMessage("system.prefix") +
                "§aStarting spawn queue for §e" + finalQueueList.size() + " §abots...");

        Queue<String> queue = new LinkedList<>(finalQueueList);
        AtomicInteger remaining = new AtomicInteger(finalQueueList.size());
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        AtomicBoolean summarySent = new AtomicBoolean(false);

        processQueue(sender, queue, remaining, successCount, failCount, summarySent, messages);
    }

    private void processQueue(CommandSender sender, Queue<String> queue, AtomicInteger remaining,
                              AtomicInteger successCount, AtomicInteger failCount,
                              AtomicBoolean summarySent, MessageManager messages) {
        if (queue.isEmpty()) {
            return;
        }

        if (!plugin.isEnabled() || Bukkit.getOnlinePlayers().size() >= Bukkit.getMaxPlayers()) {
            int skipped = queue.size();
            queue.clear();
            if (remaining.addAndGet(-skipped) <= 0) {
                sendBulkSummary(sender, successCount, failCount, summarySent, messages);
            }
            return;
        }

        String next = queue.poll();
        if (next != null && !plugin.getFakePlayerManager().isBotOnline(next)) {
            plugin.getFakePlayerManager().spawnBotAsync(next, success -> {
                if (Boolean.TRUE.equals(success)) {
                    successCount.incrementAndGet();
                    if (plugin.getConfigManager().isDebug()) {
                        sender.sendMessage(" §7-> §e" + next + " §a(Success)");
                    }
                } else {
                    failCount.incrementAndGet();
                    if (plugin.getConfigManager().isDebug()) {
                        sender.sendMessage(" §7-> §e" + next + " §c(Failed)");
                    }
                }
                if (remaining.decrementAndGet() <= 0) {
                    sendBulkSummary(sender, successCount, failCount, summarySent, messages);
                }
            });
        } else if (remaining.decrementAndGet() <= 0) {
            sendBulkSummary(sender, successCount, failCount, summarySent, messages);
        }

        if (!queue.isEmpty() && plugin.isEnabled()) {
            long delayTicks = Math.max(1L, plugin.getConfigManager().getJoinQuitIntervalTicks());
            Bukkit.getScheduler().runTaskLater(plugin, () ->
                    processQueue(sender, queue, remaining, successCount, failCount, summarySent, messages), delayTicks);
        }
    }

    private void sendBulkSummary(CommandSender sender, AtomicInteger successCount, AtomicInteger failCount,
                                 AtomicBoolean summarySent, MessageManager messages) {
        if (summarySent.compareAndSet(false, true)) {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") +
                    "§a| Completed! Success: §e" + successCount.get() +
                    " §a, Failed: §c" + failCount.get());
            DebugLogger.log(plugin.getLogger(), "SpawnCommand: bulk spawn completed, success=%d, fail=%d",
                    successCount.get(), failCount.get());
        }
    }

    private int parseAmount(String input) {
        try {
            int val = Integer.parseInt(input);
            return (val > 0) ? val : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 2) {
            String input = args[1].toLowerCase(Locale.ROOT);
            List<String> suggestions = new ArrayList<>();
            if ("*".startsWith(input)) suggestions.add("*");
            if (input.isEmpty()) suggestions.add("<number>");

            suggestions.addAll(plugin.getFakePlayerManager().getAllDatabaseBots().stream()
                    .map(FakePlayerData::getName)
                    .filter(Objects::nonNull)
                    .filter(name -> name.length() <= 16)
                    .filter(name -> !plugin.getFakePlayerManager().isBotOnline(name))
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                    .collect(Collectors.toList()));
            return suggestions;
        }
        return Collections.emptyList();
    }
}
