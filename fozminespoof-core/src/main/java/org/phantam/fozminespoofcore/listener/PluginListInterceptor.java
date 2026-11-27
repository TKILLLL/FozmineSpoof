package org.phantam.fozminespoofcore.listener;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.Plugin;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.config.ConfigManager;
import org.phantam.fozminespoofcore.utils.ColorUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Intercepts plugin-related commands from both players and console to mask plugin information.
 * Enforces standard Bukkit permissions and outputs realistic Spigot/Paper formatting.
 */
public class PluginListInterceptor implements Listener {

    private static final Set<String> LIST_COMMANDS = Set.of(
            "plugins", "pl",
            "bukkit:plugins", "bukkit:pl",
            "paper:plugins", "paper:pl"
    );

    private static final Set<String> DETAIL_COMMANDS = Set.of(
            "version", "ver", "about", "icanhasbukkit",
            "bukkit:version", "bukkit:ver", "bukkit:about",
            "paper:version", "paper:ver", "paper:about"
    );

    private final ConfigManager configManager;
    private final Plugin ownPlugin;

    record PluginEntry(String name, boolean enabled) {}

    public PluginListInterceptor(ConfigManager configManager, Plugin ownPlugin) {
        this.configManager = configManager;
        this.ownPlugin = ownPlugin;
        DebugLogger.log(Bukkit.getLogger(), "PluginListInterceptor: initialized, ownPlugin=%s", ownPlugin.getName());
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        processCommand(event.getPlayer(), event.getMessage(), event);
    }

    @EventHandler(ignoreCancelled = true)
    public void onConsoleCommand(ServerCommandEvent event) {
        processCommand(event.getSender(), event.getCommand(), event);
    }

    private void processCommand(CommandSender sender, String fullCommand, Cancellable event) {
        if (!configManager.isFakePluginEnable() || sender == null || fullCommand == null) {
            return;
        }

        String cleaned = stripLeadingSlashes(fullCommand.trim());
        if (cleaned.isEmpty()) return;

        String[] parts = cleaned.split("\\s+");
        String baseCmd = parts[0].toLowerCase(Locale.ROOT);

        if (isListCommand(baseCmd)) {
            if (!sender.hasPermission("bukkit.command.plugins")) {
                return;
            }
            event.setCancelled(true);
            String fakeName = configManager.getFakePluginName();
            sender.sendMessage(buildPluginList(fakeName));
            return;
        }

        if (isDetailCommand(baseCmd) && parts.length > 1) {
            if (!sender.hasPermission("bukkit.command.version")) {
                return;
            }
            String targetPlugin = parts[1];
            String realName = ownPlugin.getName();
            String fakeName = configManager.getFakePluginName();

            if (realName != null && targetPlugin.equalsIgnoreCase(realName)) {
                event.setCancelled(true);
                sender.sendMessage("This server is not running any plugin by that name.");
                sender.sendMessage("Use /plugins to get a list of plugins.");
                return;
            }

            if (fakeName != null && !fakeName.isBlank() && targetPlugin.equalsIgnoreCase(fakeName)) {
                event.setCancelled(true);
                sendFakePluginDetails(sender);
                return;
            }
        }

        String customFakeCmd = configManager.getFakePluginCommand();
        if (matchesCustomFakeCommand(baseCmd, customFakeCmd)) {
            event.setCancelled(true);
            sendFakePluginDetails(sender);
        }
    }

    static boolean isListCommand(String baseCmd) {
        return baseCmd != null && LIST_COMMANDS.contains(baseCmd.toLowerCase(Locale.ROOT));
    }

    static boolean isDetailCommand(String baseCmd) {
        return baseCmd != null && DETAIL_COMMANDS.contains(baseCmd.toLowerCase(Locale.ROOT));
    }

    static boolean matchesCustomFakeCommand(String baseCmd, String configuredFakeCommand) {
        if (baseCmd == null || configuredFakeCommand == null || configuredFakeCommand.isBlank()) {
            return false;
        }
        String normalized = stripLeadingSlashes(configuredFakeCommand.trim()).toLowerCase(Locale.ROOT);
        return !normalized.isEmpty() && baseCmd.toLowerCase(Locale.ROOT).equals(normalized);
    }

    static String stripLeadingSlashes(String text) {
        if (text == null) return "";
        int i = 0;
        while (i < text.length() && text.charAt(i) == '/') {
            i++;
        }
        return text.substring(i);
    }

    private String buildPluginList(String fakeName) {
        String displayFakeName = (fakeName != null && !fakeName.isBlank()) ? fakeName : "Plugin";
        Plugin[] plugins = Bukkit.getPluginManager().getPlugins();

        List<PluginEntry> entries = new ArrayList<>(plugins.length);
        for (Plugin plugin : plugins) {
            boolean isOwn = plugin.equals(ownPlugin);
            String name = isOwn ? displayFakeName : plugin.getName();
            boolean isEnabled = isOwn || plugin.isEnabled();
            entries.add(new PluginEntry(name != null ? name : "Unknown", isEnabled));
        }
        return formatPluginList(entries);
    }

    static String formatPluginList(List<PluginEntry> entries) {
        List<PluginEntry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator.comparing(PluginEntry::name, String.CASE_INSENSITIVE_ORDER));

        String pluginNames = sorted.stream()
                .map(entry -> (entry.enabled() ? "&a" : "&c") + entry.name())
                .collect(Collectors.joining("&f, "));

        return ColorUtils.colorize("&fPlugins &7(&a" + sorted.size() + "&7): &r" + pluginNames);
    }

    private void sendFakePluginDetails(CommandSender sender) {
        String name = configManager.getFakePluginName();
        String version = configManager.getFakePluginVersion();
        String description = configManager.getFakePluginDescription();
        List<String> authors = configManager.getFakePluginAuthors();

        String authorsString = (authors != null && !authors.isEmpty()) ? String.join(", ", authors) : "";

        sender.sendMessage(ColorUtils.colorize("&a" + (name != null ? name : "Plugin")
                + " &fversion &a" + (version != null ? version : "1.0.0")));
        if (description != null && !description.isBlank()) {
            sender.sendMessage(ColorUtils.colorize("&7" + description));
        }
        if (!authorsString.isBlank()) {
            sender.sendMessage(ColorUtils.colorize("&fAuthors: &6" + authorsString));
        }
    }
}
