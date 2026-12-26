package cn.qingjian.studio;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.view.Surface;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static android.opengl.EGL14.*;
import static android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES;
import static android.opengl.GLES20.*;

/** Renders decoder frames straight to the AVC input surface. No CPU video readback. */
final class ExportGL {
    private static final int RECORDABLE_ANDROID = 0x3142;
    private static final String VERTEX =
            "attribute vec2 aPosition;\n" +
            "varying highp vec2 uv;\n" +
            "void main(){\n" +
            "  gl_Position = vec4(aPosition, 0.0, 1.0);\n" +
            "  uv = vec2(aPosition.x * 0.5 + 0.5, 0.5 - aPosition.y * 0.5);\n" +
            "}\n";

    // uv is top-left based for both the user artwork and the full upright crop.
    // Android bitmaps contain premultiplied color, including antialiased text.
    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision highp float;\n" +
            "varying highp vec2 uv;\n" +
            "uniform samplerExternalOES movie;\n" +
            "uniform sampler2D mark;\n" +
            "uniform mat4 toTexture;\n" +
            "uniform vec4 crop;\n" +
            "uniform vec2 grid;\n" +
            "uniform int mode;\n" +
            "void main(){\n" +
            "  vec2 p = crop.xy + crop.zw * uv;\n" +
            "  if(mode == 1) p = clamp((floor(p/grid) + vec2(0.5))*grid, 0.0, 1.0);\n" +
            "  vec2 tex = (toTexture * vec4(p, 0.0, 1.0)).xy;\n" +
            "  vec3 rgb = texture2D(movie, tex).rgb;\n" +
            "  if(mode == 2) rgb = vec3(16.0, 17.0, 21.0) / 255.0;\n" +
            "  vec4 layer = texture2D(mark, uv);\n" +
            "  gl_FragColor = vec4(layer.rgb + rgb * (1.0 - layer.a), 1.0);\n" +
            "}\n";

    private EGLDisplay display = EGL_NO_DISPLAY;
    private EGLContext context = EGL_NO_CONTEXT;
    private EGLSurface output = EGL_NO_SURFACE;
    private int program, movie, mark, modeLoc, gridLoc, matrixLoc;
    private SurfaceTexture frames;
    private HandlerThread events;
    private final Semaphore ready = new Semaphore(0);
    private final float[] surfaceMatrix = new float[16];
    private final float[] orientation = new float[16];
    private final float[] combined = new float[16];
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final ArrayList<Region> regions = new ArrayList<>();
    Surface decoderSurface;

    private static final class Region {
        final Edit.Mask mask;
        final boolean moving;
        final float dx, dy, left, top, scaleX, scaleY;
        final int width, height;
        int x, y, w, h;

        Region(Edit.Mask m, Edit edit, int width, int height) {
            mask = m;
            moving = !m.keys.isEmpty();
            this.width = width;
            this.height = height;
            left = edit.crop.left;
            top = edit.crop.top;
            scaleX = width / edit.crop.width();
            scaleY = height / edit.crop.height();
            float pixels = Math.max(1f, m.block * Math.min(edit.width, edit.height));
            dx = pixels / edit.width;
            dy = pixels / edit.height;
            if (!moving) project(m.rect);
        }

        // Snap outward so the mask covers the entire selected rectangle.
        private void project(RectF r) {
            int l = Math.max(0, (int) Math.floor((r.left - left) * scaleX));
            int t = Math.max(0, (int) Math.floor((r.top - top) * scaleY));
            int b = Math.min(height, (int) Math.ceil((r.bottom - top) * scaleY));
            int right = Math.min(width, (int) Math.ceil((r.right - left) * scaleX));
            x = l;
            y = height - b;
            w = right - l;
            h = b - t;
        }

        boolean visible(long sourceMs) {
            if (sourceMs < mask.startMs || sourceMs >= mask.endMs) return false;
            if (moving) project(mask.at(sourceMs));
            return w > 0 && h > 0;
        }
    }

    void open(Surface encoder, int w, int h, int rawW, int rawH, int rotation, Edit edit) throws IOException {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, version, 0, version, 1))
            throw new IOException("无法初始化图形处理器");
        int[] attribs = {
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                RECORDABLE_ANDROID, 1, EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0)
            throw new IOException("设备没有可用的视频绘制配置");
        context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT,
                new int[]{EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE}, 0);
        output = EGL14.eglCreateWindowSurface(display, configs[0], encoder, new int[]{EGL_NONE}, 0);
        if (context == EGL_NO_CONTEXT || output == EGL_NO_SURFACE || !eglMakeCurrent(display, output, output, context))
            throw new IOException("无法连接视频编码器和图形处理器");

        int vert = compile(GL_VERTEX_SHADER, VERTEX);
        int frag = compile(GL_FRAGMENT_SHADER, FRAGMENT);
        program = glCreateProgram();
        glAttachShader(program, vert);
        glAttachShader(program, frag);
        glLinkProgram(program);
        int[] status = new int[1];
        glGetProgramiv(program, GL_LINK_STATUS, status, 0);
        if (status[0] != GL_TRUE) throw new IOException("视频效果初始化失败 " + glGetProgramInfoLog(program));
        glDeleteShader(vert);
        glDeleteShader(frag);
        glUseProgram(program);
        glViewport(0, 0, w, h);
        glDisable(GL_DITHER);
        vertices.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        int position = glGetAttribLocation(program, "aPosition");
        glEnableVertexAttribArray(position);
        glVertexAttribPointer(position, 2, GL_FLOAT, false, 0, vertices);
        modeLoc = glGetUniformLocation(program, "mode");
        gridLoc = glGetUniformLocation(program, "grid");
        matrixLoc = glGetUniformLocation(program, "toTexture");
        RectF c = edit.crop;
        glUniform4f(glGetUniformLocation(program, "crop"), c.left, c.top, c.width(), c.height());
        glUniform1i(glGetUniformLocation(program, "movie"), 0);
        glUniform1i(glGetUniformLocation(program, "mark"), 1);
        glUniform2f(gridLoc, 1f, 1f);

        glActiveTexture(GL_TEXTURE1);
        mark = texture(GL_TEXTURE_2D);
        Bitmap overlay = edit.overlay(w, h);
        if (overlay == null) overlay = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        try { GLUtils.texImage2D(GL_TEXTURE_2D, 0, overlay, 0); }
        finally { overlay.recycle(); }

        glActiveTexture(GL_TEXTURE0);
        movie = texture(GL_TEXTURE_EXTERNAL_OES);
        frames = new SurfaceTexture(movie);
        frames.setDefaultBufferSize(rawW, rawH);
        events = new HandlerThread("QingjianFrame");
        events.start();
        frames.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
            @Override public void onFrameAvailable(SurfaceTexture st) { ready.release(); }
        }, new Handler(events.getLooper()));
        decoderSurface = new Surface(frames);
        rotate(orientation, rotation);
        // Write solid masks last. A mosaic over a solid region must never reveal it.
        for (int i = 0; i <= 1; i++) for (Edit.Mask m : edit.masks) {
            if (m.solid != (i == 1)) continue;
            // Even a fully clipped mask can move into the crop on a later frame.
            regions.add(new Region(m, edit, w, h));
        }
        glCheck();
    }

    // Map upright, top-origin coordinates to raw, bottom-origin coordinates.
    static void rotate(float[] m, int rotation) {
        m[10] = m[15] = 1f;
        switch ((rotation % 360 + 360) % 360) {
            case 90:  m[4] = 1; m[1] = 1; break;
            case 180: m[0] = -1; m[12] = 1; m[5] = 1; break;
            case 270: m[4] = -1; m[12] = 1; m[1] = -1; m[13] = 1; break;
            default:  m[0] = 1; m[5] = -1; m[13] = 1;
        }
    }

    void draw(long sourceUs, long outputUs, VideoExport.Listener listener) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 12000L;
        while (!ready.tryAcquire(100, TimeUnit.MILLISECONDS)) {
            if (listener.cancelled()) throw new CancellationException("已取消导出");
            if (SystemClock.elapsedRealtime() >= deadline) throw new IOException("读取视频帧超时，请重试");
        }
        glActiveTexture(GL_TEXTURE0);
        frames.updateTexImage();
        frames.getTransformMatrix(surfaceMatrix);
        Matrix.multiplyMM(combined, 0, surfaceMatrix, 0, orientation, 0);
        glUniformMatrix4fv(matrixLoc, 1, false, combined, 0);
        glUniform1i(modeLoc, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        if (!regions.isEmpty()) {
            glEnable(GL_SCISSOR_TEST);
            long ms = sourceUs / 1000L;
            for (int i = 0; i < regions.size(); i++) {
                Region r = regions.get(i);
                if (!r.visible(ms)) continue;
                glScissor(r.x, r.y, r.w, r.h);
                glUniform1i(modeLoc, r.mask.solid ? 2 : 1);
                glUniform2f(gridLoc, r.dx, r.dy);
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            }
            glDisable(GL_SCISSOR_TEST);
        }
        glCheck();
        if (!EGLExt.eglPresentationTimeANDROID(display, output, outputUs * 1000L)
                || !eglSwapBuffers(display, output))
            throw new IOException("视频画面写入失败");
    }

    private static int compile(int type, String source) throws IOException {
        int id = glCreateShader(type);
        glShaderSource(id, source);
        glCompileShader(id);
        int[] status = new int[1];
        glGetShaderiv(id, GL_COMPILE_STATUS, status, 0);
        if (status[0] != GL_TRUE) throw new IOException("手机不支持当前视频效果 " + glGetShaderInfoLog(id));
        return id;
    }

    private static int texture(int target) {
        int[] tex = new int[1];
        glGenTextures(1, tex, 0);
        glBindTexture(target, tex[0]);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        return tex[0];
    }

    private static void glCheck() throws IOException {
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IOException("视频效果绘制失败 (" + error + ")");
    }

    void close() {
        if (decoderSurface != null) decoderSurface.release();
        if (frames != null) {
            frames.setOnFrameAvailableListener(null);
            frames.release();
        }
        if (events != null) events.quitSafely();
        if (display == EGL_NO_DISPLAY) return;
        if (program != 0) glDeleteProgram(program);
        if (movie != 0 || mark != 0) glDeleteTextures(2, new int[]{movie, mark}, 0);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (output != EGL_NO_SURFACE) eglDestroySurface(display, output);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        eglReleaseThread();
        eglTerminate(display);
    }
}
