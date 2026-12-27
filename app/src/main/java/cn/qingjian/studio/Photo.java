package cn.qingjian.studio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.Size;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;

final class Photo {
    private Photo() {}

    // ImageDecoder exposes the EXIF-corrected size before allocating pixels.
    // Stop at this point when the caller only needs dimensions.
    private static final class HeaderReady extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final int[] size;
        HeaderReady(Size s) {
            super(null, null, false, false);
            size = new int[]{s.getWidth(), s.getHeight()};
        }
    }

    static int[] dimensions(Context ctx, Uri uri) throws IOException {
        ImageDecoder.Source src = ImageDecoder.createSource(ctx.getContentResolver(), uri);
        try {
            ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
                throw new HeaderReady(info.getSize());
            });
        } catch (HeaderReady ready) {
            return ready.size;
        }
        throw new IOException("没有读到图片尺寸");
    }

    private static long pixelLimit() {
        Runtime rt = Runtime.getRuntime();
        long available = rt.maxMemory() - rt.totalMemory() + rt.freeMemory();
        // Source + rotated copy or output + workspace for decoding/encoding.
        return Math.max(450_000L, Math.min(16_000_000L, (available - (8L << 20)) / 12L));
    }

    static Bitmap load(Context ctx, Uri uri, int longEdge) throws IOException {
        return decode(ctx, uri, longEdge, pixelLimit());
    }

    private static Bitmap decode(Context ctx, Uri uri, int longEdge, long limit) throws IOException {
        final int edge = longEdge > 0 ? longEdge : 6000;
        ImageDecoder.Source source = ImageDecoder.createSource(ctx.getContentResolver(), uri);
        return ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
            Size size = info.getSize();
            int w = size.getWidth(), h = size.getHeight();
            double ratio = Math.min((double) edge / Math.max(w, h),
                    Math.sqrt(limit / ((double) w * h)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            if (ratio < 1) {
                decoder.setTargetSize(Math.max(1, (int) (w * ratio)), Math.max(1, (int) (h * ratio)));
            }
        });
    }

    static Bitmap rotate(Bitmap src, int turns) {
        if ((turns & 3) == 0) return src;
        Matrix m = new Matrix();
        m.setRotate(90f * (turns & 3));
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, false);
    }

    /**
     * One reduced bitmap per mosaic grid. Sample at block centers, clamping
     * the last partial cell just like the video shader. The second pass
     * enlarges this bitmap with nearest-neighbor sampling. Never hold a strong
     * reference to a full-resolution photo after the downsampling pass.
     */
    private static final class Grid {
        Bitmap pixels;
        WeakReference<Bitmap> source;
        int generation;
        long time;
        float across, down;

        void fill(Bitmap src, float nx, float ny, long ms) {
            int gen = src.getGenerationId();
            if (source != null && source.get() == src && generation == gen &&
                    across == nx && down == ny && (!src.isMutable() || ms == time)) return;
            int w = Math.max(1, (int) Math.ceil(nx));
            int h = Math.max(1, (int) Math.ceil(ny));
            if (pixels == null || pixels.getWidth() != w || pixels.getHeight() != h)
                pixels = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas small = new Canvas(pixels);
            small.drawColor(0xff101115);
            Matrix matrix = new Matrix();
            matrix.setScale(nx / src.getWidth(), ny / src.getHeight());
            BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            shader.setLocalMatrix(matrix);
            Paint sample = new Paint(0);
            sample.setFilterBitmap(false);
            sample.setShader(shader);
            small.drawRect(0, 0, w, h, sample);
            source = new WeakReference<>(src);
            generation = gen;
            time = ms;
            across = nx;
            down = ny;
        }
    }

    private static final class Masks {
        final Grid[] grids = new Grid[6];
        final Repair repair = new Repair();
        final Paint paint = new Paint(0);
        final RectF box = new RectF();
        final RectF scaled = new RectF();
        int next;

        Masks() {
            paint.setFilterBitmap(false);
            paint.setColor(0xff101115);
        }

        Grid grid(float nx, float ny) {
            for (Grid g : grids)
                if (g != null && g.across == nx && g.down == ny) return g;
            Grid g = new Grid();
            grids[next] = g;
            next = (next + 1) % grids.length;
            return g;
        }
    }

    private static final ThreadLocal<Masks> CACHE = ThreadLocal.withInitial(Masks::new);

    static void drawMasks(Canvas c, Bitmap src, RectF full, Edit e, long timeMs) {
        drawMasks(c, src, full, e, timeMs, false);
    }

    private static void drawMasks(Canvas c, Bitmap src, RectF full, Edit e, long timeMs, boolean exporting) {
        if (e.masks.isEmpty() || full.isEmpty()) return;
        Masks tmp = CACHE.get();
        int fills = 0;
        for (Edit.Mask m : e.masks)
            if (m.repair == 1 && timeMs >= m.startMs && timeMs < m.endMs) fills++;
        tmp.repair.beginFrame(exporting ? Math.min(1, fills) : fills);
        float w = e.width > 0 ? e.width : full.width();
        float h = e.height > 0 ? e.height : full.height();
        boolean canSample = src != null && !src.isRecycled() && src.getConfig() != Bitmap.Config.HARDWARE;
        int outer = c.save();
        c.clipRect(full);
        // Repairs are beneath both kinds of redaction, regardless of edit order.
        for (int pass = 0; pass < 3; pass++) {
            for (Edit.Mask m : e.masks) {
                int layer = m.repair != 0 ? 0 : m.solid ? 2 : 1;
                if (layer != pass || timeMs < m.startMs || timeMs >= m.endMs ||
                        (m.keys.isEmpty() && m.rect.isEmpty())) continue;
                RectF r = m.at(timeMs);
                tmp.box.set((float) Math.floor(full.left + r.left * full.width()),
                        (float) Math.floor(full.top + r.top * full.height()),
                        (float) Math.ceil(full.left + r.right * full.width()),
                        (float) Math.ceil(full.top + r.bottom * full.height()));
                if (!RectF.intersects(tmp.box, full)) continue;
                if (m.repair != 0) {
                    if(e.donorRedacted(m,timeMs)) c.drawRect(tmp.box,tmp.paint);
                    else if (canSample) tmp.repair.draw(c, src, tmp.box, r, m, timeMs, exporting);
                    continue;
                }
                if (m.solid || !canSample) {
                    c.drawRect(tmp.box, tmp.paint);
                    continue;
                }
                float block = Math.max(1f, Math.min(w, h) * m.block);
                // Cap scratch use on extreme panoramas and malformed inputs.
                block = Math.max(block, Math.max(Math.max(w, h) / 4096f,
                        (float) Math.sqrt(w * h / 262144.0)));
                float nx = w / block, ny = h / block;
                Grid grid = tmp.grid(nx, ny);
                grid.fill(src, nx, ny, timeMs);
                tmp.scaled.set(full.left, full.top,
                        full.left + full.width() * grid.pixels.getWidth() / nx,
                        full.top + full.height() * grid.pixels.getHeight() / ny);
                int save = c.save();
                c.clipRect(tmp.box);
                c.drawBitmap(grid.pixels, null, tmp.scaled, tmp.paint);
                c.restoreToCount(save);
            }
        }
        c.restoreToCount(outer);
    }

    static void export(Context ctx, Uri uri, Edit e, File file, boolean png) throws IOException {
        save(ctx, uri, e, file, png, -1);
    }

    static void exportFrame(Context ctx, Uri uri, Edit e, File file, long ms) throws IOException {
        // All masks, including animated ones, use the original movie timeline.
        long time = Math.max(0, ms);
        save(ctx, uri, e, file, true, time);
    }

    private static void save(Context ctx, Uri uri, Edit e, File file, boolean png, long frameMs)
            throws IOException {
        long limit = pixelLimit();
        for (int attempt = 0; ; attempt++) {
            try {
                render(ctx, uri, e, file, png, limit, frameMs);
                return;
            } catch (OutOfMemoryError ex) {
                if (attempt >= 2 || limit < 900_000L)
                    throw new IOException("可用内存不足，请关闭其他应用后重试", ex);
                limit /= 2;
            } finally {
                CACHE.remove();
            }
        }
    }

    private static Bitmap readFrame(Context ctx, Uri uri, Edit e, long ms, long limit)
            throws IOException {
        if (e.width <= 0 || e.height <= 0) throw new IOException("没有读到视频尺寸");
        int size = Math.max(e.width, e.height);
        double scale = Math.min(1, Math.sqrt(limit / ((double) e.width * e.height)));
        int edge = Math.max(1, Math.min(3840, (int) (size * scale)));
        Bitmap result;
        int rotation = 0;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(ctx, uri);
            String degrees = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (degrees != null) {
                try { rotation = Integer.parseInt(degrees); }
                catch (NumberFormatException ignored) { }
            }
            // A square bounding box keeps portrait material at the expected
            // resolution whether scaling happens before or after rotation.
            int option = MediaMetadataRetriever.OPTION_CLOSEST;
            if (Build.VERSION.SDK_INT >= 30) {
                MediaMetadataRetriever.BitmapParams params = new MediaMetadataRetriever.BitmapParams();
                params.setPreferredConfig(Bitmap.Config.ARGB_8888);
                result = retriever.getScaledFrameAtTime(ms * 1000L, option, edge, edge, params);
            } else {
                result = retriever.getScaledFrameAtTime(ms * 1000L, option, edge, edge);
            }
        } finally {
            retriever.release();
        }
        if (result == null) throw new IOException("读取当前帧失败，请移动进度条后重试");
        // The retriever normally returns an upright bitmap. Some decoders
        // return the original landscape dimensions for a 90° portrait clip.
        int w = result.getWidth(), h = result.getHeight();
        if (rotation % 180 != 0 && e.width != e.height && w != h &&
                (w > h) != (e.width > e.height)) {
            Bitmap upright = rotate(result, rotation / 90);
            if (upright != result) result.recycle();
            result = upright;
        }
        w = result.getWidth();
        h = result.getHeight();
        if (Math.max(w, h) > edge) {
            float f = edge / (float) Math.max(w, h);
            Bitmap small = Bitmap.createScaledBitmap(result, Math.max(1, Math.round(w * f)),
                    Math.max(1, Math.round(h * f)), true);
            if (small != result) result.recycle();
            result = small;
        }
        return result;
    }

    private static void restorePattern(Bitmap src,Bitmap out,PeriodicInk model) {
        int w=src.getWidth(),h=src.getHeight();
        // Refit the opacity stencil on the finest practical raster. Merely
        // enlarging the preview would spread a thin stroke into clear pixels.
        if(w!=model.width||h!=model.height){
            float scale=Math.min(1f,(float)Math.sqrt(4000000d/(w*h)));
            int fw=Math.round(w*scale),fh=Math.round(h*scale);
            if(fw>=model.width*1.1f && Runtime.getRuntime().maxMemory()>
                    Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory()+32L*fw*fh){
                try{
                    Bitmap sampling=scale==1f?src:Bitmap.createScaledBitmap(src,fw,fh,true);
                    int[] data=new int[fw*fh];
                    try{sampling.getPixels(data,0,fw,0,0,fw,fh);}
                    finally{if(sampling!=src)sampling.recycle();}
                    PeriodicInk fine=PeriodicInk.find(data,fw,fh);
                    if(fine!=null&&model.agrees(fine))model=fine;
                }catch(OutOfMemoryError noSpace){
                    // The first stencil still applies to full-size pixels.
                }
            }
        }
        // Process bands with original pixels on both sides. Never read from
        // the in-progress destination, including for a diagonal seam.
        int border=72,rows=Math.min(h,Math.max(96,450000/w));
        int length=w*Math.min(h,rows+2*border);
        int[] pixels=new int[length],restored=new int[length];
        for(int y=0;y<h;y+=rows){
            if(Thread.currentThread().isInterrupted())throw new java.util.concurrent.CancellationException();
            int lo=Math.max(0,y-border),hi=Math.min(h,y+rows+border);
            src.getPixels(pixels,0,w,0,lo,w,hi-lo);
            model.restore(pixels,restored,w,hi-lo,lo,h);
            out.setPixels(restored,(y-lo)*w,w,0,y,w,Math.min(h-y,rows));
        }
    }

    // Only automatic photo jobs carry this pair. Use the actual export size
    // (including any memory fallback), and leave the gap between both intact.
    private static void restoreCorner(Bitmap out, CornerStamp stamp) {
        int w=out.getWidth(),h=out.getHeight();
        int[] logo=stamp.project(stamp.badge,w,h),row=stamp.project(stamp.line,w,h);
        int pad=Math.max(8,2*(logo[3]-logo[1]));
        int x=Math.max(0,Math.min(logo[0],row[0])-pad),y=Math.max(0,logo[1]-pad);
        int width=Math.min(w,Math.max(logo[2],row[2])+pad)-x;
        int height=Math.min(h,row[3]+pad)-y;
        int[] patch=new int[width*height];
        out.getPixels(patch,0,width,x,y,width,height);
        for(int[] rect:new int[][]{logo,row}) {
            rect[0]-=x;rect[2]-=x;rect[1]-=y;rect[3]-=y;
        }
        BadgeRepair.apply(patch,width,height,logo,row);
        out.setPixels(patch,0,width,x,y,width,height);
    }

    private static void render(Context ctx, Uri uri, Edit e, File file, boolean png, long limit, long frameMs)
            throws IOException {
        RectF crop = new RectF(e.crop);
        if (crop.isEmpty() || !crop.intersect(0, 0, 1, 1))
            throw new IOException("请重新选择裁剪区域");
        Bitmap src = frameMs < 0 ? decode(ctx, uri, 6000, limit) : readFrame(ctx, uri, e, frameMs, limit);
        Bitmap out = null;
        try {
            Bitmap upright = rotate(src, e.turns);
            if (src != upright) src.recycle();
            src = upright;
            int outW = Math.max(1, Math.round(crop.width() * src.getWidth()));
            int outH = Math.max(1, Math.round(crop.height() * src.getHeight()));
            out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            float w = outW / crop.width(), h = outH / crop.height();
            RectF full = new RectF(-crop.left * w, -crop.top * h,
                    (1f - crop.left) * w, (1f - crop.top) * h);
            c.drawBitmap(src, null, full, new Paint(Paint.FILTER_BITMAP_FLAG));
            if(e.pattern!=null&&frameMs<0) restorePattern(src,out,e.pattern);
            if(e.corner!=null&&frameMs<0) restoreCorner(out,e.corner);
            drawMasks(c, src, full, e, Math.max(0, frameMs), true);
            e.drawMark(c, new RectF(0, 0, outW, outH));
            if (!png) c.drawColor(Color.WHITE, android.graphics.PorterDuff.Mode.DST_OVER);
            src.recycle();
            src = null;
            try (OutputStream stream = new BufferedOutputStream(new FileOutputStream(file))) {
                if (!out.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG,
                        png ? 100 : e.automatic ? 98 : 95, stream)) throw new IOException("图片编码失败");
            }
        } finally {
            if (src != null) src.recycle();
            if (out != null) out.recycle();
        }
    }
}
