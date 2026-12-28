package com.goodday360.easyauth;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.authlib.GameProfile;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.portal.TeleportTransition;

/** The auth flow: who must register or log in, the PIN check, IP sessions and the commands. */
public final class AuthManager {
    public static final long SESSION_MINUTES = 30;

    private static final long TICKS_PER_SECOND = 20;
    private static final long SESSION_MILLIS = SESSION_MINUTES * 60 * 1000;
    private static final long SESSION_REFRESH_TICKS = 30 * TICKS_PER_SECOND;
    private static final long FLUSH_TICKS = 60 * TICKS_PER_SECOND;
    private static final int MAX_FAILURES = 5;
    private static final long LOCKOUT_TICKS = 60 * TICKS_PER_SECOND;
    private static final long AUTH_TIMEOUT_TICKS = 90 * TICKS_PER_SECOND;
    private static final long ACTION_COOLDOWN_TICKS = 10;
    private static final long ATTEMPT_KEEP_TICKS = 60 * 60 * TICKS_PER_SECOND;
    private static final long LOAD_RETRY_TICKS = 10 * TICKS_PER_SECOND;
    private static final double ANCHOR_EPSILON_SQ = 0.25;

    private static final String UNAVAILABLE =
            "Account storage is unavailable. Try again later, or contact an administrator.";

    private static final Object LOCK = new Object();
    private static final State STATE = new State();
    private static final Set<UUID> PREMIUM_PROFILES = ConcurrentHashMap.newKeySet();

    private AuthManager() {}

    public enum Step {
        REGISTER, LOGIN, RESET;

        String dialog() {
            return switch (this) {
                case REGISTER -> Dialogs.REGISTER;
                case LOGIN -> Dialogs.LOGIN;
                case RESET -> Dialogs.RESET;
            };
        }
    }

    private static final class Attempts {
        int failures;
        long lockoutUntil;
        long last;
    }

    private static final class Online {
        Step step;
        boolean locked;
        double[] anchor;
        String ip;
        GameType originalMode;
        long lastAction;
        long authDeadline;
        boolean lockPending;
        boolean restorePending;
        boolean disconnecting;

        static Online authenticated(String ip, GameType mode) {
            Online online = new Online();
            online.ip = ip;
            online.originalMode = mode;
            return online;
        }

        static Online locked(String ip, GameType originalMode, double[] anchor, Step step, long deadline) {
            Online online = new Online();
            online.locked = true;
            online.step = step;
            online.anchor = anchor;
            online.ip = ip;
            online.originalMode = originalMode;
            online.authDeadline = deadline;
            return online;
        }
    }

    private static final class State {
        MinecraftServer server;
        Map<UUID, Store.Account> accounts = new LinkedHashMap<>();
        Map<UUID, Store.Session> sessions = new LinkedHashMap<>();
        Map<UUID, Online> online = new LinkedHashMap<>();
        Map<UUID, Attempts> attempts = new HashMap<>();
        long clock;
        long nextSalt;
        boolean loaded;
        boolean writable;
        boolean dirty;
        long lastFlush;
        long loadRetryAt;
        String problem;

        void reset() {
            server = null;
            accounts = new LinkedHashMap<>();
            sessions = new LinkedHashMap<>();
            online = new LinkedHashMap<>();
            attempts = new HashMap<>();
            clock = 0;
            nextSalt = 0;
            loaded = false;
            writable = false;
            dirty = false;
            lastFlush = 0;
            loadRetryAt = 0;
            problem = null;
        }
    }

    private enum DecisionType { NONE, SHOW, RESTORE, STORAGE }

    private record Decision(DecisionType type, Step step, GameType mode) {
        static Decision none() { return new Decision(DecisionType.NONE, null, null); }
        static Decision show(Step step) { return new Decision(DecisionType.SHOW, step, null); }
        static Decision restore(GameType mode) { return new Decision(DecisionType.RESTORE, null, mode); }
        static Decision storage() { return new Decision(DecisionType.STORAGE, null, null); }
    }

    private record TickItem(UUID uuid, boolean locked, double[] anchor, boolean lockPending,
                            boolean restorePending, GameType originalMode, long authDeadline,
                            boolean disconnecting) {}

    // -----------------------------------------------------------------------------------------
    // Login integration
    // -----------------------------------------------------------------------------------------

    public static void markPremium(UUID offlineUuid) {
        PREMIUM_PROFILES.add(offlineUuid);
    }

    public static boolean isPremiumProfile(GameProfile profile) {
        return profile != null && profile.properties() != null
                && (profile.properties().containsKey("textures") || PREMIUM_PROFILES.contains(profile.id()));
    }

    // -----------------------------------------------------------------------------------------
    // Lifecycle and ticks
    // -----------------------------------------------------------------------------------------

    private static void bind(MinecraftServer server, boolean immediateLoad) {
        boolean doLoad = false;
        synchronized (LOCK) {
            if (STATE.server != server) {
                STATE.reset();
                STATE.server = server;
                doLoad = true;
            } else if (!STATE.loaded && (immediateLoad || STATE.clock >= STATE.loadRetryAt)) {
                STATE.loadRetryAt = STATE.clock + LOAD_RETRY_TICKS;
                doLoad = true;
            }
        }
        if (doLoad) {
            load(server);
        }
    }

    private static void load(MinecraftServer server) {
        Store.Loaded loaded = null;
        String error = null;
        try {
            loaded = Store.load(server);
        } catch (Exception e) {
            error = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        synchronized (LOCK) {
            if (STATE.server != server) {
                return;
            }
            if (loaded != null) {
                loaded.sessions.keySet().retainAll(loaded.accounts.keySet());
                long clock = Math.max(STATE.clock, loaded.clock);
                STATE.accounts = loaded.accounts;
                STATE.sessions = loaded.sessions;
                STATE.clock = clock;
                STATE.nextSalt = loaded.nextSalt;
                STATE.loaded = true;
                STATE.writable = loaded.writable;
                STATE.dirty = false;
                STATE.lastFlush = clock;
                STATE.problem = loaded.problem;
            } else {
                STATE.loaded = false;
                STATE.writable = false;
                STATE.problem = error;
                STATE.loadRetryAt = STATE.clock + LOAD_RETRY_TICKS;
            }
        }
    }

    public static void onServerStopping(MinecraftServer server) {
        List<Map.Entry<UUID, GameType>> locked = new ArrayList<>();
        synchronized (LOCK) {
            if (STATE.server != server) {
                return;
            }
            for (Map.Entry<UUID, Online> entry : STATE.online.entrySet()) {
                Online online = entry.getValue();
                if (online.locked || online.restorePending) {
                    locked.add(Map.entry(entry.getKey(), online.originalMode));
                }
            }
        }
        for (Map.Entry<UUID, GameType> entry : locked) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null) {
                restoreMode(player, entry.getValue());
            }
        }
        flush(server);
        PREMIUM_PROFILES.clear();
    }

    public static void tick(MinecraftServer server) {
        bind(server, false);
        List<TickItem> items = new ArrayList<>();
        boolean flushNow;
        boolean loadNow = false;
        long now;
        synchronized (LOCK) {
            if (STATE.server != server) {
                return;
            }
            long nextClock = STATE.clock + 1;
            STATE.clock = nextClock;
            now = nextClock;

            if (now % (60 * TICKS_PER_SECOND) == 0) {
                STATE.attempts.values().removeIf(a -> a.lockoutUntil <= now && now - a.last >= ATTEMPT_KEEP_TICKS);
            }

            if (now % SESSION_REFRESH_TICKS == 0) {
                long stamp = System.currentTimeMillis();
                boolean changed = false;
                for (Map.Entry<UUID, Online> entry : STATE.online.entrySet()) {
                    if (!entry.getValue().locked) {
                        Store.Session session = STATE.sessions.get(entry.getKey());
                        if (session != null) {
                            session.lastSeen = stamp;
                            changed = true;
                        }
                    }
                }
                if (changed) {
                    STATE.dirty = true;
                }
            }

            for (Map.Entry<UUID, Online> entry : STATE.online.entrySet()) {
                Online online = entry.getValue();
                if (online.locked || online.lockPending || online.restorePending) {
                    items.add(new TickItem(
                            entry.getKey(), online.locked,
                            online.anchor == null ? null : online.anchor.clone(),
                            online.lockPending, online.restorePending, online.originalMode,
                            online.authDeadline, online.disconnecting));
                }
            }

            flushNow = STATE.writable && STATE.dirty && now - STATE.lastFlush >= FLUSH_TICKS;
            loadNow = !STATE.loaded && now >= STATE.loadRetryAt;
            if (loadNow) {
                STATE.loadRetryAt = now + LOAD_RETRY_TICKS;
            }
        }

        if (loadNow) {
            load(server);
        }

        for (TickItem item : items) {
            ServerPlayer player = server.getPlayerList().getPlayer(item.uuid());
            if (player == null) {
                continue;
            }

            if (item.locked() && !item.disconnecting() && item.authDeadline() > 0 && now >= item.authDeadline()) {
                if (server.isSingleplayer()) {
                    complete(server, item.uuid(), "Account connection timed out.", true);
                } else {
                    setDisconnecting(item.uuid());
                    player.connection.disconnect(Component.literal(
                            "You took too long to sign in. Reconnect to finish securing your account."));
                }
                continue;
            }
            if (item.disconnecting()) {
                continue;
            }

            if (item.locked() && item.anchor() != null) {
                double[] anchor = item.anchor();
                double dx = player.getX() - anchor[0];
                double dy = player.getY() - anchor[1];
                double dz = player.getZ() - anchor[2];
                if (dx * dx + dy * dy + dz * dz > ANCHOR_EPSILON_SQ) {
                    player.teleportTo(anchor[0], anchor[1], anchor[2]);
                }
            }

            if (item.lockPending()
                    && (player.gameMode() == GameType.SPECTATOR || player.setGameMode(GameType.SPECTATOR))) {
                setLockPending(item.uuid(), false);
            }

            if (item.restorePending() && forceGameMode(server, player, item.originalMode())) {
                setRestorePending(item.uuid(), false);
            }
        }

        if (flushNow) {
            flush(server);
        }
    }

    // -----------------------------------------------------------------------------------------
    // Player hooks
    // -----------------------------------------------------------------------------------------

    public static void onPlayerJoin(MinecraftServer server, ServerPlayer player) {
        bind(server, true);
        UUID uuid = player.getUUID();
        GameProfile profile = player.getGameProfile();
        if (profile == null || profile.name() == null) {
            return;
        }
        boolean premium = isPremiumProfile(profile);
        String ip = player.getIpAddress();
        if (ip == null || ip.isEmpty()) {
            ip = "local";
        }
        GameType mode = player.gameMode.getGameModeForPlayer();
        GameType previous = player.gameMode.getPreviousGameModeForPlayer();
        double[] anchor = new double[] {player.getX(), player.getY(), player.getZ()};
        String name = cleanName(profile.name());
        long now = System.currentTimeMillis();

        Decision decision;
        synchronized (LOCK) {
            long deadline = STATE.clock + AUTH_TIMEOUT_TICKS;
            if (premium) {
                STATE.online.put(uuid, Online.authenticated(ip, mode));
                decision = Decision.none();
            } else if (!STATE.loaded) {
                STATE.online.put(uuid, Online.locked(ip, originalMode(mode, previous), anchor, null, deadline));
                decision = Decision.storage();
            } else {
                Store.Session session = STATE.sessions.get(uuid);
                boolean fresh = session != null && session.ip.equals(ip)
                        && now - session.lastSeen <= SESSION_MILLIS;
                if (fresh) {
                    Store.Account account = STATE.accounts.get(uuid);
                    if (account != null && !account.name.equals(name)) {
                        account.name = name;
                        STATE.dirty = true;
                    }
                    if (session != null) {
                        session.lastSeen = now;
                        STATE.dirty = true;
                    }
                    GameType restore = originalMode(mode, previous);
                    STATE.online.put(uuid, Online.authenticated(ip, mode));
                    decision = mode == GameType.SPECTATOR && restore != GameType.SPECTATOR
                            ? Decision.restore(restore)
                            : Decision.none();
                } else if (STATE.accounts.containsKey(uuid)) {
                    STATE.online.put(uuid, Online.locked(ip, originalMode(mode, previous), anchor, Step.LOGIN, deadline));
                    decision = Decision.show(Step.LOGIN);
                } else if (STATE.writable) {
                    STATE.online.put(uuid, Online.locked(ip, originalMode(mode, previous), anchor, Step.REGISTER, deadline));
                    decision = Decision.show(Step.REGISTER);
                } else {
                    STATE.online.put(uuid, Online.locked(ip, originalMode(mode, previous), anchor, null, deadline));
                    decision = Decision.storage();
                }
            }
        }

        switch (decision.type()) {
            case NONE -> {}
            case SHOW -> {
                lockPlayer(server, uuid, player);
                showStep(server, uuid, decision.step());
            }
            case RESTORE -> {
                if (!forceGameMode(server, player, decision.mode())) {
                    setRestorePending(uuid, true);
                }
            }
            case STORAGE -> {
                lockPlayer(server, uuid, player);
                show(server, uuid, Dialogs.ERR_STORAGE);
            }
        }
    }

    public static void onPlayerLogout(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        Online online;
        synchronized (LOCK) {
            online = STATE.online.remove(uuid);
            if (online != null && !online.locked) {
                Store.Session session = STATE.sessions.get(uuid);
                if (session != null) {
                    session.lastSeen = System.currentTimeMillis();
                    STATE.dirty = true;
                }
            }
        }
        if (online == null) {
            PREMIUM_PROFILES.remove(uuid);
            return;
        }
        if (online.locked || online.restorePending) {
            restoreMode(player, online.originalMode);
        }
        flush(server);
        PREMIUM_PROFILES.remove(uuid);
    }

    public static boolean isLocked(UUID uuid) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            return online != null && online.locked;
        }
    }

    public static boolean cancelDimensionChange(ServerPlayer player, TeleportTransition transition) {
        if (!isLocked(player.getUUID())) {
            return false;
        }
        return transition.newLevel() != player.level();
    }

    // -----------------------------------------------------------------------------------------
    // Custom dialog clicks
    // -----------------------------------------------------------------------------------------

    public static boolean onCustomClick(ServerPlayer player, ServerboundCustomClickActionPacket packet) {
        String id = packet.id().toString();
        Step expected;
        if (id.equals(Dialogs.REGISTER_ACTION)) {
            expected = Step.REGISTER;
        } else if (id.equals(Dialogs.LOGIN_ACTION)) {
            expected = Step.LOGIN;
        } else if (id.equals(Dialogs.RESET_ACTION)) {
            expected = Step.RESET;
        } else if (id.equals(Dialogs.RETRY) || id.equals(Dialogs.CANCEL) || id.equals(Dialogs.DISCONNECT)) {
            expected = null;
        } else {
            return false;
        }

        MinecraftServer server = player.level().getServer();
        UUID uuid = player.getUUID();
        bind(server, true);
        boolean known;
        synchronized (LOCK) {
            known = STATE.online.containsKey(uuid);
        }
        if (!known) {
            clearDialog(player);
            return true;
        }

        long now;
        synchronized (LOCK) {
            now = STATE.clock;
        }

        if (id.equals(Dialogs.RETRY)) {
            retry(server, player);
            return true;
        }
        if (id.equals(Dialogs.CANCEL)) {
            cancel(server, player);
            return true;
        }
        if (id.equals(Dialogs.DISCONNECT)) {
            disconnect(server, player);
            return true;
        }

        boolean throttled;
        boolean locked;
        Step step;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online == null) {
                return true;
            }
            throttled = now - online.lastAction < ACTION_COOLDOWN_TICKS;
            if (!throttled) {
                online.lastAction = now;
            }
            if (online.locked) {
                online.authDeadline = now + AUTH_TIMEOUT_TICKS;
            }
            locked = online.locked;
            step = online.step;
        }
        if (throttled) {
            answerStale(server, player);
            return true;
        }
        if (step != expected) {
            answerStale(server, player);
            return true;
        }
        if (expected == Step.LOGIN && !locked) {
            answerStale(server, player);
            return true;
        }
        if (expected == Step.RESET && locked) {
            answerStale(server, player);
            return true;
        }

        Tag payloadTag = packet.payload().orElse(null);
        CompoundTag payload = payloadTag instanceof CompoundTag compound ? compound : null;
        switch (expected) {
            case REGISTER -> register(server, player, locked, payload);
            case LOGIN -> login(server, player, payload);
            case RESET -> reset(server, player, payload);
        }
        return true;
    }

    private static String payloadString(CompoundTag payload, String key) {
        if (payload == null) {
            return null;
        }
        String value = payload.getString(key).orElse(null);
        if (value == null) {
            return null;
        }
        if (value.length() > 64) {
            return null;
        }
        return value;
    }

    private static boolean isOnlineLocked(UUID uuid) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            return online != null && online.locked;
        }
    }

    private static void register(MinecraftServer server, ServerPlayer player, boolean locked, CompoundTag payload) {
        UUID uuid = player.getUUID();
        String error = locked ? Dialogs.ERR_INVALID : Dialogs.free(Dialogs.ERR_INVALID);
        String newPin = payloadString(payload, "new_pin");
        if (newPin == null) {
            show(server, uuid, error);
            return;
        }
        String confirm = payloadString(payload, "confirm_pin");
        if (confirm == null) {
            show(server, uuid, error);
            return;
        }
        if (!Pin.valid(newPin)) {
            show(server, uuid, error);
            return;
        }
        if (!newPin.equals(confirm)) {
            show(server, uuid, locked ? Dialogs.ERR_MISMATCH : Dialogs.free(Dialogs.ERR_MISMATCH));
            return;
        }

        byte[] salt;
        boolean writable;
        boolean already;
        synchronized (LOCK) {
            salt = Pin.newSalt(uuid, STATE.clock, STATE.nextSalt);
            writable = STATE.writable;
            already = STATE.accounts.containsKey(uuid);
        }
        if (already) {
            if (locked) {
                setStep(uuid, Step.LOGIN);
                show(server, uuid, Dialogs.ERR_ALREADY);
            } else {
                clearDialog(player);
                player.sendSystemMessage(Component.literal("An account already exists. Use /reset_pin to change its PIN."));
                setStep(uuid, null);
            }
            return;
        }
        if (!writable) {
            show(server, uuid, locked ? Dialogs.ERR_STORAGE : Dialogs.free(Dialogs.ERR_STORAGE));
            return;
        }

        byte[] hash = Pin.derive(newPin, salt, Pin.ITERATIONS);
        long now = System.currentTimeMillis();
        String name = cleanName(player.getGameProfile().name());
        byte[] bytes;
        synchronized (LOCK) {
            String ip = "local";
            Online online = STATE.online.get(uuid);
            if (online != null && online.ip != null) {
                ip = online.ip;
            }
            STATE.accounts.put(uuid, new Store.Account(name, salt, hash, Pin.ITERATIONS, now, now));
            STATE.sessions.put(uuid, new Store.Session(ip, now));
            STATE.nextSalt = STATE.nextSalt + 1;
            STATE.attempts.remove(uuid);
            if (online != null) {
                online.step = null;
            }
            STATE.dirty = true;
            bytes = Store.serialize(STATE.accounts, STATE.sessions, STATE.clock, STATE.nextSalt);
        }

        try {
            Store.write(server, bytes);
        } catch (IOException e) {
            synchronized (LOCK) {
                STATE.accounts.remove(uuid);
                STATE.sessions.remove(uuid);
                STATE.dirty = true;
            }
            show(server, uuid, locked ? Dialogs.ERR_STORAGE : Dialogs.free(Dialogs.ERR_STORAGE));
            return;
        }
        complete(server, uuid, "Account secured.", true);
    }

    private static void login(MinecraftServer server, ServerPlayer player, CompoundTag payload) {
        UUID uuid = player.getUUID();
        String entered = payloadString(payload, "pin");
        if (entered == null || entered.isEmpty() || entered.length() > 64) {
            failAttempt(server, uuid, Dialogs.ERR_WRONG, true);
            return;
        }

        Store.Account account;
        String ip;
        boolean writable;
        boolean lockedOut;
        synchronized (LOCK) {
            Store.Account stored = STATE.accounts.get(uuid);
            account = stored == null ? null : stored.copy();
            Online online = STATE.online.get(uuid);
            ip = online != null && online.ip != null ? online.ip : "local";
            writable = STATE.writable;
            Attempts attempts = STATE.attempts.get(uuid);
            lockedOut = attempts != null && STATE.clock < attempts.lockoutUntil;
        }
        if (lockedOut) {
            show(server, uuid, Dialogs.ERR_LOCKED);
            return;
        }
        if (account == null) {
            setStep(uuid, Step.REGISTER);
            show(server, uuid, Dialogs.REGISTER);
            return;
        }

        byte[] hash = Pin.derive(entered, account.salt, account.iterations);
        if (!Pin.sameDigest(hash, account.hash)) {
            failAttempt(server, uuid, Dialogs.ERR_WRONG, true);
            return;
        }

        long now = System.currentTimeMillis();
        String name = cleanName(player.getGameProfile().name());
        byte[] bytes;
        synchronized (LOCK) {
            Store.Account stored = STATE.accounts.get(uuid);
            if (stored != null && !stored.name.equals(name)) {
                stored.name = name;
                stored.updated = now;
            }
            STATE.sessions.put(uuid, new Store.Session(ip, now));
            STATE.attempts.remove(uuid);
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.step = null;
            }
            STATE.dirty = true;
            bytes = Store.serialize(STATE.accounts, STATE.sessions, STATE.clock, STATE.nextSalt);
        }
        if (writable) {
            try {
                Store.write(server, bytes);
            } catch (IOException ignored) {
                // In-memory session still works; the next flush retries.
            }
        }
        complete(server, uuid, "Welcome back.", true);
    }

    private static void reset(MinecraftServer server, ServerPlayer player, CompoundTag payload) {
        UUID uuid = player.getUUID();
        String current = payloadString(payload, "current_pin");
        if (current == null) {
            show(server, uuid, Dialogs.ERR_WRONG_CURRENT_FREE);
            return;
        }
        String newPin = payloadString(payload, "new_pin");
        if (newPin == null) {
            show(server, uuid, Dialogs.ERR_INVALID_FREE);
            return;
        }
        String confirm = payloadString(payload, "confirm_pin");
        if (confirm == null) {
            show(server, uuid, Dialogs.ERR_INVALID_FREE);
            return;
        }
        if (!Pin.valid(newPin)) {
            show(server, uuid, Dialogs.ERR_INVALID_FREE);
            return;
        }
        if (!newPin.equals(confirm)) {
            show(server, uuid, Dialogs.ERR_MISMATCH_FREE);
            return;
        }
        if (current.isEmpty() || current.length() > 64) {
            failAttempt(server, uuid, Dialogs.ERR_WRONG_CURRENT_FREE, false);
            return;
        }

        Store.Account account;
        String ip;
        boolean writable;
        boolean lockedOut;
        long clock;
        synchronized (LOCK) {
            Store.Account stored = STATE.accounts.get(uuid);
            account = stored == null ? null : stored.copy();
            Online online = STATE.online.get(uuid);
            ip = online != null && online.ip != null ? online.ip : "local";
            writable = STATE.writable;
            Attempts attempts = STATE.attempts.get(uuid);
            lockedOut = attempts != null && STATE.clock < attempts.lockoutUntil;
            clock = STATE.clock;
        }
        if (lockedOut) {
            show(server, uuid, Dialogs.ERR_LOCKED_FREE);
            return;
        }
        if (account == null) {
            setStep(uuid, Step.REGISTER);
            show(server, uuid, Dialogs.REGISTER_FREE);
            return;
        }
        byte[] currentHash = Pin.derive(current, account.salt, account.iterations);
        if (!Pin.sameDigest(currentHash, account.hash)) {
            failAttempt(server, uuid, Dialogs.ERR_WRONG_CURRENT_FREE, false);
            return;
        }
        if (!writable) {
            show(server, uuid, Dialogs.ERR_STORAGE_FREE);
            return;
        }

        long now = System.currentTimeMillis();
        byte[] salt = Pin.newSalt(uuid, clock, nextSalt());
        byte[] newHash = Pin.derive(newPin, salt, Pin.ITERATIONS);
        String name = cleanName(player.getGameProfile().name());
        Store.Account oldAccount = account.copy();
        Store.Session oldSession;
        synchronized (LOCK) {
            Store.Session stored = STATE.sessions.get(uuid);
            oldSession = stored == null ? null : stored.copy();
        }
        byte[] bytes;
        synchronized (LOCK) {
            STATE.accounts.put(uuid, new Store.Account(name, salt, newHash, Pin.ITERATIONS, oldAccount.created, now));
            STATE.sessions.put(uuid, new Store.Session(ip, now));
            STATE.nextSalt = STATE.nextSalt + 1;
            STATE.attempts.remove(uuid);
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.step = null;
            }
            STATE.dirty = true;
            bytes = Store.serialize(STATE.accounts, STATE.sessions, STATE.clock, STATE.nextSalt);
        }
        try {
            Store.write(server, bytes);
        } catch (IOException e) {
            synchronized (LOCK) {
                STATE.accounts.put(uuid, oldAccount.copy());
                if (oldSession != null) {
                    STATE.sessions.put(uuid, oldSession.copy());
                } else {
                    STATE.sessions.remove(uuid);
                }
                Online online = STATE.online.get(uuid);
                if (online != null) {
                    online.step = Step.RESET;
                }
                STATE.dirty = true;
            }
            show(server, uuid, Dialogs.ERR_STORAGE_FREE);
            return;
        }
        complete(server, uuid, "PIN changed. Other sessions were signed out.", false);
    }

    private static long nextSalt() {
        synchronized (LOCK) {
            return STATE.nextSalt;
        }
    }

    private static void disconnect(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        if (!isOnlineLocked(uuid)) {
            answerStale(server, player);
            return;
        }
        if (server.isSingleplayer()) {
            complete(server, uuid, "Account connection cancelled.", true);
            return;
        }
        setDisconnecting(uuid);
        player.connection.disconnect(Component.literal(
                "Disconnected from Easy Auth. Rejoin to finish securing your account."));
    }

    private static void cancel(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        Step step;
        boolean locked;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            step = online == null ? null : online.step;
            locked = online != null && online.locked;
        }
        if (step == Step.RESET && !locked) {
            setStep(uuid, null);
            clearDialog(player);
            player.sendOverlayMessage(Component.literal("PIN change cancelled."));
        } else {
            answerStale(server, player);
        }
    }

    private static void retry(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        bind(server, true);
        long now;
        synchronized (LOCK) {
            now = STATE.clock;
            Online online = STATE.online.get(uuid);
            if (online != null && online.locked) {
                online.authDeadline = now + AUTH_TIMEOUT_TICKS;
            }
        }
        Step step;
        boolean locked;
        boolean hasAccount;
        boolean writable;
        boolean loaded;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            step = online == null ? null : online.step;
            locked = online != null && online.locked;
            hasAccount = STATE.accounts.containsKey(uuid);
            writable = STATE.writable;
            loaded = STATE.loaded;
        }
        if (step == null && !locked) {
            clearDialog(player);
            return;
        }
        if (!loaded) {
            show(server, uuid, locked ? Dialogs.ERR_STORAGE : Dialogs.ERR_STORAGE_FREE);
            return;
        }
        if (locked) {
            if (step == Step.REGISTER) {
                if (hasAccount) {
                    setStep(uuid, Step.LOGIN);
                    show(server, uuid, Dialogs.LOGIN);
                } else if (writable) {
                    show(server, uuid, Dialogs.REGISTER);
                } else {
                    show(server, uuid, Dialogs.ERR_STORAGE);
                }
            } else {
                if (hasAccount) {
                    setStep(uuid, Step.LOGIN);
                    show(server, uuid, Dialogs.LOGIN);
                } else if (writable) {
                    setStep(uuid, Step.REGISTER);
                    show(server, uuid, Dialogs.REGISTER);
                } else {
                    show(server, uuid, Dialogs.ERR_STORAGE);
                }
            }
            return;
        }
        if (step == Step.RESET) {
            if (hasAccount) {
                show(server, uuid, Dialogs.RESET);
            } else if (writable) {
                setStep(uuid, Step.REGISTER);
                show(server, uuid, Dialogs.REGISTER_FREE);
            } else {
                show(server, uuid, Dialogs.ERR_STORAGE_FREE);
            }
        } else if (step == Step.REGISTER) {
            if (hasAccount) {
                clearDialog(player);
                player.sendSystemMessage(Component.literal("An account already exists. Use /reset_pin to change its PIN."));
                setStep(uuid, null);
            } else if (writable) {
                show(server, uuid, Dialogs.REGISTER_FREE);
            } else {
                show(server, uuid, Dialogs.ERR_STORAGE_FREE);
            }
        } else {
            clearDialog(player);
            setStep(uuid, null);
        }
    }

    // -----------------------------------------------------------------------------------------
    // Commands
    // -----------------------------------------------------------------------------------------

    public static void resetCommand(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can reset a PIN."));
            return;
        }
        MinecraftServer server = player.level().getServer();
        ensureLoaded(server);
        UUID uuid = player.getUUID();
        boolean premium = isPremiumProfile(player.getGameProfile());
        boolean locked;
        boolean hasAccount;
        boolean writable;
        boolean loaded;
        Step lockedStep = null;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            locked = online != null && online.locked;
            if (locked) {
                lockedStep = online.step;
            }
            hasAccount = STATE.accounts.containsKey(uuid);
            writable = STATE.writable;
            loaded = STATE.loaded;
        }
        if (locked) {
            player.sendOverlayMessage(Component.literal("Log in first."));
            if (lockedStep != null) {
                showStep(server, uuid, lockedStep);
            } else {
                show(server, uuid, Dialogs.ERR_STORAGE);
            }
            return;
        }
        if (!loaded) {
            player.sendSystemMessage(Component.literal(UNAVAILABLE));
            return;
        }
        if (!hasAccount) {
            if (premium) {
                player.sendSystemMessage(Component.literal("Your account is secured by Microsoft; no PIN is needed."));
                return;
            }
            if (!writable) {
                player.sendSystemMessage(Component.literal(UNAVAILABLE));
                return;
            }
            setStep(uuid, Step.REGISTER);
            show(server, uuid, Dialogs.REGISTER_FREE);
            return;
        }
        if (!writable) {
            player.sendSystemMessage(Component.literal(UNAVAILABLE));
            return;
        }
        setStep(uuid, Step.RESET);
        show(server, uuid, Dialogs.RESET);
    }

    public static void logoutCommand(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.literal("Only a player can log out."));
            return;
        }
        MinecraftServer server = player.level().getServer();
        ensureLoaded(server);
        UUID uuid = player.getUUID();
        boolean premium = isPremiumProfile(player.getGameProfile());
        if (premium) {
            player.sendSystemMessage(Component.literal(
                    "Your account is secured by Microsoft; there is no PIN session to end."));
            return;
        }

        boolean locked;
        boolean hasAccount;
        boolean writable;
        boolean loaded;
        Step lockedStep = null;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            locked = online != null && online.locked;
            if (locked) {
                lockedStep = online.step;
            }
            hasAccount = STATE.accounts.containsKey(uuid);
            writable = STATE.writable;
            loaded = STATE.loaded;
        }
        if (locked) {
            player.sendOverlayMessage(Component.literal("Log in first."));
            if (lockedStep != null) {
                showStep(server, uuid, lockedStep);
            } else {
                show(server, uuid, Dialogs.ERR_STORAGE);
            }
            return;
        }
        if (!loaded || !writable) {
            player.sendSystemMessage(Component.literal(UNAVAILABLE));
            return;
        }
        if (!hasAccount) {
            player.sendSystemMessage(Component.literal("You have no PIN account to log out of."));
            return;
        }

        GameType mode = player.gameMode.getGameModeForPlayer();
        GameType previous = player.gameMode.getPreviousGameModeForPlayer();
        GameType restore = originalMode(mode, previous);
        double[] anchor = new double[] {player.getX(), player.getY(), player.getZ()};
        Store.Session oldSession;
        synchronized (LOCK) {
            Store.Session stored = STATE.sessions.get(uuid);
            oldSession = stored == null ? null : stored.copy();
        }
        byte[] bytes;
        synchronized (LOCK) {
            long deadline = STATE.clock + AUTH_TIMEOUT_TICKS;
            STATE.sessions.remove(uuid);
            STATE.dirty = true;
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.locked = true;
                online.step = Step.LOGIN;
                online.anchor = anchor;
                online.originalMode = restore;
                online.lockPending = false;
                online.restorePending = false;
                online.authDeadline = deadline;
                online.disconnecting = false;
            }
            bytes = Store.serialize(STATE.accounts, STATE.sessions, STATE.clock, STATE.nextSalt);
        }
        try {
            Store.write(server, bytes);
        } catch (IOException e) {
            synchronized (LOCK) {
                if (oldSession != null) {
                    STATE.sessions.put(uuid, oldSession.copy());
                }
                Online online = STATE.online.get(uuid);
                if (online != null) {
                    online.locked = false;
                    online.step = null;
                    online.anchor = null;
                    online.originalMode = mode;
                }
                STATE.dirty = true;
            }
            player.sendSystemMessage(Component.literal("Account storage is unavailable; the logout was not saved."));
            return;
        }

        lockPlayer(server, uuid, player);
        showStep(server, uuid, Step.LOGIN);
        player.sendOverlayMessage(Component.literal("Logged out."));
    }

    private static void ensureLoaded(MinecraftServer server) {
        bind(server, true);
    }

    // -----------------------------------------------------------------------------------------
    // State helpers and game calls
    // -----------------------------------------------------------------------------------------

    private static void show(MinecraftServer server, UUID uuid, String dialogId) {
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player == null) {
            return;
        }
        player.openDialog(Holder.direct(Dialogs.create(dialogId)));
    }

    private static void showStep(MinecraftServer server, UUID uuid, Step step) {
        show(server, uuid, step.dialog());
    }

    private static void clearDialog(ServerPlayer player) {
        if (player.connection != null) {
            player.connection.send(ClientboundClearDialogPacket.INSTANCE);
        }
    }

    private static void answerStale(MinecraftServer server, ServerPlayer player) {
        UUID uuid = player.getUUID();
        Step step;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            step = online == null ? null : online.step;
        }
        if (step != null) {
            showStep(server, uuid, step);
        } else {
            clearDialog(player);
        }
    }

    private static void failAttempt(MinecraftServer server, UUID uuid, String errorDialog, boolean locked) {
        boolean lockedOut;
        synchronized (LOCK) {
            long now = STATE.clock;
            Attempts attempts = STATE.attempts.computeIfAbsent(uuid, key -> new Attempts());
            attempts.failures = attempts.failures + 1;
            attempts.last = now;
            if (attempts.failures >= MAX_FAILURES) {
                attempts.failures = 0;
                attempts.lockoutUntil = now + LOCKOUT_TICKS;
                lockedOut = true;
            } else {
                lockedOut = false;
            }
        }
        if (lockedOut) {
            show(server, uuid, locked ? Dialogs.ERR_LOCKED : Dialogs.ERR_LOCKED_FREE);
        } else {
            show(server, uuid, errorDialog);
        }
    }

    private static void setStep(UUID uuid, Step step) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.step = step;
            }
        }
    }

    private static void setLockPending(UUID uuid, boolean pending) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.lockPending = pending;
            }
        }
    }

    private static void setRestorePending(UUID uuid, boolean pending) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.restorePending = pending;
            }
        }
    }

    private static void setDisconnecting(UUID uuid) {
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.disconnecting = true;
                online.authDeadline = 0;
            }
        }
    }

    private static void lockPlayer(MinecraftServer server, UUID uuid, ServerPlayer player) {
        if (player == null) {
            player = server.getPlayerList().getPlayer(uuid);
        }
        if (player == null) {
            return;
        }
        if (player.gameMode() == GameType.SPECTATOR) {
            return;
        }
        if (!player.setGameMode(GameType.SPECTATOR)) {
            setLockPending(uuid, true);
        }
    }

    private static boolean restoreMode(ServerPlayer player, GameType mode) {
        if (mode == GameType.SPECTATOR) {
            return true;
        }
        if (player.gameMode() == mode) {
            return true;
        }
        return player.setGameMode(mode);
    }

    private static boolean forceGameMode(MinecraftServer server, ServerPlayer player, GameType mode) {
        if (mode == GameType.SPECTATOR) {
            return true;
        }
        if (player == null) {
            return false;
        }
        GameType intermediate = mode == GameType.ADVENTURE ? GameType.SURVIVAL : GameType.ADVENTURE;
        player.setGameMode(intermediate);
        if (player.setGameMode(mode) || player.gameMode() == mode) {
            return true;
        }
        try {
            server.getCommands().performPrefixedCommand(
                    player.createCommandSourceStack(),
                    "gamemode " + mode.getSerializedName() + " " + player.getName().getString());
        } catch (Exception ignored) {
            // Fall through to the mode check below.
        }
        return player.gameMode() == mode;
    }

    private static void complete(MinecraftServer server, UUID uuid, String message, boolean restore) {
        GameType mode = null;
        synchronized (LOCK) {
            Online online = STATE.online.get(uuid);
            if (online != null) {
                online.locked = false;
                online.step = null;
                online.anchor = null;
                online.lockPending = false;
                online.restorePending = false;
                online.authDeadline = 0;
                online.disconnecting = false;
                mode = online.originalMode;
            }
        }
        ServerPlayer player = server.getPlayerList().getPlayer(uuid);
        if (player != null) {
            clearDialog(player);
            if (mode != null && restore && mode != GameType.SPECTATOR
                    && !forceGameMode(server, player, mode)) {
                setRestorePending(uuid, true);
                player.sendSystemMessage(Component.literal(
                        "Could not restore your game mode; reconnecting will fix it."));
            }
            player.sendOverlayMessage(Component.literal(message));
        }
        flush(server);
    }

    private static boolean flush(MinecraftServer server) {
        byte[] bytes;
        synchronized (LOCK) {
            if (STATE.server != server || !STATE.writable) {
                return true;
            }
            bytes = Store.serialize(STATE.accounts, STATE.sessions, STATE.clock, STATE.nextSalt);
        }
        try {
            Store.write(server, bytes);
            synchronized (LOCK) {
                if (STATE.server == server) {
                    STATE.dirty = false;
                    STATE.lastFlush = STATE.clock;
                }
            }
            return true;
        } catch (IOException e) {
            synchronized (LOCK) {
                if (STATE.server == server) {
                    STATE.problem = e.getMessage() == null ? e.toString() : e.getMessage();
                }
            }
            return false;
        }
    }

    private static GameType originalMode(GameType mode, GameType previous) {
        if (mode != GameType.SPECTATOR) {
            return mode;
        }
        if (previous != null && previous != GameType.SPECTATOR) {
            return previous;
        }
        return GameType.SURVIVAL;
    }

    private static String cleanName(String name) {
        StringBuilder out = new StringBuilder();
        if (name != null) {
            for (int i = 0; i < name.length() && out.length() < 64; i++) {
                char c = name.charAt(i);
                if (!Character.isISOControl(c)) {
                    out.append(c);
                }
            }
        }
        return out.isEmpty() ? "player" : out.toString();
    }
}
