package com.levitunes.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

/**
 * Small immediate-mode drawing toolkit used by the panel, overlays and
 * settings screen. Mirrors the draw command helpers of NativeMusicUi.cpp
 * (rounded rectangles, circles, triangles, lines and scaled text).
 */
public final class UiDraw {
    private UiDraw() { }

    public static final int MINT = 0xFF52E3A4;
    public static final int MINT_LIGHT = 0xFF12A56E;

    public static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((Math.max(0, Math.min(255, alpha))) << 24);
    }

    /** Scales the alpha channel of a colour by percent/100 (UI opacity). */
    public static int opacity(int color, int percent) {
        int p = Math.max(20, Math.min(100, percent));
        int a = ((color >>> 24) & 0xFF) * p / 100;
        return (color & 0x00FFFFFF) | (a << 24);
    }

    public static int mix(int from, int to, float t) {
        if (t < 0f) t = 0f;
        if (t > 1f) t = 1f;
        int a = Math.round(((from >>> 24) & 0xFF) + (((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * t);
        int r = Math.round(((from >>> 16) & 0xFF) + (((to >>> 16) & 0xFF) - ((from >>> 16) & 0xFF)) * t);
        int g = Math.round(((from >>> 8) & 0xFF) + (((to >>> 8) & 0xFF) - ((from >>> 8) & 0xFF)) * t);
        int b = Math.round((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static int scaleRgb(int color, float factor) {
        int a = (color >>> 24) & 0xFF;
        int r = Math.min(255, Math.max(0, Math.round(((color >>> 16) & 0xFF) * factor)));
        int g = Math.min(255, Math.max(0, Math.round(((color >>> 8) & 0xFF) * factor)));
        int b = Math.min(255, Math.max(0, Math.round((color & 0xFF) * factor)));
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    public static int rgb(int r, int g, int b) {
        return 0xFF000000 | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    /** Filled rounded rectangle approximated with horizontal spans. */
    public static void roundRect(GuiGraphics ctx, float x, float y, float w, float h,
                                 float radius, int color) {
        if (w <= 0f || h <= 0f || (color >>> 24) == 0) return;
        float r = Math.max(0f, Math.min(radius, Math.min(w, h) * 0.5f));
        if (r < 0.75f) {
            fill(ctx, x, y, x + w, y + h, color);
            return;
        }
        int x0 = Math.round(x), x1 = Math.round(x + w);
        int y0 = Math.round(y), y1 = Math.round(y + h);
        if (x1 <= x0 || y1 <= y0) return;
        int ri = Math.min(Math.round(r), Math.min(x1 - x0, y1 - y0) / 2);
        if (ri <= 0) { ctx.fill(x0, y0, x1, y1, color); return; }
        // Middle block (full width, no corner rounding).
        if (y1 - y0 > ri * 2) ctx.fill(x0, y0 + ri, x1, y1 - ri, color);
        for (int i = 0; i < ri; i++) {
            float dy = ri - i - 0.5f;
            float span = (float) Math.sqrt((double) ri * ri - (double) dy * dy);
            int inset = Math.max(0, Math.round(ri - span));
            int a = x0 + inset, b = x1 - inset;
            if (b > a) {
                ctx.fill(a, y0 + i, b, y0 + i + 1, color);
                ctx.fill(a, y1 - 1 - i, b, y1 - i, color);
            }
        }
    }

    public static void fill(GuiGraphics ctx, float x1, float y1, float x2, float y2, int color) {
        if (x2 <= x1 || y2 <= y1 || (color >>> 24) == 0) return;
        ctx.fill(Math.round(x1), Math.round(y1), Math.round(x2), Math.round(y2), color);
    }

    /** Rounded surface with an inset border: outer border rectangle + inner fill. */
    public static void surface(GuiGraphics ctx, float x, float y, float w, float h,
                               float radius, float border, int fill, int borderColor) {
        if (border <= 0f || (borderColor >>> 24) == 0) {
            roundRect(ctx, x, y, w, h, radius, fill);
            return;
        }
        roundRect(ctx, x, y, w, h, radius, borderColor);
        roundRect(ctx, x + border, y + border, w - border * 2f, h - border * 2f,
                Math.max(0f, radius - border), fill);
    }

    /** Soft two-layer raised button used for the Glass UI style. */
    public static void raised(GuiGraphics ctx, float x, float y, float w, float h,
                              float radius, float s, boolean glass, int face,
                              int edgeDark, int edgeLight, int accent) {
        if (glass) {
            roundRect(ctx, x + 3f * s, y + h - 1f * s, w - 6f * s, 4f * s,
                    Math.max(1f, 2f * s), 0x30000000);
            roundRect(ctx, x, y, w, h, radius, 0x46FFFFFF);
            roundRect(ctx, x + 1.2f * s, y + 1.2f * s, w - 2.4f * s, h - 2.4f * s,
                    Math.max(1f, radius - 1.2f * s), face);
            float gh = Math.min(h * 0.42f, 18f * s);
            roundRect(ctx, x + radius * 0.6f + 1.2f * s, y + 1.7f * s,
                    w - radius * 1.2f - 2.4f * s, gh, Math.min(gh * 0.5f, radius),
                    0x18FFFFFF);
            return;
        }
        roundRect(ctx, x + 2f * s, y + 3f * s, w, h, radius, edgeDark);
        roundRect(ctx, x - 1.5f * s, y - 1.5f * s, w, h, radius, edgeLight);
        roundRect(ctx, x, y, w, h, radius, face);
    }

    public static void circle(GuiGraphics ctx, float cx, float cy, float r, int color) {
        if (r <= 0f || (color >>> 24) == 0) return;
        roundRect(ctx, cx - r, cy - r, r * 2f, r * 2f, r, color);
    }

    public static void ring(GuiGraphics ctx, float cx, float cy, float r, float thickness, int color) {
        if (r <= 0f || thickness <= 0f || (color >>> 24) == 0) return;
        circle(ctx, cx, cy, r, color);
        // Caller draws the inner hole separately when needed; ring here just
        // draws the disc so it can be used over arbitrary backgrounds.
    }

    public static void triangle(GuiGraphics ctx, float x1, float y1, float x2, float y2,
                                float x3, float y3, int color) {
        if ((color >>> 24) == 0) return;
        int minY = (int) Math.floor(Math.min(y1, Math.min(y2, y3)));
        int maxY = (int) Math.ceil(Math.max(y1, Math.max(y2, y3)));
        float[] ix = new float[3];
        for (int y = minY; y <= maxY; y++) {
            float py = y + 0.5f;
            int count = 0;
            count = edgeX(x1, y1, x2, y2, py, ix, count);
            count = edgeX(x2, y2, x3, y3, py, ix, count);
            count = edgeX(x3, y3, x1, y1, py, ix, count);
            if (count >= 2) {
                float a = Math.min(ix[0], ix[1]);
                float b = Math.max(ix[0], ix[1]);
                int xa = Math.round(a), xb = Math.round(b);
                if (xb > xa) ctx.fill(xa, y, xb, y + 1, color);
            }
        }
    }

    private static int edgeX(float x1, float y1, float x2, float y2, float py, float[] out, int n) {
        float dy = y2 - y1;
        if (Math.abs(dy) < 1e-5f) return n;
        float t = (py - y1) / dy;
        if (t >= 0f && t < 1f) out[n++] = x1 + (x2 - x1) * t;
        return n;
    }

    public static void line(GuiGraphics ctx, float x1, float y1, float x2, float y2,
                            float thickness, int color) {
        if (thickness <= 0f || (color >>> 24) == 0) return;
        float dx = x2 - x1, dy = y2 - y1;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.01f) return;
        float r = thickness * 0.5f;
        float step = Math.max(0.6f, thickness * 0.4f);
        int n = Math.max(1, (int) Math.ceil(len / step));
        for (int i = 0; i <= n; i++) {
            float t = (float) i / n;
            circle(ctx, x1 + dx * t, y1 + dy * t, r, color);
        }
    }

    // ---- text ---------------------------------------------------------------

    /** Text sizes are font pixel heights like NativeMusicUi (body 14*s, small 11*s). */
    public static float scaleForSize(float sizePx) {
        return Math.max(0.35f, sizePx / 9.0f);
    }

    public static float width(Font tr, String text, float sizePx) {
        if (text == null || text.isEmpty()) return 0f;
        if (CustomFont.active()) return CustomFont.width(text, sizePx);
        return tr.width(text) * scaleForSize(sizePx);
    }

    public static float drawText(GuiGraphics ctx, Font tr, String text,
                                 float x, float y, float sizePx, int color, boolean shadow) {
        if (text == null || text.isEmpty()) return 0f;
        if (CustomFont.active()) return CustomFont.draw(ctx, text, x, y, sizePx, color);
        float k = scaleForSize(sizePx);
        var m = ctx.pose();
        m.pushMatrix();
        m.translate(x, y);
        m.scale(k, k);
        ctx.drawString(tr, text, 0, 0, color, shadow);
        m.popMatrix();
        return tr.width(text) * k;
    }

    /** Draws text cut to maxWidth pixels (no ellipsis), like addTextFlow. */
    public static float drawTextFlow(GuiGraphics ctx, Font tr, String text,
                                     float x, float y, float sizePx, float maxWidth,
                                     int color, boolean shadow) {
        if (text == null || text.isEmpty() || maxWidth <= 0f) return 0f;
        if (CustomFont.active()) {
            String c = CustomFont.fit(text, sizePx, maxWidth);
            return c.isEmpty() ? 0f : CustomFont.draw(ctx, c, x, y, sizePx, color);
        }
        float k = scaleForSize(sizePx);
        int limitAt1 = Math.max(1, (int) Math.floor(maxWidth / k));
        String cut = tr.plainSubstrByWidth(text, limitAt1);
        if (cut.isEmpty()) return 0f;
        var m = ctx.pose();
        m.pushMatrix();
        m.translate(x, y);
        m.scale(k, k);
        ctx.drawString(tr, cut, 0, 0, color, shadow);
        m.popMatrix();
        return tr.width(cut) * k;
    }

    /** Longest start of text that fits maxWidth (works with either font). */
    public static String fitText(Font tr, String text, float sizePx, float maxWidth) {
        if (CustomFont.active()) return CustomFont.fit(text, sizePx, maxWidth);
        int limitAt1 = Math.max(1, (int) Math.floor(maxWidth / scaleForSize(sizePx)));
        return tr.plainSubstrByWidth(text, limitAt1);
    }

    /** Centres text at vertical centre cy. */
    public static void drawTextCenteredY(GuiGraphics ctx, Font tr, String text,
                                         float cx, float cy, float sizePx, int color,
                                         boolean shadow) {
        if (text == null || text.isEmpty()) return;
        float k = scaleForSize(sizePx);
        float w = width(tr, text, sizePx);
        drawText(ctx, tr, text, cx - w * 0.5f, cy - 4.5f * k, sizePx, color, shadow);
    }

    public static void drawTextRight(GuiGraphics ctx, Font tr, String text,
                                     float rightX, float y, float sizePx, int color,
                                     boolean shadow) {
        if (text == null || text.isEmpty()) return;
        float w = width(tr, text, sizePx);
        drawText(ctx, tr, text, rightX - w, y, sizePx, color, shadow);
    }

    /** Alias used by the settings screen: vertically centres text on cy. */
    public static void drawCenteredY(GuiGraphics ctx, Font tr, String text,
                                     float cx, float cy, float sizePx, int color,
                                     boolean shadow) {
        drawTextCenteredY(ctx, tr, text, cx, cy, sizePx, color, shadow);
    }

    /** Centres text inside a rectangle. */
    public static void drawCenteredBox(GuiGraphics ctx, Font tr, float x, float y,
                                       float w, float h, float sizePx, String text, int color) {
        if (text == null || text.isEmpty()) return;
        float k = scaleForSize(sizePx);
        String cut = fitText(tr, text, sizePx, Math.max(1f, w));
        float tw = width(tr, cut, sizePx);
        drawText(ctx, tr, cut, x + (w - tw) * 0.5f, y + (h - sizePx) * 0.5f, sizePx, color, false);
    }

    /** Draws centred text clipped to maxWidth. */
    public static void drawLyricLine(GuiGraphics ctx, Font tr, float centerX,
                                     float y, float sizePx, String text, float maxWidth,
                                     int color, boolean shadow) {
        if (text == null || text.isEmpty()) return;
        String cut = fitText(tr, text, sizePx, maxWidth);
        float w = width(tr, cut, sizePx);
        drawText(ctx, tr, cut, centerX - Math.min(w, maxWidth) * 0.5f, y, sizePx, color, shadow);
    }

}
