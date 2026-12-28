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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.core.UUIDUtil;

/**
 * Checks the public Mojang profile endpoint to tell whether a username belongs to a purchased
 * account and whether the client sent that account's profile UUID. On an offline-mode server
 * a signed-in purchased client is auto-logged in; an offline or not-signed-in client (even with
 * the same name) still joins through the PIN flow.
 */
public final class PremiumLookup {
    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    private static final ConcurrentHashMap<String, Cached> CACHE = new ConcurrentHashMap<>();
    private static final Pattern ID_PATTERN = Pattern.compile("\"id\"\\s*:\\s*\"([0-9a-fA-F]{32})\"");
    private static final long POSITIVE_TTL_MS = 10 * 60 * 1000L;
    private static final long NEGATIVE_TTL_MS = 5 * 60 * 1000L;

    private PremiumLookup() {}

    /** The Mojang profile UUID for a purchased name, or null for a non-purchased name. */
    private record Cached(UUID profileId, long expiresAt) {}

    /**
     * Calls {@code callback} with true when the name is a purchased account and the client sent
     * that account's profile UUID (a signed-in Microsoft client), false for the offline flow.
     */
    public static void lookupAsync(String name, UUID clientProfileId, Consumer<Boolean> callback) {
        String key = name.toLowerCase(Locale.ROOT);
        Cached cached = CACHE.get(key);
        if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
            callback.accept(matchesSignedIn(cached, clientProfileId));
            return;
        }
        Thread.ofVirtual().name("easy-auth-premium-lookup").start(() ->
                callback.accept(lookupNetwork(name, clientProfileId)));
    }

    public static boolean lookupNetwork(String name, UUID clientProfileId) {
        String key = name.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Cached cached = CACHE.get(key);
        if (cached != null && cached.expiresAt > now) {
            return matchesSignedIn(cached, clientProfileId);
        }
        try {
            URI uri = URI.create("https://api.mojang.com/users/profiles/minecraft/"
                    + URLEncoder.encode(name, StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(3))
                    .header("User-Agent", "easy-auth/0.2.2")
                    .GET()
                    .build();
            HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                Matcher matcher = ID_PATTERN.matcher(response.body());
                if (matcher.find()) {
                    UUID profileId = Pin.parseUuid(matcher.group(1).toLowerCase(Locale.ROOT));
                    if (profileId != null) {
                        cached = new Cached(profileId, now + POSITIVE_TTL_MS);
                        CACHE.put(key, cached);
                        return matchesSignedIn(cached, clientProfileId);
                    }
                }
                EasyAuthMod.LOGGER.warn("Mojang profile lookup for {} returned an unrecognized body", name);
            } else if (response.statusCode() == 204 || response.statusCode() == 404) {
                cached = new Cached(null, now + NEGATIVE_TTL_MS);
                CACHE.put(key, cached);
                return false;
            } else {
                EasyAuthMod.LOGGER.warn("Mojang profile lookup for {} returned HTTP {}", name, response.statusCode());
            }
        } catch (Exception e) {
            EasyAuthMod.LOGGER.warn("Mojang profile lookup failed for {}: {}", name, e.toString());
        }
        // Unknown: a signed-in client sends its real Mojang profile UUID, an offline one the offline UUID.
        return clientProfileId != null && !clientProfileId.equals(UUIDUtil.createOfflinePlayerUUID(name));
    }

    private static boolean matchesSignedIn(Cached cached, UUID clientProfileId) {
        return cached.profileId != null && cached.profileId.equals(clientProfileId);
    }
}
