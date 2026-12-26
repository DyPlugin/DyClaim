<p align="center"><img src="docs/images/logo.png" alt="DyClaim logo" width="128"></p>

# DyClaim — Chunk Claiming Made Simple

Protect your builds. Share your land. Manage your claims.

DyClaim is a chunk-based land protection plugin for survival, SMP and economy servers. Claim land with a command, choose who can use it, and manage protection settings without a GUI.

DyClaim combines temporary trust, shared ownership, player trading, automatic claiming and configurable protection with the familiar command-based workflow. **Version 1.5.0** supports Minecraft 1.20 to 26.4.1 and adds radius claims, `/claim unstuck`, three visitor settings, lists for your own protected types and a visitor log. Version 1.4.0 added a claim map, trust in all claims at once, pet protection, a playtime claim bonus, quieter protection messages, entry sounds, a cleaner chat layout and faster claim lookups. Version 1.3.1 added a developer write API for estate and economy plugins such as DyMarket and made protection checks lighter. Version 1.3.0 added claim flight, fire control per claim, closed claims and a choice to hide claim notices, and made protection checks lighter. Version 1.2.1 lets owners open their chests to visitors while blocks stay protected. Version 1.2.0 made DyClaim one JAR for every server, including Folia, and added server claims, trust for whole permission groups and glowing display borders. Version 1.1.0 added claim limits by permission, claim messages, visitor bans, PlaceholderAPI placeholders, web-map layers, importing, a developer API, three more languages, MiniMessage and bStats. Existing commands, aliases, settings and claim data are preserved.

**Zero bloat.** No complex GUIs, no unnecessary features. Just clean, fast chunk protection that works. Optional systems stay disabled until you choose to enable them.

[Modrinth](https://modrinth.com/plugin/dyclaim) · [GitHub](https://github.com/DyPlugin/DyClaim)

## Downloads and installation

| Your server | File |
|---|---|
| Bukkit, Spigot, Paper, Purpur or Folia | `DyClaim-1.5.0.jar` |

DyClaim supports **Minecraft 1.20 to 26.4.1**. Folia support covers builds up to Folia 26.3, the newest one available. Install the JAR on any supported server; it detects Folia at startup. Stop the server and back up `plugins/DyClaim` before replacing an older JAR. Keep the existing data folder; claim data stays on schema 2. Servers that used the 1.1.0 Folia build can install the same JAR. There are no proxy companions in this release.

[Releases and checksums](https://github.com/DyPlugin/DyClaim/releases) · [Platform and verification notes](docs/platforms.md) · [Command improvements](docs/claim-management.md) · [Integrations and import](docs/integrations.md) · [Developer API](docs/api.md)

## New in 1.5.0

- **Minecraft 26.4 and 26.4.1:** protection covers the blocks and entities added since 1.20, such as crafters, copper chests, shelves, copper golems, happy ghasts and sulfur cubes. The same JAR still loads on 1.20.
- **Radius claims:** `/claim radius <number>` claims the free chunks in a square around you, nearest first, each at the normal price. `claim-radius.enabled` (on) and `claim-radius.maximum-radius` (2, which is 5x5 chunks).
- **Unstuck:** `/claim unstuck` moves a player out of a claim they cannot build in after 10 seconds without moving or fighting. `unstuck.enabled` (on), `unstuck.warmup-seconds` (10) and `unstuck.cooldown-seconds` (300).
- **Visitor settings:** `/claim redstone`, `/claim pickup` and `/claim pearls` decide if visitors can use buttons and levers, pick up dropped items and teleport in with ender pearls. The defaults keep the behaviour of 1.4.0.
- **Your own protected types:** `protection.type-lists` protects extra blocks and entities or opens built-in ones to visitors, with patterns such as `"*_SHELF"`. Empty by default.
- **Visitor log:** with `visitor-log.enabled: true`, `/claim visitors` shows who came into your claims, when and where. Off by default.
- **Less work per event:** rules for a block type are worked out once, and hopper moves inside one chunk need no claim lookup.
- **Fixes:** exits and `/claim tp` no longer lead onto the Nether roof; banned visitors cannot ride in by minecart; retracting pistons cannot pull slime across a border; projectiles cannot break pots in a claim; your own ender pearl is no PvP; `/claim trustlist` has pages.

## A measured look at protection

![Processing time for 1,000 block-break checks across four plugins](docs/images/DyClaim-4-plugins-en.png)

On Purpur 1.20.4 with 50 claim areas, measured on 26 December 2026, DyClaim 1.5.0 had the lowest observed median in all three columns of this synthetic workload: owner-allowed block-break checks (0.192 against 0.419 for GriefPrevention), visitor-blocked checks (2.388 against 12.173) and a 50% / 50% mix (1.299 against 6.287), in milliseconds per 1,000 events including default denial feedback. Most of the visitor-side gain on Paper, Purpur and Folia comes from sending the denial as a ready component; Spigot keeps the text path and does not get that part. These are event-processing durations, not CPU or RAM usage, and do not establish superiority across all workloads.

[Method, results and limitations](docs/benchmark-50-claims.md)

## Features

### Claiming and economy

- Claim the chunk you are standing in with `/claim`.
- Claim the free chunks of a square around you with `/claim radius <number>`.
- Configure prices, cooldowns, total limits, world limits and spacing between different owners.
- Use Vault and an economy provider for purchases and server refunds.
- Sell claims back with `/claim sell`; refunds use the claim's recorded refund basis.
- Adjust prices with safeguards against repeated price-difference refunds.
- Enable automatic claiming while walking into eligible chunks. Balance, limit and acquisition checks still apply.
- Core claiming works without Vault. The player marketplace requires an active economy provider; free automatic claiming requires explicit configuration.

### Protection you can configure

Protect building, containers and supported entity interactions, with separate settings for PvP, explosions, mob explosions, hostile mob spawning, villager damage, visitor doors, trapdoors, containers, redstone, item pickup and ender pearls, fire spread and visitor entry. `protection.type-lists` adds or opens single block and entity types.

Villager damage by players is blocked by default, including owner attacks and player projectiles. Trading remains available. Farmland has separate visitor and mob trampling policies.

Boundary checks cover piston movement, fluid flow and hopper transfers between different owners or claimed land and wilderness. Automation between claims with the same primary owner remains available. Double-chest access checks both halves.

Server owners can define global and world defaults, force protection values and lock player toggles. External redstone checks cover nearby power effects; they do not isolate every possible circuit.

Optional mob cleanup checks loaded claim chunks with a bounded workload. Scope, excluded mob types and named/tamed exceptions are configurable. It may also remove eligible mobs already inside a claim.

### Trust and ownership

- Permanent trust using the original `/claim trust <player>` command.
- Temporary trust with durations such as `30m`, `2h` and `7d`.
- Separate access rights for building, containers, doors, trapdoors, redstone, entities and teleportation.
- One coowner per claim, added only after accepting an invitation. Coowned claims count toward acquisition limits.
- Ownership transfers that require the recipient's acceptance and renewed acquisition checks.
- Optional, experimental SimpleClans trust.

Trust does not grant ownership or selling rights. A coowner can manage trust and claim settings but cannot sell, transfer or replace the primary owner. Successful transfers clear previous trust, coownership, clan grants and market listings.

### Player marketplace

Enable `/claim market` to let players list and purchase claims. Configure minimum/maximum prices and a tax deducted from the seller's proceeds; tax is removed from circulation.

Purchases recheck ownership, price, permissions, bans and limits when confirmed. A persistent transaction journal records payment stages. Uncertain provider outcomes lock the affected claim for reconciliation rather than repeating payments automatically.

### Names, teleportation and borders

Give claims names, set safe spawn points and teleport by list number or name. Destinations are checked again when the teleport executes; warmup and movement cancellation remain available.

Paginated lists show claim names and locations. Claim information shows owners, effective settings and market status; management details require appropriate access.

Claim-entry action bars show the owner, claim name and PvP status; players can hide them with `/claim notices`, and servers can show them as titles. Owners and trusted builders with `dyclaim.fly` can fly inside claims with `/claim fly`. Java players get particle borders; an optional Floodgate path provides client-side block borders for Bedrock players. Visualization tasks have duration, distance and particle limits and are cleaned up on exit or shutdown.

### Administration and warnings

Enable or disable claiming, manage player claims, adjust prices, maintain a world blacklist and reload configuration. Additional tools include:

- Session protection bypass, separate from command permissions.
- Temporary or permanent bans on acquiring claims.
- Preview-and-confirm inactive claim cleanup with backups and bounded batches.
- Optional scheduled cleanup, with protections for online owners, active coowners and exemptions.
- Owner/coowner warnings for unauthorized visitors, with a shared cooldown and persistent sanctions.

Warnings are disabled by default. Their default rules are three valid warnings within 180 seconds, a 60-second cooldown and a two-day sanction. Server-ban and claim-entry-ban modes are configurable.

## Languages

Messages ship in **English, Turkish, German, Spanish and Russian**. Command words and TAB suggestions are translated for Turkish; in the other languages the commands stay English.

With `lang: auto`, DyClaim uses a player's saved language preference or their Minecraft language. Turkish, German, Spanish and Russian clients receive messages in their language; other client languages fall back to English. Turkish clients also receive Turkish TAB suggestions.

TAB shows only the effective language. English and Turkish command words remain accepted when typed, including operation words and trust permissions.

Players can select `/claim lang en|tr|de|es|ru` or `/claim lang auto`. An administrator's `/claim admin lang en|tr|de|es|ru` applies to everyone and takes priority over individual preferences. `/claim admin lang auto` restores automatic selection. Localized aliases are accepted without changing the active suggestion language.

## Player commands

Arguments in `<angle brackets>` are required; `[square brackets]` are optional. Use TAB for suggestions permitted by your permissions. `/dyc` is a short form of `/claim` (for example `/dyc list`).

| Command | Purpose |
|---|---|
| `/claim` | Claim your current chunk |
| `/claim radius <number>` | Claim the free chunks in a square around you |
| `/claim sell` | Sell the current claim back to the server |
| `/unclaim` | Remove the current claim through the confirmation/refund flow |
| `/claim trust <player> [duration]` | Grant permanent or temporary trust |
| `/claim trust <player> <right> <allow\|deny>` | Change a trusted player's access rights |
| `/claim untrust <player>` | Remove player trust |
| `/claim trust group:<name> [duration]` | Trust everyone in a permission group (LuckPerms gives members `group.<name>`) |
| `/claim trustlist [page]` | View current trust, 20 entries per page |
| `/claim trustall <player> [duration]` | Trust a player in every claim you manage |
| `/claim untrustall <player>` | Remove a player's trust from every claim you manage |
| `/claim coowner add <player>` | Invite one online coowner |
| `/claim coowner remove` | Remove the coowner |
| `/claim transfer <player>` | Offer ownership to an online recipient |
| `/claim market list <price>` | List the current claim for sale |
| `/claim market cancel` | Remove the listing |
| `/claim market buy` | Purchase the listed claim you are standing in |
| `/claim auto [on\|off]` | Toggle automatic claiming while walking |
| `/claim name <name>` | Name the current claim |
| `/claim setspawn` | Save a safe spawn inside the claim |
| `/claim tp <number\|name>` | Teleport to a claim from your list |
| `/cltp <number\|name>` | Short form of `/claim tp`, available to every player |
| `/claim list [page]` | View a paginated claim list; optional name/world/sale filters |
| `/claim info` | Inspect the current claim |
| `/claim map` | Show a map of the claims around you |
| `/claim see` | Display the nearby outer outline of connected claims; glowing lines only you can see on 1.19.4+ clients, or particles |
| `/claim pvp`, `/claim mob`, `/claim villager` | Toggle the corresponding unlocked setting |
| `/claim explosion [mob]` | Toggle ordinary explosions, or select `mob` for mob explosions |
| `/claim doors`, `/claim trapdoors`, `/claim containers` | Toggle visitor access to doors, trapdoors or storage blocks |
| `/claim redstone` | Let visitors use buttons, levers and pressure plates, or not |
| `/claim pickup` | Let visitors pick up dropped items, or not |
| `/claim pearls` | Let visitors teleport in with ender pearls, or not |
| `/claim fire` | Let fire spread and burn blocks in the claim, or not |
| `/claim entry` | Open or close the claim to visitors who are not trusted |
| `/claim unstuck` | Leave a claim you are trapped in |
| `/claim visitors` | See recent visitors of your claims while the visitor log is on |
| `/claim fly [on\|off]` | Fly inside your own claims and claims you can build in |
| `/claim notices [on\|off]` | Show or hide claim entry and exit notices |
| `/claim warn <player>` | Warn an unauthorized visitor inside your claim |
| `/claim message <text\|clear>` | Show a message to visitors entering the claim |
| `/claim ban <player> [duration]`, `/claim unban <player>`, `/claim banlist` | Keep a player out of the claim |
| `/claim lang <auto\|en\|tr\|de\|es\|ru>` | Select your language |
| `/claim help [page]` | Show player help, eight commands per page |
| `/confirm`, `/cancel` | Accept or reject a pending action |

Trust rights: `build`, `containers`, `doors`, `trapdoors`, `redstone`, `entities`, `teleport`. The original trust command grants all these rights. Durations use `m` for minutes, `h` for hours and `d` for days; permanent access uses `permanent` or its localized equivalent.

The old `trustperm` and `mobexplosion` commands remain accepted aliases. Help and root TAB suggestions use the grouped forms above.

## Admin commands

Use `/claim admin` or `/claim admin help [page]` for help. `/dyca` is a short form of `/claim admin` (for example `/dyca reload`); it requires `dyclaim.admin` and is hidden from other players. Console senders can use `enable`, `disable`, `price`, `pricediff`, `cooldown`, `prefix`, `economy`, `lang`, `blacklist` and `reload`, with the `dyclaim.admin` permission. Console help and TAB show this supported scope; player-specific administration and confirmation flows remain player-only. In the server console, omit the leading slash: `claim admin reload`.

Common tools include `enable`, `disable`, `price`, `pricediff`, `cooldown`, `prefix`, `economy`, `lang`, `blacklist`, `reload`, `give`, `delete`, `bulksell`, `bypass`, `ban`, `unban`, `purge`, `transactions` and `server`. `/claim admin server` protects the chunk you stand in for the server: no owner, price or limit, managed by holders of `dyclaim.admin.serverclaims`; `/claim admin server remove` lifts it.

Examples:

```text
/claim admin bypass off
/claim admin ban Alex 7d
/claim admin unban Alex
/claim admin purge 30
/claim admin transactions
/claim admin lang tr
/claim admin reload
/dyclaim admin import griefprevention
```

`/dyclaim admin import griefprevention|claimchunk` previews how many claims would be copied from another plugin; adding `confirm` imports them after a backup. Use `/dyclaim` here because GriefPrevention also registers `/claim`. Details: [integrations and import](docs/integrations.md).

Inactive cleanup removes claim records, not world blocks. Deletion and bulk operations use previews, confirmation and backups. Bypass does not exempt a player from acquisition bans, prices or limits.

## Permissions

| Permission | Default | Purpose |
|---|---|---|
| `dyclaim.player` | Everyone | Player command permission group |
| `dyclaim.admin` | OP | Core administration and player permissions; includes bypass permission |
| `dyclaim.admin.bypass` | OP | Permission to use protection bypass |
| `dyclaim.admin.serverclaims` | OP | Create, remove and manage server claims |
| `dyclaim.admin.purge` | OP | Additional permission for inactive cleanup |
| `dyclaim.admin.purge.exempt` | OP | Exemption from inactive cleanup |
| `dyclaim.warn.exempt` | OP | Exemption from visitor-warning sanctions |
| `dyclaim.message` | Everyone | Set a claim message |
| `dyclaim.ban` | Everyone | Ban visitors from your claim |
| `dyclaim.ban.exempt` | OP | Cannot be banned from claims; can enter closed claims |
| `dyclaim.fly` | OP | Fly inside claims with `/claim fly` |
| `dyclaim.map` | Everyone | Show nearby claims with `/claim map` |
| `dyclaim.radius` | Everyone | Claim several chunks with `/claim radius` |
| `dyclaim.unstuck` | Everyone | Leave a claim with `/claim unstuck` |
| `dyclaim.visitors` | Everyone | See recent visitors with `/claim visitors` |
| `dyclaim.limit.<number>` / `dyclaim.limit.unlimited` | Not set | Replaces the default claim limit; the highest one wins |

`/claim admin diagnose` works in console and for permitted administrators. It reports version, backend, storage, economy and installed integrations without secrets or filesystem paths. Installed integrations are not a compatibility certification.

Individual player permissions are available for `claim`, `sell`, `see`, `info`, `list`, `trust`, `teleport`, `settings`, `coowner`, `transfer`, `market`, `auto`, `name`, `setspawn`, `warn`, `map`, `radius`, `unstuck` and `visitors`, prefixed with `dyclaim.`. They default to everyone; configuration can still disable a feature. See [plugin.yml](src/main/resources/plugin.yml) for the complete permission definition.

## Compatibility

DyClaim supports Minecraft 1.20 to 26.4.1 on Bukkit, Spigot, Paper and Purpur, and Folia builds up to 26.3. The plugin compiles to **Java 17 bytecode**. Run the Java version required by your server; Java 17 is not the runtime requirement for every Minecraft version.

Current 1.0.3 automation and isolated-server checks are documented in [1.0.3 verification](docs/verification-1.0.3.md). The following table is historical evidence from earlier releases.

| Previously tested server | Tested Java |
|---|---|
| Purpur 1.20.4, build 2176 | Java 21 |
| Paper 26.2, build 129 | Java 25 |
| Purpur 26.2, build 2633 | Java 25 |
| Spigot 26.2, BuildTools revision 4648 | Java 25 |

The v1.0.0 release passed live claim, ownership, language and protection scenarios across these runtimes. Version 1.0.1 passed 108 automated tests and additional startup, reload, data persistence and update-notification checks on Purpur 1.20.4 and Paper 26.2. The 1.0.2 build passes 148 automated tests and targeted Purpur 1.20.4 checks for console reload, grouped commands, legacy aliases, localized help/TAB and preservation of custom messages. Earlier 1.0.2 checks covered restart persistence, visitor access and ghast projectile block protection. The full historical server matrix was not repeated for 1.0.2. Intermediate Minecraft patch releases were not individually tested. Tests on 26.2 used Java protocol clients through ViaVersion/ViaBackwards; direct 26.2 and Bedrock client tests were not performed. See the [test matrix](docs/compatibility-test.md).

### Optional integrations

| Plugin | Integration |
|---|---|
| Vault + economy provider | Claim payments, refunds and player marketplace |
| WorldGuard | Region overlap checks |
| GriefPrevention | Claim overlap checks |
| Towny | Town overlap checks |
| Lands | Land overlap checks |
| Residence | Residence area overlap checks |
| GriefDefender | Claim overlap checks |
| Floodgate | Bedrock detection and block-border visualization path |
| SimpleClans | Experimental clan trust, enabled separately |
| PlaceholderAPI | `%dyclaim_...%` placeholders such as claims, limit, owner and role |
| BlueMap, Dynmap, squaremap | Claim areas on the web map (BlueMap only on Folia) |

DyClaim also reports anonymous statistics to [bStats](https://bstats.org/plugin/bukkit/DyClaim/34849); turn this off with `metrics.enabled: false`. Plugins can read claims, listen to claim events and, since 1.3.1, transfer claims and set trust through the [developer API](docs/api.md).

No integration is required for core claiming. Installed protection hooks are detected automatically; an unavailable or failing detected hook blocks acquisition rather than allowing an unchecked overlap. Actual provider-version compatibility and Bedrock visualization require testing with your chosen integrations; they are not covered by the completed core-server matrix.

## Installation and configuration

1. Stop the server and place `DyClaim-1.5.0.jar` in `plugins/`.
2. Start the server to generate `plugins/DyClaim/`.
3. Edit `config.yml` and, if desired, the message files (English, Turkish, German, Spanish, Russian).
4. Run `/claim admin reload` as a permitted player, or `claim admin reload` in the server console.

Marketplace, auto claim, warnings, mob cleanup, scheduled purge, clan integration, pet protection, the playtime bonus, entry sounds and the visitor log are **disabled by default**. Enable the features you want and choose their policies before use. Invalid configuration reloads retain the previous valid settings.

### Update notifications and upgrading from v1.0.0

DyClaim periodically checks Modrinth for the newest compatible public stable release and notifies administrators with a direct version link. Checks run every six hours by default, failed requests retry after ten minutes, and repeated notices are avoided within a login session. Settings apply on reload. See [update checking](docs/update-checking.md).

Existing v1.0.0 claim data remains compatible. Missing configuration options are added without overwriting existing settings. Back up your JAR and complete DyClaim data folder before upgrading.

Version 1.0.3 keeps schema 2 and the existing configuration/message merge behavior. Its checks are recorded separately in [1.0.3 verification](docs/verification-1.0.3.md).

**Beta and original v1.0.0 users must update manually once.** Their installed update-checker defect cannot be repaired remotely. The checker uses Modrinth releases; publishing a GitHub release alone does not trigger Modrinth notifications. No automatic JAR replacement is performed.

### Upgrading from Beta

Back up the old JAR and the entire DyClaim data folder together before upgrading. Beta claims migrate automatically with a preserved old-format backup. Existing ownership and trust are retained, and claims receive stable IDs in the versioned format.

Rolling back requires a matching old-format data backup; replacing only the JAR is insufficient. External economy balances are not rolled back by restoring plugin files. Read the [upgrade and recovery guide](docs/upgrade-and-rollback.md).

## Build and contribute

Build from source with the bundled Gradle wrapper:

```text
Windows:      gradlew.bat clean build
Linux/macOS:  ./gradlew clean build
```

The JAR is `build/libs/DyClaim-1.5.0.jar`; it runs on every supported server, including Folia. Maintained by **Claww**. Issues, contributions and feature requests are welcome at [DyPlugin/DyClaim](https://github.com/DyPlugin/DyClaim).

Licensed under the custom [DyClaim Source-Available License 1.0](LICENSE).
Use and modification are permitted, including on commercial servers. Redistribution must be free, retain attribution and provide the corresponding source under the same terms. Paid distribution requires separate written permission. Third-party licenses and rights granted for earlier distributions remain unaffected.


