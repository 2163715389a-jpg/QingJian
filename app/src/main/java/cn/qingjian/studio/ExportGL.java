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
    // All source reads (including those outside the crop) go through the same
    // transform. The four samples are from the current decoded frame only.
    // The contribution of each axis is reduced if its two edges disagree.
    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision highp float;\n" +
            "varying highp vec2 uv;\n" +
            "uniform samplerExternalOES movie;\n" +
            "uniform sampler2D mark;\n" +
            "uniform mat4 toTexture;\n" +
            "uniform vec4 crop;\n" +
            "uniform vec2 imageSize;\n" +
            "uniform vec4 bounds;\n" + // full upright source pixels
            "uniform vec2 grid;\n" +
            "uniform int inkMode;\n" +
            "uniform int mode;\n" +
            "vec3 readRGB(vec2 p){\n" +
            "  return texture2D(movie, (toTexture * vec4(p, 0.0, 1.0)).xy).rgb;\n" +
            "}\n" +
            "vec4 estimate(vec3 a, vec3 b, float da, float db, bool hasA, bool hasB){\n" +
            "  if(hasA && hasB){\n" +
            "    vec3 d = a - b;\n" +
            "    return vec4(mix(a, b, da/(da+db)), 1.0/(da*db*(1.0+8.0*dot(d,d))));\n" +
            "  }\n" +
            "  if(hasA) return vec4(a, 0.35/(da*da));\n" +
            "  if(hasB) return vec4(b, 0.35/(db*db));\n" +
            "  return vec4(0.0);\n" +
            "}\n" +
            "vec3 stripRGB(vec2 position, vec2 stepPx){\n" +
            "  vec2 p = position/imageSize;\n" +
            "  vec3 mid = readRGB(p);\n" +
            "  if(stepPx.x + stepPx.y < 0.5) return mid;\n" +
            "  vec2 d = stepPx/imageSize;\n" +
            "  vec3 nearPair = readRGB(p-d)+readRGB(p+d);\n" +
            "  vec3 farPair = readRGB(p-2.0*d)+readRGB(p+2.0*d);\n" +
            "  return (6.0*mid+4.0*nearPair+farPair)/16.0;\n" +
            "}\n" +
            "vec3 fillXY(vec2 p){\n" +
            "  vec2 pos = clamp(p*imageSize, bounds.xy + 0.5, bounds.zw - 0.5);\n" +
            "  vec2 lo = max(vec2(0.5), bounds.xy - 1.5);\n" +
            "  vec2 hi = min(imageSize - 0.5, bounds.zw + 1.5);\n" +
            "  vec2 da = max(vec2(1.0), pos-lo);\n" +
            "  vec2 db = max(vec2(1.0), hi-pos);\n" +
            "  vec2 size = bounds.zw-bounds.xy;\n" +
            "  float radius = min(6.0,floor(min(size.x,size.y)/56.0+0.5));\n" +
            "  vec2 margin = min(pos-bounds.xy-0.5,bounds.zw-0.5-pos);\n" +
            "  vec2 stepPx = clamp(floor((margin+0.0001)*0.5),0.0,radius);\n" +
            "  vec2 dx = vec2(stepPx.x,0.0), dy = vec2(0.0,stepPx.y);\n" +
            "  vec4 x = estimate(stripRGB(vec2(lo.x,pos.y),dy), stripRGB(vec2(hi.x,pos.y),dy),\n" +
            "                    da.x, db.x, bounds.x > 0.0, bounds.z < imageSize.x);\n" +
            "  vec4 y = estimate(stripRGB(vec2(pos.x,lo.y),dx), stripRGB(vec2(pos.x,hi.y),dx),\n" +
            "                    da.y, db.y, bounds.y > 0.0, bounds.w < imageSize.y);\n" +
            "  float total = x.a + y.a;\n" +
            "  if(total <= 0.0) return vec3(128.0/255.0);\n" +
            "  return (x.rgb*x.a + y.rgb*y.a) / total;\n" +
            "}\n" +
            "vec3 cleanInk(vec2 p){\n" +
            "  vec3 src = readRGB(p);\n" +
            "  vec3 base = fillXY(p);\n" +
            "  vec2 size = bounds.zw-bounds.xy;\n" +
            "  vec2 rad = vec2(clamp(min(size.x,size.y)*0.145,2.0,14.0))/imageSize;\n" +
            "  vec2 dx = vec2(rad.x,0.0), dy = vec2(0.0,rad.y);\n" +
            "  vec3 l=readRGB(p-dx), r=readRGB(p+dx), t=readRGB(p-dy), b=readRGB(p+dy);\n" +
            "  vec3 d1=readRGB(p+dx+dy),d2=readRGB(p-dx-dy);\n" +
            "  vec3 d3=readRGB(p+dx-dy),d4=readRGB(p-dx+dy);\n" +
            "  vec4 weights=1.0/(0.002+vec4(dot(l-r,l-r),dot(t-b,t-b),dot(d1-d2,d1-d2),dot(d3-d4,d3-d4)));\n" +
            "  vec3 local=((l+r)*weights.x+(t+b)*weights.y+(d1+d2)*weights.z+(d3+d4)*weights.w)/(2.0*dot(weights,vec4(1.0)));\n" +
            "  vec2 lo=max(bounds.xy-1.5,vec2(0.5))/imageSize, hi=min(bounds.zw+1.5,imageSize-0.5)/imageSize;\n" +
            "  vec3 reference=base;\n" +
            "  vec3 error=src-reference;\n" +
            "  vec3 a=readRGB(vec2(p.x,lo.y)), z=readRGB(vec2(p.x,hi.y));\n" +
            "  vec3 left=readRGB(vec2(lo.x,p.y)),right=readRGB(vec2(hi.x,p.y));\n" +
            "  float spread=max(length(a-z),length(left-right));\n" +
            "  float busy=smoothstep(0.065,0.34,spread);\n" +
            "  float localFit=smoothstep(18.0,190.0,max(max(weights.x,weights.y),max(weights.z,weights.w)));\n" +
            "  vec3 proposal=mix(base,local,localFit*0.84);\n" +
            "  float residual=length(src-proposal);\n" +
            "  float strong=smoothstep(0.055,0.18,residual)*smoothstep(0.045,0.24,length(error));\n" +
            "  // Preserve clean texture within the moving envelope, including character counters.\n" +
            "  return mix(base,mix(src,proposal,strong),busy);\n" +
            "}\n" +
            "vec3 unprint(vec2 p, vec4 mask){\n" +
            "  vec3 src=readRGB(p);\n" +
            "  if(mask.r<0.008)return src;\n" +
            "  vec3 ink=vec3(mask.g);\n" +
            "  float a=min(0.78,mask.r);\n" +
            "  vec3 inv=clamp((src-ink*a)/(1.0-a),0.0,1.0);\n" +
            "  vec2 span=vec2(clamp(min(imageSize.x,imageSize.y)*0.012,2.0,16.0))/imageSize;\n" +
            "  vec2 u=vec2(span.x,0.0),v=vec2(0.0,span.y);\n" +
            "  vec3 l=readRGB(p-u),r=readRGB(p+u),t=readRGB(p-v),b=readRGB(p+v);\n" +
            "  float x=length(l-r)+texture2D(mark,p-u).r+texture2D(mark,p+u).r;\n" +
            "  float y=length(t-b)+texture2D(mark,p-v).r+texture2D(mark,p+v).r;\n" +
            "  vec3 expected=x<y?(l+r)*0.5:(t+b)*0.5;\n" +
            "  float uniformity=1.0-smoothstep(0.01,0.11,min(x,y));\n" +
            "  return mix(inv,expected,max(uniformity,smoothstep(0.62,0.86,mask.r)));\n" +
            "}\n" +
            "void main(){\n" +
            "  vec2 p = crop.xy + crop.zw * uv;\n" +
            "  vec3 rgb;\n" +
            "  if(mode == 3) rgb = fillXY(p);\n" +
            "  else if(mode == 5) rgb = cleanInk(p);\n" +
            "  else if(mode == 2) rgb = vec3(16.0, 17.0, 21.0) / 255.0;\n" +
            "  else {\n" +
            "    if(mode == 1) p = clamp((floor(p/grid) + vec2(0.5))*grid, 0.0, 1.0);\n" +
            "    if(mode == 4) p = clamp((p+grid)*imageSize, bounds.xy, bounds.zw)/imageSize;\n" +
            "    rgb = readRGB(p);\n" +
            "  }\n" +
            // Android bitmaps contain premultiplied color, including antialiased text.
            "  vec4 layer = texture2D(mark, uv);\n" +
            "  if(inkMode != 0){\n" +
            "    if(inkMode == 2 && mode == 0)rgb = unprint(p,layer);\n" +
            "    layer=vec4(0.0);\n" +
            "  }\n" +
            "  gl_FragColor = vec4(layer.rgb + rgb * (1.0 - layer.a), 1.0);\n" +
            "}\n";

    private EGLDisplay display = EGL_NO_DISPLAY;
    private EGLContext context = EGL_NO_CONTEXT;
    private EGLSurface output = EGL_NO_SURFACE;
    private int program, movie, mark, inkLoc, modeLoc, gridLoc, boundsLoc, matrixLoc;
    private SurfaceTexture frames;
    private Edit recipe;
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
        final int width, height, sourceW, sourceH;
        final RectF target = new RectF();
        int x, y, w, h;

        Region(Edit.Mask m, Edit edit, int width, int height) {
            mask = m;
            moving = !m.keys.isEmpty();
            this.width = width;
            this.height = height;
            sourceW = edit.width;
            sourceH = edit.height;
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
            target.set(r);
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
        recipe=edit;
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
        inkLoc = glGetUniformLocation(program,"inkMode");
        modeLoc = glGetUniformLocation(program, "mode");
        gridLoc = glGetUniformLocation(program, "grid");
        boundsLoc = glGetUniformLocation(program, "bounds");
        glUniform2f(glGetUniformLocation(program, "imageSize"), edit.width, edit.height);
        matrixLoc = glGetUniformLocation(program, "toTexture");
        RectF c = edit.crop;
        glUniform4f(glGetUniformLocation(program, "crop"), c.left, c.top, c.width(), c.height());
        glUniform1i(glGetUniformLocation(program, "movie"), 0);
        glUniform1i(glGetUniformLocation(program, "mark"), 1);
        glUniform2f(gridLoc, 1f, 1f);

        glActiveTexture(GL_TEXTURE1);
        mark = texture(GL_TEXTURE_2D);
        Bitmap overlay = edit.overlay(w, h);
        if(edit.pattern!=null){
            PeriodicInk pattern=edit.pattern;
            int[] pixels=new int[pattern.opacity.length];
            for(int i=0;i<pixels.length;i++){
                pixels[i]=0xff000000|((pattern.opacity[i]&255)<<16)|(pattern.light?0x00ff00:0);
            }
            overlay=Bitmap.createBitmap(pixels,pattern.width,pattern.height,Bitmap.Config.ARGB_8888);
        }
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
        // Repairs first, then mosaics, then opaque redactions, independent of creation order.
        for (int i = 0; i < 3; i++) for (Edit.Mask m : edit.masks) {
            if (i != (m.repair != 0 ? 0 : m.solid ? 2 : 1)) continue;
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
        glUniform1i(inkLoc,recipe.pattern==null?0:recipe.pattern.visible(sourceUs/1000L)?2:1);
        glUniform1i(modeLoc, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        if (!regions.isEmpty()) {
            glEnable(GL_SCISSOR_TEST);
            long ms = sourceUs / 1000L;
            for (int i = 0; i < regions.size(); i++) {
                Region r = regions.get(i);
                if (!r.visible(ms)) continue;
                glScissor(r.x, r.y, r.w, r.h);
                if (r.mask.repair == 1) {
                    // Snap sample boundaries in the original, not the clipped or downscaled image.
                    RectF t = r.target;
                    glUniform1i(modeLoc, r.mask.traceInk?5:3);
                    glUniform4f(boundsLoc, (float) Math.floor(t.left * r.sourceW),
                            (float) Math.floor(t.top * r.sourceH),
                            (float) Math.ceil(t.right * r.sourceW),
                            (float) Math.ceil(t.bottom * r.sourceH));
                } else if (r.mask.repair == 2) {
                    // grid now holds the normalized translation to the live clone source.
                    // Clamp to its interior pixel centers to avoid sampling beyond the donor.
                    if (recipe.donorRedacted(r.mask, ms)) throw new IOException(RepairCheck.PRIVATE_SAMPLE);
                    RectF s = r.mask.sourceAt(ms);
                    float xPad = Math.min(.5f, s.width() * r.sourceW * .5f);
                    float yPad = Math.min(.5f, s.height() * r.sourceH * .5f);
                    glUniform1i(modeLoc, 4);
                    glUniform2f(gridLoc, s.left - r.target.left, s.top - r.target.top);
                    glUniform4f(boundsLoc, s.left * r.sourceW + xPad, s.top * r.sourceH + yPad,
                            s.right * r.sourceW - xPad, s.bottom * r.sourceH - yPad);
                } else {
                    glUniform1i(modeLoc, r.mask.solid ? 2 : 1);
                    glUniform2f(gridLoc, r.dx, r.dy);
                }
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
