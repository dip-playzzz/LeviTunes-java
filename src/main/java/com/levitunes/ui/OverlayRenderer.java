package com.levitunes.ui;

import com.levitunes.audio.AudioEngine;
import com.levitunes.config.ConfigManager;
import com.levitunes.core.LeviTunesController;
import com.levitunes.lyrics.LyricsService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;

/**
 * HUD overlay: screen toast and on-screen lyrics (normal, 3D drum and World style).
 */
public final class OverlayRenderer {
    private static OverlayRenderer instance;

    private final LeviTunesController controller;

    // On-screen lyrics state.
    private float lyrX, lyrY;
    private boolean lyrPosValid;
    private boolean lyrDragging;
    private float lyrDragOffX, lyrDragOffY;
    private int drumPrev = -1;
    private int drumCur = -1;
    private long drumStartMs;

    public OverlayRenderer(LeviTunesController controller) {
        this.controller = controller;
        instance = this;
    }

    public static OverlayRenderer get() {
        return instance;
    }

    // ---- theme helpers ------------------------------------------------------

    public static boolean isDark(ConfigManager.Config cfg) {
        // System mode defaults to dark (as the Android port's system flag did on
        // the typical dark theme); Dark and Light are explicit.
        return cfg.uiMode != 2;
    }

    public static int accent(boolean dark) {
        return dark ? 0xFF52E3A4 : 0xFF12A56E;
    }

    // ---- HUD entry point ----------------------------------------------------

    public void onHudRender(GuiGraphics ctx) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) return;
        ConfigManager.Config cfg = controller.config().config();
        boolean panelOpen = mc.screen instanceof MusicPanelScreen
                || mc.screen instanceof SettingsScreen;
        drawLyricsOverlay(ctx, panelOpen, cfg);
        if (!(mc.screen instanceof MusicPanelScreen)) drawToast(ctx, cfg);
    }

    // ---- toast --------------------------------------------------------------

    private void drawToast(GuiGraphics ctx, ConfigManager.Config cfg) {
        if (!controller.toastVisible()) return;
        Minecraft mc = Minecraft.getInstance();
        Font tr = mc.font;
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        float s = Math.max(0.5f, Math.min(1.4f, cfg.uiScalePercent / 100f));
        String text = controller.toastText;
        float size = Math.max(12f, 15f * s);
        float w = Math.min(UiDraw.width(tr, text, size) + 32f * s, sw * 0.8f);
        float h = size + 18f * s;
        float x = (sw - w) * 0.5f;
        float y = sh * 0.12f;
        UiDraw.roundRect(ctx, x, y, w, h, h * 0.5f, 0xE61B1E25);
        UiDraw.drawTextFlow(ctx, tr, text, x + 16f * s, y + 9f * s, size, w - 32f * s,
                0xFF52E3A4, false);
    }

    // ---- on-screen lyrics layout and dragging -------------------------------

    public float[] lyricsLayout(ConfigManager.Config cfg) {
        Minecraft mc = Minecraft.getInstance();
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        float s = Math.max(0.5f, Math.min(1.4f, cfg.uiScalePercent / 100f));
        float w = Math.min(sw * 0.62f, 1000f * s);
        float h = (cfg.lyricsStyle == 1 ? 112f : 52f) * s;
        if (!lyrPosValid) {
            if (cfg.uiLyricsPositionSaved) {
                lyrX = cfg.uiLyricsX;
                lyrY = cfg.uiLyricsY;
            } else {
                lyrX = (sw - w) * 0.5f;
                lyrY = sh * 0.72f - h;
            }
            lyrPosValid = true;
        }
        lyrX = Math.max(0f, Math.min(lyrX, Math.max(0f, sw - w)));
        lyrY = Math.max(0f, Math.min(lyrY, Math.max(0f, sh - h)));
        return new float[] { lyrX, lyrY, w, h, s };
    }

    public boolean lyricsHit(double gx, double gy) {
        ConfigManager.Config cfg = controller.config().config();
        if (!cfg.showLyricsOverlay) return false;
        float[] l = lyricsLayout(cfg);
        return gx >= l[0] && gy >= l[1] && gx <= l[0] + l[2] && gy <= l[1] + l[3];
    }

    public void beginLyricsDrag(double gx, double gy) {
        ConfigManager.Config cfg = controller.config().config();
        float[] l = lyricsLayout(cfg);
        lyrDragging = true;
        lyrDragOffX = (float) gx - l[0];
        lyrDragOffY = (float) gy - l[1];
    }

    public boolean isLyricsDragging() { return lyrDragging; }

    public void dragLyricsTo(double gx, double gy) {
        if (!lyrDragging) return;
        Minecraft mc = Minecraft.getInstance();
        ConfigManager.Config cfg = controller.config().config();
        float[] l = lyricsLayout(cfg);
        int sw = mc.getWindow().getGuiScaledWidth();
        int sh = mc.getWindow().getGuiScaledHeight();
        lyrX = Math.max(0f, Math.min((float) gx - lyrDragOffX, Math.max(0f, sw - l[2])));
        lyrY = Math.max(0f, Math.min((float) gy - lyrDragOffY, Math.max(0f, sh - l[3])));
    }

    public void endLyricsDrag() {
        if (!lyrDragging) return;
        lyrDragging = false;
        controller.config().saveLyricsPosition(Math.round(lyrX), Math.round(lyrY), true);
    }

    public void resetPositions() {
        lyrPosValid = false;
    }

    // ---- on-screen lyrics drawing ------------------------------------------

    /** NativeMusicUi::drawLyricsOverlay: safe to call only when context is current. */
    public void drawLyricsOverlay(GuiGraphics ctx, boolean editMode, ConfigManager.Config cfg) {
        if (!cfg.showLyricsOverlay) return;
        Minecraft mc = Minecraft.getInstance();
        Font tr = mc.font;
        float[] l = lyricsLayout(cfg);
        float x = l[0], y = l[1], w = l[2], h = l[3], s = l[4];

        AudioEngine.Snapshot snap = controller.engine().snapshot();
        List<LyricsService.Line> lines = controller.lyrics;
        int state = controller.lyricsState;
        int current = -1;
        if (state == LeviTunesController.STATE_DONE && !lines.isEmpty()) {
            current = controller.currentLyricIndex();
        }
        String first = null, second = null, hint = null;
        if (state == LeviTunesController.STATE_DONE && !lines.isEmpty()) {
            if (current >= 0) first = lines.get(current).text;
            if (current + 1 < lines.size()) second = lines.get(current + 1).text;
        } else if (editMode) {
            if (!snap.hasMedia) hint = "Lyrics appear here";
            else if (state == LeviTunesController.STATE_BUSY || state == LeviTunesController.STATE_IDLE)
                hint = "Loading lyrics...";
            else hint = "No synced lyrics for this song";
        }

        if (editMode) {
            UiDraw.roundRect(ctx, x, y, w, h, 8f * s,
                    lyrDragging ? 0x5052E3A4 : 0x30FFFFFF);
        }

        if (cfg.lyricsStyle == 2) {
            WorldLyricsRenderer.publish(first == null ? "" : first, snap.playing,
                    cfg.worldColorMode, cfg.worldColorRgb, cfg.worldGlow);
            if (WorldLyricsRenderer.isDrawing()) return;
            String note = "World lyrics: " + WorldLyricsRenderer.status();
            UiDraw.drawTextFlow(ctx, tr, note, x + 4f * s, y + h - 14f * s,
                    Math.max(9f, 11f * s), w - 8f * s, 0xCCFFD27F, false);
        }

        if (cfg.lyricsStyle == 1) {
            drawLyrics3d(ctx, tr, x, y, w, h, s, state == LeviTunesController.STATE_DONE ? current : -1, hint);
            return;
        }

        float cx = x + w * 0.5f;
        float curSize = Math.max(12f, 20f * s);
        float nextSize = Math.max(10f, 15f * s);
        int shadow = 0xC0000000;
        int curColor = 0xFFFFFFFF;
        int nextColor = 0x99FFFFFF;
        float pad = 2f * s;
        if (hint != null) {
            UiDraw.drawLyricLine(ctx, tr, cx + 1.2f, y + pad + 1.2f, curSize, hint, w, shadow, false);
            UiDraw.drawLyricLine(ctx, tr, cx, y + pad, curSize, hint, w, curColor, false);
            return;
        }
        if (first != null) {
            UiDraw.drawLyricLine(ctx, tr, cx + 1.2f, y + pad + 1.2f, curSize, first, w, shadow, false);
            UiDraw.drawLyricLine(ctx, tr, cx, y + pad, curSize, first, w, curColor, false);
        }
        if (second != null) {
            float ny = y + pad + curSize + 6f * s;
            UiDraw.drawLyricLine(ctx, tr, cx + 1.0f, ny + 1.0f, nextSize, second, w, shadow, false);
            UiDraw.drawLyricLine(ctx, tr, cx, ny, nextSize, second, w, nextColor, false);
        }
    }

    private static float sineApprox(float x) {
        final float pi = 3.14159265f;
        while (x > pi) x -= 2f * pi;
        while (x < -pi) x += 2f * pi;
        float ax = x < 0f ? -x : x;
        float y = 1.27323954f * x - 0.405284735f * x * ax;
        float ay = y < 0f ? -y : y;
        return 0.225f * (y * ay - y) + y;
    }

    private static int mixColor(int from, int to, float t) {
        return UiDraw.mix(from, to, t);
    }

    private static int withAlphaF(int color, float alpha) {
        if (alpha < 0f) alpha = 0f;
        if (alpha > 1f) alpha = 1f;
        int a = (int) (((color >>> 24) & 0xFF) * alpha);
        return (color & 0x00FFFFFF) | (a << 24);
    }

    /** NativeMusicUi::drawLyrics3d: lines sit on a drum rolling toward the viewer. */
    private void drawLyrics3d(GuiGraphics ctx, Font tr, float x, float y, float w,
                              float h, float s, int current, String hint) {
        long now = System.currentTimeMillis();
        if (current != drumCur) {
            drumPrev = drumCur;
            drumCur = current;
            drumStartMs = now;
        }
        float roll = 0f;
        if (drumPrev >= 0 && current >= 0 && drumPrev != current && now - drumStartMs < 340) {
            float t = (now - drumStartMs) / 340f;
            float inv = 1f - t;
            float eased = 1f - inv * inv * inv;
            int jump = current - drumPrev;
            if (jump > 3) jump = 3;
            if (jump < -3) jump = -3;
            roll = jump * (1f - eased);
        }
        float cx = x + w * 0.5f;
        float cy = y + h * 0.5f;
        final float step = 0.62f;
        float radius = h * 0.50f;
        float baseSize = Math.max(13f, 22f * s);
        final int dark = 0xFF06201A;
        final int accent = 0xFF2FB787;

        if (hint != null) {
            for (int k = 6; k >= 1; k--) {
                int col = mixColor(dark, accent, 1f - k / 6f);
                UiDraw.drawLyricLine(ctx, tr, cx + k * 0.8f * s,
                        cy - baseSize * 0.5f + k * 1.0f * s, baseSize, hint, w, col, false);
            }
            UiDraw.drawLyricLine(ctx, tr, cx, cy - baseSize * 0.5f, baseSize, hint, w, 0xFFFFFFFF, false);
            return;
        }
        if (current < 0 || controller.lyrics.isEmpty()) return;
        final int[] order = { -3, 3, -2, 2, -1, 1, 0 };
        for (int oi = 0; oi < 7; oi++) {
            int offset = order[oi];
            int index = current + offset;
            if (index < 0 || index >= controller.lyrics.size()) continue;
            float angle = (offset + roll) * step;
            float z = sineApprox(angle + 1.5707963f);
            if (z < 0.15f) continue;
            float rise = sineApprox(angle);
            float z2 = z * z;
            float size = baseSize * (0.45f + 0.55f * z2);
            float alpha = z > 1f ? 1f : z;
            float lineY = cy + radius * rise - size * 0.5f;
            String text = controller.lyrics.get(index).text;
            int layers = (int) (6.0f * z2 * z2 + 0.5f);
            for (int k = layers; k >= 1; k--) {
                float denom = layers > 1 ? (layers - 1) : 1;
                int layer = mixColor(dark, accent, 1f - (k - 1f) / denom);
                UiDraw.drawLyricLine(ctx, tr, cx + k * 0.8f * s, lineY + k * 1.0f * s,
                        size, text, w, withAlphaF(layer, alpha), false);
            }
            int col = withAlphaF(offset == 0 && roll == 0f ? 0xFFFFFFFF : 0xFFE6F6EF, alpha);
            UiDraw.drawLyricLine(ctx, tr, cx, lineY, size, text, w, col, false);
        }
    }
}
