# Development

## Reference environment

- Java 25;
- Maven 3.10.2 through the repository wrapper;
- Minecraft 26.3 with the Paper and Velocity versions declared in the parent POM;
- UTF-8 and four-space Java indentation;
- Windows and Linux compatibility.

Do not replace Minecraft 26.3 with a 1.21.x example version and do not introduce a `paper-mojangapi` dependency. Keep Paper 26.3 pinned to a qualified build while its branch remains on the alpha channel.

## Module boundaries

Shared network contracts belong in Docker API or Core only when they are genuinely used across modules. Game rules, teams, kits, abilities, match state, and game data remain inside their game module. A new game must never depend on SheepWars business classes.

## Code design

- inject dependencies explicitly through constructors;
- keep mutable global state out of static fields;
- model game lifecycles with explicit, idempotent state transitions;
- keep Paper and Velocity adapters thin and move pure rules into testable Java classes;
- validate configuration at startup with actionable error messages;
- expose immutable collections where callers must not mutate internal state;
- use Adventure Components and MiniMessage for player text and technical logs, following the [Tropicube message style guide](MESSAGING_STYLE.md);
- keep code comments and JavaDoc in English.

## Threading

Never block the Paper or Velocity event thread with SQL, Redis, Docker, network, or disk work. Perform I/O asynchronously, then return to the server scheduler before changing worlds, entities, inventories, player profiles, or other non-thread-safe Bukkit state.

Track every scheduled task and cancel it when a match ends or a plugin stops. Close executors, connection pools, subscriptions, and clients during shutdown.

## Tests

Use JUnit for pure rules, parsers, configuration validation, resource parity, state transitions, and regressions. Avoid mocking the entire Paper or Velocity API. Extract business logic when a server runtime is unnecessary.

```powershell
.\mvnw.cmd -o -pl tropicube-sheepwars -am test --batch-mode --no-transfer-progress
.\mvnw.cmd clean verify
```

JaCoCo reports are generated under each module's `target/site/jacoco/` directory. Coverage helps locate missing behavior, but assertions must remain meaningful.

## Languages

Player-facing messages are available in French, English, German, and Spanish. Every new key must exist in all four files with the same placeholder structure. Embedded resources and deployment copies must stay synchronized. Cached interfaces must refresh after `/lang` without requiring a reconnect.

The `tropicube-core/src/main/resources/languages/*.yml` and
`tropicube-velocity/src/main/resources/languages/*.yml` files are the translation sources of truth.
Each module's Maven `process-resources` phase copies them without filtering to the matching
directory under `dockerfiles/configs`. Do not customize the Docker copies directly: the next build
or deployment replaces them.

The [language editor](LANGUAGE_EDITOR.md) provides structured and raw YAML editing, MiniMessage previews, and a LibreTranslate workflow. Start it with `language-editor.ps1` or `language-editor.sh`; its frontend and backend tests run in CI.

## Documentation site

French Markdown lives in `docs/`; English equivalents live in `docs/en/`. `README.md` and `README.en.md` provide the two home pages. Build and validate both languages with:

```powershell
node docs-site/build.mjs
node docs-site/validate.mjs
```

Generated HTML under `docs-site/` and `docs-site/en/` is committed with its Markdown sources.

## Change workflow

1. Inspect `git status`, the affected POM, resources, documentation, and consumers.
2. Identify lifecycle, threading, Redis, SQL, Docker, and compatibility constraints.
3. Implement the smallest coherent change with tests.
4. Run targeted tests after each coherent step.
5. Run the full reactor for cross-module changes.
6. Rebuild the documentation site.
7. Inspect the full diff, status, LFS state when relevant, and secrets.
8. Commit with a conventional French commit subject as defined by project policy.

## Clan SQL tests

`ClanSqlTest` runs the actual migrations against a dedicated disposable database. Without `TROPICUBE_CLAN_TEST_URL`, its four SQL scenarios are skipped; domain and resource tests remain active. Start a test MySQL container matching the Compose version, with database `clan_test`, an empty-password root account restricted to this disposable instance and a port published only on `127.0.0.1`. Set `TROPICUBE_CLAN_TEST_URL=jdbc:mysql://127.0.0.1:<port>/clan_test?allowPublicKeyRetrieval=true&useSSL=false`, then run the Maven reactor. Never target the network database. Remove the temporary container afterwards.

Assertions cover expired invitations, concurrent acceptance at capacity, permissions and ownership transfer, stale screens after clan changes, last-member departure and weekly contribution display rollover. Pure tests also cover clan identities, input deadlines, menu permissions, pagination and atomic input consumption.

## Translation reference audit

`PluginLanguageReferencesTest` analyzes Java sources across all Maven modules and resource references, then requires their presence in all four catalogs of the relevant provider (Core or Velocity), without language fallback. It also checks arguments in direct translation calls and known dynamic families, including enums, missions and configured VIP entries. New computed key families must extend its explicit registry.

`YamlResourcesTest` complements this audit with key-tree, placeholder and MiniMessage style parity, duplicate YAML detection and Docker copy synchronization. These static checks do not replace linguistic review or in-game checks of computed text and language changes.

`ConfigUpdater` preserves existing values and comments when it adds keys from an embedded resource. When an older configuration represents an empty section as `{}`, it expands that notation before inserting child keys so the resulting YAML remains valid. Related menu-geometry changes (`rows`, frame, buttons, and dynamic regions) use a module-specific migration because preserving only part of the former layout can produce a valid but unusable manifest. Every structural change must include a test starting from the form that was actually deployed before the migration.

## Reliability validation

Run `python -m unittest discover -s tools/ops -p test_ops.py -v`, `python tools/ops/integration_tests.py` and the full Maven reactor. Integration credentials apply only to the disposable test project. SQL base statements are shared between runtime startup and integration tests through DatabaseSchema. Inspect private Spark/diagnostic evidence before changing refresh rates or query strategies.

For Lobby UI changes, validate Java and Bedrock clients in all four languages: Games and Social use green hotbar labels, the main game selector is fully gray and advertises the left-click Quick Play action, `/lang` refreshes the hotbar without reconnecting, and Settings replaces a stalled Redis or MySQL load with Retry after five seconds. Closing or leaving the loading screen must prevent a late result from reopening it.

## Docker resources and maps

Maven writes build output to `target/`. After an embedded resource changes, run `node tools/ops/check-repository-resources.mjs --sync tropicube-core:languages/fr.yml` to update its Docker mirror explicitly, then review the diff. Without arguments the command checks parity and Git LFS pointers. Velocity, Lobby and SheepWars main configurations have intentional Docker overrides listed in the script.

## Choosing checks

For text changes, run the common validation and Docker mirror checks, then verify affected screens in-game if their presentation or live refresh changes. For code, run focused Wrapper tests and the whole reactor for shared contracts. For infrastructure, verify the native launchers, Compose, disposable database and cache integration, and the isolated image lot. Rehearse restore when changing data formats or persistence images.

Before implementing a minigame design, read the full design, inspect the existing games and record which parts are reusable, shared, game-specific or new. Keep rules and sessions in the game module, then integrate proxy routing, Docker, localization and deployment.

## Playtest a minigame solo

On the main stack, set `TROPICUBE_SOLO_TESTS=true` in Compose’s `.env` and apply the lot using the [release procedure](DEPLOYMENT.md). Connect to your usual lobby with an administrator account and use the commands below. The network uses its active images. Release new minigame code before trying it on that network.

### Local stack alternative

Build a local image lot with `pwsh -File deploy.ps1 -SkipRestart` on Windows or `./deploy.sh --skip-restart` on Linux. Start the test lobby. The launcher reuses a running stack or selects the latest complete local lot. You can also pass a UTC image tag explicitly.

```powershell
python -B tools/ops/playtest.py start
```

Connect Minecraft Java to the displayed address. After your first connection, grant administrator access to the profile in the test database.

```powershell
python -B tools/ops/playtest.py grant YourUsername
```

### In-game commands

- Run `/tropi test sheepwars` from the lobby. Choose the map and kit in the host menu and start. A stationary target spawns at the opposing team's spawn. It supports damage that applies to entities. Player-only interactions require multiple clients.
- Run `/tropi test stop` to return to the lobby and clean up the instance. Run `/tropi test fallenkingdoms`, select a map, kit, and kingdom, then run `/fkadmin start`. Use `/fkadmin next` to advance one phase at a time, including ending the session after sudden death.
- Repeat the same game command to join its existing session. Velocity starts cleanup after two minutes without a player. `playtest.py logs` displays logs. `playtest.py stop` stops the stack and removes its volumes, including test profiles.

The interactive stack publishes its Java port on `127.0.0.1`. Use the usual qualification stack for Bedrock, queues, and multiplayer combat checks.

### What the smoke test checks

After building a lot, `python -B tools/ops/smoke_test.py <UTC-tag>` starts a temporary Docker stack. It waits for Velocity to respond and for Lobby and both minigames to report readiness. It checks language reload, simulates a game-return handoff going from pending to ready, and checks container and volume cleanup. Logs stay under `.runtime/smoke`. Use real clients to check gameplay, menus, and the solo workflow.
