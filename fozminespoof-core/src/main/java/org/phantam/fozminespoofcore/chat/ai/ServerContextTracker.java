package org.phantam.fozminespoofcore.chat.ai;

import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;
import org.phantam.fozminespoofapi.model.FakePlayerData;
import org.phantam.fozminespoofcore.FozmineSpoofCore;
import org.phantam.fozminespoofcore.manager.FakePlayerManager;
import org.phantam.fozminespoofcore.utils.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Periodically samples live Minecraft server context (world time, weather, online player/bot counts)
 * on the main thread and combines it with thread-safe chat and event ring buffers into an
 * immutable {@link ServerContextSnapshot} readable lock-free from async AI threads.
 */
public class ServerContextTracker {

    static final int MAX_RECENT_CHAT = 12;
    static final int MAX_RECENT_EVENTS = 10;
    static final int MAX_CHAT_MESSAGE_LENGTH = 140;
    static final int MAX_EVENT_SUMMARY_LENGTH = 100;
    static final int MAX_PROMPT_LENGTH = 500;
    static final int PROMPT_RECENT_CHAT_LINES = 6;
    static final int PROMPT_RECENT_EVENT_COUNT = 3;
    private static final long REFRESH_PERIOD_TICKS = 40L;

    private static final Pattern SPIGOT_SECTION_HEX_PATTERN = Pattern.compile("(?i)\\u00A7x(?:\\u00A7[0-9a-f]){6}");
    private static final Pattern LEGACY_SECTION_CODE_PATTERN = Pattern.compile("(?i)\\u00A7[0-9a-fk-orx]");
    private static final Pattern SPIGOT_AMP_HEX_PATTERN = Pattern.compile("(?i)&x(?:&[0-9a-f]){6}");
    private static final Pattern AMP_HEX_PATTERN = Pattern.compile("(?i)&#[0-9a-f]{6}");
    private static final Pattern LEGACY_AMP_CODE_PATTERN = Pattern.compile("(?i)(?<![a-zA-Z0-9])&[0-9a-fk-or]");
    private static final Pattern CONTROL_CHARS_PATTERN = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("\\s+");

    private static final Pattern VIETNAMESE_UNIQUE_DIACRITICS_PATTERN = Pattern.compile(
            "[ăĂâÂêÊôÔơƠưƯđĐạẠảẢãÃấẤầẦẩẨẫẪậẬắẮằẰẳẲẵẴặẶẹẸẻẺẽẼếẾềỀểỂễỄệỆỉỈĩĨịỊọỌỏỎõÕốỐồỒổỔỗỖộỘớỚờỜởỞỡỠợỢụỤủỦũŨứỨừỪửỬữỮựỰỳỲỵỴỷỶỹỸ]"
    );
    private static final Pattern VIETNAMESE_SHARED_DIACRITICS_PATTERN = Pattern.compile(
            "[àáèéìíòóùúýÀÁÈÉÌÍÒÓÙÚÝ]"
    );
    private static final Pattern CHINESE_CJK_PATTERN = Pattern.compile("[\\u4E00-\\u9FFF]");
    private static final Pattern SPANISH_SPECIFIC_PATTERN = Pattern.compile("[ñÑ¿¡]");
    private static final Pattern GERMAN_SPECIFIC_PATTERN = Pattern.compile("[ßäöüÄÖÜ]");

    private static final Pattern EXPLICIT_VI_SWITCH_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:tieng\\s+viet+|tieng\\s+vit|(?:noi|chat|rep|tra\\s+loi|dung|nhap|viet)\\s+tv|vietnamese)(?:$|\\s)"
    );
    private static final Pattern EXPLICIT_EN_SWITCH_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:tieng\\s+anh|(?:speak|talk|use|chat|reply|in)\\s+english|english\\s+(?:please|pls|only))(?:$|\\s)"
    );
    private static final Pattern EXPLICIT_ES_SWITCH_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:tieng\\s+tay\\s+ban\\s+nha|(?:speak|talk|use|chat|reply|in)\\s+spanish|spanish\\s+(?:please|pls|only)|(?:habla|en)\\s+espanol)(?:$|\\s)"
    );
    private static final Pattern EXPLICIT_ZH_SWITCH_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:tieng\\s+(?:trung|hoa)|(?:speak|talk|use|chat|reply|in)\\s+chinese|chinese\\s+(?:please|pls|only))(?:$|\\s)"
    );
    private static final Pattern EXPLICIT_DE_SWITCH_PATTERN = Pattern.compile(
            "(?:^|\\s)(?:tieng\\s+duc|(?:speak|talk|use|chat|reply|in)\\s+german|german\\s+(?:please|pls|only)|(?:sprich|auf)\\s+deutsch)(?:$|\\s)"
    );

    // Unambiguously Vietnamese unaccented words (never collide with normal English Minecraft chat).
    private static final Set<String> VIETNAMESE_UNACCENTED_KEYWORDS = Set.of(
            "sao", "khong", "khum", "hok", "lam", "dau", "cho", "hoi", "huong",
            "giup", "minh", "tui", "toi", "trai", "quy", "mua", "tien", "xu",
            "lenh", "nao", "nhe", "nha", "nhi", "ne", "xin", "chao", "khoang",
            "cuop", "kham", "pha", "duoc", "nhieu", "vay", "chu", "nguoi",
            "choi", "cua", "kia", "luon", "chua", "biet", "khac", "khg", "ko",
            "moi", "hom", "vcl", "vl", "vkl", "ae", "mn", "mng", "thoi", "thay",
            "nhung", "cung", "nua", "bua", "chac", "toan", "ranh", "ngon",
            "phai", "kiem", "cuu", "muon", "xai", "chuc", "roi", "thi",
            "tieng", "viet", "viett", "ngu", "vui"
    );

    // Multi-word unaccented Vietnamese gaming/chat bigrams & phrases (matched on word boundaries).
    private static final List<String> VIETNAMESE_UNACCENTED_PHRASES = List.of(
            "co ai", "ai co", "ai mua", "ai ban", "ai biet", "ai di", "ai trade", "ai cho", "ai giup", "ai ranh",
            "o dau", "o day", "o kia", "la ai", "la gi", "la sao", "the nao", "nhu nao", "lam sao",
            "ong oi", "bro oi", "ban oi", "anh oi", "em oi", "cho tui", "cho toi", "cho minh", "cho hoi", "xin hoi",
            "cam on", "noi gi", "noi di", "noi chuyen", "noi that",
            "ban len", "mua len", "ban do", "mua do", "co ban", "co mua", "co len", "co dc", "co ko", "co k", "co khong",
            "dc ko", "dc k", "dc khong", "duoc k", "duoc ko", "duoc khong", "ko co", "k co", "khong co",
            "khong dc", "ko dc", "k dc",
            "ko biet", "k biet", "ko thay", "k thay", "ranh k", "ranh ko", "ranh khong",
            "cai gi", "cai nao", "lam gi", "lam dc", "lam ko", "lam on", "co gi",
            "di dau", "di mine", "di farm", "di nether", "di dao", "di choi", "di lam", "di tim", "di san", "di ngu",
            "dao da", "dao sat", "dao vang", "dao kim cuong", "dao khoang",
            "tan cong", "may h", "may gio",
            "hay qua", "dep qua", "dong qua", "lag qua", "manh qua", "ngon qua", "lau qua", "ghe qua", "met qua", "vui qua", "nhieu qua",
            "qua day", "ben nay", "ben kia", "het roi", "xong roi", "chet roi", "ve roi", "co roi", "biet roi",
            "roi ne", "roi nha", "roi a", "roi do",
            "ve nha", "len shop", "vao shop",
            "cach lam", "cach mua", "huong dan", "bao nhieu", "moi nguoi", "anh em", "cac ban", "ca nha",
            "kho chiu", "to tieng", "tham gia", "choi chung", "mine chung", "farm chung",
            "bro o dau", "bro di dau", "bro co", "bro choi", "bro giup", "bro mua", "bro ban", "bro lam", "bro sao", "bro ko", "bro dc"
    );

    // Contextual unaccented Vietnamese words that may appear in other languages (e.g., "ban", "dc", "dang"):
    // trigger Vietnamese only when >= 2 distinct words match OR alongside a trailing Vietnamese particle ("k", "z", "v").
    private static final Set<String> VIETNAMESE_CONTEXTUAL_WORDS = Set.of(
            "co", "ai", "ban", "len", "dc", "di", "oi", "gi", "vao", "nay",
            "dang", "ong", "anh", "cai", "het", "xong", "qua", "dao",
            "nho", "nhanh", "cham", "chan", "deu"
    );

    private static final Set<String> TRAILING_VIETNAMESE_PARTICLES = Set.of("k", "z", "v");

    private static final Set<String> SPANISH_KEYWORDS = Set.of(
            "hola", "gracias", "porfa", "xfa", "jajaja", "como", "donde",
            "ayuda", "tienda", "reglas", "buenas", "amigo", "mina"
    );

    private static final Set<String> GERMAN_KEYWORDS = Set.of(
            "hallo", "danke", "bitte", "digga", "hilfe", "regeln",
            "warum", "moin", "servus", "guten"
    );

    private static final Set<String> ENGLISH_KEYWORDS = Set.of(
            "the", "hello", "anyone", "anybody", "everyone", "everybody",
            "how", "what", "where", "who", "why", "when", "which",
            "help", "please", "thanks", "thank", "today", "tomorrow",
            "need", "want", "guys", "wait", "here", "there", "you", "your",
            "are", "doing", "can", "could", "would", "should", "have",
            "this", "that", "these", "those", "buy", "buying", "sell", "selling",
            "going", "from", "with", "about", "just", "really", "think", "know"
    );

    public record ChatEntry(String sender, boolean isBot, String message, long timestampMs) {}

    public record ServerContextSnapshot(
            long capturedAtMs,
            String worldName,
            String timeOfDayLabel,
            String weatherLabel,
            int totalOnline,
            int realPlayerCount,
            List<String> onlineBotNames,
            List<ChatEntry> recentChat,
            List<String> recentEvents,
            String inferredLanguage
    ) {
        public ServerContextSnapshot {
            worldName = (worldName != null && !worldName.isBlank()) ? worldName : "world";
            timeOfDayLabel = (timeOfDayLabel != null && !timeOfDayLabel.isBlank()) ? timeOfDayLabel : "Day";
            weatherLabel = (weatherLabel != null && !weatherLabel.isBlank()) ? weatherLabel : "Clear";
            onlineBotNames = (onlineBotNames != null) ? List.copyOf(onlineBotNames) : List.of();
            recentChat = (recentChat != null) ? List.copyOf(recentChat) : List.of();
            recentEvents = (recentEvents != null) ? List.copyOf(recentEvents) : List.of();
            inferredLanguage = (inferredLanguage != null) ? inferredLanguage : "";
        }
    }

    private final FozmineSpoofCore plugin;
    private final LongSupplier clockMillis;
    private final Object stateLock = new Object();
    private final ArrayDeque<ChatEntry> recentChat = new ArrayDeque<>(MAX_RECENT_CHAT);
    private final ArrayDeque<String> recentEvents = new ArrayDeque<>(MAX_RECENT_EVENTS);

    private String worldName = "world";
    private String timeOfDayLabel = "Morning";
    private String weatherLabel = "Clear";
    private int totalOnline = 0;
    private int realPlayerCount = 0;
    private List<String> onlineBotNames = List.of();
    private String inferredLanguage = "";

    private volatile BukkitTask samplerTask;
    private volatile ServerContextSnapshot snapshot;

    public ServerContextTracker(FozmineSpoofCore plugin) {
        this(plugin, System::currentTimeMillis);
    }

    ServerContextTracker(FozmineSpoofCore plugin, LongSupplier clockMillis) {
        this.plugin = plugin;
        this.clockMillis = (clockMillis != null) ? clockMillis : System::currentTimeMillis;
        this.snapshot = buildSnapshotLocked(this.clockMillis.getAsLong());
    }

    /**
     * Starts the lightweight 40-tick (2-second) main-thread world & player state sampler.
     */
    public void start() {
        stop();
        if (plugin == null || !plugin.isEnabled()) {
            return;
        }
        samplerTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshServerState, 1L, REFRESH_PERIOD_TICKS);
    }

    /**
     * Stops the repeating main-thread sampler task cleanly.
     */
    public void stop() {
        BukkitTask task = this.samplerTask;
        this.samplerTask = null;
        if (task != null) {
            task.cancel();
        }
    }

    /**
     * Samples live Bukkit world time, weather, online player counts, and online bots on the main thread.
     */
    void refreshServerState() {
        try {
            FakePlayerManager fpm = (plugin != null) ? plugin.getFakePlayerManager() : null;
            String botWorldName = (plugin != null && plugin.getConfigManager() != null)
                    ? plugin.getConfigManager().getBotWorldName()
                    : null;

            List<String> bots = new ArrayList<>();
            if (fpm != null) {
                Collection<FakePlayerData> onlineBotsData = fpm.getOnlineBotsData();
                if (onlineBotsData != null) {
                    for (FakePlayerData data : onlineBotsData) {
                        if (data != null && data.getName() != null && !data.getName().isBlank()) {
                            bots.add(data.getName());
                        }
                    }
                }
            }

            int realCount = 0;
            int onlineCount = 0;
            World primaryWorld = null;

            Collection<? extends Player> onlinePlayers = Bukkit.getOnlinePlayers();
            if (onlinePlayers != null) {
                onlineCount = onlinePlayers.size();
                for (Player player : onlinePlayers) {
                    if (player == null) {
                        continue;
                    }
                    boolean isFake = (fpm != null && fpm.isBotOnline(player.getName()))
                            || (plugin != null && plugin.getBridge() != null
                            && plugin.getBridge().isFakePlayer(player.getUniqueId()));
                    if (!isFake) {
                        realCount++;
                        if (primaryWorld == null) {
                            World w = player.getWorld();
                            if (w != null && (botWorldName == null || !w.getName().equalsIgnoreCase(botWorldName))) {
                                primaryWorld = w;
                            }
                        }
                    }
                }
            }

            if (primaryWorld == null) {
                primaryWorld = findPrimaryNonBotWorld(Bukkit.getWorlds(), botWorldName);
            }

            int total = Math.max(onlineCount, realCount + bots.size());
            String sampledWorld = (primaryWorld != null && primaryWorld.getName() != null)
                    ? primaryWorld.getName()
                    : "world";
            String sampledTime = (primaryWorld != null)
                    ? classifyTimeOfDay(primaryWorld.getTime())
                    : "Morning";
            String sampledWeather = (primaryWorld != null)
                    ? classifyWeather(primaryWorld.hasStorm(), primaryWorld.isThundering())
                    : "Clear";

            synchronized (stateLock) {
                this.worldName = sampledWorld;
                this.timeOfDayLabel = sampledTime;
                this.weatherLabel = sampledWeather;
                this.totalOnline = total;
                this.realPlayerCount = realCount;
                this.onlineBotNames = List.copyOf(bots);
                this.snapshot = buildSnapshotLocked(clockMillis.getAsLong());
            }
        } catch (Exception ignored) {
            // Keep last valid snapshot intact if world state is transiently unavailable
        }
    }

    /**
     * Records a sanitized chat message into the bounded ring buffer and updates inferred language for real players.
     * Safe to invoke from async chat threads.
     */
    public void recordChat(String sender, boolean isBot, String message) {
        if (message == null) {
            return;
        }
        String sanitized = sanitizeText(message, MAX_CHAT_MESSAGE_LENGTH);
        if (sanitized.isEmpty()) {
            return;
        }
        String safeSender = (sender != null && !sender.isBlank()) ? sanitizeText(sender, 32) : "Player";
        long now = clockMillis.getAsLong();

        synchronized (stateLock) {
            while (recentChat.size() >= MAX_RECENT_CHAT) {
                recentChat.pollFirst();
            }
            recentChat.addLast(new ChatEntry(safeSender, isBot, sanitized, now));

            if (!isBot) {
                String explicitSwitch = detectExplicitLanguageSwitch(sanitized);
                String detected = !explicitSwitch.isEmpty() ? explicitSwitch : inferLanguage(sanitized);
                if (!detected.isEmpty()) {
                    this.inferredLanguage = detected;
                }
            }

            this.snapshot = buildSnapshotLocked(now);
        }
    }

    /**
     * Records a short server event summary (e.g. join/quit/advancement) into the bounded ring buffer.
     * Safe to invoke from any thread.
     */
    public void recordEvent(String eventSummary) {
        if (eventSummary == null) {
            return;
        }
        String sanitized = sanitizeText(eventSummary, MAX_EVENT_SUMMARY_LENGTH);
        if (sanitized.isEmpty()) {
            return;
        }
        long now = clockMillis.getAsLong();

        synchronized (stateLock) {
            while (recentEvents.size() >= MAX_RECENT_EVENTS) {
                recentEvents.pollFirst();
            }
            recentEvents.addLast(sanitized);
            this.snapshot = buildSnapshotLocked(now);
        }
    }

    /**
     * Returns the latest immutable server context snapshot. Never null; O(1) lock-free read.
     */
    public ServerContextSnapshot getSnapshot() {
        return this.snapshot;
    }

    /**
     * Formats a compact prompt summary (&lt;= 500 chars) containing world time, weather,
     * player count, recent events, and recent chat lines.
     */
    public String formatForPrompt(ServerContextSnapshot snapshot) {
        ServerContextSnapshot effective = (snapshot != null) ? snapshot : getSnapshot();
        StringBuilder sb = new StringBuilder(MAX_PROMPT_LENGTH);

        sb.append("World: ").append(effective.worldName())
                .append(" | Time: ").append(effective.timeOfDayLabel())
                .append(" | Weather: ").append(effective.weatherLabel())
                .append(" | Online: ").append(effective.totalOnline())
                .append(" (").append(effective.realPlayerCount()).append(" real)");

        List<String> events = effective.recentEvents();
        if (!events.isEmpty()) {
            int start = Math.max(0, events.size() - PROMPT_RECENT_EVENT_COUNT);
            StringBuilder evBuilder = new StringBuilder();
            for (int i = start; i < events.size(); i++) {
                if (evBuilder.length() > 0) {
                    evBuilder.append("; ");
                }
                evBuilder.append(truncate(events.get(i), 48));
            }
            String evLine = "\nEvents: " + evBuilder;
            if (sb.length() + evLine.length() <= MAX_PROMPT_LENGTH) {
                sb.append(evLine);
            }
        }

        List<ChatEntry> chats = effective.recentChat();
        if (!chats.isEmpty()) {
            String header = "\nRecent chat:";
            if (sb.length() + header.length() + 10 <= MAX_PROMPT_LENGTH) {
                sb.append(header);
                int start = Math.max(0, chats.size() - PROMPT_RECENT_CHAT_LINES);
                for (int i = start; i < chats.size(); i++) {
                    ChatEntry entry = chats.get(i);
                    String line = "\n- " + entry.sender() + ": " + truncate(entry.message(), 58);
                    if (sb.length() + line.length() > MAX_PROMPT_LENGTH) {
                        int remaining = MAX_PROMPT_LENGTH - sb.length();
                        if (remaining > 12) {
                            sb.append(line, 0, remaining - 3).append("...");
                        }
                        break;
                    }
                    sb.append(line);
                }
            }
        }

        if (sb.length() > MAX_PROMPT_LENGTH) {
            return sb.substring(0, MAX_PROMPT_LENGTH - 3) + "...";
        }
        return sb.toString();
    }

    private ServerContextSnapshot buildSnapshotLocked(long capturedAtMs) {
        return new ServerContextSnapshot(
                capturedAtMs,
                worldName,
                timeOfDayLabel,
                weatherLabel,
                totalOnline,
                realPlayerCount,
                onlineBotNames,
                List.copyOf(recentChat),
                List.copyOf(recentEvents),
                inferredLanguage
        );
    }

    private static World findPrimaryNonBotWorld(List<World> worlds, String botWorldName) {
        if (worlds == null || worlds.isEmpty()) {
            return null;
        }
        World fallbackNonBot = null;
        for (World world : worlds) {
            if (world == null) {
                continue;
            }
            if (botWorldName != null && botWorldName.equalsIgnoreCase(world.getName())) {
                continue;
            }
            if (world.getEnvironment() == World.Environment.NORMAL) {
                return world;
            }
            if (fallbackNonBot == null) {
                fallbackNonBot = world;
            }
        }
        return (fallbackNonBot != null) ? fallbackNonBot : worlds.get(0);
    }

    static String classifyTimeOfDay(long worldTime) {
        long t = Math.floorMod(worldTime, 24_000L);
        if (t < 4_000L || t >= 23_000L) {
            return "Morning";
        }
        if (t < 8_000L) {
            return "Noon";
        }
        if (t < 12_000L) {
            return "Afternoon";
        }
        if (t < 13_500L) {
            return "Sunset";
        }
        if (t < 17_000L) {
            return "Night";
        }
        if (t < 20_000L) {
            return "Midnight";
        }
        return "Night";
    }

    static String classifyWeather(boolean hasStorm, boolean isThundering) {
        if (isThundering) {
            return "Thunder";
        }
        if (hasStorm) {
            return "Rain";
        }
        return "Clear";
    }

    static String sanitizeText(String raw, int maxLength) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String cleaned = SPIGOT_SECTION_HEX_PATTERN.matcher(raw).replaceAll("");
        cleaned = LEGACY_SECTION_CODE_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = cleaned.replace("\u00A7", "");
        cleaned = SPIGOT_AMP_HEX_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = AMP_HEX_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = LEGACY_AMP_CODE_PATTERN.matcher(cleaned).replaceAll("");
        cleaned = CONTROL_CHARS_PATTERN.matcher(cleaned).replaceAll(" ");
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim();
        if (cleaned.length() > maxLength) {
            cleaned = cleaned.substring(0, maxLength).trim();
        }
        return cleaned;
    }

    /**
     * Detects when a player explicitly requests switching the conversation language
     * (e.g. {@code "noi tieng viett di"}, {@code "noi tv"}, {@code "speak english"}, {@code "tieng anh"}).
     * Returns {@code "vi"}, {@code "en"}, {@code "es"}, {@code "zh"}, {@code "de"}, or {@code ""}.
     */
    public static String detectExplicitLanguageSwitch(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String trimmed = text.trim();
        if (trimmed.equals("中文") || trimmed.contains("说中文") || trimmed.contains("讲中文")
                || trimmed.contains("用中文") || trimmed.contains("说汉语") || trimmed.contains("用汉语")) {
            return "zh";
        }

        String cleaned = StringUtils.cleanMessage(trimmed);
        if (cleaned.isEmpty()) {
            return "";
        }

        if (EXPLICIT_VI_SWITCH_PATTERN.matcher(cleaned).find()) {
            return "vi";
        }
        if (EXPLICIT_EN_SWITCH_PATTERN.matcher(cleaned).find() || "english".equals(cleaned)) {
            return "en";
        }
        if (EXPLICIT_ES_SWITCH_PATTERN.matcher(cleaned).find()
                || "spanish".equals(cleaned) || "espanol".equals(cleaned)) {
            return "es";
        }
        if (EXPLICIT_ZH_SWITCH_PATTERN.matcher(cleaned).find() || "chinese".equals(cleaned)) {
            return "zh";
        }
        if (EXPLICIT_DE_SWITCH_PATTERN.matcher(cleaned).find()
                || "german".equals(cleaned) || "deutsch".equals(cleaned)) {
            return "de";
        }
        return "";
    }

    static String inferLanguage(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        // 1. Language-exclusive scripts & diacritics
        if (VIETNAMESE_UNIQUE_DIACRITICS_PATTERN.matcher(text).find()) {
            return "vi";
        }
        if (CHINESE_CJK_PATTERN.matcher(text).find()) {
            return "zh";
        }
        if (SPANISH_SPECIFIC_PATTERN.matcher(text).find()) {
            return "es";
        }
        if (GERMAN_SPECIFIC_PATTERN.matcher(text).find()) {
            return "de";
        }

        // 2. Unambiguous unaccented phrases, keywords, and contextual Vietnamese cues
        String cleaned = StringUtils.cleanMessage(text);
        if (!cleaned.isEmpty()) {
            String padded = " " + cleaned + " ";
            for (String phrase : VIETNAMESE_UNACCENTED_PHRASES) {
                if (padded.contains(" " + phrase + " ")) {
                    return "vi";
                }
            }

            String[] words = cleaned.split("\\s+");
            Set<String> matchedContextualVi = null;
            for (String word : words) {
                String lower = word.toLowerCase(Locale.ROOT);
                if (VIETNAMESE_UNACCENTED_KEYWORDS.contains(lower)) {
                    return "vi";
                }
                if (SPANISH_KEYWORDS.contains(lower)) {
                    return "es";
                }
                if (GERMAN_KEYWORDS.contains(lower)) {
                    return "de";
                }
                if (VIETNAMESE_CONTEXTUAL_WORDS.contains(lower)) {
                    if (matchedContextualVi == null) {
                        matchedContextualVi = new HashSet<>();
                    }
                    matchedContextualVi.add(lower);
                }
            }

            if (matchedContextualVi != null) {
                if (matchedContextualVi.size() >= 2) {
                    return "vi";
                }
                if (words.length >= 2 && TRAILING_VIETNAMESE_PARTICLES.contains(words[words.length - 1].toLowerCase(Locale.ROOT))) {
                    return "vi";
                }
            }

            // 3. Shared Latin accents (short Vietnamese phrases without unique letters)
            if (VIETNAMESE_SHARED_DIACRITICS_PATTERN.matcher(text).find()) {
                return "vi";
            }

            // 4. Common English words
            for (String word : words) {
                String lower = word.toLowerCase(Locale.ROOT);
                if (ENGLISH_KEYWORDS.contains(lower)) {
                    return "en";
                }
            }
        } else if (VIETNAMESE_SHARED_DIACRITICS_PATTERN.matcher(text).find()) {
            return "vi";
        }

        return "";
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        if (maxLen <= 3) {
            return text.substring(0, maxLen);
        }
        return text.substring(0, maxLen - 3) + "...";
    }
}
