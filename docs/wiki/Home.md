# JustLogs

**JustLogs** is a block and container logging plugin for Paper servers. It records who broke, placed, burned, blew up or took what, lets staff look it up in game, and puts it back with a rollback.

- **Logs** blocks (player, fire, explosions, fluids, falling blocks, pistons, growth, mob changes), containers, item holders (item frames, armor stands, chiseled bookshelves, decorated pots, lecterns, jukeboxes), opt-in hoppers, signs (place/edit/break), chat, commands (player/console/RCON with sensitive argument redaction), sessions (HMAC-hashed IP), interactions (including container opens), item drops/death-drops/pickups/crafts, and entity kills/deaths/hanging/vehicles.
- **Attributes indirect damage** to the player behind it: the player who lit the fire or the TNT, or poured the bucket.
- **Inspector**: click a block, sign, container, item frame or armor stand to see its history.
- **Lookup** with a short query language (`u:Notch t:2d r:20 a:-block k:"hello" e:creeper`), full-text search (SQLite FTS5 / MariaDB `MATCH`), multi-category SQL `UNION ALL` keyset paging, and clickable coordinates.
- **Rollback, restore and undo** for blocks (with chest contents and sign text/color/glow/wax restored), container items (`a:container`), and sign text edits (`a:sign`), with a private preview (ghost blocks) and confirmation for big changes. Rollbacks run chunk by chunk on region threads within a per-tick time budget (Folia safe).
- **Purge & retention**: `/jo purge` with confirmation, orphaned attachment cleanup, and optional automatic retention.
- **Disk overflow spool**: unsaved batches are written safely to `plugins/JustLogs/spool/` during database outages and replayed once the database is back without duplicates.
- **Storage**: SQLite out of the box, or MariaDB/MySQL to share one database between several servers.
- **Developer API**: `JustLogsAPI` registered via Bukkit's `ServicesManager` for async lookups, counts and custom logging.
- **Fast**: records are queued in memory and written in batches by one background thread.
- **Languages**: English and Czech, every message editable (MiniMessage).

## Pages

| Page | What it covers |
|---|---|
| [Installation](Installation) | Requirements, first start, updating |
| [Configuration](Configuration) | Every option in `config.yml` |
| [Commands and Permissions](Commands-and-Permissions) | All commands, aliases and permission nodes |
| [Query Syntax](Query-Syntax) | The `u: t: r: a: b: w: at:` parameters and `#flags` |
| [Inspector and Lookup](Inspector-and-Lookup) | Finding out what happened |
| [Rollback and Restore](Rollback-and-Restore) | Putting things back, preview, confirm, undo |
| [What Gets Logged](What-Gets-Logged) | Events, sources like `#tnt`, known gaps |
| [Storage](Storage) | SQLite, MariaDB/MySQL, shared databases, files on disk |
| [Messages and Translations](Messages-and-Translations) | Editing texts, adding a language |
| [Development](Development) | Building, tests, project layout, releasing |
| [FAQ](FAQ) | Common problems and questions |

## Quick start

1. Drop `JustLogs-<version>.jar` into `plugins/` and start the server (the first start needs internet access).
2. Give your staff `justlogs.helper` (look things up) or `justlogs.admin` (everything). Operators have everything by default.
3. In game: `/jo inspect`, then left click a block.
4. Someone griefed? `/jo rollback u:Griefer t:2h r:30 #preview`, check the ghost blocks, then `/jo confirm`.

## Links

- Source and issues: <https://github.com/filasik/justLogs>
- Downloads: [GitHub Releases](https://github.com/filasik/justLogs/releases) and Modrinth
- License: MIT
