package dev.bettermc.recipebrowser;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Description source #2: Patchouli guide books shipped by mods (Patchouli keeps entries in the CLIENT resources,
 * so they are readable without any server). Entries are indexed by the items they mention (icon / item pages).
 * Description source #1 (the item's own tooltip text) is added in the screen.
 */
public final class GuideIndex {
    public record Entry(String modId, String title, String text) {}

    private static GuideIndex cached;

    public static GuideIndex get(Minecraft mc) {
        if (cached == null) {
            cached = new GuideIndex(mc.getResourceManager());
        }
        return cached;
    }

    public static void invalidate() {
        cached = null;
    }

    private final Map<Item, List<Entry>> byItem = new HashMap<>();

    public List<Entry> forItem(Item item) {
        return byItem.getOrDefault(item, List.of());
    }

    private GuideIndex(ResourceManager manager) {
        Map<Identifier, Resource> found = manager.listResources("patchouli_books",
                id -> id.getPath().endsWith(".json") && id.getPath().contains("/en_us/entries/"));
        for (Map.Entry<Identifier, Resource> en : found.entrySet()) {
            try (Reader reader = en.getValue().openAsReader()) {
                JsonElement el = JsonParser.parseReader(reader);
                if (el.isJsonObject()) {
                    parse(en.getKey().getNamespace(), el.getAsJsonObject());
                }
            } catch (Exception ignored) {
                // skip unreadable entries
            }
        }
    }

    private void parse(String modId, JsonObject o) {
        if (!o.has("name") || !o.get("name").isJsonPrimitive() || !o.has("pages") || !o.get("pages").isJsonArray()) {
            return;
        }
        String title = clean(translate(o.get("name").getAsString()));
        if (title.isEmpty()) {
            return;
        }

        Set<Item> related = new LinkedHashSet<>();
        if (o.has("icon") && o.get("icon").isJsonPrimitive()) {
            addItems(related, o.get("icon").getAsString());
        }

        StringBuilder text = new StringBuilder();
        JsonArray pages = o.getAsJsonArray("pages");
        for (JsonElement p : pages) {
            if (p.isJsonPrimitive()) {
                appendText(text, p.getAsString());
            } else if (p.isJsonObject()) {
                JsonObject page = p.getAsJsonObject();
                if (page.has("text") && page.get("text").isJsonPrimitive()) {
                    appendText(text, page.get("text").getAsString());
                }
                for (String key : new String[] {"item", "recipe", "recipe2", "result"}) {
                    if (page.has(key) && page.get(key).isJsonPrimitive()) {
                        addItems(related, page.get(key).getAsString());
                    }
                }
            }
        }

        String body = text.toString().trim();
        if (body.isEmpty() || related.isEmpty()) {
            return;
        }
        if (body.length() > 1500) {
            body = body.substring(0, 1500) + "...";
        }
        Entry entry = new Entry(modId, title, body);
        for (Item item : related) {
            byItem.computeIfAbsent(item, k -> new ArrayList<>()).add(entry);
        }
    }

    private static void appendText(StringBuilder sb, String raw) {
        String t = clean(translate(raw));
        if (!t.isEmpty()) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(t);
        }
    }

    private static void addItems(Set<Item> out, String raw) {
        for (String part : raw.split(",")) {
            String s = part.trim();
            int nbt = s.indexOf('{');
            if (nbt >= 0) {
                s = s.substring(0, nbt);
            }
            int bracket = s.indexOf('[');
            if (bracket >= 0) {
                s = s.substring(0, bracket);
            }
            Identifier id = Identifier.tryParse(s);
            if (id != null) {
                BuiltInRegistries.ITEM.getOptional(id).filter(i -> i != Items.AIR).ifPresent(out::add);
            }
        }
    }

    private static String translate(String s) {
        return I18n.exists(s) ? I18n.get(s) : s;
    }

    /** Patchouli markup: $(br)/$(br2) = line breaks, every other $(...) is formatting. */
    private static String clean(String s) {
        return s.replaceAll("\\$\\(br2?\\)", "\n")
                .replaceAll("\\$\\([^)]*\\)", "")
                .trim();
    }
}
