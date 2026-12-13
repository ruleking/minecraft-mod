# Loop Legion

Time loop mod for Minecraft Java 26.3 (Fabric). Every 10 minutes you die and the world resets. Each loop leaves a clone that repeats everything you did, so loop after loop you build a legion of yourself.

## What it does

- A stopwatch above the hotbar counts up from 00:00 once you start moving.
- At 10:00 you die. Dying earlier ends the loop the same way.
- At the death the world goes back to how it was when the loop started: changed blocks are put back, loose items and experience orbs are removed, and you respawn with an empty inventory.
- After the respawn one clone per earlier loop stands ready. When you start moving, each clone replays its loop: walking, looking, held item, breaking blocks, hitting mobs, throwing items, and using items on blocks (placing blocks, doors, levers, buttons, tilling soil).
- Clones never pick anything up. A block broken by a clone drops nothing. What a clone throws lies on the ground for you. A clone places and throws copies of the items you held at that moment.
- You can place blocks where a clone stands.
- `/timeloop reset` followed by `/timeloop reset confirm` removes all clones and starts over from loop 1.
- `/timeloop length <seconds>` changes the loop length (5 to 3600), handy for testing.

Recordings live in memory: leaving the world resets it one last time and forgets the clones.

## Requirements

- JDK 25 (`brew install openjdk@25`)
- `export JAVA_HOME=/opt/homebrew/opt/openjdk@25`

## Commands

| Command | What it does |
| --- | --- |
| `./gradlew runClient` | Starts a development Minecraft client with the mod loaded |
| `./gradlew build` | Builds the mod jar into `build/libs/` |
| `./gradlew runClientGameTest` | Opens Minecraft and plays three short loops on its own, checking clones and world reset. Screenshots land in `build/run/clientGameTest/screenshots/` |

The development client keeps its worlds, logs and settings in `run/` (not committed).

## Install into a real Minecraft

1. Install Fabric Loader for 26.3 with the installer from https://fabricmc.net/use/
2. Put `build/libs/looplegion-<version>.jar` and the Fabric API jar for 26.3 in the game's `mods` folder.

## Versions

Minecraft, Fabric Loader, Loom and Fabric API versions are set in `gradle.properties`.
