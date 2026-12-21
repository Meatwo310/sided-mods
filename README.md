# Sided Mods

A NeoForge 1.21.1 mod that skips mods in the `mods` folder **per physical side**, so one modpack can be shared between clients and a dedicated server.

## Installation

Put `sidedmods-1.21.1-neoforge-v<version>.jar` in the `mods` folder. It does not appear in the in-game Mod List; that is expected.

## Configuration

`config/sidedmods.toml` is created on first launch. Empty lists change nothing.

```toml
client_only = ["jei", "oculus-*.jar"]   # skipped on dedicated servers
server_only = ["spark-*.jar"]           # skipped on clients

# Jars that provide FML services (see below)
client_only_service_jars = []
server_only_service_jars = []
```

An entry is either a **mod ID** (e.g. `"jei"`, matched against the jar's `neoforge.mods.toml`) or a case-insensitive **file-name pattern** with `*` and `?` (e.g. `"jei-*.jar"`).

### Service jars

Some jars provide FML services of their own (for example a locator that adds the actual mod from inside the jar). FML loads them before any mod is filtered, so `client_only` / `server_only` cannot skip them; a warning is logged when one matches. List such jars in `client_only_service_jars` / `server_only_service_jars`, usually by file name. Their services are removed, which also stops the mods they would add.

This relies on internal Java and FML APIs. If it fails, an error is logged and the jar loads as usual.

## Limitations

- Only jars directly in the `mods` folder are matched. Jar-in-jar libraries are skipped together with their parent.
- The config cannot be edited from the in-game config screen.
- Fabric mods loaded through Sinytra Connector cannot be skipped (Connector honors `environment` in `fabric.mod.json` instead).

## Building

```bash
./gradlew :1.21.1-neo:build
```

Output: `1.21.1/neo/build/libs/`. Based on [Meatwo310/custom-mdk](https://github.com/Meatwo310/custom-mdk).

## License

MIT
