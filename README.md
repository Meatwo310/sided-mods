# Sided Mods

A NeoForge 1.21.1 mod that decides, **per physical side**, whether each mod in the `mods` folder gets loaded.

With a single shared modpack, client-only mods (minimaps, shaders, and so on) can be skipped on a dedicated server, and server-only mods can be skipped on the client.

## How it works

Sided Mods does not load as a regular mod. It is an FML `IModFileCandidateLocator` service.

1. FML loads this jar into the SERVICE layer before mod discovery starts.
2. During discovery, `SidedModsLocator` runs before the built-in mods-folder locator, with priority `2000` versus the default `0`.
3. It marks each jar to skip as already located (`ILaunchContext#addLocated`). The mods-folder locator then skips those jars with "already located earlier".

Sided Mods itself will not appear in the in-game Mod List; that is expected.

## Installation

Put `sidedmods-1.21.1-neoforge-v<version>.jar` in the `mods` folder on both the client and the server, or on just the side that needs to skip mods.

## Configuration

On first launch, `config/sidedmods.toml` is created. The default contents are empty, which behaves the same as not installing the mod.

```toml
# Mods to load only on the physical client (skipped on dedicated servers)
client_only = []

# Mods to load only on the physical (dedicated) server (skipped on clients)
server_only = []
```

| Running on | Skipped |
|------------|---------|
| Client (including singleplayer and the integrated server) | Mods listed in `server_only` |
| Dedicated server | Mods listed in `client_only` |

### Writing entries

Each entry is interpreted as one of the two forms below.

- **Mod ID** (`[a-z][a-z0-9_]{1,63}`, e.g. `"jei"`)
  Matches every jar whose `META-INF/neoforge.mods.toml` declares that `modId`. If a single jar contains several mods and any one of them matches, the whole jar is skipped.
- **File-name pattern** (anything else, e.g. `"jei-*.jar"`, `"Xaero*"`)
  Matched against the jar's file name. `*` matches any run of characters and `?` matches one character. Case-insensitive.
  To match a name that looks like a mod ID by file name, include `.jar` or a wildcard (e.g. `"foo.jar"`, `"foo*"`).

```toml
client_only = ["jei", "xaerominimap", "oculus-*.jar"]
server_only = ["spark-*.jar"]
```

## Skipping FML service jars (Java agent)

Some client-only mods, such as Sodium and Ixeris, ship FML services that run before mod discovery. On a dedicated server Sodium's `GraphicsBootstrapper` crashes the launch (`NoClassDefFoundError: org/lwjgl/Version`) before the locator gets a chance to skip it.

To skip those too, load the same jar as a Java agent. On a NeoForge server, add this line to `user_jvm_args.txt`:

```
-javaagent:mods/sidedmods-1.21.1-neoforge-v<version>.jar
```

Before FML starts, the agent reads `config/sidedmods.toml`, works out which jars in `mods` are excluded on this side, and patches FML's `ModDirTransformerDiscoverer.shouldLoadInServiceLayer` so those jars are not loaded into the SERVICE layer. They then go through normal discovery, where the locator skips them as usual. Files in the `mods` folder are never moved or modified.

- The side is taken from `--launchTarget` (`forgeserver` → dedicated server, `forgeclient` → client). When it cannot be determined, the agent does nothing.
- The agent depends on a private FML method (verified with FML 4.0.45 / NeoForge 21.1.268). If the method is not found or anything fails, it prints a `[sidedmods agent]` warning to stdout and leaves FML untouched.
- The agent is optional. Without it, everything else works as before.

## Limitations

- Only jars directly in the `mods` folder are affected. Jar-in-jar libraries are not matched directly, but they are not loaded either when their parent jar is skipped.
- Jars that themselves provide FML services (Sodium's and Ixeris's `GraphicsBootstrapper`, other locators, ModLauncher transformation services, and so on) are loaded into the SERVICE layer before this mod runs, so the locator alone cannot skip them. A warning is logged when one matches. Use the [Java agent](#skipping-fml-service-jars-java-agent) for these.
- The config is read with its own parser, separate from NeoForge's config system, so it cannot be edited from the in-game config screen.
- **Fabric mods loaded through Sinytra Connector cannot be skipped.** Connector lists the `mods` folder itself and ignores the "already located" mark. Connector does, however, honor the `environment` field in `fabric.mod.json`.

## Compatibility with other locators

- `SidedModsLocator` priority is `2000`. The highest priority among NeoForge's built-in locators is `HIGHEST_SYSTEM_PRIORITY` = `1000`, and the mods-folder locator uses the default `0`.
- What priority decides here is only whether this locator runs before locators that add mods-folder jars through `IDiscoveryPipeline#addPath`. Locators that do not read the mods folder (production/userdev/maven) are unaffected by ordering, and locators that bypass `addPath` (such as Connector) cannot be stopped at any priority.
- Kotlin for Forge provides only an `IModLanguageLoader` and no locator, so it does not conflict. Kotlin mods are normal jars with a `neoforge.mods.toml`, so mod ID entries work for them.

## Building

This project is based on [Meatwo310/custom-mdk](https://github.com/Meatwo310/custom-mdk). Only `common`, `1.21.1-common` and `1.21.1-neo` are enabled in `settings.gradle.kts`.

```bash
./gradlew :1.21.1-neo:build
```

The output is written to `1.21.1/neo/build/libs/`.

## License

MIT
