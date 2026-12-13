package dev.bettermc.recipebrowser;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.tags.TagKey;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;
import net.minecraft.world.level.Level;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Builds a searchable index of every recipe the client can get hold of.
 *
 * Source 1 (singleplayer / LAN host): the integrated server's RecipeManager -> ALL recipes, incl. modded.
 * Source 2 (multiplayer): the client recipe book -> only what the server sent (unlocked recipes).
 *
 * Standard recipes are read through Recipe#display() (the same data the vanilla recipe book uses).
 * Recipes without a display (typically modded machine recipes) are encoded to JSON through their codec
 * and read with a generic walker - the same idea your recepitur.html uses for "modded" recipes.
 */
public final class RecipeIndex {
    public record View(String typeLabel, int cols, int rows, List<List<ItemStack>> slots, ItemStack result, String extra) {}

    public record Entry(ItemStack stack, String displayName, String lowerName, String namespace, String path) {}

    private static RecipeIndex cached;

    public static RecipeIndex get(Minecraft mc) {
        if (cached == null) {
            cached = new RecipeIndex(mc);
        }
        return cached;
    }

    public static void invalidate() {
        cached = null;
    }

    private static final Set<String> RESULT_KEYS = Set.of("result", "results", "output", "outputs");
    private static final Set<String> SKIP_KEYS = Set.of(
            "type", "category", "group", "experience", "cookingtime", "cooking_time", "processing_time",
            "energy", "time", "chance", "conditions", "neoforge:conditions", "show_notification");

    private final Map<Item, List<View>> byResult = new HashMap<>();
    private final Map<Item, List<View>> byIngredient = new HashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final String sourceInfo;
    private final Set<String> seen = new HashSet<>();
    private int recipeCount;

    private RecipeIndex(Minecraft mc) {
        Level level = mc.level;
        ContextMap ctx = SlotDisplayContext.fromLevel(level);
        var server = mc.getSingleplayerServer();

        if (server != null) {
            sourceInfo = "Source: integrated server - all recipes";
            for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
                try {
                    addRecipe(holder.value(), ctx, level);
                } catch (Exception ignored) {
                    // one broken modded recipe must not break the whole index
                }
            }
        } else {
            sourceInfo = "Source: local mod files + recipe book (multiplayer) - may differ from the server";
            loadLocalFiles(mc, ctx, level);
            if (mc.player != null) {
                for (RecipeCollection collection : mc.player.getRecipeBook().getCollections()) {
                    for (RecipeDisplayEntry entry : collection.getRecipes()) {
                        try {
                            addDisplay(entry.display(), ctx);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }

        Set<Item> all = new HashSet<>(byResult.keySet());
        all.addAll(byIngredient.keySet());
        for (Item item : all) {
            if (item == Items.AIR) {
                continue;
            }
            ItemStack stack = new ItemStack(item);
            Identifier id = BuiltInRegistries.ITEM.getKey(item);
            String name = stack.getHoverName().getString();
            entries.add(new Entry(stack, name, name.toLowerCase(Locale.ROOT), id.getNamespace(), id.getPath()));
        }
        entries.sort(Comparator.comparing(Entry::lowerName));
    }

    public Map<Item, List<View>> byResult() { return byResult; }
    public Map<Item, List<View>> byIngredient() { return byIngredient; }
    public List<Entry> entries() { return entries; }
    public String sourceInfo() { return sourceInfo + " (" + recipeCount + " recipe views)"; }

    // ------------------------------------------------------------------------------------------------

    /**
     * Multiplayer: the server does not send recipes, so read them from the local files of the same modpack.
     * Goes through every selected pack of the client (vanilla + all mods + resource packs), lists the recipe folders of all namespaces
     * (later/higher-priority packs override earlier ones) and decodes them with the normal recipe codec.
     * Recipes changed only on the server (KubeJS, server datapacks) are NOT visible this way.
     */
    private void loadLocalFiles(Minecraft mc, ContextMap ctx, Level level) {
        Map<Identifier, JsonElement> found = new LinkedHashMap<>();
        for (Pack pack : mc.getResourcePackRepository().getSelectedPacks()) {
            try (PackResources resources = pack.open()) {
                for (String namespace : resources.getNamespaces(PackType.SERVER_DATA)) {
                    resources.listResources(PackType.SERVER_DATA, namespace, "recipe", (id, supplier) -> {
                        if (!id.getPath().endsWith(".json")) {
                            return;
                        }
                        try (Reader reader = new InputStreamReader(supplier.get(), StandardCharsets.UTF_8)) {
                            found.put(id, JsonParser.parseReader(reader));
                        } catch (Exception ignored) {
                            // unreadable file - skip
                        }
                    });
                }
            } catch (Exception ignored) {
                // pack without data folder - skip
            }
        }

        var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (JsonElement json : found.values()) {
            try {
                Recipe<?> recipe = Recipe.CODEC.parse(ops, json).result().orElse(null);
                if (recipe != null) {
                    addRecipe(recipe, ctx, level);
                }
            } catch (Exception ignored) {
                // recipe of a mod/condition we cannot decode - skip
            }
        }
    }

    private void addRecipe(Recipe<?> recipe, ContextMap ctx, Level level) {
        List<RecipeDisplay> displays = recipe.display();
        if (!displays.isEmpty()) {
            for (RecipeDisplay d : displays) {
                addDisplay(d, ctx);
            }
            return;
        }
        addJsonFallback(recipe, level);
    }

    private void addDisplay(RecipeDisplay d, ContextMap ctx) {
        ItemStack result = d.result().resolveForFirstStack(ctx);
        if (result.isEmpty()) {
            return;
        }
        ItemStack station = d.craftingStation().resolveForFirstStack(ctx);
        String label = station.isEmpty() ? "Recipe" : station.getHoverName().getString();

        List<SlotDisplay> in;
        int cols = 3;
        int rows = 3;
        String extra = "";

        if (d instanceof ShapedCraftingRecipeDisplay shaped) {
            in = shaped.ingredients();
            cols = shaped.width();
            rows = shaped.height();
        } else if (d instanceof ShapelessCraftingRecipeDisplay shapeless) {
            in = shapeless.ingredients();
            rows = Math.max(3, (in.size() + 2) / 3);
        } else if (d instanceof FurnaceRecipeDisplay furnace) {
            in = List.of(furnace.ingredient(), furnace.fuel());
            cols = 1;
            rows = 2;
            extra = String.format(Locale.ROOT, "%.1fs, %.1f xp", furnace.duration() / 20.0, furnace.experience());
        } else if (d instanceof StonecutterRecipeDisplay cutter) {
            in = List.of(cutter.input());
            cols = 1;
            rows = 1;
        } else if (d instanceof SmithingRecipeDisplay smithing) {
            in = List.of(smithing.template(), smithing.base(), smithing.addition());
            cols = 3;
            rows = 1;
        } else {
            in = List.of();
            cols = 1;
            rows = 1;
            extra = "layout not supported";
        }

        List<List<ItemStack>> slots = new ArrayList<>();
        for (SlotDisplay slot : in) {
            slots.add(limit(slot.resolveForStacks(ctx)));
        }
        register(new View(label, cols, rows, slots, result, extra), station);
    }

    private void register(View view, ItemStack station) {
        StringBuilder key = new StringBuilder(view.typeLabel()).append('|')
                .append(BuiltInRegistries.ITEM.getKey(view.result().getItem())).append('x').append(view.result().getCount());
        for (List<ItemStack> slot : view.slots()) {
            key.append('|');
            for (ItemStack st : slot) {
                key.append(BuiltInRegistries.ITEM.getKey(st.getItem())).append(',');
            }
        }
        if (!seen.add(key.toString())) {
            return; // duplicate of a recipe we already have
        }
        byResult.computeIfAbsent(view.result().getItem(), k -> new ArrayList<>()).add(view);
        Set<Item> used = new LinkedHashSet<>();
        for (List<ItemStack> slot : view.slots()) {
            for (ItemStack s : slot) {
                used.add(s.getItem());
            }
        }
        if (station != null && !station.isEmpty()) {
            used.add(station.getItem());
        }
        for (Item item : used) {
            byIngredient.computeIfAbsent(item, k -> new ArrayList<>()).add(view);
        }
        recipeCount++;
    }

    private static List<ItemStack> limit(List<ItemStack> in) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack s : in) {
            if (!s.isEmpty()) {
                out.add(s.copy());
                if (out.size() >= 16) {
                    break;
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------
    // Generic fallback for recipes that have no display() (modded machines etc.)
    // ------------------------------------------------------------------------------------------------

    private void addJsonFallback(Recipe<?> recipe, Level level) {
        JsonElement json;
        try {
            var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
            json = Recipe.CODEC.encodeStart(ops, recipe).result().orElse(null);
        } catch (Exception e) {
            return;
        }
        if (json == null || !json.isJsonObject()) {
            return;
        }
        JsonObject obj = json.getAsJsonObject();

        List<ItemStack> results = new ArrayList<>();
        for (String key : RESULT_KEYS) {
            if (obj.has(key)) {
                collectResults(obj.get(key), results);
            }
        }
        if (results.isEmpty()) {
            return;
        }

        List<List<ItemStack>> slots = new ArrayList<>();
        for (Map.Entry<String, JsonElement> en : obj.entrySet()) {
            if (!RESULT_KEYS.contains(en.getKey()) && !SKIP_KEYS.contains(en.getKey())) {
                collectIngredients(en.getValue(), slots);
            }
        }

        String type = obj.has("type") && obj.get("type").isJsonPrimitive() ? obj.get("type").getAsString() : "modded recipe";
        int cols = Math.min(3, Math.max(1, slots.size()));
        int rows = Math.max(1, (slots.size() + 2) / 3);
        for (ItemStack result : results) {
            register(new View(type, cols, rows, slots, result, ""), ItemStack.EMPTY);
        }
    }

    private static void collectResults(JsonElement e, List<ItemStack> out) {
        if (e.isJsonPrimitive()) {
            item(e.getAsString()).ifPresent(i -> out.add(new ItemStack(i)));
        } else if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                collectResults(x, out);
            }
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            String id = null;
            if (o.has("id") && o.get("id").isJsonPrimitive()) {
                id = o.get("id").getAsString();
            } else if (o.has("item") && o.get("item").isJsonPrimitive()) {
                id = o.get("item").getAsString();
            }
            if (id != null) {
                final int count = o.has("count") && o.get("count").isJsonPrimitive() ? Math.max(1, o.get("count").getAsInt()) : 1;
                item(id).ifPresent(i -> out.add(new ItemStack(i, count)));
            } else {
                for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                    collectResults(en.getValue(), out);
                }
            }
        }
    }

    private static void collectIngredients(JsonElement e, List<List<ItemStack>> slots) {
        if (e.isJsonPrimitive()) {
            List<ItemStack> alts = resolve(e.getAsString());
            if (!alts.isEmpty()) {
                slots.add(alts);
            }
        } else if (e.isJsonArray()) {
            JsonArray array = e.getAsJsonArray();
            boolean allPrimitive = array.size() > 0;
            for (JsonElement x : array) {
                if (!x.isJsonPrimitive()) {
                    allPrimitive = false;
                    break;
                }
            }
            if (allPrimitive) { // ["a:b", "#c:d"] = one slot with alternatives
                List<ItemStack> alts = new ArrayList<>();
                for (JsonElement x : array) {
                    alts.addAll(resolve(x.getAsString()));
                }
                if (!alts.isEmpty()) {
                    slots.add(limit(alts));
                }
            } else {
                for (JsonElement x : array) {
                    collectIngredients(x, slots);
                }
            }
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            for (String key : new String[] {"item", "id", "tag"}) {
                if (o.has(key) && o.get(key).isJsonPrimitive()) {
                    String v = o.get(key).getAsString();
                    List<ItemStack> alts = resolve(key.equals("tag") ? "#" + v : v);
                    if (!alts.isEmpty()) {
                        slots.add(alts);
                        return;
                    }
                }
            }
            for (Map.Entry<String, JsonElement> en : o.entrySet()) {
                if (!SKIP_KEYS.contains(en.getKey())) {
                    collectIngredients(en.getValue(), slots);
                }
            }
        }
    }

    private static Optional<Item> item(String s) {
        Identifier id = Identifier.tryParse(s);
        if (id == null) {
            return Optional.empty();
        }
        return BuiltInRegistries.ITEM.getOptional(id).filter(i -> i != Items.AIR);
    }

    private static List<ItemStack> resolve(String s) {
        List<ItemStack> out = new ArrayList<>();
        if (s.startsWith("#")) {
            Identifier id = Identifier.tryParse(s.substring(1));
            if (id == null) {
                return out;
            }
            TagKey<Item> tag = TagKey.create(Registries.ITEM, id);
            BuiltInRegistries.ITEM.get(tag).ifPresent(named -> {
                for (Holder<Item> holder : named) {
                    if (out.size() >= 16) {
                        break;
                    }
                    out.add(new ItemStack(holder.value()));
                }
            });
        } else {
            item(s).ifPresent(i -> out.add(new ItemStack(i)));
        }
        return out;
    }
}
