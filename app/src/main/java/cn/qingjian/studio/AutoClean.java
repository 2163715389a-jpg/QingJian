package cn.qingjian.studio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;

/**
 * Worker-only analysis. Positions are normalized against the unscaled upright
 * original, so the output encoder never receives an analysis thumbnail.
 */
final class AutoClean {
    private static final int PHOTO_EDGE = 960, VIDEO_EDGE = 640;
    private static final int MAX_SAMPLES = 600;
    private AutoClean() {}

    static void check(VideoExport.Listener listener) {
        if (Thread.currentThread().isInterrupted() || listener.cancelled())
            throw new CancellationException();
    }

    static Edit analyze(Context ctx, Uri src, boolean video, VideoExport.Listener listener) throws Exception {
        check(listener);
        Edit edit = new Edit();
        edit.automatic = true;
        if (video) {
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(ctx, src);
                scan(r, edit, listener);
            } finally {
                r.release();
            }
        } else {
            listener.progress(5);
            int[] dim = Photo.dimensions(ctx, src);
            edit.width = dim[0];
            edit.height = dim[1];
            Bitmap thumb = Photo.load(ctx, src, PHOTO_EDGE);
            try {
                check(listener);
                listener.progress(27);
                photo(thumb, edit);
            } finally {
                thumb.recycle();
            }
        }
        check(listener);
        if (RepairCheck.check(edit, 0, edit.endMs) != null)
            throw new IOException("未能确定合适的背景区域，已保留原件");
        listener.progress(100);
        return edit;
    }

    static int photo(Bitmap bitmap, Edit edit) {
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        if (edit.width < 1 || edit.height < 1) {
            edit.width = w;
            edit.height = h;
        }
        float scale = Math.min(1f, PHOTO_EDGE / (float)Math.max(w,h));
        int dw = Math.max(1,Math.round(w*scale)), dh = Math.max(1,Math.round(h*scale));
        Bitmap small = scale < 1f ? Bitmap.createScaledBitmap(bitmap,dw,dh,true) : bitmap;
        int[] data = new int[dw*dh];
        try {
            small.getPixels(data,0,dw,0,0,dw,dh);
        } finally {
            if (small != bitmap) small.recycle();
        }
        edit.corner = CornerStamp.find(data,dw,dh);
        edit.pattern = PeriodicInk.find(data,dw,dh);
        // Repeated marks are recovered stroke by stroke in one pass. Filling
        // rectangular detections on top would erase the intervening texture.
        if (edit.pattern != null) return edit.corner==null ? 1 : 2;
        List<WatermarkDetector.Hit> hits = WatermarkDetector.detect(data,dw,dh);
        int found = edit.corner==null ? 0 : 1;
        float total = 0;
        for (WatermarkDetector.Hit hit : hits) {
            if (!(hit.score >= .72f)) continue;
            // The account line and logo will be reconstructed together.
            // Do not run a second fill on the isolated nickname afterwards.
            // On an image with a verified two-part corner signature, low-confidence
            // secondary hits are often material grain or lettering on the object.
            if (edit.corner != null && (edit.corner.overlaps(hit) || hit.score < .88f)) continue;
            RectF rect = new RectF(hit.left/(float)dw, hit.top/(float)dh,
                    hit.right/(float)dw, hit.bottom/(float)dh);
            if (!rect.intersect(0,0,1,1)) continue;
            float area = rect.width()*rect.height();
            if (area > .14f || area + total > .20f) continue;
            boolean duplicate = false;
            for (Edit.Mask other : edit.masks) {
                RectF overlap = new RectF(rect);
                if (overlap.intersect(other.rect) && overlap.width()*overlap.height() >
                        .35f*Math.min(area,other.rect.width()*other.rect.height())) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) continue;
            Edit.Mask mask = new Edit.Mask();
            mask.rect.set(rect);
            mask.repair = 1;
            mask.traceInk = true;
            edit.masks.add(mask);
            total += area;
            if (++found == 8) break;
        }
        return found;
    }

    /** Use precise presentation times. Seeking to nearby I-frames would
     * incorrectly freeze a moving mark for the length of a GOP. */
    static int scan(MediaMetadataRetriever r, Edit edit, VideoExport.Listener listener) throws IOException {
        int w = MainActivity.meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
        int h = MainActivity.meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
        int rot = MainActivity.meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
        boolean swap = rot % 180 != 0;
        edit.width = swap ? h : w;
        edit.height = swap ? w : h;
        long duration = MainActivity.meta(r,MediaMetadataRetriever.METADATA_KEY_DURATION);
        if (duration <= 0 || w <= 0 || h <= 0) throw new IOException("无法读取视频时长或尺寸");
        edit.endMs = duration;
        int frameCount = MainActivity.meta(r,MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
        int step = (int)Math.max(1,Math.min(250,frameCount>0 ? Math.round(duration/(double)frameCount) : 33));
        long last = Math.max(0, duration - step);
        int samples = (int)Math.min(MAX_SAMPLES,1+(last + 99)/100);
        if (frameCount>0) {
            // Very short, low-frame-count clips can switch corners in a single frame.
            samples = duration<=5000 && frameCount<=96 ? frameCount : Math.min(frameCount,samples);
        }
        int edge = Math.min(Math.max(w,h),VIDEO_EDGE);
        AutoTracks tracks = new AutoTracks();
        if(frameCount>0) tracks.setFrameInterval(step);
        WatermarkDetector detector = new WatermarkDetector();
        int[] px = null;
        int good = 0;
        for (int i=0; i<samples; i++) {
            check(listener);
            long ms = samples == 1 ? 0 : (last*i + (samples-1)/2)/(samples-1);
            if (samples>1 && frameCount>0) {
                long frameIndex = Math.round(i*(frameCount-1d)/(samples-1));
                ms = Math.min(duration-1, Math.round(frameIndex*(double)duration/frameCount));
            }
            Bitmap frame = null;
            try {
                frame = r.getScaledFrameAtTime(ms*1000L,MediaMetadataRetriever.OPTION_CLOSEST,edge,edge);
                if (frame == null) continue;
                if (swap && w != h && frame.getWidth()!=frame.getHeight() &&
                        (frame.getWidth()>frame.getHeight()) != (edit.width>edit.height)) {
                    Bitmap upright = Photo.rotate(frame,((rot%360+360)%360)/90);
                    if (frame!=upright) frame.recycle();
                    frame = upright;
                }
                if (frame.getConfig()==Bitmap.Config.HARDWARE) {
                    Bitmap software=frame.copy(Bitmap.Config.ARGB_8888,false);
                    frame.recycle(); frame=software;
                }
                int fw=frame.getWidth(), fh=frame.getHeight();
                if (px==null || px.length!=fw*fh) px = new int[fw*fh];
                frame.getPixels(px,0,fw,0,0,fw,fh);
                check(listener);
                if(edit.pattern==null&&(good==0||i==samples/2&&samples>=6||i==samples/4&&samples>=48)){
                    edit.pattern=PeriodicInk.find(px,fw,fh);
                }
                boolean tiled=edit.pattern!=null&&edit.pattern.observe(ms,px,fw,fh);
                tracks.add(ms,px,fw,fh,tiled?null:detector.frame(px,fw,fh));
                good++;
            } finally {
                if (frame!=null) frame.recycle();
            }
            listener.progress((i+1)*99/samples);
        }
        if (good<1 || good*3 < samples*2) throw new IOException("未能读取足够的视频帧，请确认视频可正常播放");
        check(listener);
        if(edit.pattern!=null&&!edit.pattern.confirm(good))edit.pattern=null;
        return tracks.finish(edit)+(edit.pattern!=null?1:0);
    }
}
