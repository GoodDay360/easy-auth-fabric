# Easy Auth (Fabric)

A server-side Fabric port of [Easy Auth](../easy-auth) for **Minecraft 26.4.1** (Java 25), with no Fabric API dependency.

Offline-mode players are held as spectators at their join spot and answer a vanilla **Secure Account Connection** dialog: new players create a PIN (6–16 printable ASCII characters), returning players enter it. A successful login is remembered for their IP for 30 minutes. `/reset_pin` changes a PIN after checking the current one; `/logout` revokes the IP session and returns the player to the login form.

## Auto login for purchased accounts

Players who join with a verified Microsoft/Mojang account are logged in automatically and never see a PIN form.

- On an **online-mode** server (`online-mode=true`), vanilla authenticates everyone; the mod detects the authenticated profile and lets them straight in.
- On an **offline-mode** server (`online-mode=false`), the mod compares the profile UUID the client sends with the Mojang profile UUID for that username. A client signed into a purchased Minecraft account is auto-logged in; a not-signed-in or offline client — even with the same purchased username — is still allowed in through the normal PIN flow. The server never forces an online-mode encryption challenge in offline mode.
- Every player is given the **offline UUID** derived from their username, in both offline and online mode. Their world data, inventory, stats and Easy Auth PIN account therefore stay on the same UUID when an offline player later switches to a purchased Minecraft account. Once authenticated by Microsoft/Mojang, they skip the PIN and keep the same account.
- A player who is already verified premium can still use `/reset_pin` if they have an old PIN account, and `/logout` tells them there is no PIN session to end.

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
- `PremiumLookup.java` — async Mojang profile lookup for hybrid offline-mode servers.
- `mixin/` — Fabric Loader mixins for login, player events, ticks, movement/dimension lock, commands and dialog clicks.
