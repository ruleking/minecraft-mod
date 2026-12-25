# Loop Legion

Time loop mod for Minecraft Java 26.3 (Fabric). Every 10 minutes you die and the world resets. Each loop leaves a clone that repeats everything you did, so loop after loop you build a legion of yourself. Alone or together with friends.

## What it does

- A stopwatch above the hotbar counts up from 00:00. In the first loop it starts once you move or do something. After every respawn it starts at once.
- At 10:00 you die. Dying earlier ends the loop the same way.
- At the death the world goes back to how it was when the loops began:
  - changed blocks are put back and loose items are removed
  - mobs are back where they were: killed animals, monsters and villagers return, and mobs that appeared during the loop are gone
  - the day-night cycle goes back to the morning
  - you respawn with an empty inventory
- Experience stays: orbs on the ground are still there in the next loop.
- After the respawn one clone per earlier loop is there and replays its loop right away: walking, looking, held item, breaking blocks, hitting mobs, throwing items, using items on blocks (placing blocks, doors, levers, buttons, tilling soil), and pouring out or scooping up water and lava with a bucket.
- Clones never pick anything up. A block broken by a clone drops nothing. What a clone throws lies on the ground for you. A clone places and throws copies of the items you held at that moment.
- You can place blocks where a clone stands, and a clone places its block even where you stand.
- Clones are saved with the world: after Save and Quit they are back when you rejoin. A loop that was under way when you left starts again from 00:00, with the world reset and an empty inventory.

Mobs start every loop in the same place, but they wander on their own. A clone hits the nearest mob of the same kind within 6 blocks of where you hit it the first time.

## Playing together

To play together we use the [e4mc](https://modrinth.com/mod/e4mc) mod: the host opens the world to LAN, and e4mc gives a link the others join with. The loop runs on the host, so the host needs Loop Legion. The other players should install it too: without it they cannot click through clones.

- All players share one loop and one stopwatch.
- When one player dies, everyone dies, and the loop ends for all.
- The next loop starts as soon as everyone has respawned. Until then the players who are back see "Waiting for everyone to respawn".
- Every player gets their own clones. The clones of a player who is not in the world stay away until that player joins again.
- A player who joins while a loop is under way is part of it from that moment on.

## Starting over: `/timeloop reset`

To go back to the very beginning, type in chat:

1. One of these — the game asks whether you are sure:
   - `/timeloop reset` for your own clones
   - `/timeloop reset <player>` for the clones of one player
   - `/timeloop reset everyone` for the clones of all players
2. `/timeloop reset confirm` — within 30 seconds.

This removes those clones for good (also the saved ones). The loop then starts over for everyone: the world is reset, inventories are emptied, the day-night cycle goes back to the morning, and the stopwatch waits for the first move.

## Other commands

- `/timeloop length <seconds>` changes the loop length (5 to 3600), handy for testing. Needs cheats.

## Requirements

- JDK 25 (`brew install openjdk@25`)
- `export JAVA_HOME=/opt/homebrew/opt/openjdk@25`

## Commands

| Command | What it does |
| --- | --- |
| `./gradlew runClient` | Starts a development Minecraft client with the mod loaded |
| `./gradlew build` | Builds the mod jar into `build/libs/` |
| `./gradlew runClientGameTest` | Opens Minecraft and plays a few short loops on its own, checking clones, world reset, the reset command, and that clones survive leaving and rejoining. Screenshots land in `build/run/clientGameTest/screenshots/` |

The development client keeps its worlds, logs and settings in `run/` (not committed).

## Install into a real Minecraft

1. Install Fabric Loader for 26.3 with the installer from https://fabricmc.net/use/
2. Put `build/libs/looplegion-<version>.jar` and the Fabric API jar for 26.3 in the game's `mods` folder.

## Versions

Minecraft, Fabric Loader, Loom and Fabric API versions are set in `gradle.properties`.
