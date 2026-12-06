# JustLogs

Fast, modern block, container, sign, item, entity and player logging with an inspector, full-text lookup and rollback. Know who broke, placed, burned, blew up, wrote or took what, and put it back.

<p align="center"><a href="https://skerik.me/plugins"><img src="docs/assets/justfamily.png" width="128" alt="just plugins family"></a></p>

> Part of the **[just plugins family](https://skerik.me/plugins)**: a collection of Paper plugins (JustLogin, JustAuction, JustPolls, JustLogs and AI Friend). Find them all at [skerik.me/plugins](https://skerik.me/plugins). Join us on [Discord](https://discord.gg/yh3H6g3kX7).

## Highlights
- **Blocks & indirect causes**: player place/break, buckets, fire (ignite, burn), explosions (TNT, creepers, beds), fluids, falling blocks, pistons (opt-in), form/fade/spread, growth, leaf decay (opt-in), mob block changes, and attached blocks — attributed to the player who lit the fire/TNT or poured the bucket when known.
- **Containers, holders & opt-in hoppers**: chests, barrels, shulker boxes, furnaces, hoppers, chiseled bookshelves, decorated pots, lecterns, jukeboxes, item frames and armor stands, with deduplicated item metadata. Opt-in hopper transfers/pickups (`logging.hoppers: true`, searchable as `u:#hopper a:container`).
- **Signs**: placements, breaks and edits on both sides; broken signs keep their text, color, glow and wax on block rollback, and `a:sign` rolls back text edits.
- **Players, items & entities**: chat, commands (player/console/RCON with automatic auth and private message redaction), sessions (HMAC-SHA256 IP hashes; raw IPs opt-in and gated by `justlogs.lookup.ip`), debounced interactions (including container opens), item drops/death-drops/pickups/crafts, and entity kills, deaths, hanging items and vehicles.
- **Fast search & rollback**: SQL `UNION ALL` keyset pagination across categories, SQLite FTS5 / MariaDB full-text keyword search (`k:`), chunk-by-chunk region-safe rollback/restore/undo with private `#preview` ghost blocks, `#silent` mode, and disk overflow spooling during DB outages.
- **Purge, retention & Developer API**: `/jo purge` with confirmation and orphaned attachment cleanup, automatic retention, and `JustLogsAPI` via Bukkit's `ServicesManager`.

## Installation
1. Download the `.jar` from Modrinth / Hangar / GitHub Releases.
2. Put it into `plugins/` on a Paper, Purpur or Folia server.
3. Start the server (the first start needs internet access: database drivers are downloaded once from Maven Central).

## Commands and permissions
Root command `/justlogs`, short aliases `/jo` and `/jlogs`. Everything is `op` by default except `justlogs.lookup.ip` and `justlogs.helper` (both `false`).

| Command | Permission | Description |
|---|---|---|
| `/justlogs inspect` (`/jo i`) | `justlogs.inspect` | Inspector mode: left click a block for its history, right click for the spot next to it; right click a sign, container or block holder; click an item frame or armor stand |
| `/justlogs lookup <parameters>` (`/jo l`) | `justlogs.lookup` | Search the log (per-category permissions below) |
| `/justlogs near [radius]` | `justlogs.lookup` | Changes around you in the last 3 days |
| `/justlogs page <n>` (`/jo p`) | `justlogs.lookup` | Another page of the last result |
| `/justlogs rollback <parameters>` (`/jo rb`) | `justlogs.rollback` | Put blocks, container items (`a:container`) or sign text (`a:sign`) back; needs `t:` and `u:` or `r:`; `#preview` shows ghost blocks first |
| `/justlogs restore <parameters>` (`/jo rs`) | `justlogs.restore` | Apply rolled-back changes again |
| `/justlogs undo` | `justlogs.rollback` | Reverse your last rollback, restore or undo |
| `/justlogs confirm / cancel` | `justlogs.rollback` or `.restore` | Run or drop a rollback waiting for confirmation |
| `/justlogs purge <parameters>` | `justlogs.purge` | Delete old log rows (`t:<age> [a:<category>] [w:<world>] [#optimize]`) with `/jo purge confirm` |
| `/justlogs tp <world> <x> <y> <z>` | `justlogs.teleport` | Target of the clickable coordinates in results |
| `/justlogs status` | `justlogs.status` | Database, schema, queue, spool, writer and rollback state |
| `/justlogs reload` | `justlogs.reload` | Reload `config.yml` and messages |

Category & extra permissions: `justlogs.lookup.container`, `justlogs.lookup.chat`, `justlogs.lookup.command`, `justlogs.lookup.session`, `justlogs.lookup.ip` (default `false`), `justlogs.lookup.entity`, `justlogs.lookup.item`, `justlogs.lookup.interact`, `justlogs.lookup.global`, `justlogs.rollback.global`, `justlogs.helper` (package: look things up, never change anything), `justlogs.admin` (everything except `lookup.ip`).

## Query parameters
`u:Notch` player (`u:!Notch`, `u:#tnt`, `u:#hopper`, `u:#console`), `t:2d` time back (`t:2d-1d` range), `r:10` radius (`r:#world`, `r:#chunk`, `r:#global`), `a:-block` action or group (`block`, `+block`, `-block`, `container`, `sign`, `chat`, `command`, `session`, `click`, `item`, `entity`, or single actions), `b:diamond_ore` block or item (`b:#ores` tag), `e:villager` entity type, `k:"hello world"` text search, `w:world`, `at:x,y,z`, flags `#count`, `#verbose`, `#preview`, `#silent`.

Example: `/jo rollback u:Griefer t:2h r:30 #preview`

## Compatibility

- Paper and Purpur on Minecraft 26.3 (compiled against Paper API 1.21.1).
- Folia 26.3 (`folia-supported: true`): block, container and sign rollback, restore, undo and previews tested across independent regions.
- Storage: SQLite (default, with FTS5 full-text indexes) and MariaDB / MySQL (tested on MariaDB 11.4).

## Known limits

- Block rollback restores container contents and sign text/color/glow/wax. Other tile entity data (banners, heads, spawners) and entity rollback are planned.
- WorldEdit / FAWE logging (`r:#worldedit`) and the web dashboard are planned.

## Configuration
See `plugins/JustLogs/config.yml` (every option is commented) or the [Wiki](https://github.com/filasik/justLogs/wiki). When you update the plugin, new options are added to your existing file automatically; your values stay and a backup `config.yml.bak-v<n>` is saved first.
Messages live in `plugins/JustLogs/messages_<locale>.yml` (MiniMessage, bundled `en` and `cs`).

## Build
```
./gradlew build        # compiles (warnings are errors), runs tests, jar in build/libs
./gradlew runServer    # local test Paper server (-PrunDir=<path> reuses an existing server directory)
./scripts/smoke-test.sh
./scripts/bench.sh     # optional local SQLite write/lookup benchmark
```

## Support the project
The plugin is free. If you like it, you can contribute voluntarily (no in-game perks): [donate via PayPal](https://www.paypal.com/donate/?hosted_button_id=94D2D46EHKU5S).

## License
MIT
