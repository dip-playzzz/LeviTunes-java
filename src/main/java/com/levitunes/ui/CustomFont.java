package com.levitunes.ui;

import com.levitunes.LeviTunesMod;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.lwjgl.stb.STBTTFontinfo;
import org.lwjgl.stb.STBTruetype;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Optional user font (.ttf / .otf from levitunes/fonts). Glyphs are rasterised
 * with STB TrueType (bundled with Minecraft) into small textures and drawn by
 * UiDraw instead of Minecraft's font. Characters the font lacks fall back to
 * nothing (a blank), so use a font that covers your language.
 */
public final class CustomFont {
    private CustomFont() { }

    private static STBTTFontinfo info;
    private static ByteBuffer data;
    private static String loadedName = "";
    private static float ascent, descent;     // font units (unscaled)
    private static int counter;
    private static boolean needsClear;
    private static final List<Identifier> live = new ArrayList<>();
    private static final List<Identifier> dead = new ArrayList<>();
    private static final List<ByteBuffer> oldData = new ArrayList<>();
    private static final Map<Long, Glyph> glyphs = new HashMap<>();

    private static final class Glyph {
        Identifier id;
        int w, h, x0, y0;
    }

    public static boolean active() { return info != null; }
    public static String name() { return loadedName; }

    /** Names of the font files found in the folder. */
    public static List<String> list(Path dir) {
        List<String> out = new ArrayList<>();
        try (Stream<Path> st = Files.list(dir)) {
            st.filter(Files::isRegularFile).forEach(f -> {
                String n = f.getFileName().toString();
                String l = n.toLowerCase(Locale.ROOT);
                if (l.endsWith(".ttf") || l.endsWith(".otf")) out.add(n);
            });
        } catch (IOException ignored) { }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    /** Loads the named font from dir; an empty or bad name selects the default font. */
    public static synchronized boolean select(Path dir, String fileName) {
        if (fileName != null && fileName.equals(loadedName) && info != null) return true;
        unload();
        if (fileName == null || fileName.isEmpty()) return true;
        try {
            byte[] bytes = Files.readAllBytes(dir.resolve(fileName));
            ByteBuffer buf = MemoryUtil.memAlloc(bytes.length);
            buf.put(bytes).flip();
            STBTTFontinfo fi = STBTTFontinfo.malloc();
            int off = STBTruetype.stbtt_GetFontOffsetForIndex(buf, 0);
            if (off < 0 || !STBTruetype.stbtt_InitFont(fi, buf, off)) {
                fi.free();
                MemoryUtil.memFree(buf);
                LeviTunesMod.LOGGER.warn("LeviTunes: cannot read font {}", fileName);
                return false;
            }
            try (MemoryStack ms = MemoryStack.stackPush()) {
                IntBuffer a = ms.mallocInt(1), d = ms.mallocInt(1), g = ms.mallocInt(1);
                STBTruetype.stbtt_GetFontVMetrics(fi, a, d, g);
                ascent = a.get(0);
                descent = d.get(0);
            }
            data = buf;
            info = fi;
            loadedName = fileName;
            return true;
        } catch (Throwable t) {
            LeviTunesMod.LOGGER.warn("LeviTunes: font {} failed", fileName, t);
            unload();
            return false;
        }
    }

    private static void unload() {
        // Textures and memory are freed in tick(), never while a frame is being drawn.
        dead.addAll(live);
        live.clear();
        glyphs.clear();
        if (data != null) oldData.add(data);
        data = null;
        info = null;
        loadedName = "";
        needsClear = true;
    }

    /** Called between frames: frees old glyph textures (never while drawing). */
    public static synchronized void tick() {
        if (live.size() >= 3000) {          // too many cached glyphs: start over
            dead.addAll(live);
            live.clear();
            glyphs.clear();
        }
        if (!needsClear && dead.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            for (Identifier id : dead) {
                try { mc.getTextureManager().release(id); } catch (Throwable ignored) { }
            }
        }
        dead.clear();
        for (ByteBuffer b : oldData) MemoryUtil.memFree(b);
        oldData.clear();
        needsClear = false;
    }

    private static float scale(float sizePx) {
        return STBTruetype.stbtt_ScaleForPixelHeight(info, Math.max(1f, sizePx * 1.08f));
    }

    public static synchronized float width(String text, float sizePx) {
        if (info == null || text == null) return 0f;
        float sc = scale(sizePx);
        float w = 0f;
        try (MemoryStack ms = MemoryStack.stackPush()) {
            IntBuffer adv = ms.mallocInt(1), lsb = ms.mallocInt(1);
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                STBTruetype.stbtt_GetCodepointHMetrics(info, cp, adv, lsb);
                w += adv.get(0) * sc;
            }
        }
        return w;
    }

    /** Longest prefix of text that fits in maxWidth at the given size. */
    public static synchronized String fit(String text, float sizePx, float maxWidth) {
        if (info == null || text == null) return text;
        float sc = scale(sizePx);
        float w = 0f;
        try (MemoryStack ms = MemoryStack.stackPush()) {
            IntBuffer adv = ms.mallocInt(1), lsb = ms.mallocInt(1);
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                STBTruetype.stbtt_GetCodepointHMetrics(info, cp, adv, lsb);
                w += adv.get(0) * sc;
                if (w > maxWidth) return text.substring(0, i);
                i += Character.charCount(cp);
            }
        }
        return text;
    }

    private static Glyph glyph(int cp, int bakePx) {
        long key = ((long) cp << 16) | bakePx;
        Glyph g = glyphs.get(key);
        if (g != null) return g;
        g = new Glyph();
        glyphs.put(key, g);              // also caches "blank" glyphs
        float sc = STBTruetype.stbtt_ScaleForPixelHeight(info, bakePx * 1.08f);
        try (MemoryStack ms = MemoryStack.stackPush()) {
            IntBuffer x0 = ms.mallocInt(1), y0 = ms.mallocInt(1), x1 = ms.mallocInt(1), y1 = ms.mallocInt(1);
            STBTruetype.stbtt_GetCodepointBitmapBox(info, cp, sc, sc, x0, y0, x1, y1);
            int w = x1.get(0) - x0.get(0), h = y1.get(0) - y0.get(0);
            if (w <= 0 || h <= 0 || w > 256 || h > 256) return g;
            ByteBuffer bmp = MemoryUtil.memAlloc(w * h);
            try {
                STBTruetype.stbtt_MakeCodepointBitmap(info, bmp, w, h, w, sc, sc, cp);
                NativeImage img = new NativeImage(NativeImage.Format.RGBA, w, h, false);
                for (int yy = 0; yy < h; yy++) {
                    for (int xx = 0; xx < w; xx++) {
                        int a = bmp.get(yy * w + xx) & 0xFF;
                        img.setPixel(xx, yy, (a << 24) | 0x00FFFFFF);   // white; same in ARGB and ABGR
                    }
                }
                counter++;
                final String texName = "font_" + counter;
                Identifier id = Identifier.fromNamespaceAndPath("levitunes", texName);
                Minecraft.getInstance().getTextureManager().register(id,
                        new DynamicTexture(() -> "levitunes " + texName, img));
                live.add(id);
                g.id = id;
                g.w = w;
                g.h = h;
                g.x0 = x0.get(0);
                g.y0 = y0.get(0);
            } finally {
                MemoryUtil.memFree(bmp);
            }
        } catch (Throwable t) {
            LeviTunesMod.LOGGER.warn("LeviTunes: glyph {} failed", cp, t);
        }
        return g;
    }

    /** Draws text with its top-left at x,y (current matrix units). Returns the width. */
    public static synchronized float draw(GuiGraphics ctx, String text, float x, float y,
                                          float sizePx, int color) {
        if (info == null || text == null || text.isEmpty()) return 0f;
        float sc = scale(sizePx);
        float baseline = y + ascent * sc;
        // How many screen pixels one unit is, so glyphs are baked 1:1.
        float unit = ctx.pose().m00() * Minecraft.getInstance().getWindow().getGuiScale();
        int bakePx = Math.max(6, Math.min(96, Math.round(sizePx * Math.max(0.2f, unit) / 2f) * 2));
        float r = sizePx / bakePx;
        float penX = x;
        try (MemoryStack ms = MemoryStack.stackPush()) {
            IntBuffer adv = ms.mallocInt(1), lsb = ms.mallocInt(1);
            for (int i = 0; i < text.length(); ) {
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                Glyph g = glyph(cp, bakePx);
                if (g.id != null) {
                    var m = ctx.pose();
                    m.pushMatrix();
                    m.translate(penX + g.x0 * r, baseline + g.y0 * r);
                    m.scale(r, r);
                    ctx.blit(RenderPipelines.GUI_TEXTURED, g.id, 0, 0, 0f, 0f, g.w, g.h,
                            g.w, g.h, g.w, g.h, color);
                    m.popMatrix();
                }
                STBTruetype.stbtt_GetCodepointHMetrics(info, cp, adv, lsb);
                penX += adv.get(0) * sc;
            }
        }
        return penX - x;
    }
}
