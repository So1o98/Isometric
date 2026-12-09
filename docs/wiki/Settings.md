# Settings

Open the settings with the **Settings** button on the map. You can also use the mod list (on Fabric that needs Mod Menu). Everything here is saved to `config/isomap-client.toml`, so you can edit that file too if you prefer.

Most settings take effect straight away. Anything that changes how the map looks will redraw the map.

- [Appearance](#appearance)
- [Map Generation](#map-generation) (performance)
- [Waypoints](#waypoints)
- [Entities](#entities)
- [Minimap](#minimap)
- [Caves](#caves)
- [Server settings](#server-settings)

---

## Appearance

How the map looks.

| Setting | Default | What it does |
|---|---|---|
| **Textures** | Zoomed in | When to draw real block textures. *Off* uses flat colours everywhere, which is fastest. *Zoomed in* uses textures only when you're zoomed in close enough to see them. *Always* uses them at every zoom. |
| **Max texture resolution** | 64x | The sharpest the textures can get. *Auto* matches your resource pack. Lower it if the map uses too much memory. It never goes sharper than your resource pack. Your performance preset sets this too. |
| **Show small blocks** | On | Flowers, grass, torches, rails and other small things. Only applies when textures are on. |
| **Fancy leaves (on map)** | On | See-through leaves like Fancy graphics. Off gives solid leaves, which is a little faster. |
| **Show trees and buildings** | On | Draws everything above the ground. Turn it off for a flat, terrain-only map that draws faster. |
| **Slope shading** | On | Shades hillsides lighter or darker so you can read the shape of the land. |
| **Edge clouds** | On | Clouds over the places you haven't explored, and around the edges of the map. |
| **Day/night tint** | Subtle | How much the map darkens at night. *Subtle* keeps it easy to read, *Full* matches the game, *Off* is always daytime. |
| **Sky clouds** | Partial | The game's real clouds drifting over the map, with shadows on the land. *Partial* is see-through, *Full* is solid. You can also change this with the *Clouds* button on the map. |
| **Night lights** | On | Torches, lanterns, lava and other lights glow on the map at night. |
| **Map overlays from other mods** | On | Areas other mods draw on the map, like claims or zones. |

---

## Map Generation

This is where the performance options live. If you don't want to think about it, leave the preset on **Auto**.

### Performance preset

Clicking the preset fills in the settings below it straight away, so you can see what each one does.

| Preset | Threads | Memory | Max textures | Chunks per tick | Background drawing |
|---|---|---|---|---|---|
| **Low** | 1–2 | 256 MB | 16x | 16 | Off |
| **Medium** | 2–4 | 512 MB | 32x | 32 | On |
| **High** | 2–6 | 1024 MB | 64x | 48 | On |
| **Ultra** | 6–16 | 3072 MB | 64x | 160 | On |

Thread counts depend on your CPU.

**Auto** picks one of these when the game starts, based on two things: how many CPU threads you have, and how much memory your launcher gives Minecraft.

| Auto picks | When you have at least |
|---|---|
| Ultra | 12 threads and ~7 GB for Minecraft |
| High | 8 threads and ~4.5 GB |
| Medium | 4 threads and ~3 GB |
| Low | anything less |

If you change any of those settings yourself, the preset switches to **Custom** and leaves your values alone.

### The rest

| Setting | Default | What it does |
|---|---|---|
| **Background threads** | Half your CPU threads (max 8) | How many threads draw map tiles. More is faster but uses more CPU. Range 1–16. |
| **Map memory limit (MB)** | 1024 | How much memory drawn tiles can use before old ones are unloaded. If the map keeps redrawing areas you just looked at, raise it. Range 64–4096. |
| **Save tiles to disk** | On | Keeps drawn tiles between sessions, so the map shows up almost instantly next time. Uses disk space, more with high-res textures. |
| **Chunks recorded per tick** | 32 | How fast newly loaded land gets added to the map. Lower it if exploring or flying fast causes stutters. Range 4–128. |
| **Autosave interval (seconds)** | 60 | How often your explored map is saved. Range 10–600. |
| **Draw map in background** | On | Keeps drawing the map around you while you play, so it's ready when you open it. Uses a bit of spare CPU. |
| **Saved maps** | *Manage...* | Shows how much space each world's map takes, and lets you delete them. |

---

## Waypoints

| Setting | Default | What it does |
|---|---|---|
| **Show on map** | On | Waypoints on the map. |
| **Waypoints in world** | On | Beams, icons and names in the world. Each waypoint can also be hidden on its own from its right-click menu. |
| **Death waypoints** | On | Makes a waypoint where you die. |
| **Death waypoints kept** | 3 | How many of your latest deaths keep a waypoint. Range 1–10. |
| **Track new deaths** | On | Tracks your newest death straight away so you can find your way back. |
| **Remove deaths on arrival** | On | Deletes a death waypoint once you get back to it. |
| **Icon frame on map** | On | A coloured frame around waypoint icons on the map. |
| **Map marker size (%)** | 100 | Size of waypoint flags and beams on the map. Range 50–200. |
| **Icon frame in world** | On | A coloured frame around waypoint icons in the world. |
| **Off-screen arrows** | On | Arrows around the edge of the map pointing at waypoints you can't see. |
| **Other dimension waypoints** | On | In the Nether, shows your Overworld waypoints at the matching Nether spot (÷8), and the other way round (×8) in the Overworld. Handy for lining up portals. |
| **Auto structure waypoints** | On | Makes a waypoint the first time you enter a structure. Works in singleplayer, and on servers with Isometric installed. |
| **Show auto waypoints in world** | Off | Whether those automatic structure waypoints also show in the world, or only on the map. |
| **Ignored structures** | mineshafts, buried treasure, nether fossils | Structures that never get a waypoint. Use the full id (`minecraft:mineshaft`), a whole mod (`somemod:*`), or just the name (`mineshaft`). |
| **Waystone waypoints** | On | With Waystones installed, a waypoint for every waystone you've activated. |
| **Auto-share new structures** | Off | Posts each new structure you find in chat so others can add it. |
| **Auto-share new waystones** | Off | Same for waystones. |
| **Max distance in world** | 2000 | Waypoints further away than this (in blocks) aren't shown in the world, only on the map. 0 means no limit. A tracked waypoint always shows. |
| **Icon size in world** | 16 | Size of waypoint icons in the world. Range 8–32. |
| **Names near crosshair only** | On | Waypoint names and distances only fade in when you look towards them. Turn it off to always see them. |
| **Distance format** | Auto | *Auto* shows metres up close and km further away. *Metres* always uses metres. *Off* hides distances. |
| **Beam style** | Normal | *Normal*, *Thin* or *Off*. Flags aren't affected. |
| **Compass bar** | Off | A compass at the top of the screen showing directions and your waypoints. |

---

## Entities

| Setting | Default | What it does |
|---|---|---|
| **Show entities on map** | On | Turns all mob, player and item icons on or off. |
| **Hostile and neutral mobs** | On | Hostile mobs (red frame) and neutral ones like wolves and endermen (yellow). |
| **Passive mobs** | On | Animals, villagers and so on (green). |
| **Other players** | On | Other players (white). |
| **Items and vehicles** | On | Dropped items, boats and minecarts (grey). |
| **Entity icon size** | 10 | How big the icons are. Range 8–32. |
| **Entity icon style** | Model | *Model* makes a small 3D head from the mob's actual model, so modded mobs look right too. *Texture* uses the flat face from the mob's texture. |

When you're zoomed out, icons shrink to small coloured squares to keep things readable. Zoom in to see the heads.

---

## Minimap

| Setting | Default | What it does |
|---|---|---|
| **Show minimap** | On | You can also bind a key to toggle it in Controls. |
| **Shape** | Square | *Square* or *Round*. |
| **Position** | Top right | Which corner of the screen. |
| **Size** | 112 | How wide it is, in GUI pixels. Range 64–256. |
| **Offset X / Offset Y** | 6 / 6 | Distance from the edge of the screen. |
| **Lock north** | Off | Keeps north at the top instead of turning with you. |
| **Show entities** | On | Mobs, players and items on the minimap. Uses the Entities settings for which kinds. |
| **Show waypoints** | On | Waypoints on the minimap. |
| **Info lines** | *Edit...* | Choose which lines show under the minimap and drag them into the order you want. Built in: coordinates, facing, biome, dimension, time, weather, light level, chunk, speed and whether you can sleep. Other mods can add their own lines too. |
| **Info line background** | On | A dark background behind each line so it's readable over anything. |

---

## Caves

| Setting | Default | What it does |
|---|---|---|
| **Cave view** | On | When you're underground, the map and minimap show the caves around you instead of the surface. The Nether always uses cave view. |

---

## Server settings

These are in `<world>/serverconfig/isomap-server.toml` and only matter when Isometric is on the server. In singleplayer, that's your world's folder.

| Setting | Default | What it does |
|---|---|---|
| **Share player positions** | On | Players show on each other's maps even when they're out of render distance. |
| **Player range** | 0 | Only show players within this many blocks of each other. 0 means anywhere in the same dimension. |
| **Hide sneaking players** | On | Players who are sneaking don't show up on other people's maps. |
