<!--
Popis pro Modrinth (Markdown). Agent: piš ANGLICKY, věcně, podle skutečného kódu.
Povinné sekce: perex (1-2 věty), Features, Commands & Permissions, Configuration, Compatibility, Support.
Žádné vymyšlené funkce. Tato stránka se synchronizuje na Modrinth (Gradle: modrinthSyncBody).
-->
# JustLogs

Fast, modern block, container, sign, item, entity and player logging with an inspector, full-text lookup and rollback. Know who broke, placed, burned, blew up, wrote or took what, and put it back.

![banner](https://raw.githubusercontent.com/filasik/justLogs/main/docs/assets/banner.png)

## Features
- **Blocks & indirect causes**: player place/break, buckets, fire (ignite, burn), explosions, fluid flow, falling blocks, pistons (opt-in), form/fade/spread, tree and crop growth, leaf decay (opt-in), mob block changes and attached blocks — attributed to the player who lit the fire/TNT or poured the bucket when known, otherwise `#fire`, `#tnt`, `#creeper`, etc.
- **Containers, item holders & opt-in hoppers**: chests, barrels, shulker boxes, hoppers, furnaces, chiseled bookshelves, decorated pots, lecterns, jukeboxes, item frames and armor stands, with deduplicated item metadata. Optional hopper transfer/pickup logging (`logging.hoppers: true`, searchable as `u:#hopper a:container`).
- **Signs**: placements, edits and breaks for both sides; broken or exploded signs preserve their text, dye color, glow and wax for block rollback, and `a:sign` rolls back text edits.
- **Chat, commands, sessions, interactions, items & entities**: player/console/RCON commands with automatic redaction of auth and private message arguments, HMAC-SHA256 hashed IPs (raw IP storage opt-in and gated by `justlogs.lookup.ip`), debounced interactions and container opens, item drops/death-drops/pickups/crafts, and entity kills, deaths, hanging items and vehicles.
- **Free-form multi-category search**: `u:` player/source, `t:` time (`2d`, `2d-1d`), `r:` radius, `a:` action/group, `b:` block/item (`#tag`), `e:` entity, `k:` full-text keyword (SQLite FTS5 / MariaDB `MATCH`), `w:` world, `at:` position; `#count`, `#verbose`, `#preview` and `#silent` flags; keyset pagination across categories.
- **Rollback, restore & undo**: works on blocks (restoring container contents and sign state), container moves (`a:container`) and sign text edits (`a:sign`). Private `#preview` ghost blocks, confirmation threshold, chunk-by-chunk region-safe execution within a per-tick time budget.
- **Reliable storage & purging**: SQLite (default) or MariaDB/MySQL, single background writer with atomic mixed batches and disk overflow spooling during DB outages, `/jo purge` with confirmation and orphaned attachment cleanup, automatic retention, and `JustLogsAPI` in Bukkit's `ServicesManager`.
- **English and Czech messages**, self-updating config (keeps admin values and comments), optional update check, and bStats with an off switch.

## Commands & Permissions
Root command `/justlogs`, short aliases `/jo` and `/jlogs`.

| Command | Permission | Description |
|---|---|---|
| `/justlogs inspect` (`/jo i`) | `justlogs.inspect` | Inspector mode: click blocks, signs, containers, block holders, item frames and armor stands |
| `/justlogs lookup <parameters>` (`/jo l`) | `justlogs.lookup` | Search the log (category permissions below) |
| `/justlogs near [radius]` | `justlogs.lookup` | Changes around you in the last 3 days |
| `/justlogs page <n>` (`/jo p`) | `justlogs.lookup` | Another page of the last result |
| `/justlogs rollback <parameters>` (`/jo rb`) | `justlogs.rollback` | Put blocks, container items (`a:container`) or sign text (`a:sign`) back; needs `t:` and `u:` or `r:` |
| `/justlogs restore <parameters>` (`/jo rs`) | `justlogs.restore` | Apply rolled-back changes again |
| `/justlogs undo` | `justlogs.rollback` | Reverse your last rollback, restore or undo |
| `/justlogs confirm / cancel` | `justlogs.rollback` or `.restore` | Run or drop a rollback waiting for confirmation |
| `/justlogs purge <parameters>` | `justlogs.purge` | Delete old rows (`t:<age> [a:<category>] [w:<world>] [#optimize]`) with `/jo purge confirm` |
| `/justlogs tp <world> <x> <y> <z>` | `justlogs.teleport` | Target of the clickable coordinates in results |
| `/justlogs status` | `justlogs.status` | Database, schema, queue, spool, writer and rollback state |
| `/justlogs reload` | `justlogs.reload` | Reload `config.yml` and messages |
| | `justlogs.lookup.container` / `.chat` / `.command` / `.session` / `.entity` / `.item` / `.interact` | Per-category lookup permissions (`op` by default) |
| | `justlogs.lookup.ip` | View raw IP addresses when `logging.log-raw-ip: true` (`false` by default) |
| | `justlogs.lookup.global` / `justlogs.rollback.global` | Whole-server queries or rollbacks and radii above `lookup.max-radius` |
| | `justlogs.helper` | Package: look things up, never change anything (`false` by default) |
| | `justlogs.admin` | Everything except `justlogs.lookup.ip` (`op` by default) |

## Configuration
Everything is in `plugins/JustLogs/config.yml` and commented: `logging.*` switches for every logger (including `hoppers`, `signs`, `command-blacklist`, `log-raw-ip`), `queue.*`, `lookup.*`, `rollback.*`, `purge.*` and `storage.*` (including `sqlite.fulltext`). New options are merged into your existing file automatically on update.

## Known limits
- Block rollback restores container contents and sign text, color, glow and wax. Other tile entities (banners, heads, spawners) and entity rollback are planned.
- WorldEdit / FAWE logging (`r:#worldedit`) and the web dashboard are planned.

## Compatibility
- Paper, Purpur and Folia (`folia-supported: true`). Block, container and sign rollback, restore, undo and previews were tested across independent regions on Folia 26.3.
- Minecraft: 26.3 (compiled against the Paper 1.21.1 API)
- Storage: SQLite (default) and MariaDB / MySQL (tested on MariaDB 11.4)
- The first start needs internet access: database drivers are downloaded once from Maven Central

## Support
Wiki: https://github.com/filasik/justLogs/wiki · Issues: https://github.com/filasik/justLogs/issues

This plugin is free. If you like it, you can support development (donations are voluntary and give no in-game advantages): [Donate via PayPal](https://www.paypal.com/donate/?hosted_button_id=94D2D46EHKU5S)
