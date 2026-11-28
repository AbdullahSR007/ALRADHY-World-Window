package com.alradhy.worldwindow.infinity;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.function.Consumer;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** One decoded video surface and one bounded still texture. Rendering wakes only for a change. */
final class ProjectorScreen extends GLSurfaceView implements GLSurfaceView.Renderer {
    record Setup(int fit, int rotation, boolean mirrorX, boolean mirrorY, int zoom,
                 int x, int y, boolean fisheye, int brightness, int saturation, int contrast) {}

    private static final String VERTEX = """
        attribute vec2 aPosition;
        varying vec2 vScreen;
        void main() {
            vScreen = vec2(aPosition.x, -aPosition.y);
            gl_Position = vec4(aPosition, 0.0, 1.0);
        }
        """;
    private static final String FRAGMENT = """
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        varying vec2 vScreen;
        uniform SAMPLER uTexture;
        uniform mat4 uMatrix;
        uniform vec2 uSize, uPosition, uFlip, uTurn;
        uniform float uFish, uAspect, uBrightness, uSaturation, uContrast;
        void main() {
            vec2 screen = vScreen - uPosition;
            if (uFish > 0.5) {
                vec2 optical = screen * vec2(uAspect, 1.0);
                float radius = length(optical);
                if (radius > 1.0) { gl_FragColor = vec4(0., 0., 0., 1.); return; }
                screen *= radius < 0.001 ? 0.637 : asin(radius) / (1.5707963 * radius);
                screen *= vec2(uAspect, 1.0);
            }
            vec2 q = vec2(uTurn.x * screen.x + uTurn.y * screen.y,
                          -uTurn.y * screen.x + uTurn.x * screen.y);
            q = q / uSize * uFlip * 0.5 + 0.5;
            if (any(lessThan(q, vec2(0.0))) || any(greaterThan(q, vec2(1.0)))) {
                gl_FragColor = vec4(0., 0., 0., 1.); return;
            }
            vec3 rgb = texture2D(uTexture, (uMatrix * vec4(TEX_COORD, 0., 1.)).xy).rgb;
            float gray = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
            rgb = mix(vec3(gray), rgb, uSaturation);
            rgb = ((rgb - 0.5) * uContrast + 0.5) * uBrightness;
            gl_FragColor = vec4(clamp(rgb, 0., 1.), 1.);
        }
        """;

    private final Consumer<Surface> surfaceReady;
    private final Runnable renderFailed;
    private final FloatBuffer vertices = ByteBuffer.allocateDirect(8 * Float.BYTES)
        .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] videoMatrix = new float[16];
    private final float[] stillMatrix = new float[16];
    private volatile SurfaceTexture stream;
    private volatile Surface decoderSurface;
    private volatile long sequence;
    private volatile int maxTexture = 2048;
    private volatile boolean closed;
    private volatile boolean paused;

    // GL-thread state.
    private volatile boolean frameAvailable;
    private boolean frameDrawn;
    private boolean picture;
    private long videoSequence = -1;
    private long stillSequence = -1;
    private Bitmap retainedStill;
    private int videoTexture, stillTexture;
    private int width = 1, height = 1;
    private float sourceAspect = 16f / 9f;
    private float geometryScreenAspect, geometrySourceAspect;
    private Setup geometrySetup;
    private float[] geometryScale;
    private Program videoProgram, stillProgram;
    private volatile Setup setup = new Setup(0, 0, false, false, 100, 0, 0, false, 100, 100, 100);

    ProjectorScreen(Context context, Consumer<Surface> surfaceReady, Runnable renderFailed) {
        super(context);
        this.surfaceReady = surfaceReady;
        this.renderFailed = renderFailed;
        vertices.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);
        android.opengl.Matrix.setIdentityM(stillMatrix, 0);
        setEGLContextClientVersion(2);
        setPreserveEGLContextOnPause(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
    }

    @Override public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        releaseDecoder();
        frameAvailable = frameDrawn = false;
        try {
            videoProgram = new Program(true);
            stillProgram = new Program(false);
            int[] textures = new int[2];
            GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, textures, 0);
            maxTexture = textures[0];
            GLES20.glGenTextures(2, textures, 0);
            videoTexture = textures[0];
            stillTexture = textures[1];
            configure(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture);
            configure(GLES20.GL_TEXTURE_2D, stillTexture);
            if (retainedStill != null) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, retainedStill, 0);
            SurfaceTexture next = new SurfaceTexture(videoTexture);
            stream = next;
            Surface output = new Surface(next);
            decoderSurface = output;
            next.setOnFrameAvailableListener(texture -> {
                if (closed || paused || stream != texture) return;
                frameAvailable = true;
                requestRender();
            }, new android.os.Handler(android.os.Looper.getMainLooper()));
            post(() -> {
                if (!closed && decoderSurface == output) surfaceReady.accept(output);
            });
        } catch (RuntimeException failure) {
            videoProgram = stillProgram = null;
            android.util.Log.e("InfinityProjector", "OpenGL setup", failure);
            post(renderFailed);
        }
    }

    @Override public void onSurfaceChanged(GL10 gl, int width, int height) {
        this.width = width;
        this.height = Math.max(1, height);
        GLES20.glViewport(0, 0, width, height);
    }

    @Override public void onDrawFrame(GL10 gl) {
        GLES20.glClearColor(0, 0, 0, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        if (closed || videoProgram == null) return;
        if (frameAvailable && stream != null) {
            frameAvailable = false;
            try {
                stream.updateTexImage();
                stream.getTransformMatrix(videoMatrix);
                frameDrawn = true;
            } catch (IllegalStateException failure) {
                frameDrawn = false;
            }
        }
        if (picture ? stillSequence != sequence : !frameDrawn || videoSequence != sequence) return;
        Setup settings = setup;
        float aspect = width / (float) height;
        if (geometrySetup != settings || geometryScreenAspect != aspect || geometrySourceAspect != sourceAspect) {
            geometrySetup = settings;
            geometryScreenAspect = aspect;
            geometrySourceAspect = sourceAspect;
            geometryScale = geometry(aspect, sourceAspect, settings);
        }
        Program program = picture ? stillProgram : videoProgram;
        GLES20.glUseProgram(program.id);
        GLES20.glEnableVertexAttribArray(program.vertex);
        GLES20.glVertexAttribPointer(program.vertex, 2, GLES20.GL_FLOAT, false, 0, vertices);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(picture ? GLES20.GL_TEXTURE_2D : GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            picture ? stillTexture : videoTexture);
        GLES20.glUniformMatrix4fv(program.matrix, 1, false, picture ? stillMatrix : videoMatrix, 0);
        GLES20.glUniform2f(program.size, geometryScale[0], geometryScale[1]);
        GLES20.glUniform2f(program.position, settings.x / 100f, -settings.y / 100f);
        GLES20.glUniform2f(program.flip, settings.mirrorX ? -1 : 1, settings.mirrorY ? -1 : 1);
        int turn = settings.rotation / 90;
        GLES20.glUniform2f(program.turn, turn % 2 == 0 ? 1 - turn : 0, turn % 2 == 1 ? 2 - turn : 0);
        GLES20.glUniform1f(program.fish, settings.fisheye ? 1 : 0);
        GLES20.glUniform1f(program.aspect, aspect);
        GLES20.glUniform1f(program.brightness, settings.brightness / 100f);
        GLES20.glUniform1f(program.saturation, settings.saturation / 100f);
        GLES20.glUniform1f(program.contrast, settings.contrast / 100f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
    }

    static float[] geometry(float screenAspect, float sourceAspect, Setup settings) {
        boolean quarter = settings.rotation % 180 != 0;
        float relative = (quarter ? 1f / sourceAspect : sourceAspect) / screenAspect;
        float scaleX = 1, scaleY = 1;
        switch (settings.fit) {
            case 0 -> { scaleX = Math.min(1, relative); scaleY = Math.min(1, 1 / relative); }
            case 1, 3 -> { scaleX = Math.max(1, relative); scaleY = Math.max(1, 1 / relative); }
            default -> { /* Stretch uses both viewport dimensions. */ }
        }
        float zoom = settings.zoom / 100f * (settings.fit == 3 ? 1.2f : 1f);
        return new float[]{zoom * (quarter ? scaleY : scaleX), zoom * (quarter ? scaleX : scaleY)};
    }

    void configure(Setup next) {
        setup = next;
        requestRender();
    }

    void clear(long token, boolean isPicture) {
        sequence = token;
        queueEvent(() -> {
            picture = isPicture;
            videoSequence = stillSequence = -1;
            frameDrawn = false;
            if (retainedStill != null) {
                retainedStill.recycle();
                retainedStill = null;
            }
        });
        requestRender();
    }

    void videoAspect(long token, float aspect) {
        queueEvent(() -> {
            if (sequence != token) return;
            videoSequence = token;
            sourceAspect = aspect;
        });
        requestRender();
    }

    void still(long token, Bitmap bitmap, Runnable ready) {
        queueEvent(() -> {
            if (closed || sequence != token || stillProgram == null) {
                bitmap.recycle();
                return;
            }
            retainedStill = bitmap;
            sourceAspect = bitmap.getWidth() / (float) bitmap.getHeight();
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, stillTexture);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0);
            stillSequence = token;
            post(() -> { if (!closed && sequence == token) ready.run(); });
        });
        requestRender();
    }

    int maxTexture() { return maxTexture; }
    @Override public void onResume() { paused = false; super.onResume(); }
    @Override public void onPause() { paused = true; super.onPause(); }
    void close() {
        closed = true;
        releaseDecoder();
        if (retainedStill != null) retainedStill.recycle();
    }
    private void releaseDecoder() {
        Surface output = decoderSurface;
        decoderSurface = null;
        SurfaceTexture texture = stream;
        stream = null;
        if (output != null) output.release();
        if (texture != null) texture.release();
    }

    private static void configure(int target, int texture) {
        GLES20.glBindTexture(target, texture);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private static final class Program {
        final int id, vertex, matrix, size, position, flip, turn, fish, aspect, brightness, saturation, contrast;
        Program(boolean video) {
            id = GLES20.glCreateProgram();
            int vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX);
            int fs = compile(GLES20.GL_FRAGMENT_SHADER, (video ? "#extension GL_OES_EGL_image_external : require\n" : "")
                + FRAGMENT.replace("SAMPLER", video ? "samplerExternalOES" : "sampler2D")
                    // The SurfaceTexture matrix expects a bottom-left origin; bitmap rows start at the top.
                    .replace("TEX_COORD", video ? "vec2(q.x, 1.0 - q.y)" : "q"));
            GLES20.glAttachShader(id, vs);
            GLES20.glAttachShader(id, fs);
            GLES20.glLinkProgram(id);
            GLES20.glDeleteShader(vs);
            GLES20.glDeleteShader(fs);
            int[] ok = new int[1];
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(id));
            vertex = GLES20.glGetAttribLocation(id, "aPosition");
            matrix = uniform("Matrix"); size = uniform("Size"); position = uniform("Position");
            flip = uniform("Flip"); turn = uniform("Turn"); fish = uniform("Fish"); aspect = uniform("Aspect");
            brightness = uniform("Brightness"); saturation = uniform("Saturation"); contrast = uniform("Contrast");
        }
        private int uniform(String name) { return GLES20.glGetUniformLocation(id, "u" + name); }
    }
}
