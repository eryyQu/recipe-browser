package dev.bettermc.recipebrowser;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

/** Client-only mod: in-game recipe browser with a button on the left side of container screens. */
@Mod(value = RecipeBrowser.MOD_ID, dist = Dist.CLIENT)
public final class RecipeBrowser {
    public static final String MOD_ID = "recipebrowser";

    // --- If the keybind API differs in your 26.1.2 build, this block is the only thing to adjust/remove. ---
    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
    private static final KeyMapping OPEN_KEY =
            new KeyMapping("key.recipebrowser.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, CATEGORY);
    // -----------------------------------------------------------------------------------------------------

    public RecipeBrowser(IEventBus modBus) {
        modBus.addListener(RecipeBrowser::registerKeys);
        NeoForge.EVENT_BUS.addListener(RecipeBrowser::onClientTick);
        NeoForge.EVENT_BUS.addListener(RecipeBrowser::onScreenInit);
        NeoForge.EVENT_BUS.addListener(RecipeBrowser::onLogin);
        NeoForge.EVENT_BUS.addListener(RecipeBrowser::onLogout);
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(OPEN_KEY);
    }

    private static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        while (OPEN_KEY.consumeClick()) {
            if (mc.screen == null) {
                open(null);
            }
        }
    }

    /** Adds the "Recipes" button on the LEFT edge of every container screen (inventory, chests, machines...). */
    private static void onScreenInit(ScreenEvent.Init.Post event) {
        Screen screen = event.getScreen();
        if (!(screen instanceof AbstractContainerScreen<?>)) {
            return;
        }
        Button button = Button.builder(Component.literal("Recipes"), b -> open(screen))
                .bounds(4, screen.height / 2 - 10, 54, 20)
                .build();
        event.addListener(button);
    }

    private static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        invalidateCaches();
    }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        invalidateCaches();
    }

    static void invalidateCaches() {
        RecipeIndex.invalidate();
        GuideIndex.invalidate();
    }

    static void open(Screen parent) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        mc.setScreen(new RecipeBrowserScreen(parent));
    }
}
