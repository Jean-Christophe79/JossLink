package com.drumseq.app;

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

/**
 * Arrangement du morceau : une ligne par séquence (16 max, 6 visibles, glisser haut/bas pour voir les autres),
 * le temps en abscisse.
 * Chaque bloc = une séquence jouée ; sa largeur est proportionnelle à son nombre de pas.
 *  - tap sur une ligne, après la fin : ajoute la séquence au bout
 *  - tap sur une autre ligne dans la colonne d'un bloc : remplace la séquence de ce bloc
 *  - tap sur un bloc : le sélectionne (rien n'est modifié) ; double-tap : le supprime
 *  - appui long sur un bloc puis glisser gauche / droite : le déplacer ; relâché sans bouger : menu
 *  - glisser : faire défiler
 *  - pincer à deux doigts : zoom du temps (écart horizontal) ou du nombre de lignes visibles (écart vertical)
 *  - tap sur un nom (à gauche) : éditer / renommer / supprimer ; ligne vide : nouvelle séquence
 *  - appui long sur un nom puis glisser haut / bas : réordonner les séquences
 *  - piste « Audio » (en bas) : sons posés librement ; tap sur un vide = ajouter un son à cet endroit,
 *    tap = sélection, double-tap = supprimer, appui long + glisser = déplacer, appui long sans bouger = menu
 */
public class SongView extends View {

    public interface Listener {
        void onSequenceLabelTap(int row);
        /** entry = n° du bloc touché, ou -1 si on a touché après la fin. */
        void onTimelineTap(int row, int entry);
        /** Tap sur la règle des temps : nouveau point de départ de la lecture (en pas, 0 = début). */
        void onStartChanged(int step);
        /** Simple tap sur un bloc (sélection, aucune modification). */
        void onBlockTap(int entry);
        void onBlockDoubleTap(int entry);
        /** Appui long relâché sans bouger : menu du bloc. */
        void onBlockLongPress(int entry);
        /** Bloc n° from glissé pour devenir le n° to. */
        void onBlockMoved(int from, int to);
        /** Séquence n° from glissée à la place n° to (appui long + glisser sur le nom). */
        void onSequenceMoved(int from, int to);

        // piste audio
        /** Son décodé d'un fichier (null tant qu'il n'est pas prêt). */
        Sound clipSound(String file);
        /** Tap sur la piste audio hors d'un son : ajouter un son qui démarre au pas step. */
        void onAudioLaneTap(int step);
        void onClipTap(int i);
        void onClipDoubleTap(int i);
        void onClipLongPress(int i);
        /** Son n° i déplacé : nouveau départ en pas. */
        void onClipMoved(int i, int start);
        /** Niveau de la piste audio (glisser sur « Audio ») ; done = doigt levé. */
        void onAudioLevel(int db, boolean done);
        void onAudioLabelTap();
    }

    static final int CLIP_COLOR = 0xFF3F7F86;

    private static final int[] PALETTE = {
            0xFF6C86A3, 0xFF6F9A8C, 0xFFD9772E, 0xFF9C8AA8, 0xFF9AA36B, 0xFFB5644E
    };
    static final int VISIBLE = 6;

    /** Couleur du point de départ choisi sur la règle. */
    static final int START_COLOR = 0xFF8DB05A;

    /** Une mesure en 4/4 : 16 pas (doubles croches). */
    static final int BAR = 16;

    static int seqColor(int i) { return PALETTE[i % PALETTE.length]; }

    private Song song;
    private Listener listener;
    private double playGlobal = -1;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float density;
    private final int touchSlop;

    private float labelW, gridW, rowH, rulerH, laneH, pps, gap, radius;
    // piste audio : sélection / double-tap / glisser d'un son
    private int selClip = -1, lastTapClip = -1, pressClip = -1, dragClip = -1, dragClipStart;
    private long lastClipTapTime;
    private float clipGrabPx;
    // réglage du niveau de la piste audio (glisser sur la case « Audio »)
    /** levelMoved : bougé avant le déverrouillage (geste abandonné) ; levelUnlocked : niveau réglable (après appui long). */
    private boolean levelDrag, levelMoved, levelUnlocked;
    private float levelLastX;

    private final Runnable levelUnlock = new Runnable() {
        @Override
        public void run() {
            if (!levelDrag || levelMoved) return;
            levelUnlocked = true;
            downX = levelLastX;
            levelStart = song.audioLevel;
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    };
    private int levelStart;
    private final Runnable clipLongPress = new Runnable() {
        @Override
        public void run() {
            if (pressClip < 0 || pressClip >= song.clips.size()) return;
            longFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            dragClip = selClip = pressClip;
            dragClipStart = song.clips.get(pressClip).start;
            dragMoved = false;
            liftX = dragX = downX;
            clipGrabPx = downX - (labelW + dragClipStart * pps - scrollX);
            invalidate();
        }
    };

    /** Nom affiché d'un son (sans l'extension). */
    static String soundTitle(String file) {
        int dot = file.lastIndexOf('.');
        return dot > 0 && file.length() - dot <= 5 ? file.substring(0, dot) : file;
    }

    /** Bas de la zone des séquences (au-dessus : séquences ; dessous : piste audio puis règle). */
    private float seqBottom() { return getHeight() - rulerH - laneH; }

    /** Longueur d'un son de la piste audio, en pas au tempo du morceau (16 tant qu'il n'est pas chargé). */
    private int clipSteps(Song.AudioClip c) {
        Sound snd = listener == null ? null : listener.clipSound(c.file);
        if (snd == null) return 16;
        return Math.max(1, (int) Math.ceil(snd.seconds() * song.bpm / 15.0));
    }

    /** Fin du contenu (blocs et sons), en pas. */
    private int contentEnd() {
        int end = song.totalSteps();
        for (Song.AudioClip c : song.clips) end = Math.max(end, c.start + clipSteps(c));
        return end;
    }

    /** Sous-piste de chaque son (les sons qui se chevauchent sont empilés) ; n[0] = nombre de sous-pistes. */
    private int[] clipLanes(int[] n) {
        int m = song.clips.size();
        int[] lane = new int[m];
        Integer[] order = new Integer[m];
        for (int i = 0; i < m; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Integer.compare(song.clips.get(a).start, song.clips.get(b).start));
        java.util.List<Integer> ends = new java.util.ArrayList<>();
        for (int i : order) {
            Song.AudioClip c = song.clips.get(i);
            int st = i == dragClip ? dragClipStart : c.start;
            int k = 0;
            while (k < ends.size() && ends.get(k) > st) k++;
            if (k == ends.size()) ends.add(0);
            ends.set(k, st + clipSteps(c));
            lane[i] = k;
        }
        n[0] = Math.max(1, ends.size());
        return lane;
    }

    /** Son sous le point (x, y) de la piste audio, ou -1. */
    private int clipAt(float x, float y) {
        float top = seqBottom();
        if (y < top || y >= top + laneH || x < labelW) return -1;
        int[] n = new int[1];
        int[] lane = clipLanes(n);
        float sub = (laneH - gap) / n[0];
        for (int i = song.clips.size() - 1; i >= 0; i--) {
            Song.AudioClip c = song.clips.get(i);
            float x0 = labelW + c.start * pps - scrollX, x1 = x0 + clipSteps(c) * pps;
            float y0 = top + gap / 2 + lane[i] * sub;
            if (x >= x0 && x < x1 && y >= y0 && y < y0 + sub) return i;
        }
        return -1;
    }
    /** Zoom : pps de base (64 pas = 1/3 d'écran), facteur horizontal, nombre de lignes visibles. */
    private float basePps, zoomX = 1f, visRows = VISIBLE;
    // pincement à deux doigts
    private boolean pinching, pinchX, pinchY, pinchDone;
    private float pStartSpanX, pStartSpanY, pStartZoomX, pStartVis, pFocusStep, pFocusRow;
    private float scrollX, scrollY;
    private boolean vScroll;
    private float startScrollY;

    // toucher
    private float downX, downY, startScroll;
    private boolean moved, longFired;
    private int pressEntry = -1;
    // réorganisation des séquences
    private int labelPress = -1, dragRow = -1, dragTarget = -1;
    private float dragY;
    private final Runnable labelLongPress = new Runnable() {
        @Override
        public void run() {
            if (labelPress < 0 || song == null || labelPress >= song.sequences.size()) return;
            longFired = true;
            dragRow = dragTarget = labelPress;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            invalidate();
        }
    };
    // sélection / double-tap / glisser d'un bloc
    private int selEntry = -1, lastTapEntry = -1;
    private long lastTapTime;
    private int dragEntry = -1, dragTo = -1;
    private float dragX, grabPx, liftX;
    private boolean dragMoved;
    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (pressEntry < 0 || pressEntry >= song.arrangement.size() || listener == null) return;
            longFired = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            dragEntry = dragTo = pressEntry;
            selEntry = pressEntry;
            dragMoved = false;
            liftX = dragX = downX;
            grabPx = downX - (labelW + entryStart(pressEntry) * pps - scrollX);
            invalidate();
        }
    };
    /** Défilement automatique quand on glisse un bloc près d'un bord. */
    private final Runnable autoScroll = new Runnable() {
        @Override
        public void run() {
            if (dragEntry < 0 && dragClip < 0) return;
            float edge = 48 * density, v = 0;
            if (dragX > getWidth() - edge) v = (dragX - (getWidth() - edge)) / edge;
            else if (dragX < labelW + edge) v = -(labelW + edge - dragX) / edge;
            if (v == 0) return;
            float ns = clampScroll(scrollX + v * 14 * density);
            if (ns != scrollX) {
                scrollX = ns;
                if (dragClip >= 0) updateClipDrag(); else updateDragTarget();
                invalidate();
            }
            postOnAnimation(this);
        }
    };

    public SongView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        text.setColor(Color.WHITE);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        small.setTypeface(Typeface.DEFAULT_BOLD);
    }

    public void setListener(Listener l) { listener = l; }

    public void setSong(Song s) {
        if (s != song) startStep = 0; // autre morceau : départ au début
        song = s;
        scrollX = 0;
        scrollY = 0;
        clearSelection();
    }

    /** Oublie le bloc sélectionné (après une modification de l'arrangement). */
    public void clearSelection() {
        selEntry = lastTapEntry = -1;
        selClip = lastTapClip = -1;
        invalidate();
    }

    private int liveSeq = -1, pendingSeq = -1, liveLoops;

    /** Séquence lancée au footswitch (verte) et séquence en attente (orange clignotant). */
    public void setLive(int live, int pending) { setLive(live, pending, 0); }

    /** Idem, avec le nombre de boucles déjà jouées par la séquence lancée (enchaînements). */
    public void setLive(int live, int pending, int loops) {
        if (live != liveSeq || pending != pendingSeq || pending >= 0 || loops != liveLoops) {
            liveSeq = live;
            pendingSeq = pending;
            liveLoops = loops;
            invalidate();
        }
    }

    /** Point de départ de la lecture (en pas depuis le début), choisi en touchant la règle des temps. */
    private int startStep;

    public int startStep() { return startStep; }

    public void setStartStep(int s) {
        startStep = Math.max(0, s);
        invalidate();
    }

    /** Revient au point de départ (le début, ou le repère posé sur la règle). */
    public void rewind() {
        scrollX = startStep > 0 && gridW > 0 ? clampScroll(startStep * pps - gridW * 0.2f) : 0;
        invalidate();
    }

    /** Position de lecture en pas depuis le début (fractionnaire), -1 = arrêt. Fait défiler si besoin. */
    public void setPlayPosition(double global) {
        playGlobal = global;
        if (global >= 0 && gridW > 0) {
            float x = (float) (global * pps) - scrollX;
            if ((x > gridW * 0.85f || x < 0) && dragEntry < 0) scrollX = clampScroll((float) (global * pps) - gridW * 0.2f);
            int e = entryAt(global);
            if (e >= 0 && labelPress < 0 && dragRow < 0 && dragEntry < 0) { // la ligne jouée reste visible
                int si = song.arrangement.get(e);
                float top = si * rowH, area = seqBottom();
                if (top < scrollY) scrollY = clampScrollY(top);
                else if (top + rowH > scrollY + area) scrollY = clampScrollY(top + rowH - area);
            }
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        gap = 3 * density;
        radius = 0; // cases carrées
        rulerH = 36 * density;
        laneH = Math.min(56 * density, h * 0.16f);
        labelW = Math.max(w * 0.17f, 120 * density);
        gridW = w - labelW;
        basePps = gridW / 192f; // 64 pas = un tiers de l'écran
        applyZoom();
        scrollX = clampScroll(scrollX);
        scrollY = clampScrollY(scrollY);
    }

    private float minZoomX() {
        int total = song == null ? 0 : contentEnd();
        // assez pour voir tout le morceau d'un coup
        return Math.min(1f, gridW * 0.95f / Math.max(64, total) / basePps);
    }

    private float maxVisRows() { return Math.max(VISIBLE, rows()); }

    /** Lignes basses : nom seul sur une ligne (sans « pas · durée »). */
    private boolean compact() { return rowH < 46 * density; }

    private void applyZoom() {
        if (basePps <= 0) return;
        zoomX = Math.max(minZoomX(), Math.min(4f, zoomX));
        visRows = Math.max(3f, Math.min(maxVisRows(), visRows));
        pps = basePps * zoomX;
        rowH = (seqBottom()) / visRows;
        if (compact()) {
            text.setTextSize(Math.min(rowH * 0.42f, 14 * density));
            small.setTextSize(Math.min(rowH * 0.36f, 12 * density));
        } else {
            text.setTextSize(Math.min(rowH * 0.26f, 15 * density));
            small.setTextSize(Math.min(rowH * 0.2f, 12 * density));
        }
    }

    /** Nombre de lignes affichées (séquences + la ligne « nouvelle séquence »), au moins 6. */
    private int rows() {
        int n = song == null ? 0 : song.sequences.size();
        return Math.max(VISIBLE, Math.min(Song.MAX_SEQ, n + 1));
    }

    private float clampScrollY(float s) {
        float max = Math.max(0, rows() * rowH - (seqBottom()));
        return Math.max(0, Math.min(max, s));
    }

    /** Ligne sous l'ordonnée y (écran). */
    private int rowAt(float y) { return (int) ((y + scrollY) / rowH); }

    private float clampScroll(float s) {
        if (song == null) return 0;
        float max = Math.max(0, contentEnd() * pps - gridW * 0.7f);
        return Math.max(0, Math.min(max, s));
    }

    // ------------------------------------------------------------------ dessin

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(StepGrid.BG);
        if (song == null) return;
        int n = song.sequences.size();
        int h = getHeight(), w = getWidth();
        Paint.FontMetrics fm = text.getFontMetrics();
        Paint.FontMetrics sfm = small.getFontMetrics();

        // noms des séquences (pendant un glisser : aperçu du nouvel ordre)
        boolean dragging = dragRow >= 0 && dragRow < n;
        int[] order = new int[n];
        for (int i = 0, k = 0; i < n; i++) {
            if (dragging && i == dragRow) continue;
            if (dragging && k == dragTarget) order[k++] = dragRow;
            order[k++] = i;
        }
        if (dragging && dragTarget == n - 1) order[n - 1] = dragRow;
        if (!pinching) applyZoom(); // le morceau a pu raccourcir / perdre des séquences
        scrollY = clampScrollY(scrollY);
        int rows = rows();
        c.save();
        c.clipRect(0, 0, labelW, seqBottom());
        c.translate(0, -scrollY);
        for (int r = 0; r < rows; r++) {
            float y = r * rowH;
            rect.set(0, y + gap / 2, labelW - gap, y + rowH - gap / 2);
            if (r < n) {
                if (dragging && order[r] == dragRow) { // place libérée
                    fill.setColor(0xFF1C1B19);
                    c.drawRoundRect(rect, radius, radius, fill);
                    continue;
                }
                drawSeqLabel(c, order[r], r + 1, false);
            } else {
                fill.setColor(0xFF23211E);
                c.drawRoundRect(rect, radius, radius, fill);
                if (r == n) {
                    small.setColor(0xFF8C867B);
                    float ty = rect.centerY() - (sfm.ascent + sfm.descent) / 2;
                    c.drawText(L.t("+ Nouvelle séquence"), 12 * density, ty, small);
                }
            }
        }

        if (dragging) { // la séquence glissée suit le doigt
            float top = Math.max(0, Math.min(dragY + scrollY - rowH / 2, (n - 1) * rowH));
            rect.set(0, top + gap / 2, labelW - gap, top + rowH - gap / 2);
            drawSeqLabel(c, dragRow, dragTarget + 1, true);
        }
        c.restore();

        // arrangement
        c.save();
        c.clipRect(labelW, 0, w, seqBottom());
        c.translate(0, -scrollY);
        for (int r = 0; r < rows; r++) {
            fill.setColor(r < n ? 0xFF282622 : 0xFF201F1C);
            c.drawRect(labelW, r * rowH + gap / 2, w, (r + 1) * rowH - gap / 2, fill);
        }
        float x = labelW - scrollX;
        int[] disp = displayOrder();
        for (int i : disp) {
            int len = song.entryLength(i);
            float bw = len * pps;
            int si = song.arrangement.get(i);
            if (si >= 0 && si < n && x + bw > labelW && x < w) {
                // repère vertical léger sur toutes les lignes
                fill.setColor(0xFF36332E);
                c.drawRect(x, scrollY, x + 1, scrollY + seqBottom(), fill);
                rect.set(x + gap / 2, si * rowH + gap / 2, x + bw - gap / 2, (si + 1) * rowH - gap / 2);
                if (i == dragEntry) { // place où le bloc va se poser
                    fill.setColor(0xFF3A3732);
                    c.drawRoundRect(rect, radius, radius, fill);
                    outline(c, seqColor(si), 2);
                } else {
                    drawBlock(c, si, fm);
                    if (i == selEntry) outline(c, Color.WHITE, 3);
                }
            }
            x += bw;
        }
        if (dragEntry >= 0 && dragEntry < song.arrangement.size()) { // le bloc glissé suit le doigt
            int si = song.arrangement.get(dragEntry);
            if (si >= 0 && si < n) {
                float bw = song.entryLength(dragEntry) * pps, left = dragX - grabPx;
                rect.set(left + gap / 2, si * rowH + gap / 2 - 4 * density,
                        left + bw - gap / 2, (si + 1) * rowH - gap / 2 - 4 * density);
                drawBlock(c, si, fm);
                outline(c, Color.WHITE, 3);
            }
        }
        // zone "ajouter au bout"
        small.setColor(0xFF6F6A61);
        for (int r = 0; r < n; r++) {
            float ty = r * rowH + rowH / 2 - (sfm.ascent + sfm.descent) / 2;
            c.drawText("+", x + 10 * density, ty, small);
        }
        // point de départ choisi sur la règle (à l'arrêt)
        if (playGlobal < 0 && startStep > 0) {
            float px = labelW + (float) (startStep * pps) - scrollX;
            fill.setColor(START_COLOR);
            c.drawRect(px - density, scrollY, px + density, scrollY + seqBottom(), fill);
        }
        // tête de lecture
        if (playGlobal >= 0) {
            float px = labelW + (float) (playGlobal * pps) - scrollX;
            fill.setColor(Color.WHITE);
            c.drawRect(px - density, scrollY, px + density, scrollY + seqBottom(), fill);
        }
        c.restore();
        // ascenseur quand toutes les lignes ne tiennent pas
        float content = rows * rowH, area = seqBottom();
        if (content > area + 1) {
            float bh = area * area / content, by = scrollY / content * area;
            fill.setColor(0x99FFFFFF);
            c.drawRect(w - 4 * density, by, w - density, by + bh, fill);
        }

        drawAudioLane(c, w);
        drawRuler(c, w, h);
    }

    /** Piste audio : nom à gauche, sons (avec leur forme d'onde) posés sur la timeline. */
    private void drawAudioLane(Canvas c, int w) {
        float top = seqBottom();
        Paint.FontMetrics sfm = small.getFontMetrics();
        fill.setColor(0xFF2C2A26);
        rect.set(0, top + gap / 2, labelW - gap, top + laneH - gap / 2);
        c.drawRect(rect, fill);
        // niveau = fond teinté proportionnel (-40 dB à gauche, +6 dB à droite)
        int level = song.audioLevel;
        float lw = rect.width() * (level - Song.AUDIO_MIN_DB) / (float) (Song.AUDIO_MAX_DB - Song.AUDIO_MIN_DB);
        fill.setColor((CLIP_COLOR & 0x00FFFFFF) | 0x66000000);
        c.drawRect(rect.left, rect.top, rect.left + lw, rect.bottom, fill);
        fill.setColor(CLIP_COLOR);
        c.drawRect(rect.left, rect.top, rect.left + 5 * density, rect.bottom, fill);
        float ty = rect.centerY() - (sfm.ascent + sfm.descent) / 2;
        String db = (level > 0 ? "+" : "") + level + " dB";
        boolean showDb = level != 0 || (levelDrag && levelUnlocked);
        float dbW = showDb ? small.measureText(db) + 8 * density : 0;
        small.setColor(Color.WHITE);
        c.drawText(fit(small, L.t("♪ Audio"), labelW - 18 * density - dbW), 12 * density, ty, small);
        if (showDb) c.drawText(db, rect.right - 6 * density - small.measureText(db), ty, small);

        c.save();
        c.clipRect(labelW, top, w, top + laneH);
        fill.setColor(0xFF201F1C);
        c.drawRect(labelW, top + gap / 2, w, top + laneH - gap / 2, fill);
        if (song.clips.isEmpty()) {
            small.setColor(0xFF6F6A61);
            c.drawText(L.t("Touche ici pour ajouter un fichier audio (WAV, MP3…) à cet endroit"),
                    labelW + 10 * density, ty, small);
        }
        int[] n = new int[1];
        int[] lane = clipLanes(n);
        float sub = (laneH - gap) / n[0];
        for (int i = 0; i < song.clips.size(); i++) {
            Song.AudioClip cl = song.clips.get(i);
            int st = i == dragClip ? dragClipStart : cl.start;
            float x0 = labelW + st * pps - scrollX, x1 = x0 + clipSteps(cl) * pps;
            if (x1 < labelW || x0 > w) continue;
            float y0 = top + gap / 2 + lane[i] * sub;
            rect.set(x0 + 1, y0 + 1, x1 - 1, y0 + sub - 1);
            fill.setColor(i == dragClip ? 0xFF4F9AA2 : CLIP_COLOR);
            c.drawRect(rect, fill);
            Sound snd = listener == null ? null : listener.clipSound(cl.file);
            if (snd != null && snd.peaks.length > 0) { // forme d'onde
                fill.setColor(0x66FFFFFF);
                float mid = rect.centerY(), half = rect.height() * 0.42f;
                float pxPerPeak = (float) (Sound.PEAK_FRAMES / (double) snd.sr * song.bpm / 15.0 * pps);
                int stepPk = Math.max(1, (int) Math.ceil(1.5f / Math.max(1e-3f, pxPerPeak)));
                int p0 = Math.max(0, (int) ((labelW - x0) / pxPerPeak) - 1);
                for (int k = p0; k < snd.peaks.length; k += stepPk) {
                    float px = x0 + k * pxPerPeak;
                    if (px > w) break;
                    int pk = 0;
                    for (int j = k; j < Math.min(snd.peaks.length, k + stepPk); j++) pk = Math.max(pk, snd.peaks[j]);
                    float a = pk / 127f * half;
                    c.drawRect(px, mid - a, px + Math.max(1, pxPerPeak * stepPk - 0.5f), mid + a, fill);
                }
            }
            small.setColor(Color.WHITE);
            String label = soundTitle(cl.file) + (cl.gainDb != 0 ? "  " + (cl.gainDb > 0 ? "+" : "") + cl.gainDb + " dB" : "")
                    + (snd == null ? "  …" : "");
            float lx = Math.max(rect.left, labelW) + 5 * density;
            float lty = rect.top + Math.min(rect.height() / 2, 14 * density) - (sfm.ascent + sfm.descent) / 2;
            c.drawText(fit(small, label, Math.max(0, rect.right - lx - 4 * density)), lx, lty, small);
            if (i == selClip || i == dragClip) outline(c, Color.WHITE, i == dragClip ? 3 : 2);
        }
        if (playGlobal >= 0) {
            float px = labelW + (float) (playGlobal * pps) - scrollX;
            fill.setColor(Color.WHITE);
            c.drawRect(px - density, top, px + density, top + laneH, fill);
        }
        c.restore();
    }

    /** Bloc de la séquence si dans rect. */
    private void drawBlock(Canvas c, int si, Paint.FontMetrics fm) {
        fill.setColor(seqColor(si));
        c.drawRoundRect(rect, radius, radius, fill);
        String t = song.label(si);
        float avail = rect.width() - 8 * density;
        if (avail > text.measureText("1") * 1.5f) {
            String shown = text.measureText(t) <= avail ? t : String.valueOf(si + 1);
            if (text.measureText(shown) <= avail) {
                float ty = rect.centerY() - (fm.ascent + fm.descent) / 2;
                c.drawText(shown, rect.left + 5 * density, ty, text);
            }
        }
    }

    private void outline(Canvas c, int color, float widthDp) {
        fill.setColor(color);
        fill.setStyle(Paint.Style.STROKE);
        fill.setStrokeWidth(widthDp * density);
        c.drawRoundRect(rect, radius, radius, fill);
        fill.setStyle(Paint.Style.FILL);
    }

    /** Ordre d'affichage des blocs : pendant un glisser, le bloc saisi est inséré à sa future place. */
    private int[] displayOrder() {
        int m = song.arrangement.size();
        int[] o = new int[m];
        boolean drag = dragEntry >= 0 && dragEntry < m;
        for (int i = 0, k = 0; i < m; i++) {
            if (drag && i == dragEntry) continue;
            if (drag && k == dragTo) o[k++] = dragEntry;
            o[k++] = i;
        }
        if (drag && dragTo == m - 1) o[m - 1] = dragEntry;
        return o;
    }

    /** Début (en pas) du bloc n° entry. */
    private int entryStart(int entry) {
        int acc = 0;
        for (int i = 0; i < entry && i < song.arrangement.size(); i++) acc += song.entryLength(i);
        return acc;
    }

    /** Nouveau départ du son glissé (au pas près). */
    private void updateClipDrag() {
        int st = Math.max(0, Math.round((dragX - clipGrabPx - labelW + scrollX) / pps));
        if (st != dragClipStart) {
            if (st / 4 != dragClipStart / 4) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            dragClipStart = st;
        }
    }

    /** Nouvelle place du bloc glissé : d'après son centre, parmi les autres blocs. */
    private void updateDragTarget() {
        int m = song.arrangement.size();
        if (dragEntry < 0 || dragEntry >= m) return;
        float center = (dragX - grabPx - labelW + scrollX) / pps + song.entryLength(dragEntry) / 2f;
        int k = 0, acc = 0;
        for (int i = 0; i < m; i++) {
            if (i == dragEntry) continue;
            int len = song.entryLength(i);
            if (acc + len / 2f < center) k++;
            acc += len;
        }
        if (k != dragTo) {
            dragTo = k;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    /** Case-nom d'une séquence dans rect, avec le numéro affiché num. */
    private void drawSeqLabel(Canvas c, int seq, int num, boolean lifted) {
        Pattern p = song.sequences.get(seq);
        Paint.FontMetrics fm = text.getFontMetrics();
        boolean live = seq == liveSeq && !lifted;
        boolean waiting = seq == pendingSeq && !lifted;
        fill.setColor(lifted ? 0xFF423F39 : live ? 0xFF323A27 : 0xFF2C2A26);
        c.drawRoundRect(rect, radius, radius, fill);
        if (live || (waiting && (System.currentTimeMillis() / 250) % 2 == 0)) {
            fill.setColor(live ? 0xFF8DB05A : 0xFFD9772E);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(3 * density);
            c.drawRoundRect(rect, radius, radius, fill);
            fill.setStyle(Paint.Style.FILL);
        }
        float tagW = 0;
        if (live || waiting) {
            small.setColor(live ? 0xFF8DB05A : 0xFFD9772E);
            String tag = !live ? L.t("en attente")
                    : p.repeat > 0 ? "▶ " + Math.min(liveLoops + 1, p.repeat) + "/" + p.repeat : L.t("▶ en boucle");
            tagW = small.measureText(tag) + 14 * density;
            c.drawText(tag, rect.right - tagW + 6 * density, rect.bottom - 8 * density, small);
        }
        if (lifted) {
            fill.setColor(seqColor(seq));
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(2 * density);
            c.drawRoundRect(rect, radius, radius, fill);
            fill.setStyle(Paint.Style.FILL);
        }
        fill.setColor(seqColor(seq));
        c.drawRect(rect.left, rect.top + radius, rect.left + 5 * density, rect.bottom - radius, fill);
        if (compact()) {
            float ty = rect.centerY() - (fm.ascent + fm.descent) / 2;
            c.drawText(fit(text, num + "." + p.name, rect.width() - 16 * density), 12 * density, ty, text);
            return;
        }
        float ty = rect.centerY() - (fm.ascent + fm.descent) / 2 - rowH * 0.12f;
        c.drawText(fit(text, num + "." + p.name, rect.width() - 16 * density), 12 * density, ty, text);
        small.setColor(0xFF9C968B);
        String sub = L.f("%d pas", p.length) + " · " + Song.time(song.seconds(p.length));
        if (p.repeat > 0) sub += " · " + song.followLabel(seq);
        c.drawText(fit(small, sub, rect.width() - 16 * density - tagW), 12 * density, ty + rowH * 0.3f, small);
    }

    private void drawRuler(Canvas c, int w, int h) {
        float top = h - rulerH;
        Paint.FontMetrics fm = small.getFontMetrics();
        float ty = top + rulerH / 2 - (fm.ascent + fm.descent) / 2;
        double total = song.seconds(contentEnd());

        // durée (ou position / durée pendant la lecture)
        small.setColor(Color.WHITE);
        String dur = playGlobal >= 0
                ? Song.time(song.seconds(playGlobal)) + " / " + Song.time(total)
                : L.t("Durée ") + Song.time(total);
        c.drawText(dur, 10 * density, ty, small);

        c.save();
        c.clipRect(labelW, top, w, h);
        fill.setColor(0xFF282622);
        c.drawRect(labelW, top + gap, w, h, fill);
        float pxPerSec = (float) (pps * song.bpm * 4 / 60.0);
        int[] steps = {1, 2, 5, 10, 15, 30, 60, 120, 300};
        int every = steps[steps.length - 1];
        for (int s : steps) if (s * pxPerSec >= 70 * density) { every = s; break; }
        small.setColor(0xFF8C867B);
        fill.setColor(0xFF5C5850);
        double maxSec = Math.max(total, song.seconds((scrollX + gridW) / pps));
        for (int s = 0; s <= maxSec + every; s += every) {
            float x = labelW + s * pxPerSec - scrollX;
            if (x < labelW - 60 * density || x > w) continue;
            c.drawRect(x, top + gap, x + density, top + rulerH * 0.4f, fill);
            c.drawText(Song.time(s), x + 4 * density, ty + rulerH * 0.12f, small);
        }
        // repères de mesure (4/4 : 16 pas), en bas de la règle ; toutes les 4 mesures si trop serrés
        float barPx = (float) (BAR * pps);
        int every4 = barPx >= 6 * density ? 1 : 4;
        fill.setColor(0xFF4A4740);
        int lastBar = (int) ((scrollX + gridW) / barPx) + 1;
        for (int b = Math.max(0, (int) (scrollX / barPx) - 1); b <= lastBar; b++) {
            if (b % every4 != 0) continue;
            float x = labelW + b * barPx - scrollX;
            float hh = b % (4 * every4) == 0 ? rulerH * 0.3f : rulerH * 0.18f;
            c.drawRect(x, h - hh, x + density, h, fill);
        }
        // point de départ : triangle vert sur la règle
        if (startStep > 0) {
            float sx = labelW + (float) (startStep * pps) - scrollX;
            fill.setColor(START_COLOR);
            android.graphics.Path tri = new android.graphics.Path();
            tri.moveTo(sx - 7 * density, top + gap);
            tri.lineTo(sx + 7 * density, top + gap);
            tri.lineTo(sx, top + gap + 11 * density);
            tri.close();
            c.drawPath(tri, fill);
            c.drawRect(sx - density, top + gap, sx + density, h, fill);
        }
        // fin du morceau
        float ex = labelW + (float) (song.totalSteps() * pps) - scrollX;
        fill.setColor(0xFFD9772E);
        c.drawRect(ex - density, top + gap, ex + density, h, fill);
        c.restore();
    }

    private static String fit(Paint p, String s, float maxW) {
        if (p.measureText(s) <= maxW) return s;
        if (maxW < p.measureText("W…")) return "";
        String t = s;
        while (t.length() > 1 && p.measureText(t + "…") > maxW) t = t.substring(0, t.length() - 1);
        return t + "…";
    }

    // ------------------------------------------------------------------ toucher

    /** N° du bloc qui contient ce pas, ou -1 après la fin. */
    private int entryAt(double step) {
        int acc = 0;
        for (int i = 0; i < song.arrangement.size(); i++) {
            int len = song.entryLength(i);
            if (step >= acc && step < acc + len) return i;
            acc += len;
        }
        return -1;
    }

    /** Zoom à deux doigts. Renvoie true si l'évènement est consommé par le pincement. */
    private boolean handlePinch(MotionEvent e) {
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount() == 2 && !pinching
                && dragEntry < 0 && dragRow < 0 && dragClip < 0) {
            removeCallbacks(longPress);
            removeCallbacks(labelLongPress);
            removeCallbacks(clipLongPress);
            labelPress = pressEntry = pressClip = -1;
            float dx = Math.abs(e.getX(0) - e.getX(1)), dy = Math.abs(e.getY(0) - e.getY(1));
            // doigts plutôt côte à côte : le temps ; l'un au-dessus de l'autre : les lignes ; en diagonale : les deux
            pinchX = dx > dy * 0.5f;
            pinchY = dy > dx * 0.5f;
            pStartSpanX = Math.max(dx, 24 * density);
            pStartSpanY = Math.max(dy, 24 * density);
            pStartZoomX = zoomX;
            pStartVis = visRows;
            float fx = (e.getX(0) + e.getX(1)) / 2, fy = (e.getY(0) + e.getY(1)) / 2;
            pFocusStep = (Math.max(fx, labelW) - labelW + scrollX) / pps;
            pFocusRow = (fy + scrollY) / rowH;
            pinching = pinchDone = true;
            removeCallbacks(levelUnlock);
            if (levelDrag && levelUnlocked && listener != null) listener.onAudioLevel(song.audioLevel, true);
            levelDrag = levelUnlocked = false;
            return true;
        }
        if (!pinching) { // doigt restant après un pincement : ignoré jusqu'au lâcher
            if (!pinchDone || act == MotionEvent.ACTION_DOWN) return false;
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) pinchDone = false;
            return true;
        }
        if (act == MotionEvent.ACTION_MOVE && e.getPointerCount() >= 2) {
            float dx = Math.abs(e.getX(0) - e.getX(1)), dy = Math.abs(e.getY(0) - e.getY(1));
            float fx = (e.getX(0) + e.getX(1)) / 2, fy = (e.getY(0) + e.getY(1)) / 2;
            if (pinchX) zoomX = pStartZoomX * Math.max(dx, 24 * density) / pStartSpanX;
            if (pinchY) visRows = pStartVis * pStartSpanY / Math.max(dy, 24 * density);
            applyZoom();
            // le point sous les doigts reste sous les doigts
            scrollX = clampScroll(pFocusStep * pps - (Math.max(fx, labelW) - labelW));
            scrollY = clampScrollY(pFocusRow * rowH - fy);
            invalidate();
            return true;
        }
        if (act == MotionEvent.ACTION_POINTER_UP || act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            pinching = false;
            if (act != MotionEvent.ACTION_POINTER_UP) pinchDone = false;
            invalidate();
            return true;
        }
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (song == null) return false;
        float x = e.getX(), y = e.getY();
        if (handlePinch(e)) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                downX = x;
                downY = y;
                startScroll = scrollX;
                startScrollY = scrollY;
                vScroll = false;
                moved = false;
                pinchDone = false;
                longFired = false;
                pressEntry = -1;
                labelPress = -1;
                dragRow = dragTarget = -1;
                dragEntry = dragTo = -1;
                pressClip = dragClip = -1;
                levelDrag = levelMoved = levelUnlocked = false;
                if (x < labelW && y >= seqBottom() && y < seqBottom() + laneH) {
                    levelDrag = true;
                    levelLastX = x;
                    levelStart = song.audioLevel;
                    postDelayed(levelUnlock, 400);
                    return true;
                }
                if (y >= seqBottom() && y < seqBottom() + laneH) {
                    pressClip = clipAt(x, y);
                    if (pressClip >= 0) postDelayed(clipLongPress, 450);
                }
                if (x < labelW && y < seqBottom()) {
                    int row = rowAt(y);
                    if (row < song.sequences.size()) {
                        labelPress = row;
                        dragY = y;
                        postDelayed(labelLongPress, 450);
                    }
                }
                if (x >= labelW && y < seqBottom()) {
                    int row = rowAt(y);
                    int entry = entryAt((x - labelW + scrollX) / pps);
                    if (entry >= 0 && song.arrangement.get(entry) == row) {
                        pressEntry = entry;
                        postDelayed(longPress, 450);
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (levelDrag) {
                    levelLastX = x;
                    float dx = x - downX;
                    if (!levelUnlocked) {
                        // bougé avant le déverrouillage : glissement accidentel, le niveau ne change pas
                        if (!levelMoved && Math.hypot(dx, y - downY) > touchSlop) {
                            levelMoved = true;
                            removeCallbacks(levelUnlock);
                        }
                    } else if (listener != null) {
                        int range = Song.AUDIO_MAX_DB - Song.AUDIO_MIN_DB;
                        int lvl = Kit.clamp(Math.round(levelStart + dx / labelW * range),
                                Song.AUDIO_MIN_DB, Song.AUDIO_MAX_DB);
                        if (lvl != song.audioLevel) listener.onAudioLevel(lvl, false);
                        invalidate();
                    }
                    return true;
                }
                if (dragClip >= 0) {
                    dragX = x;
                    if (Math.abs(x - liftX) > touchSlop) dragMoved = true;
                    if (dragMoved) updateClipDrag();
                    removeCallbacks(autoScroll);
                    postOnAnimation(autoScroll);
                    invalidate();
                    return true;
                }
                if (dragEntry >= 0) {
                    dragX = x;
                    if (Math.abs(x - liftX) > touchSlop) dragMoved = true;
                    updateDragTarget();
                    removeCallbacks(autoScroll);
                    postOnAnimation(autoScroll);
                    invalidate();
                    return true;
                }
                if (dragRow >= 0) {
                    dragY = y;
                    dragTarget = Math.max(0, Math.min(song.sequences.size() - 1, rowAt(y)));
                    invalidate();
                    return true;
                }
                if (labelPress >= 0 && !longFired
                        && (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop)) {
                    removeCallbacks(labelLongPress);
                    labelPress = -1;
                }
                if (!moved && (Math.abs(x - downX) > touchSlop || Math.abs(y - downY) > touchSlop)) {
                    moved = true;
                    vScroll = Math.abs(y - downY) > Math.abs(x - downX);
                    removeCallbacks(longPress);
                    removeCallbacks(clipLongPress);
                }
                if (moved && vScroll) {
                    scrollY = clampScrollY(startScrollY - (y - downY));
                    invalidate();
                } else if (moved && downX >= labelW) {
                    scrollX = clampScroll(startScroll - (x - downX));
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
                removeCallbacks(longPress);
                removeCallbacks(labelLongPress);
                removeCallbacks(autoScroll);
                removeCallbacks(clipLongPress);
                removeCallbacks(levelUnlock);
                if (levelDrag) {
                    levelDrag = false;
                    invalidate();
                    if (listener != null) {
                        if (levelUnlocked) listener.onAudioLevel(song.audioLevel, true);
                        else if (!levelMoved) listener.onAudioLabelTap();
                    }
                    levelUnlocked = false;
                    return true;
                }
                if (dragClip >= 0) {
                    int i = dragClip, st = dragClipStart;
                    dragClip = -1;
                    invalidate();
                    if (listener == null || i >= song.clips.size()) return true;
                    if (!dragMoved) listener.onClipLongPress(i);
                    else if (st != song.clips.get(i).start) listener.onClipMoved(i, st);
                    return true;
                }
                if (dragEntry >= 0) {
                    int from = dragEntry, to = dragTo;
                    dragEntry = dragTo = -1;
                    invalidate();
                    if (listener == null) return true;
                    if (!dragMoved) listener.onBlockLongPress(from);
                    else if (from != to) {
                        selEntry = to;
                        listener.onBlockMoved(from, to);
                    }
                    return true;
                }
                if (dragRow >= 0) {
                    int from = dragRow, to = dragTarget;
                    dragRow = dragTarget = labelPress = -1;
                    invalidate();
                    if (from != to && listener != null) listener.onSequenceMoved(from, to);
                    return true;
                }
                if (moved || longFired || listener == null) return true;
                if (downY >= seqBottom() && downY < seqBottom() + laneH) { // piste audio
                    int ci = clipAt(downX, downY);
                    selEntry = lastTapEntry = -1;
                    if (ci < 0) {
                        selClip = lastTapClip = -1;
                        int step = downX < labelW ? 0 : Math.max(0, Math.round((downX - labelW + scrollX) / pps / 4) * 4);
                        listener.onAudioLaneTap(step);
                    } else {
                        long now = System.currentTimeMillis();
                        if (ci == lastTapClip && now - lastClipTapTime < 400) {
                            selClip = lastTapClip = -1;
                            listener.onClipDoubleTap(ci);
                        } else {
                            selClip = lastTapClip = ci;
                            lastClipTapTime = now;
                            listener.onClipTap(ci);
                        }
                    }
                    invalidate();
                    return true;
                }
                if (downY >= seqBottom() + laneH) { // règle des temps : point de départ (calé sur la mesure)
                    int end = Sequencer.songEnd(song);
                    int st = downX < labelW ? 0
                            : Math.max(0, Math.round((downX - labelW + scrollX) / pps / BAR) * BAR);
                    if (st >= end) st = 0;
                    startStep = st;
                    invalidate();
                    listener.onStartChanged(st);
                    return true;
                }
                if (downY >= seqBottom()) return true;
                int row = rowAt(downY);
                if (row < 0 || row >= rows()) return true;
                if (downX < labelW) {
                    listener.onSequenceLabelTap(row);
                } else if (downY < seqBottom()) {
                    int entry = entryAt((downX - labelW + scrollX) / pps);
                    if (entry >= 0 && song.arrangement.get(entry) == row) {
                        long now = System.currentTimeMillis();
                        if (entry == lastTapEntry && now - lastTapTime < 400) {
                            selEntry = lastTapEntry = -1;
                            listener.onBlockDoubleTap(entry);
                        } else {
                            selEntry = lastTapEntry = entry;
                            lastTapTime = now;
                            invalidate();
                            listener.onBlockTap(entry);
                        }
                    } else {
                        selEntry = lastTapEntry = -1;
                        listener.onTimelineTap(row, entry);
                    }
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                removeCallbacks(longPress);
                removeCallbacks(labelLongPress);
                removeCallbacks(autoScroll);
                removeCallbacks(clipLongPress);
                removeCallbacks(levelUnlock);
                if (levelDrag && levelUnlocked && listener != null) listener.onAudioLevel(song.audioLevel, true);
                dragClip = pressClip = -1;
                levelDrag = levelUnlocked = false;
                dragRow = dragTarget = labelPress = -1;
                dragEntry = dragTo = -1;
                invalidate();
                return true;
        }
        return true;
    }
}
