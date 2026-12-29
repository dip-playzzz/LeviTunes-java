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
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Client entrypoint: builds the LeviTunes controller stack on the game
 * directory, registers the open key (K), the floating button / HUD overlay,
 * on-screen and in-world lyrics rendering and clean shutdown.
 */
public final class LeviTunesMod implements ClientModInitializer {
    public static final String MOD_ID = "levitunes";
    public static final String VERSION = "1.13.0";
    public static final Logger LOGGER = LoggerFactory.getLogger("LeviTunes");

    private static LeviTunesController controller;
    private static OverlayRenderer overlay;
    private static KeyBinding openKey;

    public static LeviTunesController controller() { return controller; }
    public static OverlayRenderer overlay() { return overlay; }

    @Override
    public void onInitializeClient() {
        MinecraftClient mc = MinecraftClient.getInstance();
        Path gameDir = mc.runDirectory.toPath();
        ConfigManager config = new ConfigManager(gameDir);
        config.initialize();
        PlaylistStore store = new PlaylistStore();
        store.load(config.modRoot());
        MusicLibrary library = new MusicLibrary();
        AudioEngine engine = new AudioEngine();
        CoverService covers = new CoverService(config);
        controller = new LeviTunesController(config, library, store, engine, covers);
        overlay = new OverlayRenderer(controller);
        controller.start();

        openKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.levitunes.open", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "category.levitunes"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (controller == null) return;
            while (openKey.wasPressed()) {
                if (client.currentScreen == null && overlay != null) {
                    MusicPanelScreen.open(client, controller, overlay);
                }
            }
            if (client.currentScreen != null
                    && !(client.currentScreen instanceof MusicPanelScreen)
                    && overlay != null) overlay.cancelFabPress();
            controller.tick();
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            if (controller != null) {
                try { controller.config().flushAutoSave(); } catch (Throwable ignored) { }
                try { controller.shutdown(); } catch (Throwable ignored) { }
                WorldLyricsRenderer.reset();
            }
        });

        HudRenderCallback.EVENT.register((ctx, tickCounter) -> {
            if (overlay != null) overlay.onHudRender(ctx);
        });
        WorldRenderEvents.LAST.register(WorldLyricsRenderer::render);

        LOGGER.info("LeviTunes {} initialized; config at {}", VERSION, config.configPath());
    }
}
