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

public class RemoveCommand implements SubCommand {

    private final FozmineSpoofCore plugin;

    public RemoveCommand(FozmineSpoofCore plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "remove";
    }

    @Override
    public String getDescription() {
        return "Permanently delete a fake player from the system and database";
    }

    @Override
    public String getSyntax() {
        return "/spoof remove <name>";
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
        DebugLogger.log(plugin.getLogger(), "RemoveCommand: removing bot %s by %s", name, sender.getName());

        FakePlayerData data = plugin.getFakePlayerManager().getBotData(name);
        if (data == null) {
            sender.sendMessage(messages.getMessage("bot.not-found").replace("%fakeplayer_name%", name));
            DebugLogger.log(plugin.getLogger(), "RemoveCommand: bot %s not found", name);
            return;
        }

        String canonicalName = data.getName();
        boolean removed = plugin.getFakePlayerManager().removeBot(canonicalName);
        if (removed) {
            sender.sendMessage(messages.getMessage("bot.remove-success").replace("%fakeplayer_name%", canonicalName));
            DebugLogger.log(plugin.getLogger(), "RemoveCommand: bot %s removed", canonicalName);
        } else {
            sender.sendMessage(messages.getOnlyMessage("system.prefix") + "§cFailed to remove " + canonicalName + ". Check console logs.");
            DebugLogger.log(plugin.getLogger(), "RemoveCommand: bot %s removal failed", canonicalName);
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
