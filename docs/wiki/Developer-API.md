# Developer API

If you make a mod and want it to show up on Isometric's map, there are two things you can add:

- **Info lines**: a line of text (with an optional icon) under the minimap. Good for things like a coin balance, current zone, or a quest objective.
- **Map overlays**: coloured areas on the world map and minimap. Good for claims, zones, regions, territories and so on.

Everything is **client side only**, and it's the same API on NeoForge and Fabric. The classes are in `com.iso.map.api`.

---

## Setting up

There's no maven yet. Grab the Isometric jar for your loader and Minecraft version and compile against it.

**NeoForge (ModDevGradle)**
```groovy
dependencies {
    compileOnly files("libs/isomap-neoforge-1.21.1-1.0.0.jar")
}
```

**Fabric (Loom)**
```groovy
dependencies {
    modCompileOnly files("libs/isomap-fabric-1.21.1-1.0.0.jar")
}
```

Use `compileOnly` so players don't need Isometric to run your mod. Then keep every call to Isometric inside its own class, and only touch that class when Isometric is actually installed (mod id `isomap`):

```java
// NeoForge
if (ModList.get().isLoaded("isomap")) MyIsoMapCompat.register();

// Fabric
if (FabricLoader.getInstance().isModLoaded("isomap")) MyIsoMapCompat.register();
```

If `MyIsoMapCompat` is the only class that imports `com.iso.map.api`, your mod won't crash when Isometric isn't there.

Register things once, on the client, after the game has started up. `FMLClientSetupEvent` (NeoForge) or `onInitializeClient` (Fabric) is fine.

---

## Info lines

```java
IsoMapAPI.addInfoLine(String id, Supplier<?> line)
IsoMapAPI.addInfoLine(String id, Supplier<?> line, ResourceLocation icon)
IsoMapAPI.removeInfoLine(String id)
```

- `id` should look like `"yourmod:name"`.
- The supplier is called every frame, so keep it cheap. Return a `Component` (colours and formatting are kept), a plain `String`, or `null` to hide the line for now.
- `icon` is any texture, drawn in front of the text.

Players can turn your line off and drag it into a different spot in **Settings → Minimap → Info lines**. It's added at the bottom by default.

```java
public final class MyIsoMapCompat {
    public static void register() {
        IsoMapAPI.addInfoLine("mymod:coins",
                () -> Component.literal(Wallet.balance() + " coins").withStyle(ChatFormatting.GOLD),
                ResourceLocation.fromNamespaceAndPath("mymod", "textures/item/coin.png"));
    }
}
```

### Without compiling against Isometric (NeoForge only)

On NeoForge you can skip the dependency completely and send a message instead, during `InterModEnqueueEvent`:

```java
InterModComms.sendTo("isomap", "info_line:coins",
        () -> (Supplier<Component>) () -> Component.literal(Wallet.balance() + " coins"));

// optional icon
InterModComms.sendTo("isomap", "info_icon:coins",
        () -> ResourceLocation.fromNamespaceAndPath("mymod", "textures/item/coin.png"));
```

The line's id becomes `yourmodid:coins`. Fabric doesn't have an equivalent, so use the API there.

---

## Map overlays

Implement `MapOverlay` and register it:

```java
IsoMapAPI.registerOverlay(MapOverlay overlay)
IsoMapAPI.removeOverlay(String id)
```

```java
public interface MapOverlay {
    String id();
    default Component name();
    int[] chunkColours(ResourceKey<Level> dimension, int chunkX, int chunkZ);
    int regionVersion(ResourceKey<Level> dimension, int regionX, int regionZ);
    default Component tooltip(ResourceKey<Level> dimension, int blockX, int blockZ);
}
```

### How it works

The map asks for colours **one chunk at a time**. `chunkColours` returns 256 ARGB colours (`0xAARRGGBB`), one per block column, with index `z * 16 + x`.
- Alpha `0` means nothing there.
- Return `null` if nothing in the chunk is coloured. That's the fast path, so use it.
- The array is copied straight away, so you can reuse the same one every call.
- Keep the alpha fairly low (around `0x40`–`0x60`) so the land still shows through.

The map caches what you give it. To make it ask again, use `regionVersion`. A region is 32 × 32 chunks (`regionX = chunkX >> 5`). Whenever anything in a region changes, return a different number for that region and it'll be redrawn. A simple global counter that you bump on every change works fine. A per-region counter is better if you have lots of data.

`tooltip` is optional. Whatever you return shows when the player hovers over that block on the world map.

Registering again with the same `id` replaces the old overlay. Everything is called on the render thread.

### Example

```java
public final class ZoneOverlay implements MapOverlay {
    private final int[] colours = new int[256];

    @Override
    public String id() {
        return "mymod:zones";
    }

    @Override
    public Component name() {
        return Component.literal("Zones");
    }

    @Override
    public int[] chunkColours(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
        boolean any = false;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                Zone zone = Zones.at(dimension, (chunkX << 4) + x, (chunkZ << 4) + z);
                int colour = zone == null ? 0 : (0x50 << 24) | (zone.rgb() & 0xFFFFFF);
                colours[z * 16 + x] = colour;
                any |= colour != 0;
            }
        }
        return any ? colours : null;
    }

    @Override
    public int regionVersion(ResourceKey<Level> dimension, int regionX, int regionZ) {
        return Zones.changeCounter(); // goes up whenever any zone changes
    }

    @Override
    public Component tooltip(ResourceKey<Level> dimension, int blockX, int blockZ) {
        Zone zone = Zones.at(dimension, blockX, blockZ);
        return zone == null ? null : Component.literal(zone.name() + " (level " + zone.level() + ")");
    }
}

// on the client, once:
IsoMapAPI.registerOverlay(new ZoneOverlay());
```

### Things to know

- Overlays are hidden in cave view, since they're meant for the surface.
- Players can turn all mod overlays off with **Settings → Appearance → Map overlays from other mods**.
- Isometric uses this same API for its built-in Open Parties and Claims support, so it handles thousands of coloured chunks without trouble.

---

Questions, or need something the API doesn't do yet? [Open a suggestion](https://github.com/So1o98/Isometric/issues/new/choose) and tell me what you're making.
