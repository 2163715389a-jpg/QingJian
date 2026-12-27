package cn.qingjian.studio;

import android.graphics.Bitmap;
import android.graphics.RectF;
import java.util.ArrayList;

/** A one-shot suggestion for the clone tool. The user can always move it. */
final class SampleFinder {
    private static final int EDGE = 320, N = 8;
    private final int w, h;
    private final int[] pixels;
    private final RectF target, crop;
    private final ArrayList<RectF> blocked = new ArrayList<>();
    private final int[] reference = new int[4 * N];
    private final boolean[] valid = new boolean[4 * N];
    private final float[] x = new float[4 * N], y = new float[4 * N];
    private final float gapX, gapY;
    private int mean, samples;
    private float variation, best = Float.POSITIVE_INFINITY, bestX, bestY;

    static void suggest(Bitmap image, Edit e, Edit.Mask m, long ms) {
        m.suggestSource(ms, e.crop, e.width, e.height);
        if (image == null || image.isRecycled() || image.getConfig() == Bitmap.Config.HARDWARE) return;
        try {
            SampleFinder finder = new SampleFinder(image, e, m, ms);
            if (!finder.target.isEmpty() && finder.search()) {
                m.offsetX = finder.bestX - finder.target.left;
                m.offsetY = finder.bestY - finder.target.top;
            }
        } catch (RuntimeException | OutOfMemoryError ignored) {
            // A disappearing TextureView or a low-memory device can still
            // use the geometric suggestion. Never modify the preview bitmap.
        }
    }

    private SampleFinder(Bitmap image, Edit e, Edit.Mask mask, long ms) {
        target = mask.at(ms);
        crop = e.crop;
        for (Edit.Mask other : e.masks) {
            if (other == mask || ms < other.startMs || ms >= other.endMs) continue;
            RectF occupied = other.at(ms);
            if (!occupied.isEmpty()) blocked.add(occupied);
        }
        blocked.add(target);
        int iw = image.getWidth(), ih = image.getHeight();
        gapX = Math.max(2.5f / iw, .003f);
        gapY = Math.max(2.5f / ih, .003f);
        float scale = Math.min(1, EDGE / (float) Math.max(iw, ih));
        w = Math.max(1, Math.round(iw * scale));
        h = Math.max(1, Math.round(ih * scale));
        pixels = new int[w * h];
        Bitmap thumb = Bitmap.createScaledBitmap(image, w, h, true);
        try { thumb.getPixels(pixels, 0, w, 0, 0, w, h); }
        finally { if (thumb != image) thumb.recycle(); }
    }

    private int pixel(float u, float v) {
        return pixels[Math.max(0, Math.min(h - 1, (int) (v * h))) * w +
                      Math.max(0, Math.min(w - 1, (int) (u * w)))];
    }

    // Green-weighted colour and opacity difference, also used for local contrast.
    private static int difference(int a, int b) {
        return (Math.abs((a >>> 24) - (b >>> 24)) * 2
                + Math.abs((a >> 16 & 255) - (b >> 16 & 255))
                + Math.abs((a >> 8 & 255) - (b >> 8 & 255)) * 2
                + Math.abs((a & 255) - (b & 255))) / 4;
    }

    private void sample(int i, float px, float py, float localX, float localY) {
        if (!crop.contains(px, py)) return;
        for (int j = 0; j < blocked.size(); j++)
            if (blocked.get(j).contains(px, py)) return;
        x[i] = localX;
        y[i] = localY;
        valid[i] = true;
        reference[i] = pixel(px, py);
        samples++;
    }

    private boolean search() {
        float tw = target.width(), th = target.height();
        float rangeX = crop.width() - tw, rangeY = crop.height() - th;
        if (rangeX < 0 || rangeY < 0) return false;
        // Compare the outside of the destination with the INSIDE of a donor.
        // Skip off-canvas edges instead of reading the watermark at the border.
        float sx = 1.5f / w, sy = 1.5f / h;
        float ix = Math.min(tw * .25f, .75f / w), iy = Math.min(th * .25f, .75f / h);
        for (int i = 0; i < N; i++) {
            float f = (i + .5f) / N;
            sample(i, target.left + tw * f, target.top - sy, tw * f, iy);
            sample(N + i, target.left + tw * f, target.bottom + sy, tw * f, th - iy);
            sample(2 * N + i, target.left - sx, target.top + th * f, ix, th * f);
            sample(3 * N + i, target.right + sx, target.top + th * f, tw - ix, th * f);
        }
        if (samples == 0) return false;
        int a = 0, r = 0, g = 0, b = 0;
        for (int i = 0; i < reference.length; i++) if (valid[i]) {
            int c = reference[i];
            a += c >>> 24;
            r += c >> 16 & 255;
            g += c >> 8 & 255;
            b += c & 255;
        }
        mean = a / samples << 24 | r / samples << 16 | g / samples << 8 | b / samples;
        for (int i = 0; i < reference.length; i++)
            if (valid[i]) variation += difference(reference[i], mean);
        variation = variation / samples * 1.8f + 5;

        // Look along adjacent rows and columns first, then cover the crop
        // coarsely. A fixed candidate budget avoids scanning the full image.
        for (int d = 0; d < 3; d++) {
            float dx = (tw + 2 * gapX) * (1 + d * .5f);
            float dy = (th + 2 * gapY) * (1 + d * .5f);
            for (int j = -3; j <= 3; j++) {
                float u = target.left + j * tw / 3, v = target.top + j * th / 3;
                tryAt(u, target.top - dy);
                tryAt(u, target.top + dy);
                tryAt(target.left - dx, v);
                tryAt(target.left + dx, v);
            }
        }
        for (int j = 0; j <= 8; j++) for (int i = 0; i <= 8; i++)
            tryAt(crop.left + rangeX * i / 8, crop.top + rangeY * j / 8);
        if (!Float.isFinite(best)) return false;
        for (int step = 0; step < 3; step++) {
            float u = bestX, v = bestY;
            float dx = Math.max(1f / w, tw / (8 << step));
            float dy = Math.max(1f / h, th / (8 << step));
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++)
                if (i != 0 || j != 0) tryAt(u + i * dx, v + j * dy);
        }
        return true;
    }

    private void tryAt(float u, float v) {
        float tw = target.width(), th = target.height();
        u = Math.max(crop.left, Math.min(crop.right - tw, u));
        v = Math.max(crop.top, Math.min(crop.bottom - th, v));
        for (int j = 0; j < blocked.size(); j++) {
            RectF q = blocked.get(j);
            if (u < q.right + gapX && v < q.bottom + gapY &&
                    u + tw > q.left - gapX && v + th > q.top - gapY) return;
        }

        float seam = 0;
        int previous = 0;
        for (int i = 0; i < reference.length; i++) if (valid[i]) {
            int c = pixel(u + x[i], v + y[i]);
            seam += difference(c, reference[i]);
            if (i % N != 0 && valid[i - 1])
                seam += .4f * Math.abs(difference(c, previous) -
                        difference(reference[i], reference[i - 1]));
            previous = c;
        }
        // Penalize unexpected high-contrast details inside an otherwise
        // matching patch (e.g. letters on a wall or another face in a crowd).
        float excess = 0, peak = 0;
        for (int j = 0; j < 4; j++) for (int i = 0; i < 5; i++) {
            int c = pixel(u + tw * (i + .5f) / 5, v + th * (j + .5f) / 4);
            float delta = Math.max(0, difference(c, mean) - variation);
            excess += delta;
            peak = Math.max(peak, delta);
        }
        float dx = (u - target.left) * w, dy = (v - target.top) * h;
        float distance = (float) Math.sqrt(dx * dx + dy * dy);
        float score = seam / samples + excess / 50 + .12f * peak + 10 * distance / Math.max(w, h);
        if (score < best) { best = score; bestX = u; bestY = v; }
    }
}
