package dev.bettermc.recipebrowser;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * Left: searchable item grid (type "@modid" to filter by mod).
 * Right: recipes (or "uses") of the selected item + description (tooltip text and Patchouli guide entries).
 * Left click = recipes, right click = uses. Clicking any ingredient/result in a recipe jumps to that item.
 */
public final class RecipeBrowserScreen extends Screen {
    private record Hit(int x, int y, ItemStack stack) {}

    private static final int SLOT = 18;

    private final Screen parent;
    private final List<Hit> hits = new ArrayList<>();
    private final Deque<ItemStack> history = new ArrayDeque<>();
    private final List<Integer> pageStarts = new ArrayList<>();

    private RecipeIndex index;
    private GuideIndex guides;

    private EditBox search;
    private List<RecipeIndex.Entry> filtered = List.of();
    private int gridX, gridY, gridCols, gridRows, gridScroll;
    private int rightX, rightW;

    private ItemStack selected = ItemStack.EMPTY;
    private boolean showUses;
    private List<RecipeIndex.View> views = List.of();
    private int page;
    private int recipeAreaTop, recipeAreaH;
    private List<FormattedCharSequence> descLines = List.of();
    private int descScroll;

    private Button btnRecipes, btnUses, btnPrev, btnNext, btnBack;
    private ItemStack hoverStack = ItemStack.EMPTY;

    public RecipeBrowserScreen(Screen parent) {
        super(Component.literal("Recipe Browser"));
        this.parent = parent;
        Minecraft mc = Minecraft.getInstance();
        this.index = RecipeIndex.get(mc);
        this.guides = GuideIndex.get(mc);
    }

    // ------------------------------------------------------------------ layout

    @Override
    protected void init() {
        int margin = 8;
        gridCols = Math.max(5, Math.min(10, (this.width / 2 - 24) / SLOT));
        gridX = margin;
        gridY = 40;
        gridRows = Math.max(3, (this.height - gridY - margin) / SLOT);
        int leftW = gridCols * SLOT;
        rightX = gridX + leftW + 14;
        rightW = Math.max(120, this.width - rightX - margin);
        recipeAreaTop = 62;
        recipeAreaH = (int) ((this.height - recipeAreaTop - margin) * 0.58);

        String keep = search == null ? "" : search.getValue();
        search = new EditBox(this.font, gridX, 14, leftW, 18, Component.literal("Search"));
        search.setHint(Component.literal("Search... (@modid = filter by mod)"));
        search.setResponder(s -> refilter());
        search.setValue(keep);
        addRenderableWidget(search);
        setInitialFocus(search);

        int bx = rightX;
        btnRecipes = addRenderableWidget(Button.builder(Component.literal("Recipes"), b -> {
            showUses = false;
            reselect();
        }).bounds(bx, 12, 54, 20).build());
        btnUses = addRenderableWidget(Button.builder(Component.literal("Uses"), b -> {
            showUses = true;
            reselect();
        }).bounds(bx + 56, 12, 44, 20).build());
        btnPrev = addRenderableWidget(Button.builder(Component.literal("<"), b -> {
            page = Math.max(0, page - 1);
            updateButtons();
        }).bounds(bx + 106, 12, 20, 20).build());
        btnNext = addRenderableWidget(Button.builder(Component.literal(">"), b -> {
            page = Math.min(pageStarts.size() - 1, page + 1);
            updateButtons();
        }).bounds(bx + 128, 12, 20, 20).build());
        btnBack = addRenderableWidget(Button.builder(Component.literal("Back"), b -> goBack())
                .bounds(bx + 154, 12, 40, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Reload"), b -> reload())
                .bounds(bx + 196, 12, 48, 20).build());

        refilter();
        relayoutRight();
    }

    private void refilter() {
        String q = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        String mod = null;
        if (q.startsWith("@")) {
            int sp = q.indexOf(' ');
            mod = sp < 0 ? q.substring(1) : q.substring(1, sp);
            q = sp < 0 ? "" : q.substring(sp + 1).trim();
        }
        List<RecipeIndex.Entry> out = new ArrayList<>();
        for (RecipeIndex.Entry e : index.entries()) {
            if (mod != null && !e.namespace().contains(mod)) {
                continue;
            }
            if (!q.isEmpty() && !e.lowerName().contains(q) && !e.path().contains(q)) {
                continue;
            }
            out.add(e);
        }
        filtered = out;
        gridScroll = 0;
    }

    private void reload() {
        RecipeBrowser.invalidateCaches();
        Minecraft mc = Minecraft.getInstance();
        index = RecipeIndex.get(mc);
        guides = GuideIndex.get(mc);
        refilter();
        relayoutRight();
    }

    // ------------------------------------------------------------------ selection

    private void select(ItemStack stack, boolean uses, boolean pushHistory) {
        if (pushHistory && !selected.isEmpty() && selected.getItem() != stack.getItem()) {
            history.push(selected);
        }
        selected = stack.copyWithCount(1);
        showUses = uses;
        reselect();
    }

    private void reselect() {
        page = 0;
        descScroll = 0;
        relayoutRight();
    }

    private void goBack() {
        if (!history.isEmpty()) {
            selected = history.pop();
            reselect();
        }
    }

    private void relayoutRight() {
        if (selected.isEmpty()) {
            views = List.of();
        } else {
            var map = showUses ? index.byIngredient() : index.byResult();
            views = map.getOrDefault(selected.getItem(), List.of());
        }
        paginate();
        buildDescription();
        updateButtons();
    }

    private static int cardHeight(RecipeIndex.View v) {
        return Math.max(3, v.rows()) * SLOT + 18;
    }

    private void paginate() {
        pageStarts.clear();
        pageStarts.add(0);
        int y = 0;
        for (int i = 0; i < views.size(); i++) {
            int h = cardHeight(views.get(i));
            if (y + h > recipeAreaH && y > 0) {
                pageStarts.add(i);
                y = 0;
            }
            y += h;
        }
        page = Math.min(page, pageStarts.size() - 1);
    }

    private void buildDescription() {
        List<FormattedCharSequence> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (!selected.isEmpty() && mc.level != null) {
            int w = rightW - 8;
            List<Component> tip = selected.getTooltipLines(Item.TooltipContext.of(mc.level), mc.player, TooltipFlag.NORMAL);
            for (int i = 1; i < tip.size(); i++) { // line 0 is the item name
                out.addAll(this.font.split(tip.get(i), w));
            }
            for (GuideIndex.Entry e : guides.forItem(selected.getItem())) {
                if (!out.isEmpty()) {
                    out.add(FormattedCharSequence.EMPTY);
                }
                out.addAll(this.font.split(
                        Component.literal("[" + e.modId() + "] " + e.title()).withStyle(ChatFormatting.GOLD), w));
                out.addAll(this.font.split(Component.literal(e.text()), w));
            }
        }
        descLines = out;
    }

    private void updateButtons() {
        if (btnRecipes == null) {
            return;
        }
        btnRecipes.active = showUses;
        btnUses.active = !showUses;
        btnPrev.active = page > 0;
        btnNext.active = page < pageStarts.size() - 1;
        btnBack.active = !history.isEmpty();
    }

    // ------------------------------------------------------------------ rendering

    /** Background is drawn in extractRenderState so that no vanilla blur/dirt is painted over it. */
    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, this.width, this.height, 0xF0101218);
        g.fill(gridX - 3, gridY - 3, gridX + gridCols * SLOT + 3, gridY + gridRows * SLOT + 3, 0xFF1C1F29);
        g.fill(rightX - 5, 36, this.width - 4, this.height - 4, 0xFF171A22);

        super.extractRenderState(g, mouseX, mouseY, partialTick); // search box + buttons

        hits.clear();
        hoverStack = ItemStack.EMPTY;

        g.text(this.font, filtered.size() + " items", gridX, 3, 0xFF9AA3B5, false);

        drawGrid(g, mouseX, mouseY);
        drawRight(g, mouseX, mouseY);

        if (!hoverStack.isEmpty()) {
            g.setTooltipForNextFrame(this.font, hoverStack, mouseX, mouseY);
        }
    }

    private void drawGrid(GuiGraphicsExtractor g, int mx, int my) {
        int total = filtered.size();
        int maxScroll = Math.max(0, (total + gridCols - 1) / gridCols - gridRows);
        gridScroll = Math.max(0, Math.min(gridScroll, maxScroll));
        for (int r = 0; r < gridRows; r++) {
            for (int c = 0; c < gridCols; c++) {
                int idx = (gridScroll + r) * gridCols + c;
                if (idx >= total) {
                    return;
                }
                ItemStack s = filtered.get(idx).stack();
                int x = gridX + c * SLOT;
                int y = gridY + r * SLOT;
                if (inside(mx, my, x, y, SLOT, SLOT)) {
                    g.fill(x, y, x + SLOT, y + SLOT, 0x80FFFFFF);
                    hoverStack = s;
                }
                if (!selected.isEmpty() && s.getItem() == selected.getItem()) {
                    g.outline(x, y, SLOT, SLOT, 0xFF55FF55);
                }
                g.item(s, x + 1, y + 1);
            }
        }
    }

    private void drawRight(GuiGraphicsExtractor g, int mx, int my) {
        if (selected.isEmpty()) {
            g.text(this.font, "Left click an item: its recipes.  Right click: where it is used.", rightX, 44, 0xFFFFFFFF, false);
            g.text(this.font, index.sourceInfo(), rightX, 58, 0xFF9AA3B5, false);
            return;
        }

        Identifier id = BuiltInRegistries.ITEM.getKey(selected.getItem());
        g.item(selected, rightX, 40);
        g.text(this.font, selected.getHoverName(), rightX + 22, 40, 0xFFFFFFFF, true);
        g.text(this.font, id.toString() + "  |  " + (showUses ? "Uses" : "Recipes") + ": " + views.size()
                + (pageStarts.size() > 1 ? "  (page " + (page + 1) + "/" + pageStarts.size() + ")" : ""),
                rightX + 22, 51, 0xFF9AA3B5, false);

        if (views.isEmpty()) {
            g.text(this.font, "No " + (showUses ? "uses" : "recipes") + " found for this item.", rightX, recipeAreaTop + 4, 0xFFFF8080, false);
        } else {
            int start = pageStarts.get(page);
            int end = page + 1 < pageStarts.size() ? pageStarts.get(page + 1) : views.size();
            int cy = recipeAreaTop;
            for (int i = start; i < end; i++) {
                cy += drawCard(g, views.get(i), rightX, cy, mx, my);
            }
        }

        // description
        int descTop = recipeAreaTop + recipeAreaH + 6;
        int descBottom = this.height - 10;
        g.fill(rightX - 1, descTop - 3, rightX + rightW, descTop - 2, 0xFF394154);
        g.text(this.font, "Description", rightX, descTop, 0xFFFFD27F, false);
        int visible = Math.max(1, (descBottom - descTop - 12) / 10);
        int maxScroll = Math.max(0, descLines.size() - visible);
        descScroll = Math.max(0, Math.min(descScroll, maxScroll));
        if (descLines.isEmpty()) {
            g.text(this.font, "(no description available for this item)", rightX, descTop + 12, 0xFF777F90, false);
        }
        for (int i = 0; i < visible && descScroll + i < descLines.size(); i++) {
            g.text(this.font, descLines.get(descScroll + i), rightX, descTop + 12 + i * 10, 0xFFDDDDDD, false);
        }
    }

    private int drawCard(GuiGraphicsExtractor g, RecipeIndex.View v, int x, int y, int mx, int my) {
        int cols = Math.max(1, v.cols());
        int rows = Math.max(1, v.rows());
        int h = cardHeight(v);

        g.fill(x - 2, y - 2, x + rightW, y + h - 4, 0xFF1E222D);
        String header = v.typeLabel() + (v.extra().isEmpty() ? "" : "  -  " + v.extra());
        g.text(this.font, header, x + 2, y + 1, 0xFFAAB4C8, false);

        int gy = y + 13;
        for (int i = 0; i < v.slots().size(); i++) {
            int c = i % cols;
            int r = i / cols;
            if (r >= rows) {
                break;
            }
            int sx = x + 2 + c * SLOT;
            int sy = gy + r * SLOT;
            g.fill(sx, sy, sx + SLOT, sy + SLOT, 0xFF2A2D3A);
            List<ItemStack> alts = v.slots().get(i);
            if (!alts.isEmpty()) {
                drawStack(g, pick(alts), sx + 1, sy + 1, mx, my, false);
            }
        }

        int ax = x + 2 + cols * SLOT + 8;
        int midY = gy + rows * SLOT / 2;
        g.text(this.font, "->", ax, midY - 4, 0xFFFFFFFF, false);
        int rx = ax + 22;
        int ry = midY - SLOT / 2;
        g.fill(rx, ry, rx + SLOT, ry + SLOT, 0xFF2A2D3A);
        drawStack(g, v.result(), rx + 1, ry + 1, mx, my, true);
        return h;
    }

    private void drawStack(GuiGraphicsExtractor g, ItemStack stack, int x, int y, int mx, int my, boolean decorations) {
        if (inside(mx, my, x - 1, y - 1, SLOT, SLOT)) {
            g.fill(x - 1, y - 1, x + SLOT - 1, y + SLOT - 1, 0x80FFFFFF);
            hoverStack = stack;
        }
        g.item(stack, x, y);
        if (decorations) {
            g.itemDecorations(this.font, stack, x, y);
        }
        hits.add(new Hit(x - 1, y - 1, stack));
    }

    private static ItemStack pick(List<ItemStack> alts) {
        return alts.get((int) ((System.currentTimeMillis() / 1000L) % alts.size()));
    }

    private static boolean inside(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        int mx = (int) event.x();
        int my = (int) event.y();
        boolean right = event.button() == 1;

        for (Hit h : hits) {
            if (inside(mx, my, h.x(), h.y(), SLOT, SLOT)) {
                select(h.stack(), right, true);
                return true;
            }
        }
        if (inside(mx, my, gridX, gridY, gridCols * SLOT, gridRows * SLOT)) {
            int idx = (gridScroll + (my - gridY) / SLOT) * gridCols + (mx - gridX) / SLOT;
            if (idx >= 0 && idx < filtered.size()) {
                select(filtered.get(idx).stack(), right, true);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int dir = (int) Math.signum(scrollY);
        if (mouseX < rightX - 6) {
            gridScroll -= dir;
        } else if (mouseY > recipeAreaTop + recipeAreaH) {
            descScroll -= dir * 3;
        } else if (dir != 0 && !pageStarts.isEmpty()) {
            page = Math.max(0, Math.min(pageStarts.size() - 1, page - dir));
            updateButtons();
        }
        return true;
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }
}
