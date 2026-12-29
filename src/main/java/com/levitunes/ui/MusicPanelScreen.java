package com.levitunes.ui;

import com.levitunes.audio.AudioEngine;
import com.levitunes.config.ConfigManager;
import com.levitunes.core.LeviTunesController;
import com.levitunes.library.MusicLibrary;
import com.levitunes.library.MusicSource;
import com.levitunes.library.MusicTrack;
import com.levitunes.lyrics.LyricsService;
import com.levitunes.media.CoverService;
import com.levitunes.online.YtItem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import java.util.List;

/**
 * The LeviTunes music panel, a Fabric Screen overlay that ports the v1.12.4
 * native panel of NativeMusicUi.cpp: header, search/source/sort row, scrolling
 * song list, lyrics view, player strip, popup menu.
 */
public final class MusicPanelScreen extends Screen {
    // Layout constants (panel base units, identical to NativeMusicUi.cpp).
    // One layout (Large): song list on the left, "now playing" card on the right,
    // player strip along the bottom. The whole panel is scaled to fit the screen.
    private static final float LARGE_W = 760f, LARGE_H = 470f;
    private static final float HEADER_H = 60f;
    private static final float SEARCH_Y = 68f, SEARCH_H = 38f;
    private static final float SRCH_W = 196f, SRC_X = 218f, SRC_W = 144f, SORT_X = 370f, SORT_W = 100f;
    private static final float LIST_X = 14f, LIST_Y = 116f, LIST_W = 456f, LIST_H = 250f;
    private static final float ROW_PITCH = 48f, ROW_H = 44f, GUTTER = 12f;
    private static final float CARD_X = 486f, CARD_Y = 68f, CARD_W = 264f, CARD_H = 298f;
    private static final float PLAYER_X = 10f, PLAYER_Y = 376f, PLAYER_W = 740f, PLAYER_H = 82f;
    private static final float SEEK_X = 62f, SEEK_W = 380f, VOL_X = 526f, VOL_W = 190f;
    private static final float MUTE_CX = VOL_X - 22f;
    private static final float[] CTRL_CX = { 470f, 515f, 565f, 615f, 660f };
    private static final float[] CTRL_R = { 15f, 16f, 21f, 16f, 15f };
    private static final float CTRL_CY = PLAYER_Y + 27f;

    // Control ids (same numbering as the C++ panel where possible).
    private static final int C_SEARCH = 14, C_CLEAR = 15, C_SORT = 16, C_MUTE = 17;
    private static final int C_SOURCE_CYCLE = 19, C_LIST_AREA = 20, C_LYRICS = 21;
    private static final int C_DOWNLOAD = 22, C_RADIO = 23;
    private static final int C_SHUFFLE = 10, C_LOOP = 11, C_PREV = 4, C_PLAY = 5, C_NEXT = 7;
    private static final int C_SEEK = 8, C_VOLUME = 9;
    private static final int C_ROW_BASE = 100, C_ROW_MENU_BASE = 5000, C_MENU_DISMISS = 6999;
    private static final int C_MENU_ITEM_BASE = 7000;
    private static final int C_SETTINGS = 9001, C_CLOSE = 9002;

    private static final int[] ACCENTS = {
            0xFF1DB954, 0xFF2D9CDB, 0xFF9B51E0, 0xFFF2994A, 0xFFEB5757, 0xFF56CCF2
    };

    private final LeviTunesController controller;
    private final OverlayRenderer overlay;

    private float panelX, panelY;
    private boolean posValid;
    private float scrollPx, flingVel;
    private int pressedControl;
    private boolean dragging;
    private float dragOffX, dragOffY;
    private boolean scrollTouching, scrolling;
    private boolean sbDrag;          // dragging the list scrollbar
    private float sbGrab;
    private float touchStartY, lastTouchY, scrollStartPx, scrollVel;
    private long lastTouchMs;

    // Palette (set every frame in applyPalette).
    private ConfigManager.Config cfg;
    private Font tr;
    private boolean dark, glass, realGlass, playing;
    private int textC, softC, mutedC, dimC, accent, accentDn, onAccent, amber;
    private int edgeDark, edgeLight, cardC, raisedC, insetC, selC, hoverC, menuC, accentSoft;

    public MusicPanelScreen(LeviTunesController controller, OverlayRenderer overlay) {
        super(Component.literal("LeviTunes"));
        this.controller = controller;
        this.overlay = overlay;
    }

    public static void open(Minecraft mc, LeviTunesController controller, OverlayRenderer overlay) {
        mc.setScreen(new MusicPanelScreen(controller, overlay));
    }

    @Override
    protected void init() {
        super.init();
        cfg = controller.config().config();
        if (!posValid) {
            if (cfg.uiPanelPositionSaved) {
                panelX = cfg.uiPanelX;
                panelY = cfg.uiPanelY;
            }
            posValid = true;
        }
        scrollPx = Math.max(0, controller.page) * ROW_PITCH;
        flingVel = 0f;
        controller.closeMenu();
        controller.showLyrics = false;
        controller.searchActive = false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        super.removed();
        saveState();
        controller.searchActive = false;
    }

    @Override
    public void onClose() {
        saveState();
        super.onClose();
    }

    private void saveState() {
        if (controller == null || !posValid) return;
        if (!controller.showLyrics) syncPageFromScroll();
        controller.savePanelUiState(Math.round(panelX), Math.round(panelY), true);
    }

    // ---- layout -------------------------------------------------------------

    private float[] layout() {
        cfg = controller.config().config();
        Minecraft mc = Minecraft.getInstance();
        float screenW = mc.getWindow().getGuiScaledWidth();
        float screenH = mc.getWindow().getGuiScaledHeight();
        float manual = TextUtilClamp.clamp(cfg.uiScalePercent / 100f, 0.40f, 1.50f);
        float baseW = LARGE_W;
        float baseH = LARGE_H;
        // The panel is laid out in Minecraft's scaled GUI units, which are small on a phone,
        // so the scale is always relative to the screen: "UI Scale 100%" = a comfortable
        // fit (at most 92% of the screen and never bigger than the design size), and the
        // setting scales that. The panel never exceeds the screen.
        float fit = Math.min((screenW - 8f) / baseW, (screenH - 8f) / baseH);
        fit = TextUtilClamp.clamp(fit, 0.20f, 1.50f);
        float comfortable = Math.min(1.0f, fit * 0.97f);
        float s = Math.min(comfortable * manual, fit);
        s = TextUtilClamp.clamp(s, 0.20f, 1.50f);
        float w = baseW * s, h = baseH * s;
        if (!posValid) {
            panelX = cfg.uiPanelPositionSaved ? cfg.uiPanelX : Math.max(0f, (screenW - w) * 0.5f);
            panelY = cfg.uiPanelPositionSaved ? cfg.uiPanelY : Math.max(0f, (screenH - h) * 0.5f);
            posValid = true;
        }
        panelX = TextUtilClamp.clamp(panelX, 0f, Math.max(0f, screenW - w));
        panelY = TextUtilClamp.clamp(panelY, 0f, Math.max(0f, screenH - h));
        return new float[] { panelX, panelY, w, h, s };
    }

    private static final class TextUtilClamp {
        static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
        static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }
    }

    private static boolean hit(double px, double py, float x, float y, float w, float h) {
        return px >= x && py >= y && px <= x + w && py <= y + h;
    }

    private int rowCount() {
        return controller.online ? controller.onlineItems.size() : controller.visibleCount();
    }

    private float maxScroll() {
        return Math.max(0f, rowCount() * ROW_PITCH - LIST_H);
    }

    private float scrollThumbH() {
        float content = Math.max(1f, rowCount() * ROW_PITCH);
        return Math.min(LIST_H, Math.max(28f, LIST_H * LIST_H / content));
    }

    private float scrollThumbY() {
        float ms = maxScroll();
        return (LIST_H - scrollThumbH()) * (ms > 0f ? scrollPx / ms : 0f);
    }

    private void syncPageFromScroll() {
        controller.page = Math.max(0, Math.round(scrollPx / ROW_PITCH));
    }

    private int classify(double x, double y, float px, float py, float pw, float ph, float s) {
        if (controller.menuOpen) {
            float[] m = menuGeometry(px, py, ph, s);
            float top = m[1] + (4f + (controller.menuMode == 1 ? 22f : 0f)) * s;
            for (int i = 0; i < controller.menuEntries.size(); i++) {
                if (hit(x, y, m[0], top + i * 34f * s, m[2], 34f * s)) return C_MENU_ITEM_BASE + i;
            }
            return C_MENU_DISMISS;
        }
        float bw = pw / s;
        float ccx = px + (bw - 28f) * s, scx = px + (bw - 60f) * s, hcy = py + 30f * s;
        float iconR = 15f * s;
        if (hit(x, y, ccx - iconR, hcy - iconR, iconR * 2f, iconR * 2f)) return C_CLOSE;
        if (hit(x, y, scx - iconR, hcy - iconR, iconR * 2f, iconR * 2f)) return C_SETTINGS;

        float rowY = py + SEARCH_Y * s, rowH = SEARCH_H * s;
        float searchX = px + 14f * s, searchW = SRCH_W * s;
        if (!controller.searchText.isEmpty()
                && hit(x, y, searchX + searchW - 40f * s, rowY, 40f * s, rowH)) return C_CLEAR;
        if (hit(x, y, searchX, rowY, searchW, rowH)) return C_SEARCH;
        if (hit(x, y, px + SRC_X * s, rowY, SRC_W * s, rowH)) return C_SOURCE_CYCLE;
        if (hit(x, y, px + SORT_X * s, rowY, SORT_W * s, rowH)) return C_SORT;

        float listX = px + LIST_X * s, listY = py + LIST_Y * s;
        float listW = LIST_W * s, listH = LIST_H * s;
        if (hit(x, y, listX, listY, listW, listH)) {
            if (controller.showLyrics) return C_LIST_AREA;
            float rel = (float) ((y - listY) / s) + scrollPx;
            int index = (int) Math.floor(rel / ROW_PITCH);
            float within = rel - index * ROW_PITCH;
            if (rel >= 0f && index >= 0 && index < rowCount() && within <= ROW_H
                    && x <= listX + (LIST_W - GUTTER) * s) {
                if (index < 4800 && x >= listX + (LIST_W - GUTTER - 44f) * s)
                    return C_ROW_MENU_BASE + index;
                return C_ROW_BASE + index;
            }
            return C_LIST_AREA;
        }

        AudioEngine.Snapshot snap = controller.engine().snapshot();
        if (snap.hasMedia && snap.path.startsWith("yt:")
                && hit(x, y, px + (PLAYER_X + 240f) * s, py + (PLAYER_Y + 4f) * s,
                48f * s, 24f * s)) return C_DOWNLOAD;
        if (hit(x, y, px + (CTRL_CX[0] - 20f) * s, py + (PLAYER_Y - 3f) * s,
                70f * s, 12f * s)) return C_RADIO;
        if (hit(x, y, px + (PLAYER_X + 2f) * s, py + (PLAYER_Y + 2f) * s,
                286f * s, 48f * s)) return C_LYRICS;

        final int[] ids = { C_SHUFFLE, C_PREV, C_PLAY, C_NEXT, C_LOOP };
        for (int i = 0; i < 5; i++) {
            float r = CTRL_R[i] + 5f;
            if (hit(x, y, px + (CTRL_CX[i] - r) * s, py + (CTRL_CY - r) * s,
                    r * 2f * s, r * 2f * s)) return ids[i];
        }
        float barY = py + (PLAYER_Y + 62f) * s;
        if (hit(x, y, px + (SEEK_X - 8f) * s, barY - 12f * s,
                (SEEK_W + 16f) * s, 26f * s)) return C_SEEK;
        if (hit(x, y, px + (MUTE_CX - 14f) * s, barY - 12f * s, 28f * s, 26f * s)) return C_MUTE;
        if (hit(x, y, px + (VOL_X - 6f) * s, barY - 12f * s,
                (VOL_W + 12f) * s, 26f * s)) return C_VOLUME;
        return 0;
    }

    private float[] menuGeometry(float px, float py, float ph, float s) {
        float w = 214f * s;
        float h = (8f + (controller.menuMode == 1 ? 22f : 0f)
                + controller.menuEntries.size() * 34f) * s;
        float x = px + (LIST_X + LIST_W - GUTTER - 214f - 4f) * s;
        float listY = py + LIST_Y * s;
        float rowTop = listY + (controller.menuRow * ROW_PITCH - scrollPx) * s;
        float y = rowTop + 30f * s;
        float minY = py + 56f * s;
        float maxY = py + ph - h - 8f * s;
        if (y > maxY) y = maxY;
        if (y < minY) y = minY;
        return new float[] { x, y, w, h };
    }

    // ---- pointer handling -----------------------------------------------------

    // ---- 1.21.11 input events: unpack and hand over to the handlers below ----------

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        return doMouseClicked(event.x(), event.y(), event.button());
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        return doMouseDragged(event.x(), event.y(), event.button(), dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        return doMouseReleased(event.x(), event.y(), event.button());
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        return doKeyPressed(event.key(), event.scancode(), event.modifiers());
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        return doCharTyped((char) event.codepoint(), event.modifiers());
    }


    private boolean doMouseClicked(double mx, double my, int button) {
        if (button != 0) return false;
        if (overlay.isLyricsDragging()) overlay.endLyricsDrag();
        if (overlay.lyricsHit(mx, my) && !insidePanel(mx, my, layout())) {
            overlay.beginLyricsDrag(mx, my);
            return true;
        }
        float[] l = layout();
        float px = l[0], py = l[1], pw = l[2], ph = l[3], s = l[4];
        if (!insidePanel(mx, my, l)) return false;
        flingVel = 0f;
        // Scrollbar on the right edge of the song list: drag the thumb, or tap above/below to page.
        if (!controller.showLyrics && !controller.menuOpen && maxScroll() > 0.5f) {
            float listTop = py + LIST_Y * s;
            if (hit(mx, my, px + (LIST_X + LIST_W - 12f) * s, listTop, 14f * s, LIST_H * s)) {
                float thumbH = scrollThumbH(), thumbY = scrollThumbY();
                float rel = (float) ((my - listTop) / s);
                if (rel >= thumbY && rel <= thumbY + thumbH) {
                    sbDrag = true;
                    sbGrab = rel - thumbY;
                } else {
                    scrollPx = TextUtilClamp.clamp(scrollPx + (rel < thumbY ? -LIST_H : LIST_H) * 0.9f,
                            0f, maxScroll());
                    syncPageFromScroll();
                    saveState();
                }
                pressedControl = 0;
                return true;
            }
        }
        pressedControl = classify(mx, my, px, py, pw, ph, s);
        if ((pressedControl >= C_ROW_BASE && pressedControl < C_MENU_DISMISS)
                || pressedControl == C_LIST_AREA) {
            scrollTouching = true;
            scrolling = false;
            touchStartY = (float) my;
            lastTouchY = (float) my;
            lastTouchMs = System.currentTimeMillis();
            scrollVel = 0f;
            scrollStartPx = scrollPx;
            if (pressedControl == C_LIST_AREA) pressedControl = 0;
            return true;
        }
        if (pressedControl != 0) return true;
        if (my <= py + HEADER_H * s) {
            dragging = true;
            dragOffX = (float) mx - px;
            dragOffY = (float) my - py;
        }
        return true;
    }

    private static boolean insidePanel(double mx, double my, float[] l) {
        return mx >= l[0] && my >= l[1] && mx <= l[0] + l[2] && my <= l[1] + l[3];
    }

    private boolean doMouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button != 0) return false;
        if (overlay.isLyricsDragging()) {
            overlay.dragLyricsTo(mx, my);
            return true;
        }
        float[] l = layout();
        float px = l[0], py = l[1], s = l[4];
        if (sbDrag) {
            float room = LIST_H - scrollThumbH();
            float rel = (float) ((my - (py + LIST_Y * s)) / s) - sbGrab;
            if (room > 0f) scrollPx = TextUtilClamp.clamp(rel / room * maxScroll(), 0f, maxScroll());
            return true;
        }
        if (dragging) {
            Minecraft mc = Minecraft.getInstance();
            panelX = (float) mx - dragOffX;
            panelY = (float) my - dragOffY;
            panelX = TextUtilClamp.clamp(panelX, 0f, Math.max(0f, mc.getWindow().getGuiScaledWidth() - l[2]));
            panelY = TextUtilClamp.clamp(panelY, 0f, Math.max(0f, mc.getWindow().getGuiScaledHeight() - l[3]));
            return true;
        }
        if (scrollTouching) {
            float d = (float) my - touchStartY;
            if (!scrolling && (d > 10f * s || d < -10f * s)) {
                scrolling = true;
                pressedControl = 0;
            }
            if (scrolling) {
                long now = System.currentTimeMillis();
                float dt = now - lastTouchMs;
                if (dt >= 1f) {
                    float instant = -((float) my - lastTouchY) / s / dt;
                    scrollVel = 0.7f * scrollVel + 0.3f * instant;
                    lastTouchMs = now;
                    lastTouchY = (float) my;
                }
                scrollPx = TextUtilClamp.clamp(scrollStartPx - d / s, 0f, maxScroll());
            }
            return true;
        }
        if (pressedControl == C_SEEK) {
            seekFromPointer(mx, px, s);
            return true;
        }
        if (pressedControl == C_VOLUME) {
            volumeFromPointer(mx, px, s);
            return true;
        }
        return true;
    }

    private boolean doMouseReleased(double mx, double my, int button) {
        if (button != 0) return false;
        if (overlay.isLyricsDragging()) {
            overlay.endLyricsDrag();
            return true;
        }
        float[] l = layout();
        float px = l[0], py = l[1], pw = l[2], ph = l[3], s = l[4];
        if (sbDrag) {
            sbDrag = false;
            syncPageFromScroll();
            saveState();
            return true;
        }
        if (dragging) {
            dragging = false;
            saveState();
            return true;
        }
        if (scrollTouching) {
            scrollTouching = false;
            if (scrolling) {
                scrolling = false;
                pressedControl = 0;
                long idle = System.currentTimeMillis() - lastTouchMs;
                float fling = idle > 90 ? 0f : scrollVel * 16f;
                if (fling > 60f) fling = 60f;
                if (fling < -60f) fling = -60f;
                flingVel = (fling > -2f && fling < 2f) ? 0f : fling;
                syncPageFromScroll();
                if (flingVel == 0f) saveState();
                return true;
            }
        }
        int pressed = pressedControl;
        int released = classify(mx, my, px, py, pw, ph, s);
        pressedControl = 0;
        if (pressed == C_SEEK) {
            seekFromPointer(mx, px, s);
            return true;
        }
        if (pressed == C_VOLUME) {
            volumeFromPointer(mx, px, s);
            return true;
        }
        if (pressed != 0 && pressed == released) {
            activateControl(pressed);
            return true;
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontalAmount, double verticalAmount) {
        float[] l = layout();
        if (insidePanel(mx, my, l) && verticalAmount != 0 && !controller.showLyrics) {
            scrollPx = TextUtilClamp.clamp(scrollPx - (float) verticalAmount * ROW_PITCH * 1.25f,
                    0f, maxScroll());
            flingVel = 0f;
            syncPageFromScroll();
            saveState();
            return true;
        }
        return false;
    }

    private void seekFromPointer(double mx, float px, float s) {
        AudioEngine.Snapshot snap = controller.engine().snapshot();
        if (!snap.hasMedia || snap.durationMs <= 0) return;
        float begin = px + SEEK_X * s;
        float width = SEEK_W * s;
        float fraction = TextUtilClamp.clamp(((float) mx - begin) / width, 0f, 1f);
        controller.seekFraction(fraction);
    }

    private void volumeFromPointer(double mx, float px, float s) {
        float begin = px + VOL_X * s;
        float width = VOL_W * s;
        float fraction = TextUtilClamp.clamp(((float) mx - begin) / width, 0f, 1f);
        controller.setVolumePercent(Math.round(fraction * 100f));
    }

    private void activateControl(int control) {
        if (control == C_MENU_DISMISS) {
            controller.closeMenu();
            return;
        }
        if (control >= C_MENU_ITEM_BASE && control < C_MENU_ITEM_BASE + 8) {
            controller.activateMenu(control - C_MENU_ITEM_BASE);
            return;
        }
        if (control >= C_ROW_MENU_BASE && control < C_MENU_DISMISS) {
            controller.openMenuForRow(control - C_ROW_MENU_BASE);
            return;
        }
        if (control == C_SEARCH || control == C_CLEAR || control == C_SOURCE_CYCLE || control == C_SORT)
            controller.showLyrics = false;
        if (control == C_DOWNLOAD) {
            YtItem now = controller.onlinePlay;
            if (now.kind == LeviTunesController.KIND_SONG && !now.id.isEmpty())
                controller.queueDownload(now);
            saveState();
            return;
        }
        if (control == C_SETTINGS) {
            Minecraft mc = Minecraft.getInstance();
            mc.setScreen(new SettingsScreen(this));
            return;
        }
        if (control == C_CLOSE) {
            onClose();
            return;
        }
        if (control == C_LYRICS) {
            controller.toggleLyricsPanel();
            saveState();
            return;
        }
        if (control == C_PREV) {
            controller.advanceByButton(-1);
        } else if (control == C_NEXT) {
            controller.advanceByButton(1);
        } else if (control == C_RADIO) {
            controller.toggleAutoRadio();
        } else if (control == C_SHUFFLE) {
            controller.cycleShuffle();
        } else if (control == C_LOOP) {
            controller.cycleLoop();
        } else if (control == C_PLAY) {
            controller.togglePlayPause();
        } else if (control == C_SEARCH) {
            controller.searchActive = true;
        } else if (control == C_CLEAR) {
            controller.clearSearch();
            scrollPx = 0f;
            flingVel = 0f;
            controller.searchActive = true;
        } else if (control == C_SORT) {
            controller.sortAction();
            scrollPx = 0f;
            flingVel = 0f;
        } else if (control == C_MUTE) {
            controller.toggleMute();
        } else if (control == C_SOURCE_CYCLE) {
            controller.cycleSource();
            scrollPx = 0f;
            flingVel = 0f;
        } else if (control >= C_ROW_BASE) {
            int row = control - C_ROW_BASE;
            if (controller.online) {
                if (row >= 0 && row < controller.onlineItems.size()) controller.activateOnlineRow(row);
            } else if (row >= 0 && row < controller.visibleCount()) {
                controller.selectTrack(row);
            }
            // Scroll the activated row into view.
            int vis = controller.online ? row : controller.visibleIndexOfPath(controller.config().config().selectedAudio);
            if (vis >= 0) {
                float top = vis * ROW_PITCH;
                if (top < scrollPx) scrollPx = top;
                else if (top + ROW_H > scrollPx + LIST_H) scrollPx = top + ROW_H - LIST_H;
                scrollPx = TextUtilClamp.clamp(scrollPx, 0f, maxScroll());
            }
        } else {
            return;
        }
        saveState();
    }

    private boolean doKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (controller.searchActive) {
            if (keyCode == 259) {   // backspace
                controller.backspaceSearch();
                scrollPx = 0f;
                flingVel = 0f;
                return true;
            }
            if (keyCode == 257 || keyCode == 335) {   // enter
                controller.submitSearchBox();
                controller.searchActive = false;
                return true;
            }
            if (keyCode == 256) {   // escape closes the keyboard/search
                controller.searchActive = false;
                return true;
            }
            return true;
        }
        if (keyCode == 256 || keyCode == 75) {   // Esc, or K again, closes the panel
            onClose();
            return true;
        }
        return false;
    }

    private boolean doCharTyped(char chr, int modifiers) {
        if (controller.searchActive) {
            if (chr >= 32 && chr != 127) {
                controller.appendSearchText(String.valueOf(chr));
                scrollPx = 0f;
                flingVel = 0f;
            }
            return true;
        }
        return false;
    }

    @Override
    public void tick() {
        super.tick();
        if (flingVel != 0f) {
            scrollPx += flingVel;
            float limit = maxScroll();
            if (scrollPx <= 0f) { scrollPx = 0f; flingVel = 0f; saveState(); }
            else if (scrollPx >= limit) { scrollPx = limit; flingVel = 0f; saveState(); }
            else {
                flingVel *= 0.93f;
                if (flingVel > -0.35f && flingVel < 0.35f) { flingVel = 0f; saveState(); }
            }
            syncPageFromScroll();
        }
    }

    // ---- palette / primitive helpers -------------------------------------------

    private void applyPalette(ConfigManager.Config c) {
        cfg = c;
        dark = OverlayRenderer.isDark(c);
        glass = c.uiStyle >= 1;
        realGlass = c.uiStyle == 2;
        textC = glass ? (dark ? 0xFFFFFFFF : 0xFF12151B) : (dark ? 0xFFF2F4F8 : 0xFF1B1E25);
        softC = glass ? (dark ? 0xFFEBEEF4 : 0xFF1B1F27) : (dark ? 0xFFD5D9E2 : 0xFF2B303A);
        mutedC = glass ? (dark ? 0xFFC3C9D6 : 0xFF353B48) : (dark ? 0xFF8B92A3 : 0xFF5B6272);
        dimC = glass ? (dark ? 0xFF9AA2B3 : 0xFF535A69) : (dark ? 0xFF5B6272 : 0xFF8B92A3);
        accent = dark ? 0xFF52E3A4 : 0xFF12A56E;
        accentDn = dark ? 0xFF3FC48C : 0xFF0E8A5C;
        onAccent = dark ? 0xFF08261A : 0xFFFFFFFF;
        amber = dark ? 0xFFF2B84A : 0xFFC98A12;
        edgeDark = dark ? 0x99050709 : 0x33000000;
        edgeLight = dark ? 0x12FFFFFF : 0xAAFFFFFF;
        cardC = realGlass ? (dark ? 0x8C080B12 : 0xA0EEF2F8)
                : glass ? (dark ? 0xD00C0F15 : 0xC8EEF2F8)
                : (dark ? 0xFA1B1E25 : 0xFAE9ECF2);
        raisedC = glass ? (dark ? 0x26FFFFFF : 0x80FFFFFF) : (dark ? 0xFF21252D : 0xFFF3F5F9);
        insetC = glass ? (dark ? 0x40000000 : 0x28000000) : (dark ? 0xFF15181E : 0xFFDCE0E8);
        selC = glass ? (dark ? 0x1CFFFFFF : 0x90FFFFFF) : (dark ? 0xFF272C36 : 0xFFFFFFFF);
        hoverC = glass ? (dark ? 0x3AFFFFFF : 0x40FFFFFF) : (dark ? 0xFF20242C : 0xFFE0E4EB);
        menuC = glass ? (dark ? 0xF2181B22 : 0xF2EEF1F6) : raisedC;
        accentSoft = (accent & 0x00FFFFFF) | 0x30000000;
    }

    private int op(int color) {
        return UiDraw.opacity(color, cfg.uiOpacityPercent);
    }

    private void rrect(GuiGraphics ctx, float x, float y, float w, float h, float r, int color) {
        UiDraw.roundRect(ctx, x, y, w, h, r, op(color));
    }

    private void circle(GuiGraphics ctx, float cx, float cy, float r, int color) {
        UiDraw.circle(ctx, cx, cy, r, op(color));
    }

    private void tri(GuiGraphics ctx, float x1, float y1, float x2, float y2, float x3, float y3, int color) {
        UiDraw.triangle(ctx, x1, y1, x2, y2, x3, y3, op(color));
    }

    private void line(GuiGraphics ctx, float x1, float y1, float x2, float y2, float w, int color) {
        UiDraw.line(ctx, x1, y1, x2, y2, w, op(color));
    }

    private void raised(GuiGraphics ctx, float x, float y, float w, float h, float radius, float s, int face) {
        UiDraw.raised(ctx, x, y, w, h, radius, s, glass, op(face), op(edgeDark), op(edgeLight), op(accent));
    }

    private void inset(GuiGraphics ctx, float x, float y, float w, float h, float radius, float s, int face) {
        rrect(ctx, x, y, w, h, radius, face);
        float inner = Math.max(radius * 0.8f, 2f * s);
        rrect(ctx, x + inner, y + 1f * s, w - inner * 2f, 1.6f * s, 0.8f * s, edgeDark);
        rrect(ctx, x + inner, y + h - 2f * s, w - inner * 2f, 1f * s, 0.5f * s, edgeLight);
    }

    private void text(GuiGraphics ctx, String s, float x, float y, float size, int color) {
        UiDraw.drawText(ctx, tr, s, x, y, size, op(color), false);
    }

    private void textFlow(GuiGraphics ctx, String s, float x, float y, float size, float maxW, int color) {
        UiDraw.drawTextFlow(ctx, tr, s, x, y, size, maxW, op(color), false);
    }

    private void textCenteredBox(GuiGraphics ctx, float x, float y, float w, float h,
                                 float size, String s, int color) {
        if (s == null || s.isEmpty()) return;
        float tw = UiDraw.width(tr, s, size);
        UiDraw.drawText(ctx, tr, s, x + (w - tw) * 0.5f, y + (h - size) * 0.5f, size, op(color), false);
    }

    private void drawCover(GuiGraphics ctx, float x, float y, float w, float h, CoverService.CoverInfo info) {
        if (info == null || !info.ready || info.texture == null) return;
        Identifier tex = info.texture;
        ctx.blit(RenderPipelines.GUI_TEXTURED, tex, Math.round(x), Math.round(y), 0f, 0f,
                Math.round(w), Math.round(h), info.textureWidth, info.textureHeight,
                info.textureWidth, info.textureHeight);
    }

    private static boolean coverReady(CoverService.CoverInfo info) {
        return info != null && info.ready && info.texture != null;
    }

    // ---- icons -------------------------------------------------------------------

    private void iconSearch(GuiGraphics ctx, float cx, float cy, float u, int color, int bg) {
        circle(ctx, cx - 1.2f * u, cy - 1.2f * u, 6.2f * u, color);
        circle(ctx, cx - 1.2f * u, cy - 1.2f * u, 3.9f * u, bg);
        line(ctx, cx + 2.8f * u, cy + 2.8f * u, cx + 8.0f * u, cy + 8.0f * u, 2.6f * u, color);
    }

    private void iconClose(GuiGraphics ctx, float cx, float cy, float u, int color) {
        float r = 5.5f * u;
        line(ctx, cx - r, cy - r, cx + r, cy + r, 2.2f * u, color);
        line(ctx, cx - r, cy + r, cx + r, cy - r, 2.2f * u, color);
    }

    private void iconSort(GuiGraphics ctx, float cx, float cy, float u, int color) {
        for (int i = 0; i < 3; i++) {
            float w = (10f - i * 2.5f) * u;
            float y = cy - 6f * u + i * 5f * u;
            line(ctx, cx - 8f * u, y, cx - 8f * u + w, y, 2.2f * u, color);
            circle(ctx, cx - 8f * u - 2.4f * u, y, 1.3f * u, color);
        }
    }

    private void drawRowDots(GuiGraphics ctx, float x, float top, float s, boolean pressed, int color) {
        float cy = top + 22f * s;
        if (pressed) circle(ctx, x, cy, 13f * s, hoverC);
        for (int i = -1; i <= 1; i++) circle(ctx, x, cy + i * 5.6f * s, 1.9f * s, color);
    }

    private void drawShuffle(GuiGraphics ctx, float cx, float cy, float u, int color) {
        line(ctx, cx - 9f * u, cy - 5f * u, cx - 3.5f * u, cy - 5f * u, 2.2f * u, color);
        line(ctx, cx - 3.5f * u, cy - 5f * u, cx + 3.5f * u, cy + 5f * u, 2.2f * u, color);
        line(ctx, cx + 3.5f * u, cy + 5f * u, cx + 7f * u, cy + 5f * u, 2.2f * u, color);
        line(ctx, cx - 9f * u, cy + 5f * u, cx - 3.5f * u, cy + 5f * u, 2.2f * u, color);
        line(ctx, cx - 3.5f * u, cy + 5f * u, cx + 3.5f * u, cy - 5f * u, 2.2f * u, color);
        line(ctx, cx + 3.5f * u, cy - 5f * u, cx + 7f * u, cy - 5f * u, 2.2f * u, color);
        tri(ctx, cx + 10f * u, cy - 5f * u, cx + 6f * u, cy - 8.5f * u, cx + 6f * u, cy - 1.5f * u, color);
        tri(ctx, cx + 10f * u, cy + 5f * u, cx + 6f * u, cy + 1.5f * u, cx + 6f * u, cy + 8.5f * u, color);
    }

    private void drawPrev(GuiGraphics ctx, float cx, float cy, float u, int color) {
        rrect(ctx, cx - 9f * u, cy - 7.5f * u, 2.6f * u, 15f * u, 1.2f * u, color);
        tri(ctx, cx + 7.5f * u, cy - 8f * u, cx + 7.5f * u, cy + 8f * u, cx - 5.5f * u, cy, color);
    }

    private void drawNext(GuiGraphics ctx, float cx, float cy, float u, int color) {
        tri(ctx, cx - 7.5f * u, cy - 8f * u, cx - 7.5f * u, cy + 8f * u, cx + 5.5f * u, cy, color);
        rrect(ctx, cx + 6.4f * u, cy - 7.5f * u, 2.6f * u, 15f * u, 1.2f * u, color);
    }

    private void drawPlayPause(GuiGraphics ctx, float cx, float cy, float u, boolean isPlaying, int color) {
        if (isPlaying) {
            rrect(ctx, cx - 6.5f * u, cy - 8f * u, 4.6f * u, 16f * u, 1.6f * u, color);
            rrect(ctx, cx + 1.9f * u, cy - 8f * u, 4.6f * u, 16f * u, 1.6f * u, color);
        } else {
            tri(ctx, cx - 5f * u, cy - 9f * u, cx - 5f * u, cy + 9f * u, cx + 9f * u, cy, color);
        }
    }

    private void roundedOutline(GuiGraphics ctx, float x, float y, float w, float h,
                                float radius, float thick, int color) {
        // Four straight sides plus sampled corner arcs.
        line(ctx, x + radius, y, x + w - radius, y, thick, color);
        line(ctx, x + radius, y + h, x + w - radius, y + h, thick, color);
        line(ctx, x, y + radius, x, y + h - radius, thick, color);
        line(ctx, x + w, y + radius, x + w, y + h - radius, thick, color);
        float[][] corners = {
                { x + radius, y + radius, 180f }, { x + w - radius, y + radius, 270f },
                { x + w - radius, y + h - radius, 0f }, { x + radius, y + h - radius, 90f }
        };
        for (float[] c : corners) {
            float prevX = 0, prevY = 0;
            for (int i = 0; i <= 5; i++) {
                double a = Math.toRadians(c[2] + i * 18f);
                float px = c[0] + (float) Math.cos(a) * radius;
                float py = c[1] + (float) Math.sin(a) * radius;
                if (i > 0) line(ctx, prevX, prevY, px, py, thick, color);
                prevX = px;
                prevY = py;
            }
        }
    }

    private void drawLoop(GuiGraphics ctx, float cx, float cy, float u, int loopMode, int color) {
        roundedOutline(ctx, cx - 9.5f * u, cy - 6.5f * u, 19f * u, 13f * u, 4.5f * u, 2.1f * u, color);
        tri(ctx, cx + 9.5f * u, cy - 10.5f * u, cx + 5.5f * u, cy - 8.5f * u, cx + 9.5f * u, cy - 4.5f * u, color);
        if (loopMode == 2) textCenteredBox(ctx, cx - 5f * u, cy - 5.5f * u, 10f * u, 11f * u,
                9f * u, "1", color);
    }

    private void drawVolumeIcon(GuiGraphics ctx, float cx, float cy, float u, boolean muted, int color) {
        rrect(ctx, cx - 9f * u, cy - 3f * u, 4f * u, 6f * u, 1f * u, color);
        tri(ctx, cx - 5f * u, cy - 3.5f * u, cx - 5f * u, cy + 3.5f * u, cx + 1f * u, cy - 8f * u, color);
        tri(ctx, cx - 5f * u, cy + 3.5f * u, cx + 1f * u, cy + 8f * u, cx + 1f * u, cy - 8f * u, color);
        if (muted) {
            line(ctx, cx + 4f * u, cy - 4f * u, cx + 11f * u, cy + 4f * u, 2.1f * u, color);
            line(ctx, cx + 4f * u, cy + 4f * u, cx + 11f * u, cy - 4f * u, 2.1f * u, color);
        } else {
            line(ctx, cx + 4f * u, cy - 3.5f * u, cx + 7f * u, cy, 2f * u, color);
            line(ctx, cx + 7f * u, cy, cx + 4f * u, cy + 3.5f * u, 2f * u, color);
            line(ctx, cx + 8f * u, cy - 6.5f * u, cx + 12f * u, cy, 1.8f * u, color);
            line(ctx, cx + 12f * u, cy, cx + 8f * u, cy + 6.5f * u, 1.8f * u, color);
        }
    }

    private void drawGear(GuiGraphics ctx, float cx, float cy, float u, int color, int hole) {
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            circle(ctx, cx + (float) Math.cos(a) * 6.6f * u, cy + (float) Math.sin(a) * 6.6f * u,
                    2.1f * u, color);
        }
        circle(ctx, cx, cy, 6.0f * u, color);
        circle(ctx, cx, cy, 3.2f * u, hole);
        circle(ctx, cx, cy, 1.4f * u, color);
    }

    private int trackAccent(String s) {
        int hash = 0x811C9DC5;
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                hash ^= s.charAt(i) & 0xFF;
                hash *= 0x01000193;
            }
        }
        return ACCENTS[(hash & 0x7FFFFFFF) % ACCENTS.length];
    }

    private static String formatTime(long ms) {
        if (ms < 0) ms = 0;
        long sec = ms / 1000L;
        return (sec / 60) + ":" + String.format("%02d", sec % 60);
    }

    private float barLevel(int i) {
        if (!playing) return 0f;
        long t = System.currentTimeMillis();
        double v = Math.abs(Math.sin(t / 210.0 + i * 1.7) * Math.cos(t / 370.0 + i * 0.9));
        return (float) Math.min(1.0, 0.15 + v);
    }

    // ---- rendering ---------------------------------------------------------------

    @Override
    public void render(GuiGraphics ctx, int mouseX, int mouseY, float delta) {
        cfg = controller.config().config();
        applyPalette(cfg);
        tr = this.font;
        float[] l = layout();
        float px = l[0], py = l[1], pw = l[2], ph = l[3], s = l[4];

        // On-screen lyrics behind/in front of the card (they are draggable while the panel is open).
        overlay.drawLyricsOverlay(ctx, overlay.isLyricsDragging(), cfg);

        int mx = mouseX, my = mouseY;
        boolean headerHover = insidePanel(mx, my, l) && my <= py + HEADER_H * s;

        // --- card -------------------------------------------------------------
        if (glass) {
            rrect(ctx, px + 12f * s, py + ph - 3f * s, pw - 24f * s, 12f * s, 10f * s,
                    dark ? 0x38000000 : 0x22000000);
            rrect(ctx, px, py, pw, ph, 22f * s, dark ? 0x58FFFFFF : 0x90FFFFFF);
            rrect(ctx, px + 1.5f * s, py + 1.5f * s, pw - 3f * s, ph - 3f * s, 20.5f * s, cardC);
            rrect(ctx, px + 16f * s, py + 3f * s, pw - 32f * s, 40f * s, 18f * s,
                    dark ? 0x12FFFFFF : 0x30FFFFFF);
            rrect(ctx, px + 28f * s, py + 2f * s, pw - 56f * s, 1.2f * s, 0.6f * s,
                    dark ? 0x70FFFFFF : 0xE0FFFFFF);
        } else {
            rrect(ctx, px + 3f * s, py + 7f * s, pw, ph, 24f * s, dark ? 0x55000000 : 0x33000000);
            rrect(ctx, px, py, pw, ph, 22f * s, cardC);
            rrect(ctx, px + 24f * s, py + 1f * s, pw - 48f * s, 1f * s, 0.5f * s, edgeLight);
        }

        AudioEngine.Snapshot snap = controller.engine().snapshot();
        playing = snap.playing;
        // Text scales with the panel (no big minimum, or it overlaps on small screens).
        float titleFont = Math.max(8f, 22f * s);
        float bodyFont = Math.max(6f, 14f * s);
        float smallFont = Math.max(5f, 11f * s);
        boolean onlineNow = snap.hasMedia && snap.path.startsWith("yt:");
        boolean onlineLoading = controller.onlineState == LeviTunesController.STATE_BUSY || controller.listBusy;
        float bw = pw / s;

        // --- header -----------------------------------------------------------
        rrect(ctx, px + 14f * s, py + 15f * s, 30f * s, 30f * s, 9f * s, accent);
        final float[] idleBars = { 7f, 13f, 9f };
        for (int bar = 0; bar < 3; bar++) {
            float level = barLevel(bar);
            float height = playing ? 6f + level * 14f : idleBars[bar];
            rrect(ctx, px + (22f + bar * 6.5f) * s, py + (38f - height) * s, 4f * s, height * s,
                    1.5f * s, onAccent);
        }
        text(ctx, "LeviTunes", px + 54f * s, py + 10f * s, titleFont, textC);
        {
            boolean toastOn = controller.toastVisible();
            String subtitle = "LOCAL PLAYER";
            int subtitleColor = mutedC;
            if (toastOn) {
                subtitle = controller.toastText;
                subtitleColor = accent;
            } else if (controller.online) {
                if (!controller.onlineStatus.isEmpty()) subtitle = controller.onlineStatus;
                else if (controller.onlineView == LeviTunesController.VIEW_LIST && !controller.listTitle.isEmpty()) {
                    int n = controller.onlineItems.size();
                    subtitle = controller.listTitle + "  -  " + n + " song" + (n == 1 ? "" : "s");
                } else if (controller.onlineView == LeviTunesController.VIEW_PLAYLISTS) {
                    subtitle = "MY PLAYLISTS";
                } else {
                    subtitle = "ONLINE - YOUTUBE MUSIC";
                }
            }
            textFlow(ctx, subtitle, px + 54f * s, py + 38f * s, smallFont,
                    pw - 54f * s - 186f * s, subtitleColor);
        }
        // Status chip.
        {
            float chipW = 104f * s, chipH = 28f * s;
            float chipX = px + (bw - 14f - 104f - 68f) * s, chipY = py + 16f * s;
            String status = "Idle";
            int statusColor = mutedC, dotColor = dimC;
            if (onlineLoading) { status = "Loading"; statusColor = amber; dotColor = amber; }
            else if (playing) { status = "Playing"; statusColor = accent; dotColor = accent; }
            else if (snap.hasMedia) { status = "Paused"; statusColor = amber; dotColor = amber; }
            inset(ctx, chipX, chipY, chipW, chipH, 14f * s, s, insetC);
            circle(ctx, chipX + 17f * s, chipY + 14f * s, 4f * s, dotColor);
            textCenteredBox(ctx, chipX + 26f * s, chipY, chipW - 32f * s, chipH,
                    smallFont + 1f * s, status, statusColor);
        }
        // Settings and Close buttons (always available even without Mod Menu).
        {
            float ccx = px + (bw - 28f) * s, scx = px + (bw - 60f) * s, hcy = py + 30f * s;
            boolean sPress = pressedControl == C_SETTINGS;
            boolean cPress = pressedControl == C_CLOSE;
            boolean sHover = headerHover && hit(mx, my, scx - 15f * s, hcy - 15f * s, 30f * s, 30f * s);
            boolean cHover = headerHover && hit(mx, my, ccx - 15f * s, hcy - 15f * s, 30f * s, 30f * s);
            circle(ctx, scx, hcy, 14f * s, sPress ? insetC : (sHover ? hoverC : raisedC));
            circle(ctx, ccx, hcy, 14f * s, cPress ? insetC : (cHover ? hoverC : raisedC));
            drawGear(ctx, scx, hcy, 0.85f * s, sHover ? accent : softC, glass ? cardC : raisedC);
            iconClose(ctx, ccx, hcy, 0.85f * s, cHover ? accent : softC);
        }

        // --- search / source / sort row ------------------------------------------
        {
            float rowY = py + SEARCH_Y * s, rowH = SEARCH_H * s;
            float searchX = px + 14f * s, searchW = SRCH_W * s;
            boolean searchOn = controller.searchActive || pressedControl == C_SEARCH;
            if (searchOn)
                rrect(ctx, searchX - 1.5f * s, rowY - 1.5f * s, searchW + 3f * s, rowH + 3f * s,
                        20.5f * s, accentSoft);
            inset(ctx, searchX, rowY, searchW, rowH, 19f * s, s, insetC);
            iconSearch(ctx, searchX + 21f * s, rowY + 18f * s, 0.7f * s, mutedC, insetC);
            float textX = searchX + 42f * s, caretX = textX;
            if (!controller.searchText.isEmpty()) {
                textFlow(ctx, controller.searchText, textX, rowY + 10f * s, bodyFont,
                        searchW - 84f * s, textC);
                caretX += Math.min(UiDraw.width(tr, controller.searchText, bodyFont), searchW - 84f * s);
                iconClose(ctx, searchX + searchW - 20f * s, rowY + 19f * s, 0.55f * s, mutedC);
            } else {
                String placeholder = "Search songs, artists";
                if (controller.online) {
                    if (controller.onlineView == LeviTunesController.VIEW_PLAYLISTS)
                        placeholder = "Name, or paste a playlist link";
                    else if (controller.onlineFilter == 1) placeholder = "Search albums";
                    else if (controller.onlineFilter == 2) placeholder = "Search playlists or paste link";
                    else placeholder = "Search, or paste a link";
                }
                text(ctx, placeholder, textX, rowY + 10f * s, bodyFont, mutedC);
            }
            if (controller.searchActive && ((System.currentTimeMillis() / 500) & 1) == 0)
                rrect(ctx, caretX + 1f * s, rowY + 9f * s, 1.5f * s, 20f * s, 0.75f * s, accent);

            // Source chip.
            float chipX = px + SRC_X * s, chipW = SRC_W * s;
            if (pressedControl == C_SOURCE_CYCLE)
                inset(ctx, chipX, rowY, chipW, rowH, 19f * s, s, insetC);
            else
                raised(ctx, chipX, rowY, chipW, rowH, 19f * s, s, raisedC);
            String sourceLabel = controller.activeSourceLabel();
            circle(ctx, chipX + 17f * s, rowY + 19f * s, 4f * s,
                    (controller.online || controller.activeTab > 0) ? accent : mutedC);
            textFlow(ctx, sourceLabel, chipX + 30f * s, rowY + 10f * s, bodyFont, chipW - 58f * s, softC);
            tri(ctx, chipX + chipW - 23f * s, rowY + 16f * s, chipX + chipW - 13f * s, rowY + 16f * s,
                    chipX + chipW - 18f * s, rowY + 23f * s, mutedC);

            // Sort chip.
            float sortX = px + SORT_X * s, sortW = SORT_W * s;
            if (pressedControl == C_SORT)
                inset(ctx, sortX, rowY, sortW, rowH, 19f * s, s, insetC);
            else
                raised(ctx, sortX, rowY, sortW, rowH, 19f * s, s, raisedC);
            if (controller.online && controller.onlineView == LeviTunesController.VIEW_LIST) {
                tri(ctx, sortX + 20f * s, rowY + 19f * s, sortX + 27f * s, rowY + 14f * s,
                        sortX + 27f * s, rowY + 24f * s, accent);
                text(ctx, "Back", sortX + 36f * s, rowY + 10f * s, bodyFont, accent);
            } else if (controller.online && controller.onlineView == LeviTunesController.VIEW_PLAYLISTS) {
                text(ctx, "+", sortX + 22f * s, rowY + 8f * s, bodyFont + 4f * s, accent);
                text(ctx, "Create", sortX + 40f * s, rowY + 10f * s, bodyFont, accent);
            } else if (controller.online) {
                iconSearch(ctx, sortX + 22f * s, rowY + 18f * s, 0.6f * s, accent, raisedC);
                textFlow(ctx, controller.onlineState == LeviTunesController.STATE_BUSY ? "Searching" : "Search",
                        sortX + 38f * s, rowY + 10f * s, bodyFont, sortW - 44f * s, accent);
            } else {
                iconSort(ctx, sortX + 18f * s, rowY + 19f * s, 0.6f * s, mutedC);
                String sortText = controller.sortMode == 0 ? "Custom"
                        : (controller.sortMode == 1 ? "Title A-Z" : "Artist A-Z");
                textFlow(ctx, sortText, sortX + 34f * s, rowY + 10f * s, bodyFont, sortW - 40f * s, softC);
            }
        }

        // --- song list ------------------------------------------------------------
        float listX = px + LIST_X * s, listY = py + LIST_Y * s;
        float listW = LIST_W * s, listH = LIST_H * s;
        float rowW = (LIST_W - GUTTER) * s;
        inset(ctx, px + 10f * s, listY - 5f * s, (LIST_W + 8f) * s, listH + 10f * s, 16f * s, s, insetC);
        drawNowCard(ctx, px, py, s, bodyFont, smallFont);

        float viewTop = listY, viewBottom = listY + listH;
        int firstRow = Math.max(0, (int) (scrollPx / ROW_PITCH));
        int rows = rowCount();

        ctx.enableScissor((int) Math.floor(listX), (int) Math.floor(viewTop),
                (int) Math.ceil(listX + listW), (int) Math.ceil(viewBottom));
        if (!controller.showLyrics && !controller.online) {
            int count = controller.visibleCount();
            drawLocalRows(ctx, listX, listY, rowW, s, firstRow, Math.min(count, firstRow + 8),
                    viewTop, viewBottom, snap, bodyFont, smallFont);
        } else if (!controller.showLyrics && controller.online) {
            drawOnlineRows(ctx, listX, listY, rowW, s, firstRow,
                    Math.min(controller.onlineItems.size(), firstRow + 8),
                    viewTop, viewBottom, snap, bodyFont, smallFont);
        }
        ctx.disableScissor();

        // Lyrics / empty states / scrollbar.
        if (controller.showLyrics) {
            drawLyricsView(ctx, listX, listY, listW, listH, s, snap, bodyFont, smallFont);
        } else if (controller.online && rows == 0) {
            drawOnlineEmpty(ctx, listX, listY, listW, s, bodyFont, smallFont);
        } else if (!controller.online && controller.visibleCount() == 0) {
            String headline = controller.scanning ? "Scanning music folders..."
                    : (!controller.searchText.isEmpty() ? "No matching songs" : "No audio found");
            String detail = !controller.searchText.isEmpty() ? "Try another search"
                    : "Use IMPORT to add songs";
            textCenteredBox(ctx, listX, listY + 62f * s, listW, 30f * s, bodyFont + 2f * s, headline, softC);
            textCenteredBox(ctx, listX, listY + 96f * s, listW, 24f * s, smallFont, detail, mutedC);
        } else if (!controller.showLyrics && maxScroll() > 0.5f) {
            float thumbH = scrollThumbH();
            float thumbY = scrollThumbY();
            rrect(ctx, listX + listW - 7f * s, listY + thumbY * s, 4f * s, thumbH * s, 2f * s,
                    (sbDrag || scrolling || flingVel != 0f) ? accent : dimC);
        }

        // --- player strip ----------------------------------------------------------
        drawPlayer(ctx, px, py, pw, ph, s, snap, onlineNow, bodyFont, smallFont);

        // --- popup menu ------------------------------------------------------------
        if (controller.menuOpen && !controller.menuEntries.isEmpty()) drawMenu(ctx, px, py, pw, ph, s, bodyFont, smallFont);

        // The screen is a true overlay: no background dim/blur is drawn.
    }


    /** Right column: cover, title, artist and the next songs in the queue. */
    private void drawNowCard(GuiGraphics ctx, float px, float py, float s, float bodyFont, float smallFont) {
        AudioEngine.Snapshot snap = controller.engine().snapshot();
        boolean onlineNow = snap.hasMedia && snap.path.startsWith("yt:");
        int selected = controller.selectedGlobalIndex();
        MusicTrack track = onlineNow ? null : (selected >= 0 ? controller.library().track(selected) : null);
        String title = onlineNow ? (controller.onlinePlay.title == null ? "" : controller.onlinePlay.title)
                : (track != null ? track.displayTitle() : "Choose a song");
        if (title.isEmpty()) title = "YouTube Music";
        String artist = onlineNow
                ? (controller.onlinePlay.artist == null || controller.onlinePlay.artist.isEmpty()
                ? "YouTube Music" : controller.onlinePlay.artist)
                : (track != null && !track.displayArtist().isEmpty() ? track.displayArtist() : "LeviTunes");

        float cx0 = px + CARD_X * s, cy0 = py + CARD_Y * s, cw0 = CARD_W * s, ch0 = CARD_H * s;
        inset(ctx, cx0, cy0, cw0, ch0, 18f * s, s, insetC);

        float art = 164f * s;
        float ax = cx0 + (cw0 - art) * 0.5f, ay = cy0 + 14f * s;
        CoverService.CoverInfo ci = null;
        if (onlineNow) ci = controller.covers().thumbCover(controller.onlinePlay.id, controller.onlinePlay.thumb);
        else if (track != null) ci = controller.covers().localCover(track);
        if (coverReady(ci)) {
            drawCover(ctx, ax, ay, art, art, ci);
        } else {
            int tile = trackAccent(title);
            rrect(ctx, ax, ay, art, art, 16f * s, tile);
            circle(ctx, ax + art * 0.5f, ay + art * 0.5f, art * 0.32f, dark ? 0xCC101010 : 0xCCFFFFFF);
            circle(ctx, ax + art * 0.5f, ay + art * 0.5f, art * 0.09f, tile);
            circle(ctx, ax + art * 0.5f, ay + art * 0.5f, art * 0.04f, dark ? 0xFF101010 : 0xFFFFFFFF);
        }
        float tx = cx0 + 16f * s, tw = cw0 - 32f * s;
        textFlow(ctx, title, tx, cy0 + 188f * s, bodyFont + 2f * s, tw, textC);
        textFlow(ctx, artist, tx, cy0 + 210f * s, smallFont + 1f * s, tw, mutedC);

        text(ctx, "UP NEXT", tx, cy0 + 238f * s, smallFont - 1f * s, dimC);
        if (controller.queue.isEmpty()) {
            textFlow(ctx, "Nothing queued", tx, cy0 + 254f * s, smallFont, tw, mutedC);
        } else {
            int shown = Math.min(2, controller.queue.size());
            for (int i = 0; i < shown; i++) {
                YtItem q = controller.queue.get(i);
                String line = (q.title == null || q.title.isEmpty()) ? "Untitled" : q.title;
                textFlow(ctx, line, tx, cy0 + (254f + i * 18f) * s, smallFont, tw, i == 0 ? softC : mutedC);
            }
            if (controller.queue.size() > shown)
                text(ctx, "+" + (controller.queue.size() - shown) + " more", tx, cy0 + 280f * s,
                        smallFont - 1f * s, dimC);
        }
    }

    private void drawLocalRows(GuiGraphics ctx, float listX, float listY, float rowW, float s,
                               int first, int end, float viewTop, float viewBottom,
                               AudioEngine.Snapshot snap, float bodyFont, float smallFont) {
        boolean isPlaying = snap.playing;
        int selected = controller.selectedGlobalIndex();
        MusicLibrary lib = controller.library();
        for (int index = first; index < end; index++) {
            float top = listY + (index * ROW_PITCH - scrollPx) * s;
            if (top >= viewBottom) break;
            float bottom = top + ROW_H * s;
            if (bottom <= viewTop) continue;
            MusicTrack track = controller.visibleTrack(index);
            if (track == null) continue;
            boolean full = top >= viewTop - 0.01f && bottom <= viewBottom + 0.01f;
            boolean selectedRow = index == selected;
            boolean pressed = pressedControl == C_ROW_BASE + index;
            if (pressed || selectedRow)
                rrect(ctx, listX, top, rowW, ROW_H * s, 12f * s, pressed ? hoverC : selC);
            if (!full) continue;
            if (selectedRow) rrect(ctx, listX + 1f * s, top + 10f * s, 3f * s, 24f * s, 1.5f * s, accent);
            CoverService.CoverInfo ci = controller.covers().localCover(track);
            boolean hasCover = coverReady(ci);
            if (hasCover) drawCover(ctx, listX + 10f * s, top + 4f * s, 36f * s, 36f * s, ci);
            if (selectedRow && isPlaying) {
                if (hasCover) rrect(ctx, listX + 10f * s, top + 4f * s, 36f * s, 36f * s, 4f * s, 0xA0000000);
                for (int bar = 0; bar < 3; bar++) {
                    float height = (5f + barLevel(bar) * 14f) * s;
                    rrect(ctx, listX + (14 + bar * 6) * s, top + 30f * s - height, 3.5f * s, height,
                            1.5f * s, accent);
                }
            } else if (!hasCover) {
                textCenteredBox(ctx, listX + 4f * s, top, 34f * s, ROW_H * s, smallFont,
                        String.valueOf(index + 1), selectedRow ? accent : dimC);
            }
            float textX = listX + (hasCover ? 52f : 46f) * s;
            float textW = rowW - (hasCover ? 106f : 100f) * s;
            textFlow(ctx, track.displayTitle(), textX, top + 6f * s, bodyFont, textW,
                    selectedRow ? accent : textC);
            textFlow(ctx, track.displayArtist(), textX, top + 25f * s, smallFont, textW, mutedC);
            boolean fav = controller.store().inFavourites(track.path);
            drawRowDots(ctx, listX + rowW - 24f * s, top, s,
                    pressedControl == C_ROW_MENU_BASE + index, fav ? accent : mutedC);
        }
    }

    private CoverService.CoverInfo coverForItem(YtItem item) {
        if (item == null) return null;
        if (item.kind == LeviTunesController.KIND_LOCAL) {
            int gi = controller.library().globalIndexForPath(item.id);
            MusicTrack t = gi >= 0 ? controller.library().track(gi) : null;
            return t == null ? null : controller.covers().localCover(t);
        }
        return controller.covers().thumbCover(item.id, item.thumb);
    }

    private void drawOnlineRows(GuiGraphics ctx, float listX, float listY, float rowW, float s,
                                int first, int end, float viewTop, float viewBottom,
                                AudioEngine.Snapshot snap, float bodyFont, float smallFont) {
        boolean isPlaying = snap.playing;
        List<YtItem> items = controller.onlineItems;
        for (int index = first; index < end && index < items.size(); index++) {
            float top = listY + (index * ROW_PITCH - scrollPx) * s;
            if (top >= viewBottom) break;
            float bottom = top + ROW_H * s;
            if (bottom <= viewTop) continue;
            YtItem item = items.get(index);
            boolean isSong = item.kind == LeviTunesController.KIND_SONG || item.kind == LeviTunesController.KIND_LOCAL;
            boolean full = top >= viewTop - 0.01f && bottom <= viewBottom + 0.01f;
            boolean selectedRow = isSong && controller.itemIsPlaying(item);
            boolean loadingRow = isSong && item.kind == LeviTunesController.KIND_SONG
                    && snap.hasMedia && snap.loading && snap.path.equals("yt:" + item.id);
            boolean pressed = pressedControl == C_ROW_BASE + index;
            if (pressed || selectedRow || loadingRow)
                rrect(ctx, listX, top, rowW, ROW_H * s, 12f * s, pressed ? hoverC : selC);
            if (!full) continue;
            if (selectedRow) rrect(ctx, listX + 1f * s, top + 10f * s, 3f * s, 24f * s, 1.5f * s, accent);
            CoverService.CoverInfo ci = item.kind == LeviTunesController.KIND_LOCAL
                    ? coverForItem(item) : coverForItem(item);
            boolean hasCover = coverReady(ci);
            float textX = listX + (hasCover ? 52f : 46f) * s;
            float textW = rowW - (hasCover ? 106f : 100f) * s;
            if (hasCover) drawCover(ctx, listX + 10f * s, top + 4f * s, 36f * s, 36f * s, ci);
            if (selectedRow && isPlaying) {
                if (hasCover) rrect(ctx, listX + 10f * s, top + 4f * s, 36f * s, 36f * s, 4f * s, 0xA0000000);
                for (int bar = 0; bar < 3; bar++) {
                    float height = (5f + barLevel(bar) * 14f) * s;
                    rrect(ctx, listX + (14 + bar * 6) * s, top + 30f * s - height, 3.5f * s, height,
                            1.5f * s, accent);
                }
            } else if (!hasCover) {
                String number;
                if (item.kind == LeviTunesController.KIND_ALBUM) number = "ALB";
                else if (item.kind == LeviTunesController.KIND_YT_LIST) number = "PL";
                else if (item.kind == LeviTunesController.KIND_PLAYLIST_ROW) {
                    number = item.seconds == 0 ? "FAV"
                            : controller.store().isLive(item.seconds) ? "LIVE" : "PL";
                } else number = String.valueOf(index + 1);
                textCenteredBox(ctx, listX + 4f * s, top, 34f * s, ROW_H * s, smallFont, number,
                        (selectedRow || loadingRow || !isSong) ? accent : dimC);
            }
            textFlow(ctx, item.title == null || item.title.isEmpty() ? "Untitled" : item.title,
                    textX, top + 6f * s, bodyFont, textW,
                    (selectedRow || loadingRow) ? accent : textC);
            String meta;
            if (isSong) {
                if (item.seconds > 0)
                    meta = item.artist + "  -  " + (item.seconds / 60) + ":" + String.format("%02d", item.seconds % 60);
                else meta = item.artist == null ? "" : item.artist;
            } else if (item.kind == LeviTunesController.KIND_PLAYLIST_ROW) {
                meta = item.artist == null ? "" : item.artist;
            } else if (item.seconds > 0) {
                meta = item.artist + "  -  " + item.seconds + " tracks";
            } else {
                meta = item.artist == null ? "" : item.artist;
            }
            textFlow(ctx, meta, textX, top + 25f * s, smallFont, textW, mutedC);
            boolean fav = isSong && controller.store().inFavourites(item.id);
            drawRowDots(ctx, listX + rowW - 24f * s, top, s,
                    pressedControl == C_ROW_MENU_BASE + index, fav ? accent : mutedC);
        }
    }

    private void drawLyricsView(GuiGraphics ctx, float listX, float listY, float listW, float listH,
                                float s, AudioEngine.Snapshot snap, float bodyFont, float smallFont) {
        float lx = listX + listW * 0.5f;
        float lw = listW - 48f * s;
        float cy = listY + listH * 0.5f;
        text(ctx, "LYRICS", listX + 14f * s, listY + 2f * s, smallFont, mutedC);
        String message = null;
        if (!snap.hasMedia) message = "Play a song to see its lyrics";
        else if (controller.lyricsState == LeviTunesController.STATE_BUSY
                || controller.lyricsState == LeviTunesController.STATE_IDLE) message = "Loading lyrics...";
        else if (controller.lyrics.isEmpty())
            message = controller.lyricsMessage.isEmpty() ? "No synced lyrics found" : controller.lyricsMessage;
        if (message != null) {
            UiDraw.drawLyricLine(ctx, tr, lx, cy - 10f * s, bodyFont + 2f * s, message, lw, op(softC), false);
            return;
        }
        List<LyricsService.Line> lines = controller.lyrics;
        int current = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).timeMs <= snap.positionMs + 200) current = i;
            else break;
        }
        for (int offset = -2; offset <= 2; offset++) {
            int index = current + offset;
            if (index < 0 || index >= lines.size()) continue;
            boolean now = offset == 0;
            float size = now ? bodyFont + 5f * s : bodyFont + 1f * s;
            int color = now ? accent : (Math.abs(offset) == 1 ? softC : dimC);
            UiDraw.drawLyricLine(ctx, tr, lx, cy + offset * 36f * s - size * 0.5f, size,
                    lines.get(index).text, lw, op(color), false);
        }
    }

    private void drawOnlineEmpty(GuiGraphics ctx, float listX, float listY, float listW, float s,
                                 float bodyFont, float smallFont) {
        boolean inList = controller.onlineView == LeviTunesController.VIEW_LIST;
        String headline = controller.onlineFilter == 1 ? "Search albums"
                : controller.onlineFilter == 2 ? "Search playlists" : "Search YouTube Music";
        String detail = controller.onlineFilter == 0
                ? "Type a song or artist, then tap Search"
                : "Type a name or paste a link, then tap Search";
        if (controller.onlineView == LeviTunesController.VIEW_PLAYLISTS) {
            headline = "No playlists yet";
            detail = "Type a name (or paste a YouTube playlist link), then tap Create";
        } else if (controller.onlineState == LeviTunesController.STATE_BUSY) {
            headline = inList ? "Loading playlist..." : "Searching...";
            detail = "";
        } else if (controller.onlineState == LeviTunesController.STATE_FAILED) {
            headline = inList ? "Could not load playlist" : "Search failed";
            detail = controller.onlineStatus;
        } else if (controller.onlineState == LeviTunesController.STATE_DONE) {
            headline = inList ? "This playlist is empty" : "No results";
            detail = inList ? "Add songs with the ... menu on any song" : "Try another search";
        } else if (!controller.onlineStatus.isEmpty()) {
            headline = "Online unavailable";
            detail = controller.onlineStatus;
        }
        textCenteredBox(ctx, listX, listY + 62f * s, listW, 30f * s, bodyFont + 2f * s, headline, softC);
        textFlow(ctx, detail, listX + 24f * s, listY + 98f * s, smallFont, listW - 48f * s, mutedC);
    }

    private void drawPlayer(GuiGraphics ctx, float px, float py, float pw, float ph, float s,
                            AudioEngine.Snapshot snap, boolean onlineNow,
                            float bodyFont, float smallFont) {
        float stripX = px + PLAYER_X * s, stripY = py + PLAYER_Y * s;
        if (glass) rrect(ctx, stripX, stripY, PLAYER_W * s, PLAYER_H * s, 18f * s,
                dark ? 0x58000000 : 0x18000000);
        raised(ctx, stripX, stripY, PLAYER_W * s, PLAYER_H * s, 18f * s, s, raisedC);

        int selected = controller.selectedGlobalIndex();
        MusicTrack selectedTrack = onlineNow ? null : (selected >= 0 ? controller.library().track(selected) : null);
        String songTitle = onlineNow ? (controller.onlinePlay.title == null ? "" : controller.onlinePlay.title)
                : (selectedTrack != null ? selectedTrack.displayTitle() : "Choose a song");
        if (songTitle.isEmpty()) songTitle = "YouTube Music";
        String artist = onlineNow
                ? (controller.onlinePlay.artist == null || controller.onlinePlay.artist.isEmpty()
                ? "YouTube Music" : controller.onlinePlay.artist)
                : (selectedTrack != null && !selectedTrack.displayArtist().isEmpty()
                ? selectedTrack.displayArtist() : "LeviTunes");

        float artX = stripX + 10f * s, artY = stripY + 9f * s, artSize = 44f * s;
        CoverService.CoverInfo nowCover = null;
        if (onlineNow) nowCover = controller.covers().thumbCover(controller.onlinePlay.id, controller.onlinePlay.thumb);
        else if (selectedTrack != null) nowCover = controller.covers().localCover(selectedTrack);
        if (coverReady(nowCover)) {
            drawCover(ctx, artX, artY, artSize, artSize, nowCover);
        } else {
            int tile = trackAccent(songTitle);
            rrect(ctx, artX, artY, artSize, artSize, 10f * s, tile);
            circle(ctx, artX + 22f * s, artY + 22f * s, 15f * s, dark ? 0xCC101010 : 0xCCFFFFFF);
            circle(ctx, artX + 22f * s, artY + 22f * s, 4.5f * s, tile);
            circle(ctx, artX + 22f * s, artY + 22f * s, 2f * s, dark ? 0xFF101010 : 0xFFFFFFFF);
        }

        boolean saveShown = onlineNow;
        textFlow(ctx, songTitle, stripX + 64f * s, stripY + 9f * s, bodyFont + 1f * s,
                (saveShown ? 176f : 226f) * s, textC);
        if (saveShown) {
            String id = controller.onlinePlay.id == null ? "" : controller.onlinePlay.id;
            String label;
            int labelColor = accent;
            if (controller.downloadActiveFor(id)) {
                int p = Math.max(0, controller.downloadPercent);
                label = p + "%";
                labelColor = mutedC;
            } else if (!controller.downloadedPath(id).isEmpty()) {
                label = "SAVED";
                labelColor = dimC;
            } else {
                label = "SAVE";
            }
            text(ctx, label, stripX + 246f * s, stripY + 10f * s, smallFont - 1f * s, labelColor);
        }
        textFlow(ctx, artist, stripX + 64f * s, stripY + 31f * s, smallFont, 176f * s, mutedC);
        text(ctx, "LYRICS", stripX + 246f * s, stripY + 33f * s, smallFont - 1f * s,
                controller.showLyrics ? accent : dimC);

        // RADIO switch + queue count.
        boolean radioOn = cfg.autoRadio;
        text(ctx, "RADIO", px + (CTRL_CX[0] - 12f) * s, stripY + 1f * s, smallFont - 1f * s,
                pressedControl == C_RADIO || radioOn ? accent : dimC);
        if (!controller.queue.isEmpty())
            text(ctx, String.valueOf(controller.queue.size()), px + (CTRL_CX[0] + 44f) * s,
                    stripY + 1f * s, smallFont - 1f * s, mutedC);

        // Transport circles.
        final int[] ids = { C_SHUFFLE, C_PREV, C_PLAY, C_NEXT, C_LOOP };
        float controlY = py + CTRL_CY * s;
        boolean shuffleOn = cfg.shuffleEnabled;
        int loopMode = cfg.loopMode;
        for (int i = 0; i < 5; i++) {
            float cx = px + CTRL_CX[i] * s;
            float r = CTRL_R[i] * s;
            boolean pressed = pressedControl == ids[i];
            boolean active = (ids[i] == C_SHUFFLE && shuffleOn) || (ids[i] == C_LOOP && loopMode != 0);
            if (ids[i] == C_PLAY) {
                if (glass) {
                    circle(ctx, cx, controlY, r + 5f * s, 0x1A000000 | (accent & 0x00FFFFFF));
                    circle(ctx, cx, controlY, r + 2.5f * s, 0x30000000 | (accent & 0x00FFFFFF));
                }
                circle(ctx, cx + 1f * s, controlY + 2.5f * s, r, glass ? 0x30000000 : edgeDark);
                circle(ctx, cx, controlY, r, pressed ? accentDn : accent);
            } else if (pressed) {
                circle(ctx, cx, controlY, r, insetC);
            } else if (active) {
                circle(ctx, cx, controlY, r, accentSoft);
            }
        }
        drawShuffle(ctx, px + CTRL_CX[0] * s, controlY, 0.7f * s, shuffleOn ? accent : softC);
        drawPrev(ctx, px + CTRL_CX[1] * s, controlY, 0.72f * s, softC);
        drawPlayPause(ctx, px + CTRL_CX[2] * s, controlY, 0.85f * s, snap.playing, onAccent);
        drawNext(ctx, px + CTRL_CX[3] * s, controlY, 0.72f * s, softC);
        drawLoop(ctx, px + CTRL_CX[4] * s, controlY, 0.7f * s, loopMode, loopMode != 0 ? accent : softC);

        // Seek bar.
        float barY = py + (PLAYER_Y + 62f) * s;
        float seekX = px + SEEK_X * s, seekW = SEEK_W * s;
        float progress = snap.durationMs > 0 ? TextUtilClamp.clamp((float) snap.positionMs / snap.durationMs, 0f, 1f) : 0f;
        text(ctx, formatTime(snap.positionMs), stripX + 10f * s, barY - 7f * s, smallFont, mutedC);
        text(ctx, formatTime(snap.durationMs), seekX + seekW + 8f * s, barY - 7f * s, smallFont, mutedC);
        rrect(ctx, seekX, barY - 2f * s, seekW, 4f * s, 2f * s, insetC);
        if (progress > 0f)
            rrect(ctx, seekX, barY - 2f * s, Math.max(4f * s, seekW * progress), 4f * s, 2f * s, accent);
        if (glass)
            circle(ctx, seekX + seekW * progress, barY,
                    (pressedControl == C_SEEK ? 11f : 8.5f) * s, 0x30000000 | (accent & 0x00FFFFFF));
        circle(ctx, seekX + seekW * progress, barY,
                (pressedControl == C_SEEK ? 7f : 5f) * s, textC);

        // Volume.
        float volume = TextUtilClamp.clamp(cfg.volumePercent / 100f, 0f, 1f);
        float volX = px + VOL_X * s, volW = VOL_W * s;
        drawVolumeIcon(ctx, px + MUTE_CX * s, barY, 0.7f * s, cfg.volumePercent == 0,
                pressedControl == C_MUTE ? accent : mutedC);
        rrect(ctx, volX, barY - 2f * s, volW, 4f * s, 2f * s, insetC);
        if (volume > 0f)
            rrect(ctx, volX, barY - 2f * s, volW * volume, 4f * s, 2f * s,
                    pressedControl == C_VOLUME ? accent : softC);
        circle(ctx, volX + volW * volume, barY,
                (pressedControl == C_VOLUME ? 6f : 4f) * s, textC);
    }

    private void drawMenu(GuiGraphics ctx, float px, float py, float pw, float ph, float s,
                          float bodyFont, float smallFont) {
        float[] m = menuGeometry(px, py, ph, s);
        float mx = m[0], my = m[1], mw = m[2], mh = m[3];
        rrect(ctx, mx + 2f * s, my + 4f * s, mw, mh, 14f * s, dark ? 0x66000000 : 0x33000000);
        raised(ctx, mx, my, mw, mh, 14f * s, s, menuC);
        float itemTop = my + 4f * s;
        if (controller.menuMode == 1) {
            text(ctx, "ADD TO PLAYLIST", mx + 14f * s, my + 8f * s, smallFont, mutedC);
            itemTop += 22f * s;
        }
        for (int i = 0; i < controller.menuEntries.size(); i++) {
            float iy = itemTop + i * 34f * s;
            if (pressedControl == C_MENU_ITEM_BASE + i)
                rrect(ctx, mx + 4f * s, iy, mw - 8f * s, 34f * s, 10f * s, hoverC);
            LeviTunesController.MenuEntry e = controller.menuEntries.get(i);
            int color = e.action == LeviTunesController.MA_DELETE ? 0xFFEB5757
                    : (e.action == LeviTunesController.MA_FAV
                    || e.action == LeviTunesController.MA_NEW_PLAYLIST) ? accent : textC;
            textFlow(ctx, e.label, mx + 16f * s, iy + 9f * s, bodyFont, mw - 32f * s, color);
        }
    }
}
