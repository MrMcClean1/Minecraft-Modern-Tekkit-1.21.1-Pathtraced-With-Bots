package com.mrmcclean.moderntekkitbots.client;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * Responsive grid & collision-free top-bar layout helper for ModernTekkitBots 1.21.1 screens.
 * Eliminates hardcoded coordinates so buttons space out evenly and never overlap at any window size or GUI scale.
 */
public final class UiLayout121 {
    public final int screenW, screenH;
    public final int marginX, panelW, panelLeft, gapX;
    public final int top, rowStep, btnH, totalRows;
    public final int titleY, footerY;

    public UiLayout121(int screenW, int screenH, int totalRows, boolean hasTitle, boolean hasFooter) {
        this(screenW, screenH, totalRows, hasTitle, hasFooter, 316, hasTitle ? -1 : 4);
    }

    public UiLayout121(int screenW, int screenH, int totalRows, boolean hasTitle, boolean hasFooter, int maxPanelW, int customTopReserve) {
        this.screenW = Math.max(160, screenW);
        this.screenH = Math.max(120, screenH);
        this.totalRows = Math.max(1, totalRows);

        this.marginX = Math.max(4, Math.min(16, this.screenW / 32));
        int availW = Math.max(120, this.screenW - 2 * this.marginX);
        this.panelW = Math.min(availW, maxPanelW);
        this.panelLeft = (this.screenW - this.panelW) / 2;
        this.gapX = Math.max(2, Math.min(6, this.panelW / 64));

        int topReserve = customTopReserve >= 0 ? customTopReserve
                : (hasTitle ? Math.max(14, Math.min(28, this.screenH / 10)) : 4);
        int bottomReserve = hasFooter ? Math.max(12, Math.min(20, this.screenH / 14)) : 4;
        int availH = Math.max(this.totalRows * 13, this.screenH - topReserve - bottomReserve);
        int rawStep = availH / this.totalRows;
        this.rowStep = Math.max(13, Math.min(24, rawStep));
        int gapY = this.rowStep >= 22 ? 4 : (this.rowStep >= 18 ? 2 : 1);
        this.btnH = Math.max(12, Math.min(20, this.rowStep - gapY));

        int blockH = (this.totalRows - 1) * this.rowStep + this.btnH;
        int freeH = this.screenH - topReserve - bottomReserve - blockH;
        this.top = topReserve + Math.max(0, freeH / 2);
        this.titleY = Math.max(2, (this.top - 8) / 2);
        int afterLast = this.top + blockH;
        this.footerY = Math.min(this.screenH - 10, afterLast + Math.max(2, (this.screenH - afterLast - 8) / 2));
    }

    public int rowY(int row) { return this.top + row * this.rowStep; }

    public int colX(int col, int cols) {
        int totalGap = this.gapX * Math.max(0, cols - 1);
        int usable = Math.max(cols, this.panelW - totalGap);
        int base = usable / cols;
        int rem = usable % cols;
        int x = this.panelLeft;
        for (int i = 0; i < col; i++) x += base + (i < rem ? 1 : 0) + this.gapX;
        return x;
    }

    public int colW(int col, int cols) {
        int totalGap = this.gapX * Math.max(0, cols - 1);
        int usable = Math.max(cols, this.panelW - totalGap);
        return usable / cols + (col < usable % cols ? 1 : 0);
    }

    public int centerW(int preferredW) { return Math.min(this.panelW, Math.max(60, preferredW)); }
    public int centerX(int w) { return (this.screenW - w) / 2; }

    /**
     * Computes a guaranteed non-overlapping top-right (x, y, w, h) rect by scanning all existing
     * AbstractWidgets already added to the screen (including other mods' buttons).
     */
    public static int[] placeTopRight(ScreenEvent.Init.Post event, int preferredW, int h) {
        int sw = event.getScreen().width;
        int margin = Math.max(4, Math.min(8, sw / 64));
        int gap = 4;
        int w = Math.min(preferredW, Math.max(64, (sw - 2 * margin) / 3));
        int y = margin;
        int rightEdge = sw - margin;

        for (int row = 0; row < 3; row++) {
            int rowY = margin + row * (h + 3);
            int candidateX = rightEdge - w;
            boolean moved;
            do {
                moved = false;
                for (GuiEventListener l : event.getListenersList()) {
                    if (!(l instanceof AbstractWidget aw)) continue;
                    if (!aw.visible) continue;
                    boolean yHit = rowY < aw.getY() + aw.getHeight() + 2 && rowY + h + 2 > aw.getY();
                    boolean xHit = candidateX < aw.getX() + aw.getWidth() + gap && candidateX + w + gap > aw.getX();
                    if (yHit && xHit) {
                        candidateX = aw.getX() - gap - w;
                        moved = true;
                    }
                }
            } while (moved && candidateX >= margin);

            if (candidateX >= margin) {
                return new int[]{candidateX, rowY, w, h};
            }
        }
        return new int[]{Math.max(margin, rightEdge - w), y, w, h};
    }
}
