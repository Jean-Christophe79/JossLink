package com.drumseq.app;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * Son décodé (fichier audio de l'utilisateur : WAV, MP3, AAC, FLAC, OGG… tout ce qu'Android sait lire),
 * en stéréo 16 bits entrelacé, à la fréquence de la sortie audio.
 */
final class Sound {
    static final int PEAK_FRAMES = 1024;

    final String name;
    /** Échantillons stéréo entrelacés (G, D, G, D…). */
    final short[] pcm;
    final int frames, sr;
    /** Crête (0..127) de chaque tranche de PEAK_FRAMES images : forme d'onde dessinée dans le morceau. */
    final byte[] peaks;

    private Sound(String name, short[] pcm, int sr) {
        this.name = name;
        this.pcm = pcm;
        this.frames = pcm.length / 2;
        this.sr = sr;
        peaks = new byte[(frames + PEAK_FRAMES - 1) / PEAK_FRAMES];
        for (int i = 0; i < peaks.length; i++) {
            int m = 0, end = Math.min(frames, (i + 1) * PEAK_FRAMES);
            for (int f = i * PEAK_FRAMES; f < end; f++) {
                m = Math.max(m, Math.abs(pcm[2 * f]));
                m = Math.max(m, Math.abs(pcm[2 * f + 1]));
            }
            peaks[i] = (byte) Math.min(127, m >> 8);
        }
    }

    double seconds() { return frames / (double) sr; }

    /** Décode le flux (copié d'abord dans tmp : MediaExtractor veut un fichier). Limite : maxSec secondes. */
    static Sound decode(String name, InputStream in, File tmp, int outSr, int maxSec) throws IOException {
        try (OutputStream o = new FileOutputStream(tmp)) {
            Storage.copy(in, o);
        }
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(tmp.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { track = i; fmt = f; break; }
            }
            if (track < 0) throw new IOException(L.t("pas de piste audio dans ce fichier"));
            ex.selectTrack(track);
            int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            long maxFrames = (long) maxSec * rate;
            long cap = 1 << 16; // place prévue d'après la durée annoncée (évite les recopies)
            if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                long frames = fmt.getLong(MediaFormat.KEY_DURATION) * rate / 1_000_000L;
                cap = Math.max(cap, Math.min(maxFrames, frames) * ch + 8192);
            }
            ShortGrow out = new ShortGrow((int) Math.min(Integer.MAX_VALUE / 2, cap));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEnd = false, outEnd = false;
            int encoding = 2; // ENCODING_PCM_16BIT
            while (!outEnd) {
                if (!inEnd) {
                    int ii = codec.dequeueInputBuffer(10_000);
                    if (ii >= 0) {
                        ByteBuffer b = codec.getInputBuffer(ii);
                        int n = ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEnd = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 10_000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (of.containsKey("pcm-encoding")) encoding = of.getInteger("pcm-encoding");
                } else if (oi >= 0) {
                    ByteBuffer b = codec.getOutputBuffer(oi);
                    if (b != null && info.size > 0) {
                        b.position(info.offset);
                        b.limit(info.offset + info.size);
                        b.order(ByteOrder.nativeOrder());
                        if (encoding == 4) { // ENCODING_PCM_FLOAT
                            java.nio.FloatBuffer fb = b.asFloatBuffer();
                            while (fb.hasRemaining()) out.add((short) Math.max(-32768, Math.min(32767, fb.get() * 32767f)));
                        } else {
                            ShortBuffer sb = b.asShortBuffer();
                            while (sb.hasRemaining()) out.add(sb.get());
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outEnd = true;
                    if (out.n / Math.max(1, ch) > maxFrames) outEnd = true;
                }
            }
            return new Sound(name, resampleStereo(out.a, out.n, ch, rate, outSr), outSr);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(L.t("format audio non pris en charge") + " (" + e.getMessage() + ")");
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) { }
                codec.release();
            }
            ex.release();
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** n échantillons entrelacés à ch canaux, fréquence from → stéréo entrelacé à to (interpolation linéaire). */
    private static short[] resampleStereo(short[] x, int n, int ch, int from, int to) {
        ch = Math.max(1, ch);
        if (ch == 2 && from == to) return n == x.length ? x : java.util.Arrays.copyOf(x, n);
        int inFrames = n / ch;
        if (inFrames == 0) return new short[0];
        long outFrames = (long) inFrames * to / from;
        short[] y = new short[(int) outFrames * 2];
        double step = from / (double) to;
        for (int i = 0; i < outFrames; i++) {
            double pos = i * step;
            int k = (int) pos;
            float fr = (float) (pos - k);
            int k1 = Math.min(k + 1, inFrames - 1);
            for (int c = 0; c < 2; c++) {
                int sc = Math.min(c, ch - 1); // mono → les deux côtés
                float a = x[k * ch + sc], b = x[k1 * ch + sc];
                y[2 * i + c] = (short) Math.round(a + (b - a) * fr);
            }
        }
        return y;
    }

    /** Tableau de short extensible. */
    private static final class ShortGrow {
        short[] a;
        int n;

        ShortGrow(int cap) { a = new short[cap]; }

        void add(short v) {
            if (n == a.length) a = java.util.Arrays.copyOf(a, a.length * 2);
            a[n++] = v;
        }
    }
}
