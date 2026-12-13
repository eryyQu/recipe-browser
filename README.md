# Recipe Browser

A **client-side** NeoForge mod that adds an in-game recipe browser, built for the BetterMC modpack.
No more alt-tabbing to a website: open it right from your inventory.

- **Minecraft:** 26.1.2
- **NeoForge:** 26.1.2.116+
- **Side:** client only (do **not** install it on the server)
- **Author:** eryyqu
- **License:** MIT

## Features

- **"Recipes" button on the left side** of every container screen (inventory, chests, machines), plus a keybind (default `B`) to open it from the world.
- Searchable list of every item that has a recipe or a use. Type `@modid` to filter by mod (e.g. `@create`, `@minecraft sword`).
- **Recipes** and **Uses** views for each item: shaped/shapeless crafting, smelting, stonecutting, smithing and generic modded machine recipes.
- Click any ingredient or result to jump to it; **Back** returns to the previous item.
- **Description** panel with the item's tooltip text and Patchouli guide entries (English) that mention the item.

### Controls

| Action | Result |
| --- | --- |
| Left click an item | Show its recipes |
| Right click an item | Show where it is used |
| Click an ingredient / result | Jump to that item |
| Mouse wheel | Scroll the list, recipe pages or the description (depending on cursor position) |
| `Reload` button | Rebuild the recipe index |

## Where the recipes come from

- **Singleplayer / LAN:** all recipes from the integrated server, including modded ones.
- **Multiplayer:** the server does not send recipes to clients, so the mod reads the recipe files of your **local** copy of the modpack (vanilla + mods) and merges them with what the server sends to the recipe book.
  Recipes changed only on the server (KubeJS scripts, server datapacks) will **not** be visible.

The first time you open the browser on a server it may take a few seconds to read all recipe files.

## Installation

1. Install NeoForge 26.1.2 (build 116 or newer).
2. Put `recipebrowser-<version>.jar` into your `mods` folder (client only).
3. Launch the game, open your inventory and click **Recipes** on the left.

## Building from source

Requirements: JDK 25.

```bash
./gradlew build        # jar ends up in build/libs/
./gradlew runClient    # start a test client
```

## Known limitations

- Multiplayer data comes from local files, see above.
- Descriptions come from item tooltips and English Patchouli entries only.
- The interface is English only.

## License

Released under the [MIT License](LICENSE). Copyright (c) 2026 eryyqu.
