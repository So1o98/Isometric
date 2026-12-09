# Isometric

Isometric is a world map and minimap for Minecraft that shows your world from an isometric angle, with real block textures. It records everything you explore and remembers it, so the map keeps building up as you play.

This wiki covers how to use the map and what every setting does. There's also a page for mod developers who want to draw on the map.

- **[Settings](Settings)**: every option, explained
- **[Developer API](Developer-API)**: adding info lines and map overlays from your own mod

Found a bug? Please [open an issue](https://github.com/So1o98/Isometric/issues/new/choose). The form asks for everything I need.

---

## Installing

| Loader | Minecraft | Also needs |
|---|---|---|
| NeoForge | 1.21.1 | Nothing |
| Fabric | 1.21.1 | [Fabric API](https://modrinth.com/mod/fabric-api) and [Forge Config API Port](https://modrinth.com/mod/forge-config-api-port) |

On Fabric, [Mod Menu](https://modrinth.com/mod/modmenu) is optional but gives you a config button in the mods list.

It works on its own in singleplayer. On servers, the map works fine even if the server doesn't have it. Installing it on the server as well turns on a few extras: other players on the map beyond render distance, and automatic structure waypoints.

Optional mods it works with:
- **Waystones**: your activated waystones become waypoints
- **Open Parties and Claims**: claims show on the map, and you can claim chunks from the right-click menu

---

## Controls

These keys can be changed in **Options → Controls** under *Isometric Map*.

| Key | What it does |
|---|---|
| **I** | Open the map |
| **B** | New waypoint where you're standing |
| **=** / **-** | Zoom the minimap in / out |
| *(unbound)* | Toggle the minimap on and off |

On the map itself:

| Input | What it does |
|---|---|
| Scroll | Zoom |
| Left-drag | Move around |
| Right-click | Options menu (see below) |
| **R** | Rotate 90° |
| **C** | Centre on yourself |
| **V** | Switch between surface and cave view |
| **↑ / ↓** or **Page Up / Page Down** | Move the cave layer up or down |
| **P** | Save the current view as an image (goes in your `screenshots` folder) |

---

## Using the map

**Rotating.** The map is drawn from one of four fixed angles. Press **R** or click *Rotate* to turn it. Each angle is drawn separately, so the first time you look from a new angle it'll take a moment to fill in.

**Right-click menu.** Right-click on the land for:
- New waypoint here
- Centre map here
- Copy coordinates
- Export map image
- Teleport here (only if you're allowed to use /tp)
- Claim / Unclaim chunk (with Open Parties and Claims)

Right-click a waypoint to edit it, hide or show it in the world, track it, share it in chat or delete it.

**Biomes.** Hover over the land and the biome name shows at the top of the screen.

**Caves.** When you go underground, the map and minimap switch to cave view on their own and show the caves around your height. You can also press **V** to switch manually, and move up and down through the layers with the arrow keys. The Nether always uses cave view. Waypoints, mobs and players only show when they're within the layer you're looking at, so surface stuff doesn't clutter the caves.

**Clouds.** The white clouds around the edge of the map cover places you haven't explored yet, and roll back as new land gets drawn. The game's real clouds can also drift over the map with their shadows. Use the *Clouds* button on the map to change that.

---

## Waypoints

Make one with **B**, or right-click the map and choose *New waypoint here*. Click *Waypoints* on the map to see them all, sorted into groups.

Some get made for you:
- **Deaths**: a waypoint where you died. By default the last 3 are kept, the newest one is tracked, and each is removed when you get back to it.
- **Structures**: the first time you walk into a village, temple, outpost or any modded structure. Needs singleplayer, or a server with Isometric installed.
- **Waystones**: one for each waystone you've activated, kept up to date if it's renamed or broken.

**Sharing.** Right-click a waypoint and choose *Share in chat*. Anyone else with Isometric will see **[Add]** and **[Show]** buttons on that chat message. Players without the mod just see the name and coordinates. You can also turn on auto-sharing for new structures and waystones in the settings.

**Tracking.** Tracking a waypoint keeps it visible in the world however far away it is, and it shows on the compass bar if you've turned that on.

---

## Where things are saved

| What | Where |
|---|---|
| Your settings | `config/isomap-client.toml` |
| Server settings | `<world>/serverconfig/isomap-server.toml` |
| Info line layout | `config/isomap-info-lines.json` |
| Map data and saved tiles | `isomap/<world or server>/<dimension>/` in your game folder |
| Exported images | `screenshots/` |

You don't need to touch the map folder yourself. **Settings → Map Generation → Saved maps → Manage...** shows how much space each world uses and lets you delete old ones. When you delete a singleplayer world, its map gets cleaned up automatically.

---

## Common questions

**The map is slow to fill in.** Try a higher performance preset (Settings → Map Generation). If your PC's struggling, go the other way: use *Low*, or turn textures to *Zoomed in only*.

**A patch of the map looks wrong or stuck.** Go to *Saved maps → Manage...* and delete that world's map. It'll redraw as you play. If it keeps happening, please report it.

**Does it work with Sodium / Iris / shaders?** Yes. It's tested with Sodium, Iris (with shaders), Lithium, ImmediatelyFast, Entity Culling and FerriteCore.

**Does it collect any data?** No. Nothing is sent anywhere except to the server you're playing on (and only for multiplayer features like player positions).
