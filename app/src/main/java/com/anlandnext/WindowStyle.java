package com.anlandnext;

/** Per-window decoration state; never shared between windows. */
final class WindowStyle {
    int scalePercent = 100;
    int alpha = 230;          /* 0..255 */
    int titlebarHeightDp = 38;
    int borderWidthDp = 1;

    int scalePercent() { return scalePercent; }
    int alpha() { return alpha; }
    int titlebarHeightDp() { return titlebarHeightDp; }
    int borderWidthDp() { return borderWidthDp; }
}
