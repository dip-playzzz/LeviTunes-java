package com.levitunes.ui;

import com.levitunes.LeviTunesMod;
import com.levitunes.config.ConfigManager;
import com.levitunes.core.LeviTunesController;
import com.levitunes.library.MusicLibrary;
import com.levitunes.util.TextUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Settings screen with the full v1.12.4 option set (same order and ranges as
 * NativeMusicUi::initializeSettingsEntries) plus built-in Stop Playback and
 * Import Songs buttons, so Mod Menu is optional.
 */
public final class SettingsScreen extends Screen {
    private static final int ROW_H = 38;

    private static final int SLIDER = 0, TOGGLE = 1, RADIO = 2, COLOR = 3, BUTTON = 4;
    private static final int[] TYPES = {
            SLIDER, SLIDER, SLIDER, RADIO, SLIDER,
            TOGGLE, RADIO, RADIO, COLOR, RADIO, BUTTON, BUTTON, TOGGLE, BUTTON
    };
    private static final String[] LABELS = {
            "Volume", "UI Opacity", "UI Scale", "UI Mode",
            "Library Limit", "Show Lyrics On Screen",
            "Lyrics Style", "World Lyrics Color", "World Custom Color", "UI Style",
            "Stop Playback", "Import Songs", "World Lyrics Glow", "Font"
    };
    private static final String[][] OPTIONS = new String[14][];
    static {
        OPTIONS[3] = new String[] { "System", "Dark", "Light" };
        OPTIONS[6] = new String[] { "Normal", "3D", "World" };
        OPTIONS[7] = new String[] { "Mint", "Rainbow", "Custom" };
        OPTIONS[9] = new String[] { "Classic", "Glass", "Blur" };
    }

    private final Screen parent;
    private final LeviTunesController controller;
    private float scroll;
    private float k = 1f;          // card scale (the card is laid out in "design" units)
    private boolean sbDrag;
    private float sbGrab;
    // touch scrolling: 0 = pending tap, 1 = scrolling, 2 = dragging a slider
    private boolean touching;
    private int touchMode;
    private float downX, downY, downScroll, lastTouchY, touchVel, flingVel;
    private long lastTouchMs, lastFlingMs;
    private int dragSlider = -1;
    private boolean colorFocused;
    private String colorEdit = "";
    private boolean importing;

    // layout computed during render
    private float cx, cy, cw, ch, bodyTop, bodyBottom;

    public SettingsScreen(Screen parent) {
        super(Component.literal("LeviTunes Settings"));
        this.parent = parent;
        this.controller = LeviTunesMod.controller();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        Minecraft mc = Minecraft.getInstance();
        mc.setScreen(parent);
    }

    private ConfigManager.Config cfg() {
        return controller.config().config();
    }

    private void computeLayout() {
        Minecraft mc = Minecraft.getInstance();
        float sw = mc.getWindow().getGuiScaledWidth();
        float sh = mc.getWindow().getGuiScaledHeight();
        // Scale the whole card down on small screens (phones use a big GUI scale).
        k = Math.max(0.40f, Math.min(1f, Math.min((sw - 12f) / 420f, (sh - 12f) / 300f)));
        float dw = sw / k, dh = sh / k;
        cw = Math.max(200f, Math.min(520f, dw - 16f));
        ch = Math.max(160f, Math.min(470f, dh - 16f));
        cx = (dw - cw) * 0.5f;
        cy = (dh - ch) * 0.5f;
        bodyTop = cy + 56f;
        bodyBottom = cy + ch - 10f;
    }

    private float maxScroll() {
        return Math.max(0f, TYPES.length * ROW_H + 8f - (bodyBottom - bodyTop));
    }

    private int sliderMin(int row) {
        return switch (row) {
            case 0 -> 0;
            case 1 -> 20;
            case 2 -> 40;
            default -> 1;
        };
    }

    private int sliderMax(int row) {
        return switch (row) {
            case 0, 1 -> 100;
            case 2 -> 150;
            default -> 1024;
        };
    }

    private int sliderValue(int row) {
        ConfigManager.Config c = cfg();
        return switch (row) {
            case 0 -> c.volumePercent;
            case 1 -> c.uiOpacityPercent;
            case 2 -> c.uiScalePercent;
            default -> c.maxTracks;
        };
    }

    private void setSliderValue(int row, int value) {
        int v = Math.max(sliderMin(row), Math.min(sliderMax(row), value));
        if (v == sliderValue(row)) return;
        switch (row) {
            case 0 -> controller.setVolumePercent(v);
            case 1 -> controller.config().setUiOpacityPercent(v);
            case 2 -> controller.config().setUiScalePercent(v);
            default -> controller.config().setMaxTracks(v);
        }
    }

    private float[] sliderTrack() {
        // Track spans the right part of the row.
        float x1 = cx + cw * 0.46f;
        float x2 = cx + cw - 56f;
        return new float[] { x1, x2 };
    }

    private void setSliderFromMouse(int row, double mx) {
        float[] t = sliderTrack();
        float frac = (float) ((mx - t[0]) / Math.max(1f, t[1] - t[0]));
        frac = Math.max(0f, Math.min(1f, frac));
        int min = sliderMin(row), max = sliderMax(row);
        setSliderValue(row, Math.round(min + frac * (max - min)));
    }

    private String[] radioLabels(int row) {
        String[] o = OPTIONS[row];
        return o == null ? new String[0] : o;
    }

    private int radioValue(int row) {
        ConfigManager.Config c = cfg();
        return switch (row) {
            case 3 -> c.uiMode;
            case 6 -> c.lyricsStyle;
            case 7 -> c.worldColorMode;
            case 9 -> c.uiStyle;
            default -> 0;
        };
    }

    private void setRadioValue(int row, int value) {
        if (value == radioValue(row)) return;
        switch (row) {
            case 3 -> controller.config().setUiMode(value);
            case 6 -> controller.config().setLyricsStyle(value);
            case 7 -> controller.config().setWorldColorMode(value);
            case 9 -> controller.config().setUiStyle(value);
        }
    }

    private boolean toggleValue(int row) {
        ConfigManager.Config c = cfg();
        return switch (row) {
            case 5 -> c.showLyricsOverlay;
            default -> c.worldGlow;
        };
    }

    private void setToggleValue(int row, boolean v) {
        switch (row) {
            case 5 -> controller.config().setShowLyricsOverlay(v);
            default -> controller.config().setWorldGlow(v);
        }
    }

    private String hexColor() {
        return String.format(Locale.ROOT, "#%06X", cfg().worldColorRgb & 0xFFFFFF);
    }

    /** Option chip bounds within a row. */
    private float[][] chipBounds(int row, float rowY) {
        String[] labels = radioLabels(row);
        Minecraft mc = Minecraft.getInstance();
        float[] widths = new float[labels.length];
        float total = 0f;
        for (int i = 0; i < labels.length; i++) {
            widths[i] = Math.max(48f, UiDraw.width(mc.font, labels[i], 9f) + 22f);
            total += widths[i] + (i > 0 ? 5f : 0f);
        }
        float x = cx + cw - 16f - total;
        float y = rowY + (ROW_H - 24f) * 0.5f;
        float[][] out = new float[labels.length][4];
        for (int i = 0; i < labels.length; i++) {
            out[i] = new float[] { x, y, widths[i], 24f };
            x += widths[i] + 5f;
        }
        return out;
    }

    // ---- input -----------------------------------------------------------------

    private float sbThumbH() {
        float visible = bodyBottom - bodyTop;
        float content = TYPES.length * ROW_H + 8f;
        return Math.max(28f, visible * visible / content);
    }

    private float sbThumbY() {
        float visible = bodyBottom - bodyTop;
        float ms = maxScroll();
        return bodyTop + (visible - sbThumbH()) * (ms > 0f ? scroll / ms : 0f);
    }

    private void sbSetFromThumbTop(float thumbTop) {
        float room = (bodyBottom - bodyTop) - sbThumbH();
        if (room <= 0f) return;
        float frac = Math.max(0f, Math.min(1f, (thumbTop - bodyTop) / room));
        scroll = frac * maxScroll();
    }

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
        computeLayout();
        mx /= k;
        my /= k;
        flingVel = 0f;
        // Scrollbar on the right edge of the body (wide, easy to grab).
        if (maxScroll() > 0.5f && mx >= cx + cw - 16f && mx <= cx + cw && my >= bodyTop && my <= bodyBottom) {
            float ty = sbThumbY(), th = sbThumbH();
            if (my >= ty && my <= ty + th) {
                sbDrag = true;
                sbGrab = (float) my - ty;
            } else {
                float page = (bodyBottom - bodyTop) * 0.9f;
                scroll = Math.max(0f, Math.min(maxScroll(), scroll + (my < ty ? -page : page)));
            }
            return true;
        }
        // Done button in the header.
        if (mx >= cx + cw - 84f && mx <= cx + cw - 16f && my >= cy + 14f && my <= cy + 42f) {
            onClose();
            return true;
        }
        if (mx < cx || mx > cx + cw || my < bodyTop || my > bodyBottom) {
            colorFocused = false;
            return true;
        }
        // The body can be dragged with a finger; a plain tap is handled on release.
        touching = true;
        touchMode = 0;
        downX = (float) mx;
        downY = (float) my;
        downScroll = scroll;
        lastTouchY = (float) my;
        lastTouchMs = System.currentTimeMillis();
        touchVel = 0f;
        return true;
    }

    private int rowAt(double my) {
        float localY = (float) my - bodyTop + scroll;
        int row = (int) Math.floor(localY / ROW_H);
        return (row < 0 || row >= TYPES.length) ? -1 : row;
    }

    private void tap(double mx, double my) {
        int row = rowAt(my);
        if (row < 0) {
            colorFocused = false;
            return;
        }
        float rowY = bodyTop + row * ROW_H - scroll;
        int type = TYPES[row];
        if (type == SLIDER) {
            float[] t = sliderTrack();
            colorFocused = false;
            if (mx >= t[0] - 14f) setSliderFromMouse(row, mx);
            return;
        }
        colorFocused = false;
        if (type == TOGGLE) {
            if (mx >= cx + cw * 0.40f) setToggleValue(row, !toggleValue(row));
        } else if (type == RADIO) {
            float[][] chips = chipBounds(row, rowY);
            for (int i = 0; i < chips.length; i++) {
                float[] c = chips[i];
                if (mx >= c[0] && mx <= c[0] + c[2] && my >= c[1] && my <= c[1] + c[3]) {
                    setRadioValue(row, i);
                    break;
                }
            }
        } else if (type == COLOR) {
            colorFocused = true;
            colorEdit = "#";
        } else if (type == BUTTON) {
            if (row == 10) {
                controller.stopPlayback();
                controller.toast("Playback stopped");
            } else if (row == 11) {
                importSongs();
            } else if (row == 13) {
                cycleFont();
            }
        }
    }

    private boolean doMouseDragged(double mx, double my, int button, double dx, double dy) {
        computeLayout();
        mx /= k;
        my /= k;
        if (sbDrag) {
            sbSetFromThumbTop((float) my - sbGrab);
            return true;
        }
        if (!touching) return false;
        float moveY = (float) my - downY, moveX = (float) mx - downX;
        if (touchMode == 0 && (Math.abs(moveY) >= 10f || Math.abs(moveX) >= 10f)) {
            // Decide by the main direction, after the pointer has moved a little.
            int row = rowAt(downY);
            boolean onSlider = row >= 0 && TYPES[row] == SLIDER && downX >= sliderTrack()[0] - 14f;
            if (onSlider && Math.abs(moveX) > Math.abs(moveY)) {
                touchMode = 2;
                dragSlider = row;
            } else {
                touchMode = 1;
            }
        }
        if (touchMode == 2) {
            setSliderFromMouse(dragSlider, mx);
        } else if (touchMode == 1) {
            long now = System.currentTimeMillis();
            long dt = now - lastTouchMs;
            if (dt >= 1) {
                float inst = -((float) my - lastTouchY) / dt;
                touchVel = 0.7f * touchVel + 0.3f * inst;
                lastTouchMs = now;
                lastTouchY = (float) my;
            }
            scroll = Math.max(0f, Math.min(maxScroll(), downScroll - moveY));
        }
        return true;
    }

    private boolean doMouseReleased(double mx, double my, int button) {
        computeLayout();
        mx /= k;
        my /= k;
        if (sbDrag) {
            sbDrag = false;
            return true;
        }
        if (!touching) return false;
        touching = false;
        dragSlider = -1;
        if (touchMode == 0) {
            tap(mx, my);
        } else if (touchMode == 1) {
            long idle = System.currentTimeMillis() - lastTouchMs;
            flingVel = idle > 90 ? 0f : Math.max(-4f, Math.min(4f, touchVel));
            lastFlingMs = System.currentTimeMillis();
        }
        touchMode = 0;
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double horizontalAmount, double verticalAmount) {
        computeLayout();
        flingVel = 0f;
        scroll = Math.max(0f, Math.min(maxScroll(), scroll - (float) verticalAmount * ROW_H));
        return true;
    }

    private boolean doKeyPressed(int keyCode, int scanCode, int modifiers) {
        if (colorFocused) {
            if (keyCode == 259) {   // backspace
                if (!colorEdit.isEmpty()) {
                    colorEdit = colorEdit.substring(0, colorEdit.length() - 1);
                }
                return true;
            }
            if (keyCode == 257 || keyCode == 256 || keyCode == 335) {
                if (colorEdit.length() == 7) controller.config().setWorldColor(colorEdit);
                colorFocused = false;
                return true;
            }
            return true;
        }
        if (keyCode == 256) {
            onClose();
            return true;
        }
        return false;
    }

    private static boolean isHexChar(char chr) {
        return (chr >= '0' && chr <= '9') || (chr >= 'a' && chr <= 'f') || (chr >= 'A' && chr <= 'F');
    }

    private boolean doCharTyped(char chr, int modifiers) {
        if (colorFocused) {
            if (colorEdit.isEmpty()) {
                if (chr == '#') colorEdit = "#";
                else if (isHexChar(chr)) colorEdit = "#" + chr;
            } else if (colorEdit.length() < 7 && isHexChar(chr)) {
                colorEdit += chr;
            }
            if (colorEdit.length() == 7) controller.config().setWorldColor(colorEdit);
            return true;
        }
        return false;
    }

    // ---- font ----------------------------------------------------------------

    private String fontButtonLabel() {
        String n = cfg().fontName;
        if (n == null || n.isEmpty()) return "Default";
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private static void copyFontsFromInbox(Path dir) {
        try {
            Files.createDirectories(dir);
            for (File f : inboxFiles()) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!f.isFile() || !(n.endsWith(".ttf") || n.endsWith(".otf"))) continue;
                Path t = dir.resolve(f.getName());
                if (Files.exists(t) && Files.size(t) == f.length()) continue;
                Files.copy(f.toPath(), t, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Throwable e) {
            LeviTunesMod.LOGGER.warn("LeviTunes: font copy failed", e);
        }
    }

    /** Default -> each font in levitunes/fonts -> Default. */
    private void cycleFont() {
        java.nio.file.Path dir = controller.config().fontsDir();
        copyFontsFromInbox(dir);
        java.util.List<String> names = CustomFont.list(dir);
        if (names.isEmpty()) {
            controller.toast("Copy .ttf or .otf files into Download/LeviTunes, then press again");
            return;
        }
        String cur = cfg().fontName == null ? "" : cfg().fontName;
        int idx = names.indexOf(cur);          // -1 = default
        String next = idx + 1 >= names.size() ? "" : names.get(idx + 1);
        if (!CustomFont.select(dir, next)) {
            controller.toast("Could not load that font");
            next = "";
            CustomFont.select(dir, "");
        }
        controller.config().setFontName(next);
    }

    // ---- import songs ------------------------------------------------------------

    /** Phone folder the user drops songs (and fonts) into; there is no file picker on Android. */
    static final Path INBOX = Path.of("/storage/emulated/0/Download/LeviTunes");

    private static File[] inboxFiles() {
        try {
            Files.createDirectories(INBOX);
        } catch (Throwable ignored) { }
        File[] list = INBOX.toFile().listFiles();
        return list == null ? new File[0] : list;
    }

    private void importSongs() {
        if (importing) {
            controller.toast("Import is already running");
            return;
        }
        importing = true;
        Thread t = new Thread(() -> {
            File[] files = inboxFiles();
            Minecraft mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> finishImport(files));
            } else {
                importing = false;
            }
        }, "LeviTunes-import");
        t.setDaemon(true);
        t.start();
    }

    private static Path uniqueTarget(Path dir, String name) {
        String base = name;
        String ext = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            base = name.substring(0, dot);
            ext = name.substring(dot);
        }
        Path target = dir.resolve(name);
        int n = 2;
        while (Files.exists(target)) {
            target = dir.resolve(base + " (" + n + ")" + ext);
            n++;
        }
        return target;
    }

    private void finishImport(File[] files) {
        importing = false;
        Path dir = controller.config().importDir();
        int copied = 0, audio = 0;
        try {
            Files.createDirectories(dir);
        } catch (Throwable ignored) { }
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (!MusicLibrary.isAudioPath(name)) continue;
            audio++;
            try {
                Path same = dir.resolve(name);
                if (Files.exists(same) && Files.size(same) == f.length()) continue;   // already imported
                Path target = uniqueTarget(dir, name);
                Files.copy(f.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
                copied++;
            } catch (Throwable e) {
                LeviTunesMod.LOGGER.warn("LeviTunes: could not import {}", name, e);
            }
        }
        if (copied > 0) {
            controller.toast("Imported " + copied + " song" + (copied == 1 ? "" : "s"));
            controller.rescan();
        } else if (audio > 0) {
            controller.toast("Songs in Download/LeviTunes are already imported");
        } else {
            controller.toast("Copy songs into Download/LeviTunes, then press again");
        }
    }

    // ---- rendering -----------------------------------------------------------------

    private int op(int color) {
        return UiDraw.opacity(color, cfg().uiOpacityPercent);
    }

    @Override
    public void render(GuiGraphics ctx, int mouseX, int mouseY, float delta) {
        if (controller == null) {
            super.render(ctx, mouseX, mouseY, delta);
            return;
        }
        computeLayout();
        if (flingVel != 0f) {
            long now = System.currentTimeMillis();
            long dt = Math.min(50L, Math.max(1L, now - lastFlingMs));
            lastFlingMs = now;
            scroll += flingVel * dt;
            flingVel *= (float) Math.pow(0.94, dt / 16.0);
            if (Math.abs(flingVel) < 0.03f || scroll <= 0f || scroll >= maxScroll()) flingVel = 0f;
        }
        scroll = Math.max(0f, Math.min(scroll, maxScroll()));
        ConfigManager.Config c = cfg();
        boolean dark = OverlayRenderer.isDark(c);
        int textC = dark ? 0xFFF2F4F8 : 0xFF1B1E25;
        int softC = dark ? 0xFFD5D9E2 : 0xFF2B303A;
        int mutedC = dark ? 0xFF8B92A3 : 0xFF5B6272;
        int accent = dark ? 0xFF52E3A4 : 0xFF12A56E;
        int onAccent = dark ? 0xFF08261A : 0xFFFFFFFF;
        int cardC = dark ? 0xFA171A20 : 0xFAF1F3F7;
        int raisedC = dark ? 0xFF21252D : 0xFFE2E6EE;
        int insetC = dark ? 0xFF15181E : 0xFFDCE0E8;
        int selC = dark ? 0xFF272C36 : 0xFFFFFFFF;
        int edgeDark = dark ? 0x99050709 : 0x33000000;
        int edgeLight = dark ? 0x12FFFFFF : 0xAAFFFFFF;
        var tr = this.font;

        // Dim the world behind the settings card.
        ctx.fill(0, 0, width, height, 0x88000000);
        final float hx = mouseX / k, hy = mouseY / k;
        ctx.pose().pushMatrix();
        ctx.pose().scale(k, k);

        UiDraw.roundRect(ctx, cx + 3, cy + 6, cw, ch, 20, dark ? 0x66000000 : 0x33000000);
        UiDraw.surface(ctx, cx, cy, cw, ch, 18, 1.5f, op(cardC), op(edgeLight));

        // Header.
        UiDraw.drawText(ctx, tr, "Settings", cx + 20, cy + 16, 20, op(textC), false);
        UiDraw.drawText(ctx, tr, "LeviTunes " + LeviTunesMod.VERSION, cx + 20, cy + 38, 10, op(mutedC), false);
        UiDraw.raised(ctx, cx + cw - 84, cy + 14, 68, 28, 12, 1f, false, op(accent),
                op(edgeDark), op(edgeLight), op(accent));
        UiDraw.drawCenteredY(ctx, tr, "Done", cx + cw - 50, cy + 28, 14, op(onAccent), false);

        // Body rows (scrollable, clipped).
        // 1.21.11: the scissor rectangle is transformed by the current matrix,
        // so it is given in the same scaled units as the drawing.
        ctx.enableScissor((int) Math.floor(cx + 4), (int) Math.floor(bodyTop),
                (int) Math.ceil(cx + cw - 4), (int) Math.ceil(bodyBottom));
        float[] track = sliderTrack();
        for (int row = 0; row < TYPES.length; row++) {
            float rowY = bodyTop + row * ROW_H - scroll;
            if (rowY + ROW_H < bodyTop - 1 || rowY > bodyBottom + 1) continue;
            boolean hover = hx >= cx + 8 && hx <= cx + cw - 8 && hy >= rowY && hy <= rowY + ROW_H
                    && hy >= bodyTop && hy <= bodyBottom;
            if (hover) UiDraw.roundRect(ctx, cx + 8, rowY, cw - 16, ROW_H, 9, op(selC));
            UiDraw.drawText(ctx, tr, LABELS[row], cx + 20,
                    rowY + ROW_H * 0.5f - 4.5f * UiDraw.scaleForSize(14), 14, op(textC), false);
            int type = TYPES[row];
            if (type == SLIDER) {
                int min = sliderMin(row), max = sliderMax(row), val = sliderValue(row);
                float frac = max > min ? (val - min) / (float) (max - min) : 0f;
                float y = rowY + ROW_H * 0.5f;
                UiDraw.roundRect(ctx, track[0], y - 2.5f, track[1] - track[0], 5, 2.5f, op(insetC));
                UiDraw.roundRect(ctx, track[0], y - 2.5f, Math.max(5, (track[1] - track[0]) * frac), 5, 2.5f, op(accent));
                UiDraw.circle(ctx, track[0] + (track[1] - track[0]) * frac, y, 6.5f, op(textC));
                UiDraw.drawTextRight(ctx, tr, String.valueOf(val), cx + cw - 16, rowY + (ROW_H - 10) * 0.5f,
                        12, op(softC), false);
            } else if (type == TOGGLE) {
                boolean on = toggleValue(row);
                float sw = 42, sh = 22;
                float x = cx + cw - 16 - sw, y = rowY + (ROW_H - sh) * 0.5f;
                UiDraw.roundRect(ctx, x, y, sw, sh, sh * 0.5f, op(on ? accent : insetC));
                float kx = on ? x + sw - sh * 0.5f : x + sh * 0.5f;
                UiDraw.circle(ctx, kx, y + sh * 0.5f, sh * 0.5f - 2.5f, op(on ? onAccent : mutedC));
            } else if (type == RADIO) {
                String[] labels = radioLabels(row);
                float[][] chips = chipBounds(row, rowY);
                int cur = radioValue(row);
                for (int i = 0; i < labels.length; i++) {
                    float[] cb = chips[i];
                    boolean selected = i == cur;
                    UiDraw.roundRect(ctx, cb[0], cb[1], cb[2], cb[3], 10, op(selected ? accent : insetC));
                    UiDraw.drawCenteredY(ctx, tr, labels[i], cb[0] + cb[2] * 0.5f, cb[1] + cb[3] * 0.5f,
                            12, op(selected ? onAccent : softC), false);
                }
            } else if (type == COLOR) {
                float y = rowY + (ROW_H - 24) * 0.5f;
                float bw = 92;
                float x = cx + cw - 16 - bw;
                int rgb = c.worldColorRgb & 0xFFFFFF;
                UiDraw.circle(ctx, x - 14, y + 12, 7, op(0xFF000000 | rgb));
                UiDraw.roundRect(ctx, x, y, bw, 24, 9, op(colorFocused ? accent : insetC));
                UiDraw.roundRect(ctx, x + 1.5f, y + 1.5f, bw - 3, 21, 8, op(insetC));
                String shown = colorFocused ? colorEdit : hexColor();
                UiDraw.drawCenteredBox(ctx, tr, x, y, bw, 24, 12, shown, op(softC));
            } else if (type == BUTTON) {
                float bw = 160, bh = 24;
                float x = cx + cw - 16 - bw, y = rowY + (ROW_H - bh) * 0.5f;
                boolean accentBtn = row == 11;
                String fontLabel = row == 13 ? fontButtonLabel() : "";
                UiDraw.raised(ctx, x, y, bw, bh, 10, 1f, false,
                        op(accentBtn ? accent : raisedC), op(edgeDark), op(edgeLight), op(accent));
                String label = row == 13 ? fontLabel
                        : row == 10 ? "Stop Playback" : (importing ? "Importing..." : "Import Songs");
                UiDraw.drawCenteredY(ctx, tr, label, x + bw * 0.5f, y + bh * 0.5f, 12,
                        op(accentBtn ? onAccent : softC), false);
            }
        }
        ctx.disableScissor();

        // Scrollbar (drag the thumb, or tap above/below it to page).
        if (maxScroll() > 0.5f) {
            UiDraw.roundRect(ctx, cx + cw - 9, bodyTop, 5, bodyBottom - bodyTop, 2.5f, op(insetC));
            UiDraw.roundRect(ctx, cx + cw - 9, sbThumbY(), 5, sbThumbH(), 2.5f,
                    op(sbDrag ? accent : mutedC));
        }
        ctx.pose().popMatrix();
    }
}
