package org.phantam.fozminespoofcore.manager;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.phantam.fozminespoofapi.utils.DebugLogger;
import org.phantam.fozminespoofcore.FozmineSpoofCore;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Asynchronous skin fetcher with bounded RAM caching, negative-result TTL caching,
 * and in-flight request deduplication for fake players.
 */
public class SkinManager {

    private static final int MAX_CACHE_ENTRIES = 1000;
    private static final long NEGATIVE_CACHE_TTL_MS = 30L * 60L * 1000L; // 30 minutes

    private final FozmineSpoofCore plugin;
    private final ExecutorService httpExecutor;
    private final HttpClient httpClient;
    private final Map<String, SkinProperty> memoryCache = new ConcurrentHashMap<>();
    private final Map<String, Long> negativeCache = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Optional<SkinProperty>>> inFlight = new ConcurrentHashMap<>();
    private volatile boolean shutDown = false;

    public record SkinProperty(String value, String signature) {}

    public SkinManager(FozmineSpoofCore plugin) {
        this.plugin = plugin;
        AtomicInteger threadCounter = new AtomicInteger(1);
        this.httpExecutor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "FozmineSpoof-SkinHTTP-" + threadCounter.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        this.httpClient = HttpClient.newBuilder()
                .executor(this.httpExecutor)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public CompletableFuture<Optional<SkinProperty>> getSkinAsync(String botName) {
        if (shutDown || botName == null || botName.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }

        String lowerName = botName.trim().toLowerCase(Locale.ROOT);

        SkinProperty cached = memoryCache.get(lowerName);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }

        long now = System.currentTimeMillis();
        Long negativeExpiry = negativeCache.get(lowerName);
        if (negativeExpiry != null) {
            if (now < negativeExpiry) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            negativeCache.remove(lowerName, negativeExpiry);
        }

        return inFlight.computeIfAbsent(lowerName, key ->
                fetchSkinFromApi(botName.trim()).whenComplete((skinOpt, err) -> {
                    inFlight.remove(key);
                    if (shutDown) {
                        return;
                    }
                    if (err == null && skinOpt != null && skinOpt.isPresent()) {
                        if (memoryCache.size() >= MAX_CACHE_ENTRIES) {
                            evictHalf(memoryCache);
                        }
                        memoryCache.put(key, skinOpt.get());
                        negativeCache.remove(key);
                    } else {
                        if (negativeCache.size() >= MAX_CACHE_ENTRIES) {
                            pruneNegativeCache(System.currentTimeMillis());
                        }
                        negativeCache.put(key, System.currentTimeMillis() + NEGATIVE_CACHE_TTL_MS);
                    }
                })
        );
    }

    private CompletableFuture<Optional<SkinProperty>> fetchSkinFromApi(String botName) {
        HttpRequest request;
        try {
            String encodedName = URLEncoder.encode(botName, StandardCharsets.UTF_8);
            String url = "https://api.ashcon.app/mojang/v2/user/" + encodedName;
            request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "FozmineSpoof-SkinFetcher/2.0")
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
        } catch (Exception e) {
            DebugLogger.logFine(plugin.getLogger(), "SkinManager: invalid URI for %s: %s", botName, e.getMessage());
            return CompletableFuture.completedFuture(Optional.empty());
        }

        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .handle((response, ex) -> {
                    if (ex != null || response == null || response.statusCode() != 200) {
                        if (ex != null) {
                            DebugLogger.logFine(plugin.getLogger(), "SkinManager: skin fetch failed for %s: %s", botName, ex.getMessage());
                        } else if (response != null) {
                            DebugLogger.logFine(plugin.getLogger(), "SkinManager: HTTP %d for %s", response.statusCode(), botName);
                        }
                        return Optional.<SkinProperty>empty();
                    }
                    return parseSkinResponse(response.body(), botName);
                });
    }

    static Optional<SkinProperty> parseSkinResponse(String body, String botName) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonElement parsed = JsonParser.parseString(body);
            if (!parsed.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonElement texturesEl = root.get("textures");
            if (texturesEl == null || !texturesEl.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject textures = texturesEl.getAsJsonObject();
            JsonElement rawEl = textures.get("raw");
            if (rawEl == null || !rawEl.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject raw = rawEl.getAsJsonObject();
            JsonElement valueEl = raw.get("value");
            JsonElement signatureEl = raw.get("signature");
            if (valueEl == null || !valueEl.isJsonPrimitive()) {
                return Optional.empty();
            }
            String value = valueEl.getAsString();
            if (value == null || value.isBlank()) {
                return Optional.empty();
            }
            String signature = (signatureEl != null && signatureEl.isJsonPrimitive()) ? signatureEl.getAsString() : null;
            return Optional.of(new SkinProperty(value, signature));
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    private static <K, V> void evictHalf(Map<K, V> cache) {
        int toRemove = Math.max(1, cache.size() / 2);
        var it = cache.keySet().iterator();
        while (it.hasNext() && toRemove > 0) {
            it.next();
            it.remove();
            toRemove--;
        }
    }

    private void pruneNegativeCache(long now) {
        negativeCache.entrySet().removeIf(entry -> now >= entry.getValue());
        if (negativeCache.size() >= MAX_CACHE_ENTRIES) {
            evictHalf(negativeCache);
        }
    }

    /**
     * Releases HTTP executor threads and clears all in-memory caches during plugin shutdown.
     */
    public void shutdown() {
        shutDown = true;
        for (CompletableFuture<Optional<SkinProperty>> future : inFlight.values()) {
            future.cancel(true);
        }
        inFlight.clear();
        memoryCache.clear();
        negativeCache.clear();
        httpExecutor.shutdownNow();
    }
}
