package com.goodday360.easyauth;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class StoreTest {
    private static Store.Account account() {
        return new Store.Account("Tester", fill((byte) 1, 16), fill((byte) 2, 32), 20, 3, 4);
    }

    private static byte[] fill(byte value, int length) {
        byte[] bytes = new byte[length];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }

    @Test
    void roundTrip() throws Exception {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000034");
        Map<UUID, Store.Account> accounts = new TreeMap<>();
        accounts.put(id, account());
        Map<UUID, Store.Session> sessions = new TreeMap<>();
        sessions.put(id, new Store.Session("203.0.113.7", 99));
        byte[] bytes = Store.serialize(accounts, sessions, 42, 7);
        Store.Loaded loaded = Store.parse(bytes);
        assertTrue(loaded.writable);
        assertEquals(42, loaded.clock);
        assertEquals(7, loaded.nextSalt);
        assertEquals("Tester", loaded.accounts.get(id).name);
        assertEquals("203.0.113.7", loaded.sessions.get(id).ip);
        assertEquals(99, loaded.sessions.get(id).lastSeen);
    }

    @Test
    void emptyFileIsEmptyAndWritable() throws Exception {
        Store.Loaded loaded = Store.parse(new byte[0]);
        assertTrue(loaded.writable);
        assertTrue(loaded.accounts.isEmpty());
        assertEquals(0, loaded.clock);
    }

    @Test
    void futureOrForeignFileIsReadButNeverOverwritten() throws Exception {
        Store.Loaded loaded = Store.parse("easy_auth\t1\nclock\t5\nfuture\tsomething\n".getBytes(StandardCharsets.UTF_8));
        assertEquals(5, loaded.clock);
        assertFalse(loaded.writable);
        assertNotNull(loaded.problem);
    }

    @Test
    void wrongHeaderIsRefused() {
        assertThrows(Exception.class, () -> Store.parse("other\t1\nclock\t5\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void brokenAccountIsSkippedAndBlocksWriting() throws Exception {
        Store.Loaded loaded = Store.parse("easy_auth\t1\naccount\tx\tTester\t00\t00\t20\t0\t0\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(loaded.accounts.isEmpty());
        assertFalse(loaded.writable);
    }

    @Test
    void localSessionUsesDash() throws Exception {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        Map<UUID, Store.Session> sessions = new TreeMap<>();
        sessions.put(id, new Store.Session("", 2));
        byte[] bytes = Store.serialize(new TreeMap<>(), sessions, 0, 0);
        assertTrue(new String(bytes, StandardCharsets.UTF_8)
                .contains("session\t00000000000000000000000000000001\t-\t2"));
        Store.Loaded loaded = Store.parse(bytes);
        assertEquals("", loaded.sessions.get(id).ip);
    }
}
