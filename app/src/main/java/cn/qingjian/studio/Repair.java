package cn.qingjian.studio;

import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Works in upright source coordinates. Neither sampling nor the output changes
 * when the user pans, crops or zooms. Read only the four strips OUTSIDE the
 * selected area. A missing side at the edge of the image has zero weight.
 */
final class Repair {
    private static final int WORK_PIXELS = 256 * 1024;
    private final Paint replace = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect from = new Rect();
    private final RectF band = new RectF();
    private final Axis horizontal = new Axis(), vertical = new Axis();
    private int[] pixels = new int[0];
    private final ArrayList<Patch> cache = new ArrayList<>();
    private int next, budget = WORK_PIXELS;

    Repair() {
        // A transparent replacement must remove the old pixels, too.
        replace.setBlendMode(BlendMode.SRC);
    }

    // Android can defer hardware drawing until the display list is replayed.
    // Never modify the same patch twice while building one preview frame.
    void beginFrame(int count) {
        next = 0;
        budget = Math.max(8192, Math.min(WORK_PIXELS, 4 * WORK_PIXELS / Math.max(1, count)));
        while (cache.size() > count) cache.remove(cache.size() - 1);
    }

    private static final class Patch {
        Bitmap bitmap;
        final Rect content = new Rect();
        WeakReference<Bitmap> source;
        int generation, l, t, r, b;
        long time;
        boolean matches(Bitmap src, int x, int y, int right, int bottom, long ms) {
            return l == x && t == y && r == right && b == bottom &&
                    (!src.isMutable() || time == ms) &&
                    generation == src.getGenerationId() && source != null && source.get() == src;
        }
        void allocate(int w, int h) {
            if (bitmap == null || bitmap.getWidth() < w || bitmap.getHeight() < h) {
                // Reserve room while a corner is dragged. Never reconfigure
                // a Bitmap owned by the hardware-rendered preview.
                bitmap = Bitmap.createBitmap(w + w / 6, h + h / 6, Bitmap.Config.ARGB_8888);
            }
            content.set(0, 0, w, h);
        }
    }

    void draw(Canvas canvas, Bitmap src, RectF dst, RectF target, Edit.Mask m,
              long ms, boolean exporting) {
        int sw = src.getWidth(), sh = src.getHeight();
        int l = Math.max(0, (int) Math.floor(target.left * sw));
        int t = Math.max(0, (int) Math.floor(target.top * sh));
        int r = Math.min(sw, (int) Math.ceil(target.right * sw));
        int b = Math.min(sh, (int) Math.ceil(target.bottom * sh));
        int width = r - l, height = b - t;
        if (width < 1 || height < 1) return;
        if (m.repair == 2) {
            RectF clean = m.sourceAt(ms);
            int x = Math.max(0, Math.min(sw - width, l + Math.round((clean.left - target.left) * sw)));
            int y = Math.max(0, Math.min(sh - height, t + Math.round((clean.top - target.top) * sh)));
            from.set(x, y, x + width, y + height);
            canvas.drawBitmap(src, from, dst, replace);
            return;
        }

        // Reuse still-image results for repeated redraws. Mutable video
        // captures change generation on each new frame.
        int slot = exporting ? 0 : next++;
        if (slot == cache.size()) cache.add(new Patch());
        Patch patch = cache.get(slot);
        if (!exporting && patch.matches(src, l, t, r, b, ms)) {
            canvas.drawBitmap(patch.bitmap, patch.content, dst, replace);
            return;
        }

        int w = width, h = height;
        if (!exporting && width * height > budget) {
            double scale = Math.sqrt((double) budget / (width * height));
            w = Math.max(1, (int) (w * scale));
            h = Math.max(1, (int) (h * scale));
        }
        horizontal.read(src, true, l, r, sw, t, height, h);
        vertical.read(src, false, t, b, sh, l, width, w);
        horizontal.prepare(width, w);
        vertical.prepare(height, h);

        // Full-resolution exports use strips, including on very large photos.
        int rows = Math.min(h, WORK_PIXELS / w);
        if (pixels.length < w * rows) pixels = new int[Math.min(WORK_PIXELS, w * rows * 3 / 2)];
        patch.source = null;
        patch.allocate(w, rows);
        for (int y = 0; y < h; y += rows) {
            int count = Math.min(rows, h - y);
            fill(horizontal, vertical, pixels, w, y, count);
            if (exporting && m.traceInk && count == h) StrokeRepair.refine(src, l, t, w, h, pixels);
            patch.bitmap.setPixels(pixels, 0, w, 0, 0, w, count);
            from.set(0, 0, w, count);
            band.set(dst.left, dst.top + dst.height() * y / h,
                    dst.right, dst.top + dst.height() * (y + count) / h);
            canvas.drawBitmap(patch.bitmap, from, band, replace);
        }
        if (!exporting) {
            patch.l = l;
            patch.t = t;
            patch.r = r;
            patch.b = b;
            patch.time = ms;
            patch.generation = src.getGenerationId();
            patch.source = new WeakReference<>(src);
        }
    }

    /**
     * Each row (or column) has two samples and one confidence value. Its
     * distance factors depend only on x (or y), so precompute both separately.
     */
    static final class Axis {
        int[] first = new int[0], last = new int[0], scratch = new int[0];
        float[] confidence = new float[0], ratio = new float[0], weight = new float[0];
        int before, after;

        void read(Bitmap src, boolean across, int lo, int hi, int size,
                  int origin, int span, int samples) {
            if (first.length < span) {
                first = new int[span * 2];
                last = new int[first.length];
                scratch = new int[first.length];
                confidence = new float[first.length];
            }
            before = Math.min(2, lo);
            after = Math.min(2, size - hi);
            if (before > 0) strip(src, across, lo - before, origin, span, first);
            if (after > 0) strip(src, across, hi + after - 1, origin, span, last);
            // Smooth along the donor strips only. A single grain or compression
            // speck on the boundary should not become a line across the repair.
            int radius = Math.min(6, Math.round(Math.min(span, hi - lo) / 56f));
            if (radius > 0 && span >= 5) {
                if (before > 0) filter(first, span, radius);
                if (after > 0) filter(last, span, radius);
            }
            for (int i = 0; i < samples; i++) {
                int j = samples == span ? i : (int) ((i + .5f) * span / samples);
                int a = before > 0 ? first[j] : after > 0 ? last[j] : 0xff808080;
                int b = after > 0 ? last[j] : a;
                first[i] = a;
                last[i] = b;
                int dr = (a >> 16 & 255) - (b >> 16 & 255);
                int dg = (a >> 8 & 255) - (b >> 8 & 255);
                int db = (a & 255) - (b & 255);
                confidence[i] = 1f / (1f + 8f / 65025f * (dr * dr + dg * dg + db * db));
            }
        }

        private void filter(int[] line, int length, int radius) {
            System.arraycopy(line, 0, scratch, 0, length);
            for (int i=2;i<length-2;i++) {
                int d = Math.min(radius, Math.min(i,length-1-i)/2);
                int a=scratch[i-2*d], b=scratch[i-d], c=scratch[i], e=scratch[i+d], f=scratch[i+2*d];
                if (((a & b & c & e & f) >>> 24) != 255) continue;
                int color=0xff000000;
                for (int shift=0;shift<=16;shift+=8) {
                    int v=(a>>>shift&255)+4*(b>>>shift&255)+6*(c>>>shift&255)+4*(e>>>shift&255)+(f>>>shift&255);
                    color |= ((v+8)>>4)<<shift;
                }
                line[i]=color;
            }
        }

        private void strip(Bitmap src, boolean across, int pos, int origin, int span, int[] out) {
            if (across) src.getPixels(out, 0, 1, pos, origin, 1, span);
            else src.getPixels(out, 0, span, origin, pos, span, 1);
        }

        void prepare(int length, int count) {
            if (ratio.length < count) {
                ratio = new float[count * 2];
                weight = new float[ratio.length];
            }
            for (int i = 0; i < count; i++) {
                float p = (i + .5f) * length / count;
                float a = p + before - .5f, b = length - p + after - .5f;
                if (before > 0 && after > 0) {
                    ratio[i] = a / (a + b);
                    weight[i] = 1f / (a * b);
                } else {
                    ratio[i] = 0;
                    float d = before > 0 ? a : b;
                    weight[i] = before + after == 0 ? 0 : .35f / (d * d);
                }
            }
        }
    }

    static void fill(Axis h, Axis v, int[] out, int width, int y0, int rows) {
        if (h.before + h.after + v.before + v.after == 0) {
            Arrays.fill(out, 0, width * rows, 0xff808080);
            return;
        }
        int index = 0;
        for (int y = y0; y < y0 + rows; y++) {
            int l = h.first[y], r = h.last[y];
            for (int x = 0; x < width; x++) {
                int t = v.first[x], b = v.last[x];
                float wh = h.weight[x] * h.confidence[y];
                float wv = v.weight[y] * v.confidence[x];
                float u = wh / (wh + wv);
                float wr = u * h.ratio[x], wl = u - wr;
                float wb = (1 - u) * v.ratio[y], wt = 1 - u - wb;
                int alpha = 255;
                if (((l & r & t & b) >>> 24) != 255) {
                    // Bitmap.getPixels exposes straight alpha. Interpolate
                    // premultiplied colors to avoid dark seams in a PNG.
                    wl *= l >>> 24;
                    wr *= r >>> 24;
                    wt *= t >>> 24;
                    wb *= b >>> 24;
                    float a = wl + wr + wt + wb;
                    alpha = (int) (a + .5f);
                    if (alpha == 0) { out[index++] = 0; continue; }
                    wl /= a; wr /= a; wt /= a; wb /= a;
                }
                int red = (int) ((l >> 16 & 255) * wl + (r >> 16 & 255) * wr +
                        (t >> 16 & 255) * wt + (b >> 16 & 255) * wb + .5f);
                int green = (int) ((l >> 8 & 255) * wl + (r >> 8 & 255) * wr +
                        (t >> 8 & 255) * wt + (b >> 8 & 255) * wb + .5f);
                int blue = (int) ((l & 255) * wl + (r & 255) * wr +
                        (t & 255) * wt + (b & 255) * wb + .5f);
                out[index++] = alpha << 24 | red << 16 | green << 8 | blue;
            }
        }
    }
}
