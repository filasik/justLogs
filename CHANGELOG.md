# Changelog

## 0.5.2 - 2026-12-23
- Significantly reduces MariaDB/MySQL write-path load and CPU/IO overhead:
  - Enables `rewriteBatchedStatements=true` on MariaDB/MySQL connections so MySQL rewrites batched inserts into multi-row `INSERT` statements (MariaDB continues using its binary bulk protocol).
  - Stops writing and deleting `jl_spool_applied` receipts on normal in-memory batches (receipts remain active for disk spool replay after outages or restarts), removing three extra SQL queries and a second commit per batch.
  - Keeps the dedicated MariaDB/MySQL writer connection in explicit-commit mode (`autocommit=0`) across batches to eliminate two `SET autocommit` round-trips per flush, while SQLite keeps auto-commit between flushes so it never holds an idle write lock.
  - Paces partial flushes in `BatchWriter` so steady traffic coalesces across `queue.flush-interval-ms` instead of looping on tiny micro-batches; full batches, lookups/inspect/rollbacks (`flushAll()`), spool replay and shutdown still drain immediately.
  - Raises the default `queue.flush-interval-ms` for new configs from `250` to `1000` ms (existing configs keep their current value and can be changed live with `/jo reload`).

## 0.5.1 - 2026-12-11
- Adds support for Minecraft 26.4 (Paper, Purpur and Folia). The plugin still compiles against Paper API 1.21.1 and runs on 1.21.1 or newer; the CI smoke test now starts a Paper 26.4 server.

## 0.5.0 - 2026-12-06
- Signs (`a:sign`):
  - Logs sign placements (`sign-place`) and breaks (`sign-break`) in addition to text edits (`sign-edit`) on both front and back sides.
  - Right-clicking a sign in `/jo inspect` mode shows its text history.
  - Supports rollback, restore and undo for sign text edits (`a:sign`), and preserves both sides' text, dye color, glow and wax state when rolling back broken or exploded signs.
- Item holders & opt-in hoppers:
  - Logs item deposits and withdrawals in chiseled bookshelves, decorated pots, lecterns and jukeboxes (`a:container`), as well as item frame (`frame-put`, `frame-take`) and armor stand (`stand-put`, `stand-take`) changes.
  - Clicking an item frame or armor stand in `/jo inspect` mode inspects its position history without removing items or damaging the holder.
  - Opt-in hopper transfer and pickup logging (`logging.hoppers: false`, searchable as `u:#hopper a:container`), registered/unregistered dynamically on `/jo reload`.
- Items & interactions:
  - Logs player death drops (`a:death-drop`) with item metadata under `logging.item-drops`, accurate crafting counts (including shift-click and overflow) and partial pickups.
  - Logs debounced container opens (`a:container-open`) and cleans up expired debounce keys automatically.
- Chat, commands, sessions & full-text search:
  - Logs console (`#console`), RCON (`#rcon`) and command block (`#commandblock`) commands; expands sensitive command redaction (JustLogin aliases, private messages, namespaced labels) and adds namespace-aware `logging.command-blacklist`.
  - Raw IP display (when `logging.log-raw-ip: true`) now requires `justlogs.lookup.ip` (`false` by default).
  - Folia-safe player location capture for `AsyncChatEvent`.
  - Adds SQLite FTS5 trigram indexes for `k:` keyword lookups (`storage.sqlite.fulltext: true`) with Unicode case-insensitive literal fallback, and MariaDB `MATCH ... AGAINST` with literal substring fallback.
- Queries & rollbacks:
  - Multi-category lookups use bounded SQL `UNION ALL` keyset pagination, `#count` displays per-category breakdowns, and permissions are re-checked on `/jo page` and result delivery.
  - `#silent` flag suppresses rollback/restore planning and progress messages.
- Storage & write-path reliability:
  - Mixed-category writer batches commit atomically with an isolated writer dictionary cache and race-safe item attachment deduplication.
  - Spool replay receipts (`jl_spool_applied`) prevent duplicate rows on ambiguous commits, newer/unreadable spool segments stay pending instead of being discarded, and incoming records continue spilling to disk during database outage backoff.
  - FIFO in-queue flush barriers ensure lookups wait for all earlier writes across Folia regions and startup spool replay.
- Developer API:
  - Registers `JustLogsAPI` in Bukkit's `ServicesManager` (`parse`, `LogQuery.Builder`, async `lookup` with redacted IPs, `blockHistory`, `count`, `logBlockChange`, `logContainer`).
- Schema v4 (`jl_rollback_extra_rows`, `jl_spool_applied`, SQLite FTS5 tables/triggers) and config-version 8 (`logging.hoppers`, `storage.sqlite.fulltext`); existing installations upgrade automatically.

## 0.4.1 - 2026-11-24
- Rollback previews send batched block updates for chunks sent to the player. Cancelling or expiring a preview reads the real blocks on their region threads and restores the view on the player’s thread.
- Verified block and container rollback, restore and undo across independent regions on Folia 26.3.

## 0.4.0 - 2026-11-22
- Chat, command and session logging (`a:chat`, `a:command`, `a:session`, `+session`, `-session`):
  - Authentication commands (`/login`, `/register`, `/changepassword`, `/2fa`, `/totp`, `/email`, `/auth`) have their arguments redacted to `***` before entering the queue; `logging.command-blacklist` skips listed commands completely.
  - Player join/quit sessions store HMAC-SHA256 hashed IPs (`secrets.key`), with optional raw IP logging (`logging.log-raw-ip`, off by default).
- Interaction logging (`a:click`): doors, buttons, levers, pressure plates, note blocks and bells, debounced per player and block position.
- Item logging (`a:item`, `a:drop`, `a:pickup`, `a:craft`): dropped, picked up and crafted items with deduplicated item metadata.
- Entity logging (`a:entity`, `a:kill`): entity kills, player deaths, item frame/painting place and break, vehicle destruction, shearing, taming, leashing and bucket captures. Filter by entity type with `e:<entity>` (supports `!` negation).
- Keyword text search `k:<word>` (supports quoted phrases like `k:"diamond sword"`) across chat, commands and signs, plus multi-category keyset-paged queries (e.g. `a:chat,command`).
- Per-category lookup permissions (`justlogs.lookup.chat`, `justlogs.lookup.command`, `justlogs.lookup.session`, `justlogs.lookup.entity`, `justlogs.lookup.item`, `justlogs.lookup.interact`).
- Log purging and automatic retention: `/jo purge t:<age> [a:<category>] [w:<world>] [#optimize]` with `/jo purge confirm`, orphaned attachment cleanup (`jl_block_nbt`, `jl_item_data`), and optional `purge.retention-days`.
- Config-version 7 (existing configs are updated automatically).

## 0.3.0 - 2026-11-22
- Sign logging: every text edit of a sign (front or back side) is recorded with the old and new text. Look it up with `a:sign` (for example `/jo lookup a:sign r:20 t:1d`) or `#verbose` for the old text. Signs are not part of rollback yet.
- New `logging.signs` switch (config-version 6, existing configs are updated automatically).

## 0.2.2 - 2026-11-22
- Extended natural-cause logging: fluid flow (`FLOW`, attributed to the player who poured the bucket when known), falling blocks (`FALL`), piston extend/retract (`PISTON`, off by default), block form/fade/spread/sponge/portals (`FORM`, `FADE`, `SPREAD`), crop growth (`crop-growth`, off by default), bone meal fertilization, and attached blocks popped by breaking a support block (`BlockDestroyEvent`).
- Added disk overflow `Spool` (`plugins/JustLogs/spool/`): unsaved log batches are written safely to disk during database outages or shutdown timeouts and replayed in order once the database is back; `/jo status` shows spooled record counts when present.
- Config-version 5: added `logging.fluids`, `logging.falling-blocks`, `logging.pistons`, `logging.form-fade`, and `logging.crop-growth` (existing configs are updated automatically).

## 0.2.1 - 2026-11-17
- Fixed the [download] button in the "new version available" message (the link was shown as raw text).

## 0.2.0 - 2026-11-16
- Logs blocks placed and broken by players and water/lava buckets (queued in memory, written in batches by one thread).
- `/justlogs` (`/jo`, `/jlogs`): `inspect`, `lookup`, `near`, `page`, `tp`, `status`, `reload`, `help` with a free-form
  query (`u: t: r: a: b: w: at:` and `#count`, `#verbose`), tab completion, clickable positions and paging.
- SQLite (default) and MariaDB/MySQL storage with a versioned schema; English and Czech messages.
- `rollback` (`rb`), `restore` (`rs`), `undo`, `confirm`, `cancel`: put blocks back by player, area and time. Needs `t:` and `u:` or `r:`,
  `#preview` shows the result to you only (ghost blocks), big changes wait for `/jo confirm`, `/jo undo` reverses the last one.
  Blocks are changed chunk by chunk within a per-tick time budget. New permissions `justlogs.rollback`, `justlogs.restore`,
  `justlogs.rollback.global`, new `rollback:` section in config.yml (config-version 2, existing configs are updated automatically).
- Logs fire (ignite, burn), explosions, tree growth and block changes by mobs, attributed to the player who lit the fire or TNT
  (otherwise `#fire`, `#tnt`, `#creeper`, `#nature`). New `logging:` switches, config-version 3.
- Container logging: items put into and taken out of chests, barrels, shulker boxes, hoppers, furnaces and the like (`a:container`,
  `a:deposit`, `a:-container`), also for named and enchanted items. The inspector shows the item history when you right click a container
  (double chests share one history). New permission `justlogs.lookup.container`, new `logging.containers` switch.
- Container rollback: `rollback`, `restore` and `undo` also work on `a:container` queries and move the items back.
- A broken or exploded chest keeps its contents; a block rollback puts them back into the restored chest.
- Schema v3 (new table `jl_rollback_crows`), config-version 4. Existing installs are migrated and the config is updated automatically.
- README and the Modrinth/Spigot descriptions are filled in.
