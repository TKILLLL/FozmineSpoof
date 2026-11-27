package org.phantam.fozminespoofcore.listener;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.chat.BotChatProcessor;
import org.phantam.fozminespoofcore.chat.BotSelector;
import org.phantam.fozminespoofcore.chat.TranslatorService;
import org.phantam.fozminespoofcore.config.ChatConfig;
import org.phantam.fozminespoofcore.config.InteractionConfig;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

public class InteractiveChatListener implements Listener {

    private final FozmineSpoofCore plugin;
    @SuppressWarnings("unused")
    private final BotSelector botSelector;
    private final BotChatProcessor chatProcessor;
    @SuppressWarnings("unused")
    private final TranslatorService translator;

    private final Map<String, Long> globalCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Long>> playerCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Long>> playerReplyCache = new ConcurrentHashMap<>();

    public InteractiveChatListener(FozmineSpoofCore plugin, BotSelector botSelector,
                                   BotChatProcessor chatProcessor, TranslatorService translator) {
        this.plugin = plugin;
        this.botSelector = botSelector;
        this.chatProcessor = chatProcessor;
        this.translator = translator;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        if (!plugin.isEnabled()) {
            return;
        }

        ChatConfig chatConfig = plugin.getConfigManager().getChatConfig();
        if (chatConfig == null || !chatConfig.isEnabled() || "ai".equalsIgnoreCase(chatConfig.getMode())) {
            return;
        }

        var interactiveConfig = plugin.getInteractiveMessageConfig();
        if (interactiveConfig == null || !interactiveConfig.isEnabled()) {
            return;
        }

        Player player = event.getPlayer();
        if (player == null) return;

        String name = player.getName();
        if ((plugin.getBridge() != null && plugin.getBridge().isFakePlayer(player.getUniqueId()))
                || player.hasMetadata("NPC")
                || plugin.getFakePlayerManager().isBotOnline(name)) {
            return;
        }

        String rawMessage = event.getMessage();
        if (rawMessage == null || rawMessage.isBlank()) return;

        String cleanedMessage = StringUtils.cleanMessage(rawMessage);
        if (cleanedMessage.isBlank()) return;

        long now = System.currentTimeMillis();
        UUID playerUuid = player.getUniqueId();
        ZoneId zoneId = resolveActiveZoneId();

        // Thread-safe bot mention detection via FakePlayerRegistry snapshot (no off-thread Bukkit.getOnlinePlayers())
        Player targetedBot = findMentionedBot(rawMessage);

        for (InteractionConfig interaction : interactiveConfig.getInteractions()) {
            String interactionKey = interaction.getKey();

            if (!interaction.isInActiveHours(zoneId)) {
                continue;
            }

            String testMessage = cleanedMessage;
            if (targetedBot != null) {
                String cleanBotName = StringUtils.cleanMessage(targetedBot.getName());
                if (!cleanBotName.isEmpty()) {
                    testMessage = Pattern.compile("\\b" + Pattern.quote(cleanBotName) + "\\b", Pattern.CASE_INSENSITIVE)
                            .matcher(testMessage)
                            .replaceAll(InteractionConfig.BOT_TOKEN);
                }
            }

            if (!interaction.matches(testMessage)) {
                continue;
            }

            // Validate non-empty replies & bots BEFORE consuming cooldowns
            List<String> replies = interaction.getReplies();
            if (replies == null || replies.isEmpty()) {
                continue;
            }

            List<Player> speakingBots = selectSpeakingBots(targetedBot, interaction.getMaxBurst());
            if (speakingBots.isEmpty()) {
                continue;
            }

            // Probability chance roll before touching cooldown maps
            if (!interaction.rollsChance()) {
                continue;
            }

            // Atomic cooldown acquisition across concurrent async chat threads
            if (!tryAcquireCooldowns(interactionKey, playerUuid, now,
                    interaction.getGlobalCooldownMs(), interaction.getPerPlayerCooldownMs())) {
                continue;
            }

            long baseStaggerTicks = 0L;

            for (Player bot : speakingBots) {
                String reply = selectDeduplicatedReply(playerUuid, replies, now);
                if (reply == null) continue;

                String botName = bot.getName();
                String previewForTypingDelay = reply
                        .replace("[name]", name)
                        .replace("%name%", name)
                        .replace("[bot]", botName)
                        .replace("%bot%", botName);

                Map<String, String> placeholders = Map.of(
                        "[name]", name,
                        "%name%", name,
                        "[bot]", botName,
                        "%bot%", botName
                );

                long totalDelayTicks = Math.max(1L, interaction.getTypingDelayTicks(previewForTypingDelay) + baseStaggerTicks);

                if (!plugin.isEnabled()) {
                    return;
                }

                // Do NOT run blocking HTTP translation inside AsyncPlayerChatEvent;
                // BotChatProcessor performs a single async translation before substituting placeholders.
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (!plugin.isEnabled() || !player.isOnline()) return;
                    if (!bot.isOnline() || !plugin.getFakePlayerManager().isBotOnline(botName)) return;
                    ChatConfig latestChatConfig = plugin.getConfigManager().getChatConfig();
                    if (latestChatConfig == null || !latestChatConfig.isEnabled() || "ai".equalsIgnoreCase(latestChatConfig.getMode())) {
                        return;
                    }
                    chatProcessor.processChatAsync(bot, reply, latestChatConfig, placeholders);
                }, totalDelayTicks);

                baseStaggerTicks += ThreadLocalRandom.current().nextLong(10L, 25L);
            }

            break;
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        playerCooldowns.remove(uuid);
        playerReplyCache.remove(uuid);
    }

    private boolean tryAcquireCooldowns(String interactionKey, UUID playerUuid, long now,
                                        long globalCdMs, long perPlayerCdMs) {
        Map<String, Long> pCooldowns = playerCooldowns.computeIfAbsent(playerUuid, k -> new ConcurrentHashMap<>());

        // Atomically check & claim per-player cooldown first
        AtomicBoolean playerAllowed = new AtomicBoolean(false);
        Long previousPlayerTs = pCooldowns.get(interactionKey);
        pCooldowns.compute(interactionKey, (k, last) -> {
            if (last != null && now - last < perPlayerCdMs) {
                return last;
            }
            playerAllowed.set(true);
            return now;
        });
        if (!playerAllowed.get()) {
            return false;
        }

        // Atomically check & claim global cooldown; roll back per-player claim if global is active
        AtomicBoolean globalAllowed = new AtomicBoolean(false);
        globalCooldowns.compute(interactionKey, (k, last) -> {
            if (last != null && now - last < globalCdMs) {
                return last;
            }
            globalAllowed.set(true);
            return now;
        });
        if (!globalAllowed.get()) {
            if (previousPlayerTs == null) {
                pCooldowns.remove(interactionKey, now);
            } else {
                pCooldowns.replace(interactionKey, now, previousPlayerTs);
            }
            return false;
        }
        return true;
    }

    private List<Player> selectSpeakingBots(Player targetedBot, int maxBurst) {
        if (targetedBot != null) {
            return List.of(targetedBot);
        }
        if (maxBurst <= 0) {
            return Collections.emptyList();
        }
        Collection<FakePlayerData> onlineBots = plugin.getFakePlayerManager().getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) {
            return Collections.emptyList();
        }
        List<Player> candidates = new ArrayList<>();
        for (FakePlayerData data : onlineBots) {
            if (data == null || data.getName() == null) continue;
            Player entity = plugin.getFakePlayerManager().getOnlineBotEntity(data.getName());
            if (entity != null && entity.isOnline()) {
                candidates.add(entity);
            }
        }
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        Collections.shuffle(candidates);
        return new ArrayList<>(candidates.subList(0, Math.min(maxBurst, candidates.size())));
    }

    /**
     * Thread-safe bot mention matching using FakePlayerRegistry snapshots.
     */
    private Player findMentionedBot(String rawMessage) {
        if (rawMessage == null || rawMessage.isBlank()) return null;

        Collection<FakePlayerData> onlineBots = plugin.getFakePlayerManager().getOnlineBotsData();
        if (onlineBots == null || onlineBots.isEmpty()) return null;

        for (FakePlayerData data : onlineBots) {
            if (data == null || data.getName() == null || data.getName().isBlank()) continue;
            String botName = data.getName();

            if (Pattern.compile("(?:^|\\s+)@" + Pattern.quote(botName) + "(?:$|\\s+|[.,:!?])", Pattern.CASE_INSENSITIVE)
                    .matcher(rawMessage).find()
                    || Pattern.compile("\\b" + Pattern.quote(botName) + "\\b", Pattern.CASE_INSENSITIVE)
                    .matcher(rawMessage).find()) {
                Player entity = plugin.getFakePlayerManager().getOnlineBotEntity(botName);
                if (entity != null && entity.isOnline()) {
                    return entity;
                }
            }
        }
        return null;
    }

    private ZoneId resolveActiveZoneId() {
        try {
            FileConfiguration cfg = plugin.getConfig();
            if (cfg != null) {
                String configured = cfg.getString("fluctuations.timezone", "");
                if (configured != null && !configured.isBlank()) {
                    return parseZoneId(configured);
                }
            }
        } catch (Exception ignored) {
            // Fall through to system default
        }
        return ZoneId.systemDefault();
    }

    static ZoneId parseZoneId(String zoneStr) {
        if (zoneStr == null || zoneStr.isBlank() || "system".equalsIgnoreCase(zoneStr.trim())) {
            return ZoneId.systemDefault();
        }
        String normalized = zoneStr.trim();
        if ("vietnam".equalsIgnoreCase(normalized) || "vn".equalsIgnoreCase(normalized)) {
            return ZoneId.of("Asia/Ho_Chi_Minh");
        }
        try {
            return ZoneId.of(normalized);
        } catch (Exception e) {
            try {
                return ZoneId.of("GMT" + (normalized.startsWith("+") || normalized.startsWith("-") ? normalized : "+" + normalized));
            } catch (Exception ex) {
                return ZoneId.systemDefault();
            }
        }
    }

    private String selectDeduplicatedReply(UUID playerUuid, List<String> replies, long now) {
        if (replies.isEmpty()) return null;

        Map<String, Long> cache = playerReplyCache.computeIfAbsent(playerUuid, k -> new ConcurrentHashMap<>());
        cache.entrySet().removeIf(e -> now - e.getValue() > 90_000L);

        List<String> fresh = new ArrayList<>();
        for (String r : replies) {
            if (r != null && !cache.containsKey(r.toLowerCase(Locale.ROOT))) {
                fresh.add(r);
            }
        }

        String chosen = fresh.isEmpty()
                ? replies.get(ThreadLocalRandom.current().nextInt(replies.size()))
                : fresh.get(ThreadLocalRandom.current().nextInt(fresh.size()));

        if (chosen != null) {
            cache.put(chosen.toLowerCase(Locale.ROOT), now);
        }
        return chosen;
    }
}
