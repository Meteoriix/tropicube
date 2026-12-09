# Changelog

This document records functional, technical, and operational changes. Entries are grouped under **Unreleased** until a version is published.

## Unreleased

### 2026-12-09

- Allow SheepWars rejoin retries after failed transfers and let players leave the queue from the game sheet.
- Add personal Fallen Kingdoms results to Profile and a private SheepWars practice arena to the game sheet.
- Add Bedrock to the isolated interactive stack and optional incident and recovery notifications to diagnostics.
- Save SheepWars kits and hotbar layouts and Fallen Kingdoms kits and kingdoms in selection order. Late reads preserve choices made during play.
- Keep the last player in `/queue` when their transfer fails and prevent duplicate attempts during connection.
- Fix the Windows Maven wrapper with a regular `.m2` directory and make command and identifier matching independent of the JVM locale.
- Run the clan SQL tests in the CI integration stack and record smoke-test success only after Docker cleanup. CI also detects generated pages missing from Git.
- Allow administrators to launch one solo test from the main network lobby after opt-in. Test results and minigame settings stay ephemeral.

- Add an interactive local stack and private solo testing for SheepWars and Fallen Kingdoms.
- Report startup stages and transfer outcomes per template in `/netdiag`. Show queue, preparation, and transfer status in Games and the scoreboard.
- Add a cooperative beacon hunt under **Social → Party**.
- Add experimental sheep passing in custom SheepWars matches and a Fallen Kingdoms supply convoy on Cactus. Both settings are disabled by default.
- Find JDK 25 on `PATH` during Windows deployment when `JAVA_HOME` is missing or invalid.

### 2026-12-02

- Standardize click hints across menus in French, English, German and Spanish, and add icons to actions and status labels.
- Show the Games selector shortcuts and both adjustment speeds for SheepWars spawn weights.
- Publish the NetherNet TCP signaling port alongside the UDP gameplay port for Bedrock access through Geyser.

### 2026-12-01

- Add game sheets with primary-click controls, persistent favorites, and a SheepWars rejoin shortcut.
- Add personal SheepWars match history to Profile and clarify queue entry, Social counters, and match-end titles.

- Preserve language drafts across modules, propose translations on demand, validate and save a batch before requesting live reload.
- Record candidate image IDs and checksums, detect mirror discrepancies and test Redis RDB recovery through an AOF restart.
- Retry partial ranked transfers and recover the return-to-lobby authorization from a committed match receipt.
- Update the Maven wrapper, frontend toolchain and the candidate Paper, Velocity, MySQL and Redis versions.

- Reserve a separate server for each ranked batch and acknowledge queue entry after Velocity accepts it.
- Allow players to return to the lobby before Docker teardown and replay SheepWars rewards after an interruption.
- Validate YAML before replacement, serialize editor saves, and check Docker resources and Git LFS pointers in CI.
- Use Maven Wrapper for deployment and distinguish failures before and after the image tag switch.

### 2026-09-30

- Added Shield and Reveal sheep to every SheepWars mode, concise combat feedback, and a combat hotbar layout saved across instances.
- Preserved configured direct sheep damage attributed to its caster instead of replacing it with that caster's sword damage.

### 2026-09-28

- Prevents opponents from crossing open Fallen Kingdoms base gates until the base becomes neutral, including as vehicle passengers.

### 2026-09-27

- Replaces “Party” with “Groupe” in all French player-facing text and now displays G on the corresponding Social tab.
- Replaces the Social menu's Clans shield with a wooden HeadDatabase letter and adapts all three tab letters to the player's French, English, German, or Spanish label.

### 2026-09-26

- Migrates the former Guilds button left in persisted Lobby menu configurations, preventing a duplicate slot from disabling the plugin after the Clans rename.
- Immediately renames the complete Guild system to Clans: a single `/clan` command, dedicated code and interfaces, migrated `clans.*` configuration, and a lossless `V013` schema rename.
- Adds a versioned language-editor tab for exact words and phrases that machine translation must always preserve.
- Fixes the MiniMessage rendering of the whitelist status in `/tropi info`, applying its color without displaying formatting tags.
- Completes the Fallen Kingdoms waiting scoreboard with its total capacity, shortens kingdom names to their color, and fully localizes kit-menu items, quantities, potions, and enchantments.

### 2026-09-25

- Standardizes menus without a blue glass line, fixes Shop balances up to 100B, preserves authenticated names in friend lists, and completes friend-request counts.
- Shows the game, queue icon, and format on the queue scoreboard, reports unavailable Ranked queues, and simplifies Clans without a permanent refresh button.
- Aligned UI validation with the new palette and migrated the former green Games button to its dark aqua accent without replacing customizations.
- Made the SheepWars scoreboard spacer row truly blank by explicitly hiding its client-side score number and validating every variant's complete Paper representation.

### 2026-09-24

- Prevented an older Redis UI generation from restoring retired Lobby menu labels while preserving text genuinely customized in the editor.
- Fixed Profile → Settings opening when automatic replay is disabled or awaiting confirmation, without passing a value to text that expects none.
- Allowed the `/tropi start`, `stop`, `kill`, and `info` administration commands to use server names containing spaces.
- Updated the Cactus map metadata for Minecraft 26.3's split world-data layout without including player data or temporary files.
- Prevented a stale but unchanged UI manifest from blocking another draft in the language editor.
- Made Fallen Kingdoms scoreboards and tablists deployable from the editor and synchronized their Docker mirror during Maven builds.

### 2026-09-23

- Fixed Cactus's tenth progressive chest position so map validation allows Fallen Kingdoms matches to start.
- Reworked Fallen Kingdoms into six ten-minute days: PvP at 10 minutes, assault at 20, sudden death at 40, and resolution at 60, with the current day in the scoreboard and updated custom-game defaults.
- Added kingdom-colored profile names, ally-only glowing, exact kit contents, and defending-team alerts after valid heart damage.
- Added Cactus's ten progressive neutral chests, empty on day 1 and refilled from weighted day 2–6 tables, with storage, hopper, and destruction protection.
- Removed the welcome message from Velocity's periodic rotation while retaining its translation for manual announcements.

### 2026-09-22

- Renamed the hotbar button to Games, colored Games and Social green, made the game selector fully gray, and restored the left-click Quick Play hint in all four languages.
- Prevented Settings from loading forever: Redis and MySQL now each have five seconds before Retry is shown, without reopening a screen the player has left.
- Made the language editor's Apply action reliable: only one operation can run at a time, conflicts and errors preserve the draft, and live success now requires every targeted Core or Velocity container to confirm that its reload completed.

### 2026-09-17

- Migrated the network to Minecraft 26.3 with explicitly pinned Paper alpha build 8, Velocity 4.2.0, Geyser 2.11.3-b1245, and Paper 26.3 descriptors; advancing Paper still requires full lot qualification.
- Updated JUnit, Maven Compiler, Surefire, JaCoCo, React, Vite, Vitest, MySQL, Redis, and Adminer; moved Redis Commander to the maintained GHCR image and refreshed the Java 25 runtime digests.
- Extended production manifests, backups, activation, rollback, and isolated smoke tests to Fallen Kingdoms and the static MySQL, Redis, and Docker proxy images.
- Excluded NoChatReports 2.7.8 from the 26.3 images after confirming its NMS incompatibility, while retaining HeadDatabase 4.24.0 qualified on all three backends.
- Fixed SheepWars scoreboard spacing by declaring the blank line after the map in every state, including players without a team and the starting countdown.
- Pre-converted the Fallen Kingdoms world template to Paper 26.2 storage so new instances no longer run the world-folder migration or wait 30 seconds.

### 2026-09-16

- Fixed and balanced Fallen Kingdoms with preference-aware kingdoms and no Blue/Red priority, protected waiting states, a 5/5-minute day/night cycle, fewer night monsters, increased flint and gunpowder, visible enemy limits, a new waiting spawn, and 12-chunk rendering.
- Fixed SheepWars so every player has one map vote, blank scoreboard lines survive client rendering, and the localized selected kit appears and refreshes immediately in every state.
- Streamlined the Lobby tablist with an icon-free label and purple server address, and added whitespace after the map in the SheepWars waiting scoreboard.
- Immediately restores the real name after `/nick off` in SheepWars and Fallen Kingdoms by refreshing their HUDs after Core completes the profile mutation; `/pull` now suggests and resolves nicked players by authenticated name.
- Fixed SheepWars startup after map-vote pagination by expanding YAML sections written as `{}` before inserting child keys and migrating the former map-menu geometry as one unit.
- Moved Beta into the game selector footer, to the left of an empty central slot, and shifted Custom games to the right.
- Fixed SheepWars so every map is voteable in every mode, the vote leader appears in the scoreboard, network XP and waiting menus are cleared, Galions poisons players in water without a lower kill limit, bonus poison arrows last five seconds, Swap Sheep no longer dashes without a target, and blank scoreboard lines render.
- Stopped automatically starting SheepWars and Fallen Kingdoms servers by setting their minimum instance floor to zero; only Lobby remains warm.
- Enables 1.8 combat by default in Fallen Kingdoms, shows allied-heart health in the actionbar, and lowers Quick Play startup to six players without changing beta thresholds.
- Simplified and aligned the Lobby, SheepWars, and Fallen Kingdoms tablists around the Tropicube brand and server address, and streamlined the Lobby scoreboard.
- Fixed and adjusted Fallen Kingdoms with usable containers, coherent territorial building and gates, PvP at 5 minutes, assault at 15 minutes, sudden death at 45 minutes, forced resolution at 60 minutes, the Alchemist kit, 32 steaks, and removal of the network XP display on entry.
- Reworked the Fallen Kingdoms HUD with active teams and no heart health in the scoreboard, a named next phase, team-colored waiting-room tablist, contextual actionbar, and a temporary bossbar for the enemy heart being hit.
- Abbreviated billion-scale balances with the `B` suffix and capped every TropiCoin balance at 100 billion, including transfers, missions, and season rewards.
- Preserved the beta queue name's MiniMessage formatting in the join message and removed visible tags from its cancellation description.
- Freed the Docker development capacity required by Fallen Kingdoms beta queues by starting the regular template on demand as well.

### 2026-09-15

- Added a Beta category to the game selector with two on-demand Fallen Kingdoms queues: a minimum of one or two players per kingdom across two to five kingdoms.
- Aligned the Fallen Kingdoms waiting room with SheepWars: complete hotbar, explicit current choices, manifest-driven menus, kit descriptions, preference counts, visible voting, host control, Profile, and lobby return.
- Fixed the Fallen Kingdoms selector opening on the first connection tick while the player's grade is still loading asynchronously.
- Completed the Fallen Kingdoms V1 contract with map voting, persistent preferences, complete historical kits, limited 1.8 combat, friendly indirect-damage protection, Paper events, respawn countdowns, neutral ruins, manifest-driven HUD, atomic ending, and stale-instance protection.
- Added the Lobby setup screen for custom Fallen Kingdoms games and an allowlisted Velocity transport for capacity, timeline, hearts, respawn, combat, kit, and ruin settings.
- Removed the intermediate mode menu: left-clicking a game once again starts its Quick Play flow directly, while the Ranked and Public Matches shortcuts remain available.
- Removed backups, player data, session files, temporary mod data, and empty regions generated while editing the Fallen Kingdoms world, then strengthened their Git exclusions.
- Automatically starts one Fallen Kingdoms Quick Play instance with the proxy and maintains that floor like SheepWars.

### 2026-09-14

- Removed the unconsumed `NetworkEvent` Redis envelope, strictly empty Minecraft regions, and leftover mod or legacy-format files from world templates; also removed stale descriptions of the Fallen Kingdoms module.
- Replaced the deprecated Paper maximum-health call in Fallen Kingdoms, removed the Velocity Redis configuration varargs warning, and aligned the integration test with the actual migration index.
- Distributed the verified third-party Paper plugins to Fallen Kingdoms so Core's HeadDatabase dependency is available when an instance starts.
- Adjusted the development Fallen Kingdoms memory envelope to 1–2 GiB so an instance can start alongside Lobby and SheepWars within the local 8 GiB budget.
- Aligned the Fallen Kingdoms image Paper metadata with the other backends so the prewarming check permits deployment.
- Delivered a playable Fallen Kingdoms V1 with map-independent sessions, kingdom and kit selectors, territorial protections, hearts, lives and reconnects, ruins, sudden death, localized HUD, idempotent result persistence, and Velocity cleanup.
- Enabled the Fallen Kingdoms Velocity template with the immutable Cactus map and added the generic `V010__game_statistics.sql` MySQL migration.

- Added the Cactus Fallen Kingdoms map: Git LFS world, five bases, hearts, spawns, playable region, and a 490-block initial border.

- Added the Fallen Kingdoms foundation: Paper module, testable phase and heart domain rules, public kingdom balancing, validated configuration, administration command, and Docker image.

- Updated Fallen Kingdoms documentation for its instance lifecycle, localized UI, Geyser/Floodgate, and deployment integration.
- Fallen Kingdoms ranked play is planned after the V1 foundation, with FK-specific fixed formats and Elo independent from SheepWars.

### 2026-09-11

- Simplified development redeploys: `deploy.ps1` and `deploy.sh` now recreate Velocity directly from verified images without maintenance, backup, or drain delay; running dynamic games are stopped. Production releases still require explicit activation of a prepared lot.

### 2026-09-10

- Core, Lobby, and SheepWars menus now apply the frame declared by their manifests, including neutral fast-choice screens. Manifests now validate frames and dynamic regions when loaded.
- Grade purchases and permanent deletion of read notifications now show a clear confirmation in all four languages.

### 2026-09-06

- An automated audit checks translation references across all plugins in all four languages, including known dynamic families. Clan result, insufficient balance and quick-play filter keys are corrected; Docker copies remain synchronized.
- Social now hosts complete clan management: invitations, members, challenges, ranking and cancellable private input; Profile no longer contains the button. Mutations revalidate permissions and the displayed clan under a SQL lock; roles, challenges and results are localized.

### 2026-09-04

#### Added

- The Velocity proxy now accepts Bedrock clients through Geyser and Floodgate on a configurable UDP port, with verified artifacts, a persistent private key, and identities supported by Social and SheepWars whitelists.
- SheepWars now displays glowing wool targets between bases: shooting one grants the whole team healing, poison arrows, or speed, with configurable effects, weights, positions, and respawn timing.

#### Fixed

- Bedrock clients now receive sparse menus without decorative panes and Geyser's required integrated pack; all eleven HeadDatabase icons used by Tropicube are pre-registered and no longer fall back to a Steve head.
- Fake enchantments used as decorative glints in menus and the hotbar are no longer added for Bedrock clients; gameplay enchantments remain unchanged.
- Dynamic player heads in Profile and Social screens now use vanilla status icons on Bedrock instead of falling back to a Steve head; Java keeps resolved skins.
- SheepWars now displays one power-up target at a time, rotates through five locations per map without a software cap, automatically audits its language keys, and renders the colored summary status without exposing MiniMessage tags.

### 2026-09-03

#### Added

- The global `{instance_name}` placeholder exposes the visible current Paper instance name, or the server a player is connected to for Velocity messages, in every localized text.
- The editor now provides a Tablists view to edit and preview Lobby and SheepWars-state headers and footers in all four languages; each scoreboard line can now be edited alongside its layout.
- The editor now provides a Placeholders tab that groups names used throughout language resources and lists their consuming keys and modules.
- Every placeholder now displays a description of its dynamic value; a compact picker can search and insert them at the cursor while editing text.

#### Changed

- The Lobby scoreboard now presents the player's grade, queue, network, and current instance separately; the SheepWars waiting scoreboard hides the redundant minimum-player line.
- The global `{player_grade}` placeholder now exposes the recipient player's MiniMessage-formatted grade without their username in Core and Velocity rendering and in the editor catalog.
- The 291 placeholders produced by the positional migration have been consolidated into 139 canonical business names; the editor provides a precise description and readable example for each one.
- French input now regenerates EN, DE, and ES automatically after a short debounce in text, scoreboard, and tablist editors; proposal and intermediate approval buttons were removed.
- The editor now communicates automatic translation state more clearly, improves focus feedback, and adapts to narrower windows.
- The Lobby scoreboard now displays `{instance_name}` instead of the instance's technical identifier.
- Lobby now resolves its scoreboard `{instance_number}` placeholder instead of displaying it literally; automated previews also verify multiple-placeholder replacement.

### 2026-09-02

#### Added

- The editor now groups Core, Lobby, and SheepWars scoreboards and menus with full previews, add/remove/reorder controls, history, and local Minecraft 26.2 textures.
- A shared named-placeholder API protects plain MiniMessage values while temporarily accepting existing positional placeholders.
- Live configurations are stored as hashed Redis generations so new instances inherit the latest approved version.
- The language editor now synchronizes every validated save with active Core or Velocity containers and reloads in-game text without rebuilding an image.
- Added a local web language editor with contextual MiniMessage previews, reviewed LibreTranslate workflow, glossary, and atomic four-language writes.
- The language editor can now search either by key or by text across all four translations.
- The Windows and Linux editor launchers now start an independent process and provide `start`, `status`, `stop`, and `foreground` actions without occupying the terminal.

#### Changed

- The remaining positional placeholders in Core and Velocity resources now use stable names shared by all four languages and their Docker copies.
- Scoreboard titles can now be edited in all four languages, and their preview applies the actual MiniMessage formatting and sample placeholders.
- The language editor's structured view now accepts natural line breaks with Enter and preserves them as MiniMessage `<br>` tags.
- Lore previously split across numbered keys now uses one key with `<br>` line breaks; the language selector configuration follows the same convention.

#### Fixed

- Lore line breaks are now converted into actual item rows in Core, Lobby, and SheepWars, including blank rows, instead of displaying an unknown control glyph.
- The editor and resource tests now recognize every standard MiniMessage tag from the configured Adventure version, including `<br>` and `<newline>`.
- The editor no longer wraps long YAML strings across physical lines, keeping them compatible with deployment-time configuration merging.
- Decorative Unicode symbols, including `▶`, are now preserved unchanged in the language editor's proposed English, German, and Spanish translations.
- The editor server now completes static-file responses correctly, so the interface loads without hanging.
- Approving an English translation now retains both the German and Spanish proposals instead of overwriting German.
- The profile hotbar name now correctly separates its icon from its label in all four languages.

### 2026-08-28

#### Fixed

- The German `/level` translation now uses natural wording for the access category and moderator hierarchy limit.

### 2026-08-27

#### Changed

- Replaced grade and individual-permission authorization with cumulative `vipLevel` (0–3) and `modLevel` (0–4), `/level`, SQL auditing, and a revisioned Redis cache shared with Velocity.
- Grades are now cosmetic and atomically apply their configured default levels; administrator UUIDs, Docker operators, and `/tropiperm` were removed.
- Match and mission XP now contributes automatically to the player's clan within the configured weekly cap.
- Global chat applies `tropicube.chat.color` only to safe MiniMessage colors and decorations; online and offline private messages use the recipient's language.
- Unconsumed classes, methods, permissions, SheepWars configuration, and 85 language keys were removed together with their Docker copies and obsolete tests.

#### Fixed

- MySQL schema preparation is now serialized across backends; V008 uses MySQL 9.7-compatible syntax and resumes an interrupted run without duplicate audit entries.
- `/level` is published in Velocity suggestions again, while stale `/permissions` and `/tropiperm` entries are gone.
- `/maintenance` now reads and validates `maintenance.default-deadline-minutes` when no duration is supplied.

### 2026-08-25

#### Changed

- Maven builds and Windows/Linux deployments now synchronize Core and Velocity translations exactly from their resources to `dockerfiles/configs`, with automatic parity verification.

### 2026-08-24

#### Changed

- Core, Lobby, and SheepWars menus now share one frame; Profile uses the player's head, missions and settings explain their contents, and actions and domain values are localized without technical identifiers.
- Profile now uses the selectors' 54-slot grid and explicit click guidance; Social displays “Social • Friends”, while party requests mirror the Friends incoming/sent columns and allow right-click cancellation.
- Custom-game type selection now says “Left click: select this type and choose a game”.
- The experience bar now displays the network level and progress toward the next level, refreshing after each XP gain.

#### Fixed

- The full “Welcome to Tropicube” title is now reserved for the initial lobby arrival after proxy login; returns from a mini-game keep only the discreet action bar.
- Profile heads in the hotbar and full Profile menu now consistently retain their localized labels instead of reverting to “Player's Head”.

### 2026-08-23

#### Added

- Two-tab Friends/Party Social navigation, visual party-member and invitation management, and targeted `/party warp <player>` transfers.
- Paginated Social submenu for incoming and sent friend requests, with profile heads, left-click acceptance, and right-click denial or cancellation.
- Persistent immersive lobby experience with origin-aware welcome effects, a profile/action sidebar, and reliable live queue state.
- Three game-selector actions: left click for Quick Play, right click for Ranked 4v4/8v8, and `Shift + left click` for the filtered unified public-instance browser.
- Shop home and Grades tab with honest “Available now”/“Coming soon” sections, previous-grade price deduction, and transactional grade purchases.
- TOTP-protected staff tools: network-connection-scoped sessions, recovery codes, cross-server staff chat, and controlled invisible spectator mode.

#### Changed

- Staff 2FA remains active for the whole network connection and Velocity revokes it on the actual disconnect.
- Unreleased changelog entries are now dated and sorted from newest to oldest.
- The Social menu now uses left click to join a friend's server and right click to invite them to the party; incoming friend and party invitations can be accepted directly from chat.
- The lobby hotbar is now `Games 0`, `Social 2`, `Profile 4`, and `Shop 8`; custom-game creation moved into the game selector and visibly explains its VIP+ requirement.
- Tropicube Center is now Profile, uses the player's head, embeds Settings, and shares one visual inventory style across Core and Lobby.
- Each player has at most one matchmaking queue; choosing another format replaces it and the Ranked menu exposes an explicit leave action.
- The `/help` catalog now displays one primary command per line, keeps only its actual aliases on that line, and details arguments and subcommands in all four languages.

#### Fixed

- The Profile hotbar item now retains its localized label instead of showing Minecraft's generated English head name.
- The public-instance browser now opens with `Shift + left click` in the game selector, an interaction available in Adventure mode unlike middle click.
- Velocity administrator UUIDs now receive the missing operations permissions; `/netdiag`, `/maintenance`, and `/announce` work after reconnecting.
- Command help and usage parameters in angle brackets now render literally in all four languages, including 2FA and SheepWars; the remaining `§` color codes were replaced with MiniMessage, and tests now validate palettes, tags, placeholders, Velocity parity, and Docker copies.

### 2026-08-22

#### Added

- Registered Tropicube commands and aliases are now all suggested after `/`, subject to permissions; Lobby and SheepWars share a localized player-center hotbar item.
- Velocity operations foundation: versioned SQL migrations, typed instance modes, versioned Redis events, draining maintenance, bilingual MOTD, targeted announcements, network diagnostics, and adaptive connection protection.
- Network communication and moderation: global chat, offline private messages, ignores, proxy-enforced bans, reports, and 90-day chat evidence.
- Visibility-aware network profiles, network levels, a versioned mission catalog, personal 5-daily/3-weekly rotations, rerolls, and atomic rewards.
- Lobby contextual help, persistent entity visibility, and fill-oriented smart match selection.
- Complete persistent clans with 50-member capacity, bounded roles, invites, audit, capped contributions, weekly challenges, aggregate competitive ranking, and inactive-owner succession.

#### Fixed

- Staff 2FA now reports enrollment/session state, completes subcommands, provides copyable enrollment data, uses consistent four-language colors, and consumes codes transactionally to prevent concurrent replay.

### 2026-08-21

#### Changed

- Party members are removed after one offline minute; leadership then moves to an online member and fully offline parties are deleted immediately. The Social menu now displays every friend's profile head.

#### Fixed

- Social-menu heads now start dynamic resolution with the UUID alone and embed the server-resolved texture; incomplete static profiles no longer produce an incorrect default skin, and friends do not need to reconnect recently.

### 2026-08-15

#### Added

- Lobby Settings menu with language selection and confirmed five-game automatic replay batches.
- Complete network social system: durable friends, Redis parties, party chat, individual leader following, `/party warp`, spectator-capable `/friend join`, and the lobby Social hotbar menu.

#### Changed

- The game selector uses HeadDatabase head 52706, the language setting is now labelled “Langues / Language”, and new profiles inherit the Minecraft client language with an English fallback.
- The Settings menu Language button now reuses HeadDatabase head 71786, the hotbar Settings button uses head 89489, and slash completion publishes only Tropicube commands.
- Non-Tropicube command discovery and Bukkit/vanilla commands are blocked network-wide; protected container interfaces are disabled and `/money` is personal-only.
- Party-to-party acceptance is atomic, SheepWars favors party grouping without breaking team balance, and host capacity changes now reach Velocity immediately.
- In a custom SheepWars game without map voting, the host-selected map now appears immediately in every player's waiting sidebar.
- Lobby and SheepWars sidebars now use airy tropical separators and show more useful context: profile, balance, network activity, and visible games in the lobby; map, capacity, required minimum, team, class, and personal statistics in game. Economy data remains loaded away from the main thread.
- Lobby and SheepWars tab lists and sidebars now use a clearer tropical identity, localized titles, and structured game states; connection and game join/leave events are narrative and unprefixed.
- Messages and locales now share one identity: bracket-free `TROPICUBE >` and `SHEEPWARS >` branding, modernized grades, prefixes limited to commands and notifications, and MiniMessage technical logs rendered to ANSI with a plain-text fallback.
- SheepWars uses a twenty-second default delivery interval and direct independent weighted draws, preserving the configured probability on short and long matches.

#### Fixed

- The Social menu no longer raises a `LinkageError`: Core is now the sole Paper provider of `tropicube-docker-api` models, which are no longer duplicated in Lobby and SheepWars JARs.
- The Social menu no longer renders `<tc>`, reports construction failures safely, and follows the common hotbar style.
- The `<tc>` and `<sw>` MiniMessage prefixes no longer leak bold styling into message bodies; only branding and explicitly tagged segments remain bold.
- Sheep delivery deadlines are now tracked per player and remain pending while the five-sheep stock is full; a standard ten-minute match exposes twenty-nine useful periodic deadlines plus the starting sheep.
- `/nick off` no longer deletes its recovery state before the backend has restored the profile and can repair a desynchronized visual identity instead of incorrectly reporting that no nick is active.
- Changing teams in the SheepWars waiting room now immediately refreshes the name color in the tablist, including for nicked players.
- SheepWars chat now refreshes the player name after `/nick off`, and the tablist removes the heart before names while retaining team or spectator colors.
- The SheepWars tablist now consistently hides grades and reapplies the visible name alone in the team color, or gray for spectators, after every identity change.
- `/nick off` now restores the real name in the lobby tablist as well; a deferred refresh can no longer reapply the stale nicked profile name.
- After reconnecting with `/nick`, the lobby join announcement now uses the restored nick name and fake grade without exposing the real grade.
- Deferred lobby tablist refreshes now retain the `/nick` name together with its fake grade instead of restoring the real profile name.
- `/lobby` now reports that the player is already there; outside an active `/nick` identity, the lobby tablist and join announcements retain the real grade.
- The fake `/nick` display grade now survives reconnects: disconnecting no longer shortens its TTL to 30 seconds, and the lobby tablist uses that grade without changing real permissions. Legacy Redis payloads remain compatible and default to `PREMIUM`.

### 2026-08-14

#### Added

- Complete private custom-game access control: proxy `/whitelist`, SheepWars host item and anvil input, removal menu, Redis persistence, and per-player lobby filtering.

### 2026-08-12

#### Added

- Bilingual French/English Markdown documentation and static site, with a page-preserving language switch.
- Blue `PLAYING` server presentation for active SheepWars matches.
- Late-join SheepWars spectator mode: no team assignment and no effect on victory conditions.

#### Changed

- SheepWars scoreboard teams now use the profile name actually visible to the client, including active nicknames.
- Team entries are installed before glow metadata, and tablist names are colored explicitly for participants and spectators.

#### Fixed

- Nickname profile changes no longer leave SheepWars tablist entries under the historical Bukkit name, which could produce white glowing and incorrect team colors.
- Lobby recognition now matches the published `GAME_PLAYING` status instead of checking only the unused `PLAYING` spelling.
- `/nick` grade cache, concurrent requests, invalid arguments, `/nick off`, and multi-backend cleanup remain protected by the previous fixes.
- SheepWars distribution, lobby instance visibility, orchestration stop handling, anonymous-volume cleanup, and documentation cache invalidation include their previously released regressions fixes.

#### Documentation

- Architecture, commands, configuration, deployment, game design, development, Git/CI, and changelog are available in both languages.

## Reliability preparation — 2026-09-07

Bound SQL work and container memory, add application readiness and owned Docker cleanup, verify migration checksums, provide encrypted off-host backups and staged image activation, and test Windows/Linux plus real disposable MySQL/Redis services.
