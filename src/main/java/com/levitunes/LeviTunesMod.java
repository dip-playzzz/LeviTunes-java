package com.levitunes;

import com.levitunes.audio.AudioEngine;
import com.levitunes.config.ConfigManager;
import com.levitunes.core.LeviTunesController;
import com.levitunes.library.MusicLibrary;
import com.levitunes.library.PlaylistStore;
import com.levitunes.media.CoverService;
import com.levitunes.ui.MusicPanelScreen;
import com.levitunes.ui.OverlayRenderer;
import com.levitunes.ui.WorldLyricsRenderer;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.resources.Identifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import com.mojang.blaze3d.platform.InputConstants;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Client entrypoint: builds the LeviTunes controller stack on the game
 * directory, registers the open key (K), the HUD overlay,
 * on-screen and in-world lyrics rendering and clean shutdown.
 */
public final class LeviTunesMod implements ClientModInitializer {
    public static final String MOD_ID = "levitunes";
    public static final String VERSION = "1.14.3";
    public static final Logger LOGGER = LoggerFactory.getLogger("LeviTunes");

    private static LeviTunesController controller;
    private static OverlayRenderer overlay;
    private static KeyMapping openKey;

    public static LeviTunesController controller() { return controller; }
    public static OverlayRenderer overlay() { return overlay; }

    @Override
    public void onInitializeClient() {
        Minecraft mc = Minecraft.getInstance();
        Path gameDir = mc.gameDirectory.toPath();
        ConfigManager config = new ConfigManager(gameDir);
        config.initialize();
        PlaylistStore store = new PlaylistStore();
        store.load(config.modRoot());
        MusicLibrary library = new MusicLibrary();
        AudioEngine engine = new AudioEngine();
        CoverService covers = new CoverService(config);
        controller = new LeviTunesController(config, library, store, engine, covers);
        com.levitunes.ui.CustomFont.select(config.fontsDir(), config.config().fontName);
        overlay = new OverlayRenderer(controller);
        controller.start();

        KeyMapping.Category category = KeyMapping.Category.register(
                Identifier.fromNamespaceAndPath("levitunes", "main"));
        openKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.levitunes.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, category));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (controller == null) return;
            while (openKey.consumeClick()) {
                if (client.screen == null && overlay != null) {
                    MusicPanelScreen.open(client, controller, overlay);
                }
            }
            controller.tick();
            com.levitunes.ui.CustomFont.tick();
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (controller != null) {
                try { controller.config().flushAutoSave(); } catch (Throwable ignored) { }
                try { controller.shutdown(); } catch (Throwable ignored) { }
                WorldLyricsRenderer.reset();
            }
        });

        HudElementRegistry.attachElementAfter(VanillaHudElements.SUBTITLES,
                Identifier.fromNamespaceAndPath("levitunes", "lyrics"), (ctx, tickCounter) -> {
                    if (overlay != null) overlay.onHudRender(ctx);
                });
        WorldRenderEvents.BEFORE_TRANSLUCENT.register(WorldLyricsRenderer::render);

        LOGGER.info("LeviTunes {} initialized; config at {}", VERSION, config.configPath());
    }
}
