package cn.qingjian.studio;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.CancellationException;

/** Single-use, synchronous export on a worker thread. All edit times refer to the original file. */
final class VideoExport {
    interface Listener {
        void progress(int percent);
        boolean cancelled();
    }

    private static final String AUDIO_ERROR = "原声音轨无法写入 MP4，请开启静音后再导出";
    private static final String AVC = MediaFormat.MIMETYPE_VIDEO_AVC;
    private static final int END = MediaCodec.BUFFER_FLAG_END_OF_STREAM;
    private static final int CONFIG = MediaCodec.BUFFER_FLAG_CODEC_CONFIG;
    private final Edit edit;
    private final Listener listener;
    private final long beginUs, endUs;
    private final MediaCodec.BufferInfo decoded = new MediaCodec.BufferInfo();
    private final MediaCodec.BufferInfo encoded = new MediaCodec.BufferInfo();
    private final MediaCodec.BufferInfo audioInfo = new MediaCodec.BufferInfo();
    private MediaExtractor video, audio;
    private MediaCodec decoder, encoder;
    private MediaMuxer muxer;
    private Surface encodeSurface;
    private ExportGL gl;
    private MediaFormat audioFormat;
    private ByteBuffer audioData;
    private int maxFps=30,sourceBits;
    private int videoTrack = -1, audioTrack = -1, lastPercent = -1;
    private long lastVideoUs = -1, lastAudioUs = -1, firstFrame = -1, frameSlot = -1;
    private boolean inputDone, decoderDone, encoderDone, muxing;

    private VideoExport(Edit e, Listener cb) {
        edit = e;
        listener = cb;
        beginUs = Math.max(0, e.startMs) * 1000L;
        endUs = Math.min((Long.MAX_VALUE - 3000000L) / 1000L, e.endMs) * 1000L;
    }

    static void run(Context ctx, Uri uri, File out, Edit e, Listener cb) throws Exception {
        VideoExport job = new VideoExport(e, cb);
        try {
            job.export(ctx, uri, out);
        } catch (MediaCodec.CodecException ex) {
            throw new IOException("系统编解码器无法处理这个视频，请关闭其他视频应用或尝试普通 SDR 视频", ex);
        } finally {
            job.close();
        }
    }

    private void check() {
        if (listener.cancelled() || Thread.currentThread().isInterrupted())
            throw new CancellationException("已取消导出");
    }

    private void report(int value) {
        if (value > lastPercent) {
            lastPercent = value;
            listener.progress(value);
        }
    }

    private void export(Context ctx, Uri uri, File out) throws Exception {
        if (endUs <= beginUs || edit.crop.isEmpty()) throw new IOException("请重新选择截取范围");
        check();
        report(0);
        video = new MediaExtractor();
        video.setDataSource(ctx, uri, null);
        int vi = -1, ai = -1;
        for (int i = 0; i < video.getTrackCount(); i++) {
            String mime = video.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime == null) continue;
            if (vi < 0 && mime.startsWith("video/")) vi = i;
            if (ai < 0 && mime.startsWith("audio/")) ai = i;
        }
        if (vi < 0) throw new IOException("文件里没有可读的视频轨道");
        if (ai >= 0 && !edit.mute) openAudio(ctx, uri, ai);
        video.selectTrack(vi);
        if (beginUs > 0) video.seekTo(beginUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        MediaFormat src = video.getTrackFormat(vi);
        sourceBits=src.getInteger(MediaFormat.KEY_BIT_RATE,0);
        int rotation = src.getInteger(MediaFormat.KEY_ROTATION, 0);
        // Rotation is applied exactly once by the renderer, before crop and masks.
        src.setInteger(MediaFormat.KEY_ROTATION, 0);
        if (Build.VERSION.SDK_INT >= 31) {
            src.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0);
            int transfer = src.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0);
            if (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG)
                src.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
        }

        int fps = 30;
        Number rate = src.getNumber(MediaFormat.KEY_FRAME_RATE);
        if (rate != null && rate.doubleValue() > 0)
            fps = Math.max(1, Math.min(edit.automatic ? 60 : 30, Math.round(rate.floatValue())));
        MediaFormat target;
        try {
            target=chooseFormat(fps,edit.automatic);
        } catch(IOException unsupported) {
            if(!edit.automatic)throw unsupported;
            target=chooseFormat(Math.min(fps,30),false);
        }
        encodeSurface = encoder.createInputSurface();
        encoder.start();
        gl = new ExportGL();
        gl.open(encodeSurface, target.getInteger(MediaFormat.KEY_WIDTH), target.getInteger(MediaFormat.KEY_HEIGHT),
                src.getInteger(MediaFormat.KEY_WIDTH), src.getInteger(MediaFormat.KEY_HEIGHT), rotation, edit);
        check();
        decoder = MediaCodec.createDecoderByType(src.getString(MediaFormat.KEY_MIME));
        decoder.configure(src, gl.decoderSurface, null, 0);
        decoder.start();
        muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        long lastWork = SystemClock.elapsedRealtime();
        while (!encoderDone) {
            check();
            // Always take pending encoded buffers before sending more to the EGL queue.
            boolean worked = drain();
            if (!inputDone && !decoderDone) worked |= feed();
            if (!decoderDone) worked |= renderFrame(worked ? 0 : 2500);
            if (worked) lastWork = SystemClock.elapsedRealtime();
            else if (SystemClock.elapsedRealtime() - lastWork > 30000)
                throw new IOException("视频处理超时，请尝试较短的片段或普通 SDR 视频");
        }
        if (lastVideoUs < 0) throw new IOException("所选片段没有可导出的视频帧，请加长片段");
        copyAudio(endUs);
        writeEnd(videoTrack, lastVideoUs);
        if (lastAudioUs >= 0) writeEnd(audioTrack, lastAudioUs);
        check();
        muxing = false;
        muxer.stop();
        report(100);
    }

    /** Preserve the crop's aspect ratio, obey hardware alignment, respect the selected output size. */
    private MediaFormat chooseFormat(int fps,boolean high) throws IOException {
        double w = edit.width * edit.crop.width(), h = edit.height * edit.crop.height();
        int wide = edit.compact ? 1280 : high ? 3840 : 1920, narrow = edit.compact ? 720 : high ? 2160 : 1080;
        double maximum = Math.min((double)wide / Math.max(w, h), (double)narrow / Math.min(w, h));
        if (Math.min(w, h) <= 0) throw new IOException("请重新选择裁剪范围");
        for (MediaCodecInfo ci : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!ci.isEncoder()) continue;
            MediaCodecInfo.CodecCapabilities caps;
            try { caps = ci.getCapabilitiesForType(AVC); }
            catch (IllegalArgumentException ignored) { continue; }
            MediaCodecInfo.VideoCapabilities vc = caps.getVideoCapabilities();
            if (vc == null) continue;
            int aw = Math.max(2, vc.getWidthAlignment()), ah = Math.max(2, vc.getHeightAlignment());
            double minScale = Math.max(vc.getSupportedWidths().getLower() / w, vc.getSupportedHeights().getLower() / h);
            double scale = Math.min(maximum, Math.max(1.0, minScale));
            int ow = (int) Math.round(w * scale / aw) * aw;
            int oh = (int) Math.round(h * scale / ah) * ah;
            if (ow > (w >= h ? wide : narrow)) ow -= aw;
            if (oh > (h > w ? wide : narrow)) oh -= ah;
            if (!vc.isSizeSupported(ow, oh)) continue;
            if(high && !vc.areSizeAndRateSupported(ow,oh,fps))continue;
            MediaFormat fmt = MediaFormat.createVideoFormat(AVC, ow, oh);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            int bits = (int) (ow * oh * Math.max(15, fps) * (edit.compact ? 0.12 : edit.automatic ? 0.26 : 0.18));
            if(edit.automatic){
                bits=Math.min(90000000,Math.max(bits,sourceBits));
            }
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, vc.getBitrateRange().clamp(Math.max(700000, bits)));
            fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            try {
                encoder = MediaCodec.createByCodecName(ci.getName());
                encoder.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                maxFps=high?60:30;
                return fmt;
            } catch (RuntimeException | IOException problem) {
                releaseCodec(encoder);
                encoder = null;
            }
        }
        throw new IOException("手机的 H.264 编码器不支持当前尺寸，请调整裁剪比例再试");
    }

    private boolean feed() throws IOException {
        int index = decoder.dequeueInputBuffer(0);
        if (index < 0) return false;
        long us = video.getSampleTime();
        // Decode some extra input past the cut to keep reference frames for reordered video.
        if (video.getSampleTrackIndex() < 0 || us >= endUs + 2000000L) {
            decoder.queueInputBuffer(index, 0, 0, 0, END);
            inputDone = true;
            return true;
        }
        int flags = video.getSampleFlags();
        if ((flags & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
            throw new IOException("不支持受保护的视频");
        ByteBuffer buf = decoder.getInputBuffer(index);
        if (buf == null || video.getSampleSize() > buf.capacity())
            throw new IOException("源视频的单帧过大，请尝试较低分辨率的视频");
        buf.clear();
        int count = video.readSampleData(buf, 0);
        if (count < 0) {
            decoder.queueInputBuffer(index, 0, 0, 0, END);
            inputDone = true;
        } else {
            int codecFlags = (flags & MediaExtractor.SAMPLE_FLAG_SYNC) == 0 ? 0 : MediaCodec.BUFFER_FLAG_KEY_FRAME;
            if ((flags & MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0)
                codecFlags |= MediaCodec.BUFFER_FLAG_PARTIAL_FRAME;
            decoder.queueInputBuffer(index, 0, count, us, codecFlags);
            video.advance();
        }
        return true;
    }

    private boolean renderFrame(long timeoutUs) throws Exception {
        int index = decoder.dequeueOutputBuffer(decoded, timeoutUs);
        if (index < 0) return index != MediaCodec.INFO_TRY_AGAIN_LATER;
        long us = decoded.presentationTimeUs;
        boolean frame = decoded.size > 0 && (decoded.flags & CONFIG) == 0;
        boolean valid = frame && us >= beginUs && us < endUs;
        if (valid && firstFrame < 0) firstFrame = us;
        // 1 ms tolerance avoids accidental drops with millisecond timestamps at 30 Hz.
        long slot = (us - firstFrame + 1000L) * maxFps / 1000000L;
        boolean show = valid && slot > frameSlot;
        decoder.releaseOutputBuffer(index, show);
        if (show) {
            frameSlot = slot;
            gl.draw(us, us - beginUs, listener);
            report((int) ((us - beginUs) * 99L / (endUs - beginUs)));
        }
        if ((decoded.flags & END) != 0 || (frame && us >= endUs)) {
            if (firstFrame < 0) throw new IOException("所选片段没有可导出的视频帧，请加长片段");
            decoderDone = true;
            encoder.signalEndOfInputStream();
        }
        return true;
    }

    private boolean drain() throws IOException {
        boolean worked = false;
        while (!encoderDone) {
            check();
            int index = encoder.dequeueOutputBuffer(encoded, decoderDone && !worked ? 5000 : 0);
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) break;
            worked = true;
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (muxing) throw new IOException("视频格式在导出中发生变化");
                videoTrack = muxer.addTrack(encoder.getOutputFormat());
                if (audioFormat != null) {
                    try { audioTrack = muxer.addTrack(audioFormat); }
                    catch (RuntimeException e) { throw new IOException(AUDIO_ERROR, e); }
                }
                muxer.start();
                muxing = true;
            } else if (index >= 0) {
                try {
                    if (encoded.size > 0 && (encoded.flags & CONFIG) == 0) {
                        ByteBuffer bytes = encoder.getOutputBuffer(index);
                        if (bytes == null || !muxing) throw new IOException("视频编码器没有返回完整数据");
                        bytes.position(encoded.offset);
                        bytes.limit(encoded.offset + encoded.size);
                        muxer.writeSampleData(videoTrack, bytes, encoded);
                        lastVideoUs = encoded.presentationTimeUs;
                        copyAudio(Math.min(endUs, beginUs + lastVideoUs + 50000L));
                    }
                    encoderDone = (encoded.flags & END) != 0;
                } finally {
                    encoder.releaseOutputBuffer(index, false);
                }
            }
        }
        return worked;
    }

    private void openAudio(Context ctx, Uri uri, int track) throws IOException {
        try {
            audio = new MediaExtractor();
            audio.setDataSource(ctx, uri, null);
            MediaFormat format = audio.getTrackFormat(track);
            if (!MediaFormat.MIMETYPE_AUDIO_AAC.equals(format.getString(MediaFormat.KEY_MIME))
                    || format.getInteger(MediaFormat.KEY_IS_ADTS, 0) != 0)
                throw new IOException(AUDIO_ERROR);
            audio.selectTrack(track);
            if (beginUs > 0) audio.seekTo(beginUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            while (audio.getSampleTrackIndex() >= 0 && audio.getSampleTime() < beginUs) {
                check();
                if (!audio.advance()) break;
            }
            if (audio.getSampleTrackIndex() >= 0 && audio.getSampleTime() >= beginUs && audio.getSampleTime() < endUs) {
                audioData = ByteBuffer.allocateDirect(65536);
                audioFormat = format;
            }
        } catch (CancellationException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new IOException(AUDIO_ERROR, ex);
        }
    }

    private void copyAudio(long until) throws IOException {
        if (audioTrack < 0) return;
        while (audio.getSampleTrackIndex() >= 0 && audio.getSampleTime() < until) {
            check();
            try {
                long pts = audio.getSampleTime() - beginUs;
                if (pts >= 0 && pts > lastAudioUs) {
                    long size = audio.getSampleSize();
                    if (size > 1048576 || (audio.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
                        throw new IOException(AUDIO_ERROR);
                    if (size > audioData.capacity()) audioData = ByteBuffer.allocateDirect((int) size);
                    audioData.clear();
                    int count = audio.readSampleData(audioData, 0);
                    if (count <= 0) throw new IOException(AUDIO_ERROR);
                    audioInfo.set(0, count, pts, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                    muxer.writeSampleData(audioTrack, audioData, audioInfo);
                    lastAudioUs = pts;
                }
                if (!audio.advance()) break;
            } catch (RuntimeException ex) {
                throw new IOException(AUDIO_ERROR, ex);
            }
        }
    }

    private void writeEnd(int track, long last) {
        long duration = endUs - beginUs;
        if (duration <= last || duration - last > 1000000) return;
        MediaCodec.BufferInfo eos = new MediaCodec.BufferInfo();
        eos.set(0, 0, duration, END);
        muxer.writeSampleData(track, ByteBuffer.allocateDirect(1), eos);
    }

    private void close() {
        releaseCodec(decoder);
        if (gl != null) gl.close();
        if (encodeSurface != null) encodeSurface.release();
        releaseCodec(encoder);
        if (video != null) video.release();
        if (audio != null) audio.release();
        if (muxer != null) {
            if (muxing) try { muxer.stop(); } catch (RuntimeException ignored) { }
            try { muxer.release(); } catch (RuntimeException ignored) { }
        }
    }

    private static void releaseCodec(MediaCodec codec) {
        if (codec == null) return;
        try { codec.stop(); } catch (RuntimeException ignored) { }
        try { codec.release(); } catch (RuntimeException ignored) { }
    }
}
