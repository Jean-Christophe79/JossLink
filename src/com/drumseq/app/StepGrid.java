package com.drumseq.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Grille 6 x 16 (une page de 16 pas), dessinée à la main.
 *  - tap : allume / éteint un pas ; glisser lentement : peint plusieurs pas
 *  - appui long puis glisser vers le haut / le bas : vélocité de la note (1 à 127)
 *  - glissement rapide horizontal : page de 16 pas suivante / précédente
 *  - onglets en bas : accès direct à une page
 *  - nom d'instrument : tap = écoute, glisser gauche/droite = niveau
 */
public class StepGrid extends View {

    public interface Listener {
        void onPatternEdited();
        void onRowPreview(int row);
        /** Niveau d'un instrument modifié (table de mixage). */
        void onLevelChanged();
        /** Appui long sur un onglet de page (effacer / copier / coller). */
        void onPageMenu(int page);
    }

    static final int BG = 0xFF1C1B19;
    private static final int LABEL_BG = 0xFF2C2A26;
    private static final int OFF_A = 0xFF35332F;
    private static final int OFF_B = 0xFF423F39;
    private static final int PLAYHEAD = 0xFF625D54;
    static final int[] ROW_COLORS = {
            0xFFD9772E, 0xFFC9A24A, 0xFFC7B98A, 0xFF9AA36B, 0xFF86A7B5, 0xFF9C8AA8,
            0xFFB5644E, 0xFFC08350, 0xFFB89A62, 0xFF6F9A8C, 0xFF6C86A3, 0xFF9A9AA8,
            0xFFB0607E, 0xFFC9864A, 0xFFA8A050, 0xFF7FA36A, 0xFF5E9AA6, 0xFF8C7FBF,
            0xFFC2694A, 0xFFB8904A, 0xFFA88A6A, 0xFF9E6A58, 0xFFB07A55, 0xFFA59060, 0xFF8E8AA0,
            0xFF7F9A9A, 0xFFA0A0B0, 0xFF8FA0A8, 0xFF6F9078, 0xFFB89558, 0xFF8FA568, 0xFF9A8060
    };
    /** Lignes visibles à la fois : 4 pages d'instruments (1–8, 9–16, 17–24, 25–32). */
    static final int VIS = 8;
    private int rowBase;
    /** Ordre d'affichage : ligne affichée n° d → instrument order[d] (les instruments qui jouent d'abord). */
    private int[] order = identity();
    /** Instruments qui ne jouent pas dans le morceau : nom grisé. */
    private boolean[] faded = new boolean[Pattern.ROWS];

    private static int[] identity() {
        int[] o = new int[Pattern.ROWS];
        for (int i = 0; i < o.length; i++) o[i] = i;
        return o;
    }

    /**
     * Ordre des instruments à l'écran (null = ordre normal) et ceux à griser (null = aucun).
     * Ne change que l'affichage : chaque instrument garde ses notes, sa note MIDI et son son.
     */
    public void setRowOrder(int[] o, boolean[] f) {
        int[] n = o != null && o.length == Pattern.ROWS ? o : identity();
        if (!java.util.Arrays.equals(n, order)) rowBase = 0; // nouvel ordre : on repart de la 1re page
        order = n;
        faded = f != null && f.length == Pattern.ROWS ? f : new boolean[Pattern.ROWS];
        invalidate();
    }

    private Pattern pattern;
    private String[] labels = new String[0];
    private int playStep = -1;
    private int page;
    private float slide;            // décalage de l'animation de page, en px
    private ValueAnimator anim;
    private Listener listener;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private final int touchSlop;

    private float labelW, gridW, cellW, cellH, tabH, gap, radius;

    // --- état du toucher
    private static final int T_NONE = 0, T_CELLS = 1, T_LABEL = 2, T_TAB = 3;
    private int tabDown = -1;
    private boolean tabLongFired;
    private final Runnable tabLongPress = new Runnable() {
        @Override
        public void run() {
            if (touch != T_TAB || tabDown < 0) return;
            tabLongFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            setPage(tabDown, true);
            if (listener != null) listener.onPageMenu(tabDown);
        }
    };
    private int touch = T_NONE;
    private float downX, downY;
    private long downTime;
    private int downRow = -1, downStep = -1, lastRow = -1, lastStep = -1;
    private int paintValue;
    private boolean longFired;
    /** Vélocité des notes ajoutées (réglage « Vélocité » du kit). */
    private int defaultVel = Pattern.DEFAULT_VEL;
    /** Réglage de la vélocité d'une case en cours (après un appui long) : case, vélocité au départ. */
    private int velRow = -1, velStep = -1, velStart;
    private float velY;
    /** Valeurs d'origine des cases modifiées pendant le geste (pour annuler si c'était un swipe). */
    private final Map<Integer, Integer> changes = new LinkedHashMap<>();
    private int labelRow = -1, startLevel;
    /** labelMoved : le doigt a bougé avant le déverrouillage (geste abandonné) ; labelUnlocked : niveau réglable. */
    private boolean labelMoved, labelUnlocked;
    private float labelLastX;
    /** Délai d'appui avant de pouvoir régler le niveau (évite les changements accidentels). */
    private static final int LEVEL_UNLOCK_MS = 400;

    private final Runnable labelUnlock = new Runnable() {
        @Override
        public void run() {
            if (touch != T_LABEL || labelMoved || labelRow < 0) return;
            labelUnlocked = true;
            downX = labelLastX;
            startLevel = lv()[labelRow];
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    };

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (touch != T_CELLS || downRow < 0 || pattern == null) return;
            // le tap avait peut-être éteint la case : on la rallume avec sa vélocité d'avant
            Integer before = changes.get(downRow * Pattern.MAX_STEPS + downStep);
            record(downRow, downStep);
            int v = before != null && before > 0 ? before : defaultVel;
            pattern.cells[downRow][downStep] = Pattern.vel(v);
            velRow = downRow;
            velStep = downStep;
            velStart = pattern.cells[downRow][downStep];
            velY = downY;
            longFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            invalidate();
            if (listener != null) listener.onPatternEdited();
        }
    };

    public StepGrid(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        small.setColor(0xFFC2BCB0);
        small.setTypeface(Typeface.DEFAULT_BOLD);
    }

    public void setListener(Listener l) { listener = l; }

    public void setPattern(Pattern p) {
        pattern = p;
        refresh();
    }

    /** Niveaux affichés / réglés : ceux du morceau en édition de séquence, sinon ceux du pattern. */
    private int[] levels;

    public void setLevels(int[] l) {
        levels = l;
        invalidate();
    }

    private int[] lv() { return levels != null ? levels : pattern.levels; }

    public void setDefaultVelocity(int v) { defaultVel = Pattern.vel(v); }

    public void setLabels(String[] l) {
        labels = l;
        invalidate();
    }

    /** À appeler quand la longueur du pattern change. */
    public void refresh() {
        if (pattern != null && page >= pattern.pages()) {
            page = 0;
            slide = 0;
        }
        invalidate();
    }

    private String dimmed;

    /** Grille grisée avec un message (le morceau joue, pas ce pattern) ; null = normale. */
    public void setDimmed(String msg) {
        if (msg == null ? dimmed != null : !msg.equals(dimmed)) {
            dimmed = msg;
            invalidate();
        }
    }

    public void setPlayStep(int s) {
        if (s != playStep) {
            playStep = s;
            invalidate();
        }
    }

    public void setPage(int p, boolean animate) {
        if (pattern == null || p < 0 || p >= pattern.pages() || p == page) return;
        int dir = p > page ? 1 : -1;
        page = p;
        if (anim != null) anim.cancel();
        if (!animate) {
            slide = 0;
            invalidate();
            return;
        }
        anim = ValueAnimator.ofFloat(dir * gridW, 0f);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            slide = (float) a.getAnimatedValue();
            invalidate();
        });
        anim.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        gap = 3 * density;
        radius = 0; // cases carrées
        tabH = 30 * density;
        labelW = Math.max(w * 0.15f, 84 * density);
        gridW = w - labelW;
        cellW = gridW / Pattern.PAGE;
        cellH = (h - tabH) / VIS;
        text.setTextSize(Math.min(cellH * 0.28f, 15 * density));
        small.setTextSize(Math.min(cellH * 0.22f, 12 * density));
    }

    // ------------------------------------------------------------------ dessin

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(BG);
        if (pattern == null) return;

        for (int d = rowBase; d < rowBase + VIS; d++) drawLabel(c, d);

        c.save();
        c.clipRect(labelW, 0, getWidth(), getHeight() - tabH);
        drawPage(c, page, slide);
        if (slide > 0) drawPage(c, page - 1, slide - gridW);
        if (slide < 0) drawPage(c, page + 1, slide + gridW);
        if (dimmed != null) {
            fill.setColor((BG & 0x00FFFFFF) | 0xC0000000);
            c.drawRect(labelW, 0, getWidth(), getHeight() - tabH, fill);
            float maxW = gridW - 24 * density;
            String[] lines = dimmed.split(" · ");
            text.setColor(0xFFD9772E);
            Paint.FontMetrics fm = text.getFontMetrics();
            float lh = (fm.descent - fm.ascent) * 1.4f;
            float ty = (getHeight() - tabH) / 2f - (lines.length - 1) * lh / 2 - (fm.ascent + fm.descent) / 2;
            for (String line : lines) {
                String m = fitText(line, maxW);
                c.drawText(m, labelW + (gridW - text.measureText(m)) / 2, ty, text);
                ty += lh;
                text.setColor(0xFFCFC8BC);
            }
            text.setColor(Color.WHITE);
        }
        c.restore();

        drawTabs(c);
    }

    private void drawLabel(Canvas c, int d) {
        int r = order[d];
        float y = (d - rowBase) * cellH;
        int color = ROW_COLORS[r % ROW_COLORS.length];
        int level = lv()[r];
        rect.set(0, y + gap / 2, labelW - gap, y + cellH - gap / 2);
        fill.setColor(LABEL_BG);
        c.drawRoundRect(rect, radius, radius, fill);

        // niveau = fond teinté proportionnel (-20 dB à gauche, +6 dB à droite)
        float lw = rect.width() * (level - Pattern.LEVEL_MIN_DB)
                / (float) (Pattern.LEVEL_MAX_DB - Pattern.LEVEL_MIN_DB);
        if (lw > 0) {
            c.save();
            c.clipRect(rect.left, rect.top, rect.left + lw, rect.bottom);
            fill.setColor((color & 0x00FFFFFF) | 0x55000000);
            c.drawRoundRect(rect, radius, radius, fill);
            c.restore();
        }
        fill.setColor(color);
        c.drawRect(0, rect.top + radius, 4 * density, rect.bottom - radius, fill);

        Paint.FontMetrics fm = text.getFontMetrics();
        float ty = rect.centerY() - (fm.ascent + fm.descent) / 2;
        boolean showPct = level != 0 || (touch == T_LABEL && labelRow == r && labelUnlocked);
        String pct = (level > 0 ? "+" : "") + level + " dB";
        float pctW = showPct ? small.measureText(pct) + 6 * density : 0;
        String label = r < labels.length ? labels[r] : "";
        int tc = text.getColor();
        if (faded[r] && !hasNotes(r)) text.setColor(0xFF6E6A63); // ne joue pas dans ce morceau (dégrisé dès une note)
        c.drawText(fitText(label, rect.width() - 14 * density - pctW), 10 * density, ty, text);
        text.setColor(tc);
        if (showPct) {
            c.drawText(pct, rect.right - 6 * density - small.measureText(pct), ty, small);
        }
    }

    private void drawPage(Canvas c, int pg, float dx) {
        if (pg < 0 || pg >= pattern.pages()) return;
        for (int d = rowBase; d < rowBase + VIS; d++) {
            int r = order[d];
            float y = (d - rowBase) * cellH;
            int rowColor = ROW_COLORS[r % ROW_COLORS.length];
            for (int s = 0; s < Pattern.PAGE; s++) {
                int step = pg * Pattern.PAGE + s;
                float x = labelW + s * cellW + dx;
                rect.set(x + gap / 2, y + gap / 2, x + cellW - gap / 2, y + cellH - gap / 2);
                if (step >= pattern.length) { // au-delà de la longueur : case inactive
                    fill.setColor(0xFF262420);
                    c.drawRoundRect(rect, radius, radius, fill);
                    continue;
                }
                int v = pattern.cells[r][step];
                boolean head = step == playStep;
                int color;
                if (v > 0) {
                    // la note : fond foncé, et la couleur monte du bas selon la vélocité
                    fill.setColor(head ? 0xFFBDBDBD : darken(darken(rowColor)));
                    c.drawRoundRect(rect, radius, radius, fill);
                    float top = rect.bottom - rect.height() * Pattern.vel(v) / 127f;
                    c.save();
                    c.clipRect(rect.left, top, rect.right, rect.bottom);
                    fill.setColor(head ? Color.WHITE : rowColor);
                    c.drawRoundRect(rect, radius, radius, fill);
                    c.restore();
                    if (r == velRow && step == velStep) { // réglage en cours : la valeur
                        Paint.FontMetrics fm = text.getFontMetrics();
                        fill.setColor(0xCC000000);
                        float w = text.measureText("127") + 8 * density;
                        float h = fm.descent - fm.ascent + 4 * density;
                        c.drawRoundRect(rect.centerX() - w / 2, rect.centerY() - h / 2,
                                rect.centerX() + w / 2, rect.centerY() + h / 2, radius, radius, fill);
                        int old = text.getColor();
                        Paint.Align al = text.getTextAlign();
                        text.setColor(Color.WHITE);
                        text.setTextAlign(Paint.Align.CENTER);
                        c.drawText(String.valueOf(v), rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2, text);
                        text.setColor(old);
                        text.setTextAlign(al);
                    }
                    continue;
                }
                color = head ? PLAYHEAD : ((s / 4) % 2 == 0 ? OFF_A : OFF_B);
                fill.setColor(color);
                c.drawRoundRect(rect, radius, radius, fill);
            }
        }
    }

    private void drawTabs(Canvas c) {
        int pages = pattern.pages();
        float top = getHeight() - tabH + gap;
        float bottom = getHeight() - gap / 2;
        Paint.FontMetrics fm = small.getFontMetrics();
        float ty = (top + bottom) / 2 - (fm.ascent + fm.descent) / 2;

        // page d'instruments suivante (point vert si une autre page a des notes ici)
        rect.set(0, top, labelW - gap, bottom);
        fill.setColor(0xFF4A5868);
        c.drawRoundRect(rect, radius, radius, fill);
        int next = rowBase + VIS >= Pattern.ROWS ? 0 : rowBase + VIS;
        String bank = (next == 0 ? "▲ " : "▼ ")
                + L.f("Instr. %d–%d", next + 1, Math.min(next + VIS, Pattern.ROWS));
        small.setColor(Color.WHITE);
        c.drawText(bank, rect.centerX() - small.measureText(bank) / 2, ty, small);
        if (otherBankHasNotes()) {
            fill.setColor(0xFF8DB05A);
            c.drawCircle(rect.right - 8 * density, rect.centerY(), 3 * density, fill);
        }

        int playPage = playStep >= 0 ? playStep / Pattern.PAGE : -1;
        float tw = gridW / pages;
        for (int p = 0; p < pages; p++) {
            float x = labelW + p * tw;
            rect.set(x + gap / 2, top, x + tw - gap / 2, bottom);
            fill.setColor(p == page ? 0xFF55514A : 0xFF2C2A26);
            c.drawRoundRect(rect, radius, radius, fill);
            int end = Math.min(p * 16 + 16, pattern.length);
            String t = end == p * 16 + 1 ? String.valueOf(end) : (p * 16 + 1) + "–" + end;
            small.setColor(p == page ? Color.WHITE : 0xFF8C867B);
            c.drawText(t, rect.centerX() - small.measureText(t) / 2, ty, small);
            if (p == playPage) {
                fill.setColor(0xFF8DB05A);
                c.drawCircle(rect.left + 10 * density, rect.centerY(), 4 * density, fill);
            }
        }
        small.setColor(0xFFC2BCB0);
    }

    private boolean otherBankHasNotes() {
        for (int d = 0; d < Pattern.ROWS; d++) {
            if (d >= rowBase && d < rowBase + VIS) continue;
            int r = order[d];
            for (int st = 0; st < pattern.length; st++) if (pattern.cells[r][st] != 0) return true;
        }
        return false;
    }

    private boolean hasNotes(int r) {
        for (int st = 0; st < pattern.length && st < pattern.cells[r].length; st++) if (pattern.cells[r][st] != 0) return true;
        return false;
    }

    /** Page d'instruments suivante : 1–8 → 9–16 → 17–24 → 25–32 → 1–8. */
    public void toggleBank() {
        rowBase = rowBase + VIS >= Pattern.ROWS ? 0 : rowBase + VIS;
        invalidate();
    }

    private static int darken(int c) {
        return Color.rgb(Color.red(c) * 72 / 100, Color.green(c) * 72 / 100, Color.blue(c) * 72 / 100);
    }

    private String fitText(String s, float maxW) {
        if (maxW <= 0) return "";
        if (text.measureText(s) <= maxW) return s;
        String t = s;
        while (t.length() > 1 && text.measureText(t + "…") > maxW) t = t.substring(0, t.length() - 1);
        return t + "…";
    }

    // ------------------------------------------------------------------ toucher

    private void record(int row, int step) {
        int key = row * Pattern.MAX_STEPS + step;
        if (!changes.containsKey(key)) changes.put(key, pattern.cells[row][step]);
    }

    private void revertChanges() {
        for (Map.Entry<Integer, Integer> e : changes.entrySet()) {
            int k = e.getKey();
            pattern.cells[k / Pattern.MAX_STEPS][k % Pattern.MAX_STEPS] = e.getValue();
        }
        changes.clear();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (pattern == null) return false;
        float x = e.getX(), y = e.getY();
        int vr = (int) Math.floor(y / cellH);
        int disp = rowBase + vr;
        int row = disp >= 0 && disp < Pattern.ROWS ? order[disp] : disp;
        int col = x < labelW ? -1 : (int) ((x - labelW) / cellW);
        boolean inGrid = y < getHeight() - tabH && vr >= 0 && vr < VIS
                && col >= 0 && col < Pattern.PAGE;

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                if (y >= getHeight() - tabH) {
                    // onglets de page : tap = afficher, appui long = menu
                    touch = T_NONE;
                    if (x < labelW) {
                        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        toggleBank();
                        return true;
                    }
                    if (x >= labelW) {
                        touch = T_TAB;
                        tabDown = Math.min(pattern.pages() - 1, (int) ((x - labelW) / (gridW / pattern.pages())));
                        tabLongFired = false;
                        postDelayed(tabLongPress, 500);
                    }
                    return true;
                }
                if (x < labelW && vr >= 0 && vr < VIS) {
                    touch = T_LABEL;
                    labelRow = row;
                    downX = labelLastX = x;
                    downY = y;
                    startLevel = lv()[row];
                    labelMoved = labelUnlocked = false;
                    postDelayed(labelUnlock, LEVEL_UNLOCK_MS);
                    return true;
                }
                if (!inGrid) return false;
                if (page * Pattern.PAGE + col >= pattern.length) return true; // case inactive
                touch = T_CELLS;
                downX = x;
                downY = y;
                downTime = e.getEventTime();
                changes.clear();
                int step = page * Pattern.PAGE + col;
                downRow = lastRow = row;
                downStep = lastStep = step;
                longFired = false;
                paintValue = pattern.cells[row][step] == 0 ? defaultVel : 0;
                record(row, step);
                pattern.cells[row][step] = paintValue;
                postDelayed(longPress, 450);
                invalidate();
                if (listener != null) listener.onPatternEdited();
                return true;
            }

            case MotionEvent.ACTION_MOVE:
                if (touch == T_LABEL) {
                    labelLastX = x;
                    float dx = x - downX;
                    if (!labelUnlocked) {
                        // bougé avant le déverrouillage : glissement accidentel, le niveau ne change pas
                        if (!labelMoved && Math.hypot(dx, y - downY) > touchSlop) {
                            labelMoved = true;
                            removeCallbacks(labelUnlock);
                        }
                    } else {
                        int range = Pattern.LEVEL_MAX_DB - Pattern.LEVEL_MIN_DB;
                        int lvl = Kit.clamp(Math.round(startLevel + dx / labelW * range),
                                Pattern.LEVEL_MIN_DB, Pattern.LEVEL_MAX_DB);
                        if (lvl != lv()[labelRow]) {
                            lv()[labelRow] = lvl;
                            if (listener != null) listener.onLevelChanged();
                        }
                        invalidate();
                    }
                    return true;
                }
                if (touch == T_CELLS && velRow >= 0) {
                    // vers le haut = plus fort : 127 crans sur ~3 hauteurs de case
                    int nv = Pattern.vel(Math.round(velStart + (velY - y) / (3 * cellH) * 127));
                    if (nv != pattern.cells[velRow][velStep]) {
                        pattern.cells[velRow][velStep] = nv;
                        invalidate();
                        if (listener != null) listener.onPatternEdited();
                    }
                    return true;
                }
                if (touch != T_CELLS || longFired || !inGrid) return true;
                int step = page * Pattern.PAGE + col;
                if (step >= pattern.length) return true;
                if (row != lastRow || step != lastStep) {
                    removeCallbacks(longPress);
                    lastRow = row;
                    lastStep = step;
                    int cur = pattern.cells[row][step];
                    record(row, step);
                    if (paintValue == 0) pattern.cells[row][step] = 0;
                    else if (cur == 0) pattern.cells[row][step] = paintValue;
                    invalidate();
                    if (listener != null) listener.onPatternEdited();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                removeCallbacks(longPress);
                removeCallbacks(tabLongPress);
                removeCallbacks(labelUnlock);
                boolean up = e.getActionMasked() == MotionEvent.ACTION_UP;
                if (touch == T_TAB) {
                    if (up && !tabLongFired) setPage(tabDown, true);
                    tabDown = -1;
                } else if (touch == T_LABEL) {
                    if (up && !labelMoved && !labelUnlocked && listener != null) listener.onRowPreview(labelRow);
                    labelUnlocked = false;
                } else if (touch == T_CELLS && up && !longFired) {
                    // swipe rapide = changement de page (on annule ce qui a été peint)
                    float dx = x - downX, dy = y - downY;
                    long dt = e.getEventTime() - downTime;
                    if (pattern.pages() > 1 && Math.abs(dx) > 3.5f * cellW
                            && Math.abs(dx) > 2 * Math.abs(dy) && dt < 300) {
                        int target = page + (dx < 0 ? 1 : -1);
                        if (target >= 0 && target < pattern.pages()) {
                            revertChanges();
                            setPage(target, true);
                        }
                    }
                }
                touch = T_NONE;
                labelRow = -1;
                velRow = velStep = -1;
                downRow = downStep = lastRow = lastStep = -1;
                changes.clear();
                invalidate();
                return true;
            }
        }
        return true;
    }
}
