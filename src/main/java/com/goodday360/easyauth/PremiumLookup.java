package com.goodday360.easyauth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import net.minecraft.core.UUIDUtil;

/**
 * Checks the public Mojang profile endpoint to tell whether a username belongs to a purchased
 * account. Positive and negative answers are cached briefly; network failure falls back to the
 * UUID the client sent in its hello packet (a purchased client sends its real Mojang UUID, an
 * offline launcher sends the offline UUID).
 */
public final class PremiumLookup {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private static final ConcurrentHashMap<String, Cached> CACHE = new ConcurrentHashMap<>();
    private static final long POSITIVE_TTL_MS = 10 * 60 * 1000L;
    private static final long NEGATIVE_TTL_MS = 5 * 60 * 1000L;

    private PremiumLookup() {}

    private record Cached(boolean premium, long expiresAt) {}

    public static void lookupAsync(String name, UUID clientProfileId, Consumer<Boolean> callback) {
        Cached cached = CACHE.get(name.toLowerCase(Locale.ROOT));
        if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
            callback.accept(cached.premium);
            return;
        }
        Thread.ofVirtual().name("easy-auth-premium-lookup").start(() -> callback.accept(lookupNetwork(name, clientProfileId)));
    }

    public static boolean lookupNetwork(String name, UUID clientProfileId) {
        String key = name.toLowerCase(Locale.ROOT);
        Cached cached = CACHE.get(key);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt > now) {
            return cached.premium;
        }
        try {
            URI uri = URI.create("https://api.mojang.com/users/profiles/minecraft/"
                    + URLEncoder.encode(name, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(3))
                    .header("User-Agent", "easy-auth/0.2.0")
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200 && response.body().contains("\"id\"")) {
                CACHE.put(key, new Cached(true, now + POSITIVE_TTL_MS));
                return true;
            }
            if (response.statusCode() == 204 || response.statusCode() == 404) {
                CACHE.put(key, new Cached(false, now + NEGATIVE_TTL_MS));
                return false;
            }
            EasyAuthMod.LOGGER.warn("Mojang profile lookup for {} returned HTTP {}", name, response.statusCode());
        } catch (Exception e) {
            EasyAuthMod.LOGGER.warn("Mojang profile lookup failed for {}: {}", name, e.toString());
        }
        // Unknown: a purchased client sends its real profile UUID, an offline launcher the offline one.
        if (clientProfileId == null) {
            return false;
        }
        return !clientProfileId.equals(UUIDUtil.createOfflinePlayerUUID(name));
    }
}
