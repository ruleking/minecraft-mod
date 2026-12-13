# Hello Mod

Fabric mod for Minecraft Java 26.3.

## Requirements

- JDK 25 (`brew install openjdk@25`)
- `export JAVA_HOME=/opt/homebrew/opt/openjdk@25`

## Commands

| Command | What it does |
| --- | --- |
| `./gradlew runClient` | Starts a development Minecraft client with the mod loaded |
| `./gradlew build` | Builds the mod jar into `build/libs/` |

The development client keeps its worlds, logs and settings in `run/` (not committed).

## Install into a real Minecraft

1. Install Fabric Loader for 26.3 with the installer from https://fabricmc.net/use/
2. Put `build/libs/hellomod-<version>.jar` and the Fabric API jar for 26.3 in the game's `mods` folder.

## Versions

Minecraft, Fabric Loader, Loom and Fabric API versions are set in `gradle.properties`.
