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
    boolean mute, compact, automatic;
    PeriodicInk pattern;
    CornerStamp corner;

    boolean hasRepairs() {
        return corner!=null || pattern!=null || !masks.isEmpty();
    }

    static final class Mask {
        RectF rect = new RectF();
        boolean solid, traceInk;
        // 0 = privacy mask, 1 = directional fill, 2 = displaced source patch.
        int repair;
        float offsetX, offsetY;

        RectF sourceAt(long ms) {
            RectF r = new RectF(at(ms));
            r.offset(Math.max(-r.left, Math.min(1 - r.right, offsetX)),
                     Math.max(-r.top, Math.min(1 - r.bottom, offsetY)));
            return r;
        }

        // Prefer the closest unobstructed side inside the current viewport.
        void suggestSource(long ms, RectF view, int width, int height) {
            RectF r = at(ms);
            float gapX = Math.max(3f / width, .006f), gapY = Math.max(3f / height, .006f);
            float dx = r.width()+gapX, dy = r.height()+gapY;
            float[] xs = {0, 0, -dx, dx}, ys = {-dy, dy, 0, 0};
            double best = Double.POSITIVE_INFINITY;
            for (int i=0;i<4;i++) {
                float x = Math.max(Math.min(0,view.left-r.left),Math.min(Math.max(0,view.right-r.right),xs[i]));
                float y = Math.max(Math.min(0,view.top-r.top),Math.min(Math.max(0,view.bottom-r.bottom),ys[i]));
                double overlap = Math.max(0,1-Math.abs(x)/Math.max(.000001f,r.width()))
                        * Math.max(0,1-Math.abs(y)/Math.max(.000001f,r.height()));
                double score = overlap * 100000 + Math.hypot(width * x,height * y)
                        + ((x!=xs[i]||y!=ys[i]) ? 50 : 0);
                if (score<best) { best=score; offsetX=x; offsetY=y; }
            }
        }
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
            m.solid = solid; m.traceInk = traceInk;
            m.repair = repair;
            m.offsetX = offsetX;
            m.offsetY = offsetY;
            m.block = block;
            m.startMs = startMs;
            m.endMs = endMs;
            return m;
        }
    }

    // Clone pixels come from the unedited input. A later redaction on a
    // different part of the frame must not expose its contents via a clone.
    boolean donorRedacted(Mask clone, long ms) {
        if (clone.repair!=2) return false;
        RectF source=clone.sourceAt(ms);
        source.inset(-1f/Math.max(1,width), -1f/Math.max(1,height));
        for (Mask m:masks)
            if (m.repair==0 && ms>=m.startMs && ms<m.endMs && RectF.intersects(m.at(ms),source))
                return true;
        return false;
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
        e.automatic = automatic;
        e.pattern = pattern;
        e.corner = corner;
        e.compact = compact;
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
