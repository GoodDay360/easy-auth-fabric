package com.goodday360.easyauth;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Reading and writing the world's state.txt. The format is one tab-separated record per line,
 * versioned by the first line. A record this version does not understand is read for what it
 * can give but the file is marked not writable and is never overwritten.
 */
public final class Store {
    public static final String FILE = "state.txt";
    private static final String HEADER = "easy_auth\t1";

    private Store() {}

    public static final class Account {
        public String name;
        public byte[] salt;
        public byte[] hash;
        public int iterations;
        public long created;
        public long updated;

        public Account(String name, byte[] salt, byte[] hash, int iterations, long created, long updated) {
            this.name = name;
            this.salt = salt;
            this.hash = hash;
            this.iterations = iterations;
            this.created = created;
            this.updated = updated;
        }

        public Account copy() {
            return new Account(name, salt.clone(), hash.clone(), iterations, created, updated);
        }
    }

    public static final class Session {
        public String ip;
        public long lastSeen;

        public Session(String ip, long lastSeen) {
            this.ip = ip;
            this.lastSeen = lastSeen;
        }

        public Session copy() {
            return new Session(ip, lastSeen);
        }
    }

    public static final class Loaded {
        public Map<UUID, Account> accounts = new TreeMap<>();
        public Map<UUID, Session> sessions = new TreeMap<>();
        public long clock;
        public long nextSalt;
        public boolean writable = true;
        public String problem;
    }

    public static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT)
                .resolve("horizon-mod-data")
                .resolve("easy_auth")
                .resolve(FILE);
    }

    public static Loaded load(MinecraftServer server) throws IOException {
        Path path = path(server);
        if (!Files.exists(path)) {
            return new Loaded();
        }
        return parse(Files.readAllBytes(path));
    }

    public static void write(MinecraftServer server, byte[] bytes) throws IOException {
        Path path = path(server);
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = path.resolveSibling(FILE + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static byte[] serialize(
            Map<UUID, Account> accounts,
            Map<UUID, Session> sessions,
            long clock,
            long nextSalt) {
        StringBuilder out = new StringBuilder();
        out.append(HEADER).append('\n');
        out.append("clock\t").append(clock).append('\n');
        out.append("next\t").append(nextSalt).append('\n');
        for (Map.Entry<UUID, Account> entry : accounts.entrySet()) {
            UUID uuid = entry.getKey();
            Account account = entry.getValue();
            out.append("account\t")
                    .append(Pin.uuidHex(uuid)).append('\t')
                    .append(clean(account.name)).append('\t')
                    .append(Pin.hex(account.salt)).append('\t')
                    .append(Pin.hex(account.hash)).append('\t')
                    .append(account.iterations).append('\t')
                    .append(account.created).append('\t')
                    .append(account.updated).append('\n');
        }
        for (Map.Entry<UUID, Session> entry : sessions.entrySet()) {
            UUID uuid = entry.getKey();
            Session session = entry.getValue();
            out.append("session\t")
                    .append(Pin.uuidHex(uuid)).append('\t')
                    .append(session.ip.isEmpty() ? "-" : clean(session.ip)).append('\t')
                    .append(session.lastSeen).append('\n');
        }
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String clean(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < 128; i++) {
            char c = value.charAt(i);
            out.append(Character.isISOControl(c) || c == '\t' ? '_' : c);
        }
        return out.toString();
    }

    public static Loaded parse(byte[] bytes) throws IOException {
        String text = new String(bytes, StandardCharsets.UTF_8);
        Loaded loaded = new Loaded();
        if (text.trim().isEmpty()) {
            return loaded;
        }
        String[] allLines = text.split("\\R", -1);
        int index = 0;
        String first = null;
        while (index < allLines.length) {
            String line = stripLine(allLines[index++]);
            if (!line.isEmpty() && !line.startsWith("#")) {
                first = line;
                break;
            }
        }
        if (first == null) {
            throw new IOException("state file is empty");
        }
        if (!first.equals(HEADER)) {
            throw new IOException("unrecognized state file header \"" + first + "\"; expected \"" + HEADER + "\"");
        }
        while (index < allLines.length) {
            String line = stripLine(allLines[index++]);
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] fields = line.split("\t", -1);
            boolean understood = switch (fields[0]) {
                case "clock" -> parseClock(fields, loaded);
                case "next" -> parseNext(fields, loaded);
                case "account" -> parseAccount(fields, loaded);
                case "session" -> parseSession(fields, loaded);
                default -> false;
            };
            if (!understood) {
                loaded.writable = false;
                if (loaded.problem == null) {
                    loaded.problem = "ignored a record this version does not know: " + line;
                }
            }
        }
        return loaded;
    }

    private static String stripLine(String raw) {
        int end = raw.length();
        while (end > 0 && raw.charAt(end - 1) == '\r') {
            end--;
        }
        return raw.substring(0, end).trim();
    }

    private static boolean parseClock(String[] fields, Loaded loaded) {
        if (fields.length != 2) {
            return false;
        }
        try {
            loaded.clock = Long.parseLong(fields[1]);
            return loaded.clock >= 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean parseNext(String[] fields, Loaded loaded) {
        if (fields.length != 2) {
            return false;
        }
        try {
            loaded.nextSalt = Long.parseLong(fields[1]);
            return loaded.nextSalt >= 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean parseAccount(String[] fields, Loaded loaded) {
        if (fields.length != 8) {
            return false;
        }
        UUID uuid = Pin.parseUuid(fields[1]);
        if (uuid == null) {
            return false;
        }
        String name = fields[2].trim();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 64
                || name.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        byte[] salt = Pin.unhex(fields[3], 32);
        if (salt == null || salt.length != 16) {
            return false;
        }
        byte[] hash = Pin.unhex(fields[4], 32);
        if (hash == null || hash.length != 32) {
            return false;
        }
        int iterations;
        try {
            iterations = Integer.parseInt(fields[5]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (iterations <= 0 || iterations > Pin.MAX_ITERATIONS) {
            return false;
        }
        long created;
        long updated;
        try {
            created = Long.parseLong(fields[6]);
            updated = Long.parseLong(fields[7]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (created < 0 || updated < 0) {
            return false;
        }
        if (loaded.accounts.containsKey(uuid)) {
            loaded.writable = false;
            loaded.problem = "duplicate account " + Pin.uuidHex(uuid) + "; kept the last";
        }
        loaded.accounts.put(uuid, new Account(name, salt, hash, iterations, created, updated));
        return true;
    }

    private static boolean parseSession(String[] fields, Loaded loaded) {
        if (fields.length != 4) {
            return false;
        }
        UUID uuid = Pin.parseUuid(fields[1]);
        if (uuid == null) {
            return false;
        }
        String ip = fields[2].equals("-") ? "" : fields[2];
        if (ip.codePointCount(0, ip.length()) > 128 || ip.chars().anyMatch(Character::isISOControl)) {
            return false;
        }
        long lastSeen;
        try {
            lastSeen = Long.parseLong(fields[3]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (lastSeen < 0) {
            return false;
        }
        if (loaded.sessions.containsKey(uuid)) {
            loaded.writable = false;
            loaded.problem = "duplicate session " + Pin.uuidHex(uuid) + "; kept the last";
        }
        loaded.sessions.put(uuid, new Session(ip, lastSeen));
        return true;
    }
}
