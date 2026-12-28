# Easy Auth (Fabric)

A server-side Fabric port of [Easy Auth](../easy-auth) for **Minecraft 26.4.1** (Java 25), with no Fabric API dependency.

Offline-mode players are held as spectators at their join spot and answer a vanilla **Secure Account Connection** dialog: new players create a PIN (6–16 printable ASCII characters), returning players enter it. A successful login is remembered for their IP for 30 minutes. `/reset_pin` changes a PIN after checking the current one; `/logout` revokes the IP session and returns the player to the login form.

## Everyone signs in with a PIN

Every player must register or log in with a PIN, whether they are on an offline-mode or online-mode server and whether they use a purchased or offline Minecraft account. There is no online-mode authentication challenge or automatic premium bypass.

Every player is given the **offline UUID** derived from their username, in both offline and online mode. Their world data, inventory, stats and Easy Auth PIN account therefore stay on the same UUID whether they join offline or with a purchased account.

## Where data lives

`<world>/horizon-mod-data/easy_auth/state.txt` — the same versioned, tab-separated format and salted SHA-256 PIN hashes as the Horizon version. Sessions use wall-clock time, so they keep ageing while the server is stopped.

## Build and test

```sh
./gradlew build        # jar in build/libs/
./gradlew test
./gradlew runServer    # dev server on run/
```

Requires Java 25. The build targets Minecraft `26.4.1` via Fabric Loom `1.20-SNAPSHOT` and Fabric Loader `0.20.1`.

Pushing to the `build` branch (or running **Build mod** manually on `build`) runs `.github/workflows/build.yml`: tests, builds the jar, and uploads the jar and its SHA-256 to the draft release `v<version>`.

## Layout

- `src/main/java/com/goodday360/easyauth/AuthManager.java` — flow: locking, register/login/reset, IP sessions, commands, tick work.
- `Dialogs.java` — builds the vanilla dialog objects directly (no data pack needed).
- `Store.java` — `<world>/horizon-mod-data/easy_auth/state.txt`.
- `Pin.java` — PIN rules, salt, iterated hash.
- `mixin/` — Fabric Loader mixins for login, player events, ticks, movement/dimension lock, commands and dialog clicks.
