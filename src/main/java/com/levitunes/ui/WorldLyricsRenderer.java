package com.levitunes.ui;

import com.levitunes.LeviTunesMod;
import com.levitunes.config.ConfigManager;
import com.levitunes.core.LeviTunesController;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

/**
 * World lyrics: draws the current lyric line as extruded 5x7 block letters
 * floating in front of the player, facing the camera. Port of the GPL-3.0
 * WorldLyrics.cpp module: billboard around Y, up to two lines, entry/fade
 * animation, mint / rainbow / custom colour and an optional soft halo.
 */
public final class WorldLyricsRenderer {
    private static final int MAX_PIXELS = 2400;

    private static String text = "";
    private static int textSerial;
    private static boolean playing;
    private static int colorMode;
    private static int colorRgb = 0x52E3A4;
    private static boolean glow = true;

    private static float fade;
    private static long lastFrameMs;
    private static volatile long lastDrawMs;
    private static volatile long lastWorldMs;
    private static String status = "waiting: not in a game";

    private static Vec3d anchor;
    private static boolean anchorValid;
    private static int anchorSerial = -1;
    private static Object anchorWorld;
    private static Object anchorPlayer;
    private static long spawnMs;

    // Glyphs in pixel units, cached for the current text.
    private static String glyphText = "";
    private static float[] gx = new float[0];
    private static float[] gy = new float[0];
    private static int gCount;
    private static float gMaxWidth = 1f;
    private static float gHeight = 7f;

    private WorldLyricsRenderer() { }

    /** Called on the client thread when the overlay publishes a new line. */
    public static void publish(String line, boolean isPlaying, int mode, int rgb, boolean glowOn) {
        String clean = line == null ? "" : line;
        if (clean.length() > 159) clean = clean.substring(0, 159);
        if (!clean.equals(text)) {
            text = clean;
            textSerial++;
        }
        playing = isPlaying;
        colorMode = mode < 0 || mode > 2 ? 0 : mode;
        colorRgb = rgb & 0xFFFFFF;
        glow = glowOn;
    }

    public static boolean isDrawing() {
        return lastDrawMs > 0 && System.currentTimeMillis() - lastDrawMs < 500;
    }

    public static String status() {
        return status;
    }

    public static void reset() {
        text = "";
        textSerial++;
        fade = 0f;
        lastFrameMs = 0L;
        lastDrawMs = 0L;
        anchorValid = false;
        status = "waiting: not in a game";
    }

    // ---- glyph layout (mirrors WorldLyrics.cpp buildGlyphs) ----------------

    private static String sanitize(String in) {
        StringBuilder sb = new StringBuilder();
        boolean lastSpace = true;
        for (int i = 0; i < in.length() && sb.length() < 159; i++) {
            char ch = in.charAt(i);
            if (ch >= 128) continue;
            char c;
            if (ch < 32) c = ' ';
            else if (ch == 127) continue;
            else c = ch;
            if (c == ' ') {
                if (lastSpace) continue;
                lastSpace = true;
            } else {
                lastSpace = false;
            }
            sb.append(c);
        }
        int n = sb.length();
        while (n > 0 && sb.charAt(n - 1) == ' ') n--;
        sb.setLength(n);
        return sb.toString();
    }

    private static final class Builder {
        float[] x = new float[MAX_PIXELS];
        float[] y = new float[MAX_PIXELS];
        int count;
        float maxWidth;
    }

    private static void addRow(Builder g, String s, int start, int len, int rowIndex) {
        if (len <= 0) return;
        float rowWidth = len * 6f - 1f;
        if (rowWidth > g.maxWidth) g.maxWidth = rowWidth;
        float left = -rowWidth * 0.5f;
        for (int k = 0; k < len; k++) {
            int code = s.charAt(start + k);
            if (code < 32 || code > 126) continue;
            byte[] rows = WorldFont.GLYPHS[code - 32];
            for (int ry = 0; ry < 7; ry++) {
                for (int cx = 0; cx < 5; cx++) {
                    if ((rows[ry] & (1 << (4 - cx))) == 0) continue;
                    if (g.count >= MAX_PIXELS) return;
                    g.x[g.count] = left + (k * 6 + cx);
                    g.y[g.count] = -(rowIndex * 10 + ry);
                    g.count++;
                }
            }
        }
    }

    private static void buildGlyphs(String raw) {
        if (raw.equals(glyphText) && gCount > 0) return;
        glyphText = raw;
        gCount = 0;
        gMaxWidth = 0f;
        gHeight = 0f;
        String clean = sanitize(raw);
        int len = clean.length();
        if (len == 0) { gHeight = 0f; return; }
        Builder g = new Builder();
        int rows = 1;
        int split = len;
        if (len > 26) {
            rows = 2;
            int best = -1;
            for (int d = 0; d < len / 2; d++) {
                int a = len / 2 - d, b = len / 2 + d;
                if (a > 0 && clean.charAt(a) == ' ') { best = a; break; }
                if (b < len && clean.charAt(b) == ' ') { best = b; break; }
            }
            split = best > 0 ? best : len / 2;
        }
        if (rows == 1) {
            addRow(g, clean, 0, Math.min(len, 40), 0);
            gHeight = 7f;
        } else {
            int first = Math.min(split, 40);
            int secondStart = split;
            while (secondStart < len && clean.charAt(secondStart) == ' ') secondStart++;
            int second = Math.min(len - secondStart, 40);
            addRow(g, clean, 0, first, 0);
            addRow(g, clean, secondStart, second, 1);
            gHeight = 17f;
        }
        float mid = -(gHeight - 1f) * 0.5f;
        for (int i = 0; i < g.count; i++) g.y[i] -= mid;
        if (gx.length < g.count || gy.length < g.count) {
            gx = new float[Math.max(g.count, 128)];
            gy = new float[Math.max(g.count, 128)];
        }
        System.arraycopy(g.x, 0, gx, 0, g.count);
        System.arraycopy(g.y, 0, gy, 0, g.count);
        gCount = g.count;
        gMaxWidth = Math.max(1f, g.maxWidth);
        gHeight = Math.max(1f, gHeight);
    }

    // ---- rendering ----------------------------------------------------------

    private static float easeOut(float t) {
        t = Math.max(0f, Math.min(1f, t));
        float u = 1f - t;
        return 1f - u * u * u;
    }

    private static float[] hsvToRgb(float h, float s, float v) {
        h = h - (float) Math.floor(h);
        float r = v, g = v, b = v;
        if (s > 0f) {
            float hh = h * 6f;
            int sector = (int) Math.floor(hh);
            float f = hh - sector;
            float p = v * (1f - s);
            float q = v * (1f - s * f);
            float t = v * (1f - s * (1f - f));
            switch (sector % 6) {
                case 0 -> { r = v; g = t; b = p; }
                case 1 -> { r = q; g = v; b = p; }
                case 2 -> { r = p; g = v; b = t; }
                case 3 -> { r = p; g = q; b = v; }
                case 4 -> { r = t; g = p; b = v; }
                default -> { r = v; g = p; b = q; }
            }
        }
        return new float[] { r, g, b };
    }

    public static void render(WorldRenderContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.player == null) return;
        long now = System.currentTimeMillis();
        lastWorldMs = now;
        LeviTunesController controller = LeviTunesMod.controller();
        if (controller == null) return;
        ConfigManager.Config cfg = controller.config().config();
        if (cfg.lyricsStyle != 2 || !cfg.showLyricsOverlay) {
            status = "waiting: not enabled";
            lastDrawMs = 0L;
            return;
        }
        long dt = lastFrameMs == 0L ? 0L : Math.max(0L, now - lastFrameMs);
        lastFrameMs = now;
        boolean hasText = !text.isEmpty();
        float target = hasText && playing ? 1f : 0f;
        float rate = dt / (target > fade ? 220f : 180f);
        if (target > fade) fade = Math.min(target, fade + rate);
        else fade = Math.max(target, fade - rate);
        if (!hasText || fade <= 0.01f) {
            status = "waiting: no lyric text";
            return;
        }
        buildGlyphs(text);
        if (gCount == 0) {
            status = "waiting: text has no drawable glyphs";
            return;
        }

        Vec3d cam = ctx.camera().getPos();
        Vec3d eye = mc.player.getEyePos();
        boolean third = eye.squaredDistanceTo(cam) > 6.25; // > 2.5 blocks
        if (!anchorValid || anchorSerial != textSerial || anchorWorld != mc.world
                || anchorPlayer != mc.player) {
            double yaw = Math.toRadians(mc.player.getYaw());
            Vec3d fwd = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
            Vec3d from = third ? eye : cam;
            anchor = from.add(fwd.multiply(third ? 4.2 : 5.4))
                    .add(0.0, third ? 0.9 : 0.35, 0.0);
            anchorValid = true;
            anchorSerial = textSerial;
            anchorWorld = mc.world;
            anchorPlayer = mc.player;
            spawnMs = now;
        } else {
            double dx = anchor.x - cam.x, dz = anchor.z - cam.z;
            if (dx * dx + dz * dz > 18.0 * 18.0) {
                double yaw = Math.toRadians(mc.player.getYaw());
                Vec3d fwd = new Vec3d(-Math.sin(yaw), 0.0, Math.cos(yaw));
                Vec3d from = third ? eye : cam;
                anchor = from.add(fwd.multiply(third ? 4.2 : 5.4))
                        .add(0.0, third ? 0.9 : 0.35, 0.0);
                spawnMs = now;
            }
        }

        Vec3d rel = anchor.subtract(cam);
        double hl = Math.sqrt(rel.x * rel.x + rel.z * rel.z);
        if (hl < 0.6) return;
        double[] dir = { rel.x / hl, 0.0, rel.z / hl };
        double[] right = { -dir[2], 0.0, dir[0] };
        double[] up = { 0.0, 1.0, 0.0 };

        float unit = 7.0f / Math.max(gMaxWidth, 1f);
        float hFit = 1.7f / Math.max(gHeight, 1f);
        if (hFit < unit) unit = hFit;
        if (unit > 0.085f) unit = 0.085f;
        float enter = easeOut((now - spawnMs) / 300f);
        unit *= 0.80f + 0.20f * enter;
        float alpha = Math.max(0f, Math.min(1f, fade * (0.25f + 0.75f * enter)));
        if (alpha <= 0.01f) return;

        int layers = gCount <= 500 ? 4 : (gCount <= 1100 ? 3 : 2);
        boolean halo = glow;
        while (layers > 1 && gCount * (layers + (halo ? 1 : 0)) > 4800) layers--;
        float thick = unit * 0.9f;
        float size = unit * 0.98f;
        float cr = ((colorRgb >> 16) & 255) / 255f;
        float cg = ((colorRgb >> 8) & 255) / 255f;
        float cb = (colorRgb & 255) / 255f;
        float hueBase = (now % 6000L) / 6000f;

        try {
            Tessellator tess = Tessellator.getInstance();
            BufferBuilder buf = tess.begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
            Matrix4f mat = ctx.matrixStack().peek().getPositionMatrix();

            if (halo) {
                float hr = 0.25f, hg = 0.95f, hb = 0.75f;
                if (colorMode == 2) { hr = cr; hg = cg; hb = cb; }
                float haloSize = size * 1.9f;
                float pad = (haloSize - size) * 0.5f;
                double ox = rel.x + dir[0] * (thick * layers);
                double oy = rel.y + dir[1] * (thick * layers);
                double oz = rel.z + dir[2] * (thick * layers);
                for (int i = 0; i < gCount; i++) {
                    double tlx = ox + right[0] * (gx[i] * unit - pad) + up[0] * (gy[i] * unit + pad);
                    double tly = oy + right[1] * (gx[i] * unit - pad) + up[1] * (gy[i] * unit + pad);
                    double tlz = oz + right[2] * (gx[i] * unit - pad) + up[2] * (gy[i] * unit + pad);
                    if (colorMode == 1) {
                        float[] c = hsvToRgb(hueBase + gx[i] * 0.012f, 0.8f, 1f);
                        hr = c[0]; hg = c[1]; hb = c[2];
                    }
                    double trx = tlx + right[0] * haloSize, tryy = tly + right[1] * haloSize, trz = tlz + right[2] * haloSize;
                    double blx = tlx - up[0] * haloSize, bly = tly - up[1] * haloSize, blz = tlz - up[2] * haloSize;
                    float a = alpha * 0.22f;
                    buf.vertex(mat, (float) blx, (float) bly, (float) blz).color(hr, hg, hb, a);
                    buf.vertex(mat, (float) (blx + right[0] * haloSize), (float) (bly + right[1] * haloSize), (float) (blz + right[2] * haloSize)).color(hr, hg, hb, a);
                    buf.vertex(mat, (float) trx, (float) tryy, (float) trz).color(hr, hg, hb, a);
                    buf.vertex(mat, (float) tlx, (float) tly, (float) tlz).color(hr, hg, hb, a);
                }
            }

            for (int layer = layers - 1; layer >= 0; layer--) {
                float r, g, b;
                float t = (float) layer / (float) layers;
                if (colorMode == 2) {
                    if (layer == 0) {
                        r = cr + (1f - cr) * 0.25f; g = cg + (1f - cg) * 0.25f; b = cb + (1f - cb) * 0.25f;
                    } else {
                        float k = 0.62f - 0.34f * t;
                        r = cr * k; g = cg * k; b = cb * k;
                    }
                } else if (layer == 0) {
                    r = 0.93f; g = 0.98f; b = 1.0f;
                } else {
                    r = 0.20f - 0.12f * t; g = 0.62f - 0.40f * t; b = 0.52f - 0.32f * t;
                }
                if (halo && layer > 0 && colorMode != 1) {
                    r = Math.min(1f, r * 1.55f + 0.08f);
                    g = Math.min(1f, g * 1.55f + 0.08f);
                    b = Math.min(1f, b * 1.55f + 0.08f);
                }
                double ox = rel.x + dir[0] * (thick * layer);
                double oy = rel.y + dir[1] * (thick * layer);
                double oz = rel.z + dir[2] * (thick * layer);
                for (int i = 0; i < gCount; i++) {
                    double tlx = ox + right[0] * (gx[i] * unit) + up[0] * (gy[i] * unit);
                    double tly = oy + right[1] * (gx[i] * unit) + up[1] * (gy[i] * unit);
                    double tlz = oz + right[2] * (gx[i] * unit) + up[2] * (gy[i] * unit);
                    if (colorMode == 1) {
                        float h = hueBase + gx[i] * 0.012f;
                        float[] c = layer == 0 ? hsvToRgb(h, 0.55f, 1f)
                                : hsvToRgb(h, 0.9f, (halo ? 0.95f : 0.62f) - (halo ? 0.2f : 0.34f) * t);
                        r = c[0]; g = c[1]; b = c[2];
                    }
                    double trx = tlx + right[0] * size, tryy = tly + right[1] * size, trz = tlz + right[2] * size;
                    double blx = tlx - up[0] * size, bly = tly - up[1] * size, blz = tlz - up[2] * size;
                    double brx = trx - up[0] * size, bry = tryy - up[1] * size, brz = trz - up[2] * size;
                    buf.vertex(mat, (float) blx, (float) bly, (float) blz).color(r, g, b, alpha);
                    buf.vertex(mat, (float) brx, (float) bry, (float) brz).color(r, g, b, alpha);
                    buf.vertex(mat, (float) trx, (float) tryy, (float) trz).color(r, g, b, alpha);
                    buf.vertex(mat, (float) tlx, (float) tly, (float) tlz).color(r, g, b, alpha);
                }
            }

            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.disableCull();
            RenderSystem.depthMask(false);
            RenderLayer.getDebugQuads().draw(buf.end());
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.disableBlend();
            lastDrawMs = now;
            status = "drawing";
        } catch (Throwable t) {
            status = "render error: " + t.getClass().getSimpleName();
        }
    }
}
