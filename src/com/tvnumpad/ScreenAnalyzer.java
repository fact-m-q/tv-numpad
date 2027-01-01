package com.tvnumpad;

import android.graphics.Bitmap;

import java.util.ArrayList;
import java.util.List;

/**
 * Pixel-level analyzer for YouTube TV Cobalt 1920x1080 screenshots.
 * Calibrated against real captures:
 * - Sidebar panel bg (x=1875..1908): luma 15 (sd 0)
 * - Cards (x=1250..1860, y=120 + i*108, h=96, gap=12): unfocused edge luma 39 (sd 0), focused 241 (sd 0)
 * - Right glyph column (x=1810..1848):
 *     - 設定 menu (8 or 9 rows): EVERY row has chevron '>' (sd ~38..40) or checkbox '□' (sd ~73)
 *     - 動画再生速度 submenu (8 rows): NO chevrons; only current selected row has '✓' (sd ~48), others sd ~0
 * - OSD bottom progress bar: thin horizontal peak at y=705..722 across x=110..1810 (works for white, gray, and red bars)
 */
public class ScreenAnalyzer {
    public static final int GRID_TOP = 120;
    public static final int GRID_PITCH = 108;
    public static final int CARD_HEIGHT = 96;
    public static final int MAX_ROWS = 9;

    public static final class SidebarState {
        public final boolean open;
        public final int rowCount;
        public final int firstRowIndex;
        public final int lastRowIndex;
        public final int focusedRow;
        public final int rowsWithRightGlyph;
        public final boolean isSettingsMenu;
        public final boolean isSpeedSubmenu;
        public final float[] cardLumas;
        public final float[] rightGlyphSds;
        public final float leftOfSidebarLuma;
        public final float panelBgLuma;
        public final boolean osdBottomVisible;
        public final float osdBarPeakPct;
        public final boolean hasCheckboxBelowFocused;
        public final String summary;

        public SidebarState(boolean open, int rowCount, int firstRowIndex, int lastRowIndex,
                            int focusedRow, int rowsWithRightGlyph, boolean isSettingsMenu,
                            boolean isSpeedSubmenu, float[] cardLumas, float[] rightGlyphSds,
                            float leftOfSidebarLuma, float panelBgLuma,
                            boolean osdBottomVisible, float osdBarPeakPct,
                            boolean hasCheckboxBelowFocused, String summary) {
            this.open = open;
            this.rowCount = rowCount;
            this.firstRowIndex = firstRowIndex;
            this.lastRowIndex = lastRowIndex;
            this.focusedRow = focusedRow;
            this.rowsWithRightGlyph = rowsWithRightGlyph;
            this.isSettingsMenu = isSettingsMenu;
            this.isSpeedSubmenu = isSpeedSubmenu;
            this.cardLumas = cardLumas;
            this.rightGlyphSds = rightGlyphSds;
            this.leftOfSidebarLuma = leftOfSidebarLuma;
            this.panelBgLuma = panelBgLuma;
            this.osdBottomVisible = osdBottomVisible;
            this.osdBarPeakPct = osdBarPeakPct;
            this.hasCheckboxBelowFocused = hasCheckboxBelowFocused;
            this.summary = summary;
        }
    }

    public static float luma(int pixel) {
        int r = (pixel >> 16) & 0xFF;
        int g = (pixel >> 8) & 0xFF;
        int b = pixel & 0xFF;
        return 0.2126f * r + 0.7152f * g + 0.0722f * b;
    }

    private static float avgLuma(Bitmap bmp, int x0, int y0, int x1, int y1, int stepX, int stepY) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        x0 = Math.max(0, Math.min(w - 1, x0));
        x1 = Math.max(x0, Math.min(w - 1, x1));
        y0 = Math.max(0, Math.min(h - 1, y0));
        y1 = Math.max(y0, Math.min(h - 1, y1));
        double sum = 0;
        int count = 0;
        for (int y = y0; y <= y1; y += stepY) {
            for (int x = x0; x <= x1; x += stepX) {
                sum += luma(bmp.getPixel(x, y));
                count++;
            }
        }
        return count > 0 ? (float) (sum / count) : 0f;
    }

    private static float stddevLuma(Bitmap bmp, int x0, int y0, int x1, int y1, int stepX, int stepY, float mean) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        x0 = Math.max(0, Math.min(w - 1, x0));
        x1 = Math.max(x0, Math.min(w - 1, x1));
        y0 = Math.max(0, Math.min(h - 1, y0));
        y1 = Math.max(y0, Math.min(h - 1, y1));
        double sumSq = 0;
        int count = 0;
        for (int y = y0; y <= y1; y += stepY) {
            for (int x = x0; x <= x1; x += stepX) {
                float d = luma(bmp.getPixel(x, y)) - mean;
                sumSq += d * d;
                count++;
            }
        }
        return count > 0 ? (float) Math.sqrt(sumSq / count) : 0f;
    }

    public static SidebarState analyze(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        float sx = w / 1920f;
        float sy = h / 1080f;

        float[] cardLumas = new float[MAX_ROWS];
        float[] rightGlyphSds = new float[MAX_ROWS];
        boolean[] isCard = new boolean[MAX_ROWS];
        boolean[] isFocused = new boolean[MAX_ROWS];

        float panelBg = avgLuma(bmp, Math.round(1875 * sx), Math.round(200 * sy),
                Math.round(1908 * sx), Math.round(900 * sy), 4, 16);
        float panelBgStd = stddevLuma(bmp, Math.round(1875 * sx), Math.round(200 * sy),
                Math.round(1908 * sx), Math.round(900 * sy), 4, 16, panelBg);
        float leftEdge = avgLuma(bmp, Math.round(1150 * sx), Math.round(200 * sy),
                Math.round(1200 * sx), Math.round(900 * sy), 4, 16);

        int focusedRow = -1;
        float bestFocusLuma = 0f;

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("bmp=%dx%d pBg=%.1f(s%.1f) rows=[", w, h, panelBg, panelBgStd));

        for (int i = 0; i < MAX_ROWS; i++) {
            int yMid0 = Math.round((GRID_TOP + i * GRID_PITCH + 24) * sy);
            int yMid1 = Math.round((GRID_TOP + i * GRID_PITCH + 72) * sy);

            // Left interior card border (avoids icon, label, and right glyph)
            float edgeM = avgLuma(bmp, Math.round(1258 * sx), yMid0, Math.round(1272 * sx), yMid1, 2, 4);
            float edgeSd = stddevLuma(bmp, Math.round(1258 * sx), yMid0, Math.round(1272 * sx), yMid1, 2, 4, edgeM);

            // Right glyph column (chevron '>', checkbox '□', or speed checkmark '✓')
            float chM = avgLuma(bmp, Math.round(1810 * sx), yMid0, Math.round(1848 * sx), yMid1, 2, 2);
            float chSd = stddevLuma(bmp, Math.round(1810 * sx), yMid0, Math.round(1848 * sx), yMid1, 2, 2, chM);

            cardLumas[i] = edgeM;
            rightGlyphSds[i] = chSd;

            boolean unfocusedCard = (edgeM >= 22f && edgeM <= 75f && edgeSd < 15f);
            boolean focusedCard = (edgeM >= 185f && edgeSd < 20f);
            isCard[i] = unfocusedCard || focusedCard;
            isFocused[i] = focusedCard;

            if (focusedCard && edgeM > bestFocusLuma) {
                bestFocusLuma = edgeM;
                focusedRow = i;
            }
            if (i > 0) sb.append(",");
            sb.append(String.format("%d:%.0f/ch%.0f%s", i, edgeM, chSd,
                    focusedCard ? "*" : (unfocusedCard ? "c" : "-")));
        }
        sb.append("]");

        // Longest contiguous block of uniform cards
        int first = -1;
        int last = -1;
        List<int[]> runs = new ArrayList<>();
        int runStart = -1;
        for (int i = 0; i < MAX_ROWS; i++) {
            if (isCard[i]) {
                if (runStart < 0) runStart = i;
            } else if (runStart >= 0) {
                runs.add(new int[]{runStart, i - 1});
                runStart = -1;
            }
        }
        if (runStart >= 0) runs.add(new int[]{runStart, MAX_ROWS - 1});

        int bestLen = 0;
        for (int[] r : runs) {
            int len = r[1] - r[0] + 1;
            if (len > bestLen) {
                bestLen = len;
                first = r[0];
                last = r[1];
            }
        }

        boolean rightPanelDark = panelBg < 35f && panelBgStd < 15f;
        boolean sidebarOpen = rightPanelDark && bestLen >= 4
                && ((focusedRow >= first && focusedRow <= last) || bestLen >= 6);
        int rowCount = sidebarOpen ? bestLen : 0;
        if (sidebarOpen && (focusedRow < first || focusedRow > last)) {
            focusedRow = -1;
        }

        int rowsWithRightGlyph = 0;
        if (sidebarOpen) {
            for (int i = first; i <= last; i++) {
                if (rightGlyphSds[i] >= 15f) {
                    rowsWithRightGlyph++;
                }
            }
        }

        // Discriminator calibrated from yt_21.png (8-row 設定: 8/8 glyphs), yt_70_set.png (9-row 設定: 9/9 glyphs),
        // and yt_50_spd.png (8-row 動画再生速度: 1/8 glyph = checkmark only).
        boolean isSettingsMenu = sidebarOpen && rowCount >= 6 && rowsWithRightGlyph >= rowCount - 1;
        boolean isSpeedSubmenu = sidebarOpen && rowCount == 8 && rowsWithRightGlyph <= 2;

        // Checkbox rows (繰り返し, 統計情報) measure sd ~73 vs chevron '>' sd ~38..40
        boolean cbBelow = sidebarOpen && focusedRow >= first && focusedRow < last
                && rightGlyphSds[focusedRow + 1] >= 55f;

        float osdPeakPct = detectOsdBarPeakPct(bmp, sx, sy);
        boolean osdVisible = osdPeakPct >= 50f;

        sb.append(String.format(" open=%b n=%d [%d..%d] foc=%d rg=%d set=%b spd=%b osd=%b(%.1f%%) cbBelow=%b",
                sidebarOpen, rowCount, first, last, focusedRow, rowsWithRightGlyph,
                isSettingsMenu, isSpeedSubmenu, osdVisible, osdPeakPct, cbBelow));

        return new SidebarState(sidebarOpen, rowCount, first, last, focusedRow,
                rowsWithRightGlyph, isSettingsMenu, isSpeedSubmenu,
                cardLumas, rightGlyphSds, leftEdge, panelBg,
                osdVisible, osdPeakPct, cbBelow, sb.toString());
    }

    /**
     * Measures horizontal peak of YouTube TV bottom progress bar (white, gray track, or red).
     * Reference captures: hidden = 0..13%, visible = 68..97% at y=705..722.
     */
    private static float detectOsdBarPeakPct(Bitmap bmp, float sx, float sy) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int dy = Math.max(4, Math.round(12 * sy));
        int xStart = Math.round(110 * sx);
        int xEnd = Math.min(w - 1, Math.round(1810 * sx));
        int stepX = Math.max(8, Math.round(25 * sx));
        int yStart = Math.max(dy, Math.round(705 * sy));
        int yEnd = Math.min(h - 1 - dy, Math.round(722 * sy));

        float bestPct = 0f;
        for (int y = yStart; y <= yEnd; y++) {
            int hits = 0;
            int total = 0;
            for (int x = xStart; x <= xEnd; x += stepX) {
                int pc = bmp.getPixel(x, y);
                int r = (pc >> 16) & 0xFF;
                int g = (pc >> 8) & 0xFF;
                int b = pc & 0xFF;
                float lc = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                float lu = luma(bmp.getPixel(x, y - dy));
                float ld = luma(bmp.getPixel(x, y + dy));
                boolean isPeak = (lc - lu > 25f && lc - ld > 25f);
                boolean isYtRed = (r > 200 && g < 60 && b < 60);
                if (isPeak || isYtRed) {
                    hits++;
                }
                total++;
            }
            if (total > 0) {
                float pct = 100f * hits / total;
                if (pct > bestPct) bestPct = pct;
            }
        }
        return bestPct;
    }

    /**
     * Subsampled mean absolute luma difference between two screenshots (0..255).
     */
    public static float meanAbsDiff(Bitmap a, Bitmap b) {
        if (a == null || b == null || a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return -1f;
        }
        int w = a.getWidth();
        int h = a.getHeight();
        double sum = 0;
        int n = 0;
        for (int y = 0; y < h; y += 16) {
            for (int x = 0; x < w; x += 16) {
                sum += Math.abs(luma(a.getPixel(x, y)) - luma(b.getPixel(x, y)));
                n++;
            }
        }
        return n > 0 ? (float) (sum / n) : 0f;
    }

    public static String statusSample(Bitmap bmp) {
        return analyze(bmp).summary;
    }
}
