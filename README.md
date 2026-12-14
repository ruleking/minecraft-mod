# Loop Legion

Time loop mod for Minecraft Java 26.3 (Fabric). Every 10 minutes you die and the world resets. Each loop leaves a clone that repeats everything you did, so loop after loop you build a legion of yourself.

## What it does

- A stopwatch above the hotbar counts up from 00:00 once you start moving.
- At 10:00 you die. Dying earlier ends the loop the same way.
- At the death the world goes back to how it was when the loop started: changed blocks are put back, loose items and experience orbs are removed, the day-night cycle goes back to the morning, and you respawn with an empty inventory. Every loop runs from the same time of day.
- After the respawn one clone per earlier loop stands ready. When you start moving, each clone replays its loop: walking, looking, held item, breaking blocks, hitting mobs, throwing items, and using items on blocks (placing blocks, doors, levers, buttons, tilling soil), and pouring out or scooping up water and lava with a bucket.
- Clones never pick anything up. A block broken by a clone drops nothing. What a clone throws lies on the ground for you. A clone places and throws copies of the items you held at that moment.
- You can place blocks where a clone stands.
- Clones are saved with the world: after Save and Quit they are back when you rejoin. A loop that was under way when you left starts again from 00:00, with the world reset and an empty inventory.

## Starting over: `/timeloop reset`

To go back to the very beginning, type in chat:

1. `/timeloop reset` — the game asks whether you are sure.
2. `/timeloop reset confirm` — within 30 seconds.

This removes all your clones for good (also the saved ones), resets the world, empties your inventory and sets the day-night cycle back to the morning. You are at loop 1 again, with no clones.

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
