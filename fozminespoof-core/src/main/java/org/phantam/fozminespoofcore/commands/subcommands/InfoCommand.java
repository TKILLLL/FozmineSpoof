package org.phantam.fozminespoofcore.commands.subcommands;

import org.bukkit.command.CommandSender;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.config.MessageManager;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

public class InfoCommand implements SubCommand {

    private final FozmineSpoofCore plugin;

    public InfoCommand(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "info";
    }

    @Override
    public String getDescription() {
        return "Show detailed information of a fake player";
    }

    @Override
    public String getSyntax() {
        return "/spoof info <name>";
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

        String name = args[1];
        DebugLogger.log(plugin.getLogger(), "InfoCommand: querying bot %s by %s", name, sender.getName());

        FakePlayerData data = plugin.getFakePlayerManager().getBotData(name);
        if (data == null) {
            sender.sendMessage(messages.getMessage("bot.not-found").replace("%fakeplayer_name%", name));
            DebugLogger.log(plugin.getLogger(), "InfoCommand: bot %s not found", name);
            return;
        }

        boolean online = plugin.getFakePlayerManager().isBotOnline(data.getName());
        String statusKey = online ? "bot.status-online" : "bot.status-offline";
        String status = messages.getOnlyMessage(statusKey);
        if (status.startsWith("§cMissing")) {
            status = online ? "§aONLINE" : "§cOFFLINE";
        }

        DebugLogger.log(plugin.getLogger(), "InfoCommand: displaying info for %s (online=%s)", data.getName(), online);

        List<String> lines = messages.getMessageList("bot.info-format");
        if (lines.size() == 1 && lines.get(0).startsWith("§cMissing")) {
            sender.sendMessage("§6=== FAKE PLAYER INFORMATION ===");
            sender.sendMessage("§e• Name: §b" + data.getName());
            sender.sendMessage("§e• UUID: §7" + data.getUuid());
            sender.sendMessage("§e• Status: " + status);
            sender.sendMessage("§e• World: §7" + data.getWorldName());
            sender.sendMessage("§e• Location: §7" + String.format(Locale.ROOT, "%.2f, %.2f, %.2f", data.getX(), data.getY(), data.getZ()));
            sender.sendMessage("§e• Rotation: §7Yaw=" + String.format(Locale.ROOT, "%.1f", data.getYaw())
                    + " Pitch=" + String.format(Locale.ROOT, "%.1f", data.getPitch()));
            return;
        }

        String xStr = String.format(Locale.ROOT, "%.2f", data.getX());
        String yStr = String.format(Locale.ROOT, "%.2f", data.getY());
        String zStr = String.format(Locale.ROOT, "%.2f", data.getZ());
        String yawStr = String.format(Locale.ROOT, "%.1f", data.getYaw());
        String pitchStr = String.format(Locale.ROOT, "%.1f", data.getPitch());

        for (String line : lines) {
            sender.sendMessage(line
                    .replace("%fakeplayer_name%", data.getName())
                    .replace("%status_formatted%", status)
                    .replace("%uuid%", String.valueOf(data.getUuid()))
                    .replace("%world%", String.valueOf(data.getWorldName()))
                    .replace("%x%", xStr)
                    .replace("%y%", yStr)
                    .replace("%z%", zStr)
                    .replace("%yaw%", yawStr)
                    .replace("%pitch%", pitchStr));
        }
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String[] args) {
        if (args.length == 2) {
            String input = args[1].toLowerCase(Locale.ROOT);
            return plugin.getFakePlayerManager().getAllDatabaseBots().stream()
                    .map(FakePlayerData::getName)
                    .filter(Objects::nonNull)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(input))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
