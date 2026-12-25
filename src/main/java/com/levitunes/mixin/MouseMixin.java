package com.levitunes.mixin;

import com.levitunes.ui.OverlayRenderer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Routes mouse input to the floating headphone button while no screen is open
 * (the panel itself receives input through MusicPanelScreen).
 */
@Mixin(Mouse.class)
public abstract class MouseMixin {
    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void levitunes$onMouseButton(long window, int button, int action, int mods, CallbackInfo ci) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.currentScreen != null) return;
        OverlayRenderer overlay = OverlayRenderer.get();
        if (overlay == null) return;
        double scale = Math.max(1e-6, mc.getWindow().getScaleFactor());
        double gx = mc.mouse.getX() / scale;
        double gy = mc.mouse.getY() / scale;
        if (overlay.handleMouseButton(button, action, gx, gy)) ci.cancel();
    }

    @Inject(method = "onCursorPos", at = @At("TAIL"))
    private void levitunes$onCursorPos(long window, double x, double y, CallbackInfo ci) {
        OverlayRenderer overlay = OverlayRenderer.get();
        if (overlay != null) overlay.handleCursorPos(x, y);
    }
}
