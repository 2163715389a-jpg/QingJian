package cn.qingjian.studio;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.TreeMap;
import java.util.Map;

/**
 * Mask and crop coordinates use the full upright picture. The mark instead
 * belongs to the cropped output, so moving the crop keeps the mark on screen.
 */
final class Edit {
    int width, height, turns;
    RectF crop = new RectF(0, 0, 1, 1);
    ArrayList<Mask> masks = new ArrayList<>();
    long startMs, endMs = Long.MAX_VALUE;
    boolean mute;

    static final class Mask {
        RectF rect = new RectF();
        boolean solid;
        float block = .032f;
        long startMs, endMs = Long.MAX_VALUE;

        // Points are keyed to the original movie, independent of the export cut.
        final TreeMap<Long, RectF> keys = new TreeMap<>();
        RectF at(long ms) {
            if (keys.isEmpty()) return rect;
            Map.Entry<Long, RectF> a = keys.floorEntry(ms), b = keys.ceilingEntry(ms);
            if (a == null) return b.getValue();
            if (b == null || a.getKey().equals(b.getKey())) return a.getValue();
            float f = (float) (ms-a.getKey()) / (b.getKey()-a.getKey());
            RectF l = a.getValue(), h = b.getValue();
            return new RectF(l.left+(h.left-l.left)*f, l.top+(h.top-l.top)*f,
                             l.right+(h.right-l.right)*f, l.bottom+(h.bottom-l.bottom)*f);
        }
        RectF editableAt(long ms) {
            if (keys.isEmpty()) return rect;
            RectF point = keys.get(ms);
            if (point == null) {
                point = new RectF(at(ms));
                keys.put(ms, point);
            }
            return point;
        }

        Mask copy() {
            Mask m = new Mask();
            m.rect.set(rect);
            for (Map.Entry<Long, RectF> k : keys.entrySet())
                m.keys.put(k.getKey(), new RectF(k.getValue()));
            m.solid = solid;
            m.block = block;
            m.startMs = startMs;
            m.endMs = endMs;
            return m;
        }
    }

    String text = "";
    Bitmap logo;
    boolean tile;
    float markX = .75f, markY = .86f, size = .06f, angle;
    int color = Color.WHITE, alpha = 210;

    Edit copy() {
        Edit e = new Edit();
        e.width = width;
        e.height = height;
        e.turns = turns;
        e.crop.set(crop);
        for (Mask m : masks) e.masks.add(m.copy());
        e.startMs = startMs;
        e.endMs = endMs;
        e.mute = mute;
        e.text = text;
        // Logos are read-only. Undo states and exports can safely share one.
        e.logo = logo;
        e.tile = tile;
        e.markX = markX;
        e.markY = markY;
        e.size = size;
        e.angle = angle;
        e.color = color;
        e.alpha = alpha;
        return e;
    }

    private boolean validLogo() {
        return logo != null && !logo.isRecycled();
    }

    boolean hasMark() {
        return validLogo() || (text != null && !text.trim().isEmpty());
    }

    Bitmap overlay(int outW, int outH) {
        if (!hasMark() || alpha <= 0 || outW < 1 || outH < 1) return null;
        Bitmap result = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        drawMark(new Canvas(result), new RectF(0, 0, outW, outH));
        return result;
    }

    private static float clamp(float x, float from, float to) {
        return Math.max(from, Math.min(x, to));
    }

    void drawMark(Canvas c, RectF dest) {
        if (!hasMark() || alpha <= 0 || dest.isEmpty()) return;
        final boolean image = validLogo();
        final float shortEdge = Math.min(dest.width(), dest.height());
        final float em = shortEdge * clamp(size, .002f, .95f);
        final float rotation = Float.isFinite(angle) ? angle % 360f : 0f;
        final String line = image ? "" : text.replace('\n', ' ').replace('\r', ' ');
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColor(color);
        p.setAlpha(Math.min(255, alpha));

        // Work in a common text coordinate system for all output resolutions.
        // Measure both advances and ink, including overhangs and fallback fonts.
        final float ref = 128f;
        float w, h, scale, x = 0, y = 0;
        if (image) {
            w = logo.getWidth();
            h = logo.getHeight();
            scale = 4f * em / w;
        } else {
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            p.setTextSize(ref);
            p.setSubpixelText(true);
            Rect ink = new Rect();
            p.getTextBounds(line, 0, line.length(), ink);
            Paint.FontMetrics fm = p.getFontMetrics();
            float left = Math.min(0, ink.left);
            float right = Math.max(p.measureText(line), ink.right);
            float top = Math.min(fm.ascent, ink.top);
            float bottom = Math.max(fm.descent, ink.bottom);
            x = -(left + right) * .5f;
            y = -(top + bottom) * .5f;
            w = right - left + ref * .32f;
            h = bottom - top + ref * .36f;
            scale = em / ref;
            int shadow = Color.luminance(color) < .17f ? Color.WHITE : Color.BLACK;
            p.setShadowLayer(.065f * ref, 0, .045f * ref,
                    (shadow & 0x00ffffff) | (Math.round(p.getAlpha() * .57f) << 24));
        }
        // Fit the *rotated* bounding box. A vertical logo or long label can
        // therefore still be dragged all the way to any of the four corners.
        double radians = Math.toRadians(rotation);
        float cs = (float) Math.abs(Math.cos(radians));
        float sn = (float) Math.abs(Math.sin(radians));
        float boxW = w * cs + h * sn, boxH = h * cs + w * sn;
        float pad = shortEdge * .012f;
        scale = Math.min(scale, Math.min((dest.width() - 2 * pad) / boxW,
                (dest.height() - 2 * pad) / boxH));
        if (!(scale > 0f) || !Float.isFinite(scale)) return;
        boxW *= scale;
        boxH *= scale;
        float cx = clamp(dest.left + dest.width() * markX,
                dest.left + boxW / 2 + pad, dest.right - boxW / 2 - pad);
        float cy = clamp(dest.top + dest.height() * markY,
                dest.top + boxH / 2 + pad, dest.bottom - boxH / 2 - pad);
        RectF imgRect = image ? new RectF(-w / 2, -h / 2, w / 2, h / 2) : null;

        // Bound the number of repetitions even for panoramas and tiny fonts.
        float dx = Math.max(boxW + .14f * shortEdge, Math.max(.52f * shortEdge, dest.width() / 18));
        float dy = Math.max(boxH + .11f * shortEdge, Math.max(.29f * shortEdge, dest.height() / 22));
        int nx = tile ? 1 + (int) Math.ceil(dest.width() / dx) : 0;
        int ny = tile ? 1 + (int) Math.ceil(dest.height() / dy) : 0;
        int outer = c.save();
        c.clipRect(dest);
        for (int row = -ny; row <= ny; row++) {
            float py = cy + row * dy;
            if (py + boxH / 2 < dest.top || py - boxH / 2 > dest.bottom) continue;
            for (int col = -nx; col <= nx; col++) {
                float px = cx + (col + (row & 1) * .5f) * dx;
                if (px + boxW / 2 < dest.left || px - boxW / 2 > dest.right) continue;
                int item = c.save();
                c.translate(px, py);
                c.rotate(rotation);
                c.scale(scale, scale);
                if (image) c.drawBitmap(logo, null, imgRect, p);
                else c.drawText(line, x, y, p);
                c.restoreToCount(item);
            }
        }
        c.restoreToCount(outer);
    }
}
