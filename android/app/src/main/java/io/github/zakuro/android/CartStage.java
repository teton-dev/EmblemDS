package io.github.zakuro.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.List;

import javax.microedition.khronos.egl.EGL10;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.egl.EGLDisplay;
import javax.microedition.khronos.opengles.GL10;

/**
 * The game picker's top screen (ported from the goldenrod-eterna/SinjohDS picker, adapted to 3DS cartridges): the
 * games as cartridges in a row, the chosen one in the middle under a spotlight. Each wears a label made from its own
 * icon and banner (CartArt) and, on its back, its cartridge code. The chosen cart turns and bobs in the light that
 * shines up out of a slot at the bottom centre of the screen; pointing at another slides the row. When a game is
 * chosen to play ({@link #seat}), its cart turns to the front and is pushed into the slot with a soft click.
 *
 * <p>The cart is one small mesh (about two hundred triangles, made by android/exalt/cart3ds.py from "3DS Cartridge"
 * by SGLilac, CC BY 4.0: assets/licenses/3DS-CARTRIDGE-MODEL.txt) with the model's colour texture, whose sample label
 * and back stamp are painted out; the shader puts each game's label on the sticker and its code on the back. Drawn
 * with OpenGL ES 3 in a view of its own, which renders only while it is attached and visible. The chosen cart is lit
 * from the upper left with a rim of light on the faces that turn away from the eye (Fresnel) and throws a soft shadow
 * down and to the right on the backdrop; the slot's beam of light is one blended shape and the dust in it a few
 * dozen points. The stage is see-through: it is drawn over the picker's ground (the game's blurred backdrop, Glass),
 * its shadow darkening what is under it and its light adding to it. An app built without the asset has no stage ({@link #create} returns null). The click is made here
 * from a few decaying tones and a burst of noise: no sound file.
 */
final class CartStage extends GLSurfaceView implements GLSurfaceView.Renderer {
    private static final String TAG = "EmblemDS";
    private static final String MESH_ASSET = "cart/cart3ds.mesh", BODY_ASSET = "cart/body.png";
    private static final int MESH_MAGIC = 0x33545243; // "CRT3"
    private static final int MESH_HEADER_BYTES = 12 + 8 * 4; // magic, counts, the label and back rectangles
    private static final int VERTEX_FLOATS = 8; // position, normal, texture uv
    private static final int MAX_MESH_BYTES = 1 << 20;

    // The camera: 30 degrees tall, far enough that the cart (1 unit tall) is under half the screen's height
    private static final float FOV_DEGREES = 30f;
    private static final float CAMERA_DISTANCE = 4.6f;
    private static final float HALF_HEIGHT = CAMERA_DISTANCE * (float) Math.tan(Math.toRadians(FOV_DEGREES / 2));

    // Seating: when a game is chosen to play, its cart turns to face the front and is pushed down into the slot.
    // Quick, in seconds from its start: the turn, the drop to just short of home, the push against the slot's spring
    // (the click is there), then the spring's small give.
    private static final float SEAT_TURN = 0.14f;
    private static final float SEAT_DROP_END = 0.24f;
    private static final float SEAT_PUSH_END = 0.34f;
    private static final float SEAT_CLICK_AT = 0.31f;
    private static final float SEAT_SETTLE = 0.22f;
    /** When the stage says the cart is seated (seat's callback). */
    private static final float SEAT_DONE = 0.60f;
    /** The stage's start: the slot's light comes on, and the chosen cart's turn gets up to speed, over these seconds. */
    private static final float LIGHT_ON = 0.5f;
    private static final float SPIN_UP = 0.8f;
    private static final float SPIN_DEGREES_PER_SECOND = 55f;
    private static final float BOB_HEIGHT = 0.035f;
    private static final float BOB_SECONDS = 3.4f;

    /** In the slot: the cart's centre this far above the screen's bottom edge (most of the cart below it). */
    private static final float SLOT_Y = -HALF_HEIGHT + 0.12f;
    private static final float REST_Y = 0.08f;

    // The row: the carts beside the chosen one are smaller, further back, dimmer and face the front
    private static final float ROW_SPACING = 1.42f;
    private static final float SIDE_SCALE = 0.70f;
    private static final float SIDE_BACK = 0.55f;
    private static final float SIDE_Y = -0.02f;
    private static final float SIDE_BRIGHTNESS = 0.34f;
    private static final float SIDE_TURN_DEGREES = 20f;
    /** How fast the row follows a new choice, and a cart new to the row slides in (per second, exponential). */
    private static final float SLIDE_RATE = 9f;
    private static final float APPEAR_RATE = 5f;
    private static final float APPEAR_FROM = 2.6f;

    private static final String VERTEX_SHADER =
        "uniform mat4 uProjection;\n"
        + "uniform mat4 uModel;\n"
        + "attribute vec3 aPosition;\n"
        + "attribute vec3 aNormal;\n"
        + "attribute vec2 aUv;\n"
        + "varying vec3 vNormal;\n"
        + "varying vec2 vUv;\n"
        + "varying vec3 vView;\n"
        + "void main() {\n"
        + "  vec4 world = uModel * vec4(aPosition, 1.0);\n"
        + "  vNormal = mat3(uModel) * aNormal;\n"
        + "  vUv = aUv;\n"
        + "  vView = -world.xyz;\n"
        + "  gl_Position = uProjection * world;\n"
        + "}\n";

    // The model's faces are double-sided: light the side that faces the camera. The label goes where the body's texture
    // has its (blank) sticker, which is lighter than the plastic, so the sticker's cut corner stays plastic.
    private static final String FRAGMENT_SHADER =
        "precision mediump float;\n"
        + "uniform sampler2D uBody;\n"
        + "uniform sampler2D uLabel;\n"
        + "uniform sampler2D uBack;\n"
        + "uniform vec4 uLabelRect;\n"
        + "uniform vec4 uBackRect;\n"
        + "uniform float uBrightness;\n"
        + "uniform float uUplight;\n"
        + "varying vec3 vNormal;\n"
        + "varying vec2 vUv;\n"
        + "varying vec3 vView;\n"
        + "void main() {\n"
        + "  vec3 normal = normalize(vNormal);\n"
        + "  vec3 view = normalize(vView);\n"
        + "  if (dot(normal, view) < 0.0) normal = -normal;\n"
        + "  vec3 light = normalize(vec3(0.35, 0.65, 0.70));\n"
        + "  vec3 base = texture2D(uBody, vUv).rgb;\n"
        + "  vec2 l = (vUv - uLabelRect.xy) / (uLabelRect.zw - uLabelRect.xy);\n"
        + "  if (l.x >= 0.0 && l.y >= 0.0 && l.x <= 1.0 && l.y <= 1.0) {\n"
        + "    float sticker = smoothstep(0.82, 0.88, base.g);\n"
        + "    base = mix(base, texture2D(uLabel, l).rgb, sticker);\n"
        + "  }\n"
        + "  vec2 b = (vUv - uBackRect.xy) / (uBackRect.zw - uBackRect.xy);\n"
        + "  if (b.x >= 0.0 && b.y >= 0.0 && b.x <= 1.0 && b.y <= 1.0) {\n"
        // The back's code over the plastic (the texture's colours come multiplied by their alpha)
        + "    vec4 text = texture2D(uBack, b);\n"
        + "    base = base * (1.0 - text.a) + text.rgb;\n"
        + "  }\n"
        + "  float diffuse = max(dot(normal, light), 0.0);\n"
        + "  float shine = pow(max(dot(normal, normalize(light + view)), 0.0), 24.0);\n"
        // Fresnel: a face seen at a grazing angle reflects more of the (cool) light around it
        + "  float rim = pow(1.0 - max(dot(normal, view), 0.0), 3.0);\n"
        // The slot's light, from below and in front: warm, and only on the chosen cart (uUplight)
        + "  float uplight = max(dot(normal, normalize(vec3(0.0, -0.80, 0.60))), 0.0);\n"
        + "  vec3 lit = base * (0.50 + 0.72 * diffuse) + vec3(0.20) * shine + vec3(0.42, 0.50, 0.66) * rim * 0.7\n"
        + "      + base * vec3(1.0, 0.93, 0.80) * (0.55 * uplight * uUplight);\n"
        + "  gl_FragColor = vec4(lit * uBrightness, 1.0);\n"
        + "}\n";

    private static final String FLAT_VERTEX_SHADER =
        "attribute vec2 aPosition;\n"
        + "void main() { gl_Position = vec4(aPosition, 0.0, 1.0); }\n";
    private static final String FLAT_FRAGMENT_SHADER =
        "precision mediump float;\n"
        + "uniform vec4 uColor;\n"
        + "void main() { gl_FragColor = uColor; }\n";
    // All of the shadow at one depth, at the back: a pixel it covers once is not drawn again (the depth test), so
    // overlapping faces and copies never darken it twice
    private static final String SHADOW_VERTEX_SHADER =
        "uniform mat4 uProjection;\n"
        + "uniform mat4 uModel;\n"
        + "attribute vec3 aPosition;\n"
        + "void main() {\n"
        + "  gl_Position = uProjection * (uModel * vec4(aPosition, 1.0));\n"
        + "  gl_Position.z = 0.9999 * gl_Position.w;\n"
        + "}\n";

    // The shadow: the cart's outline on the backdrop behind it, down and to the right of the cart (the light is at the
    // upper left). Its soft edge is a ring of lighter copies around the dark one, drawn after it: each pixel takes
    // the first copy that covers it (the shader's single depth), so overlapping faces and copies never darken it twice.
    private static final float SHADOW_RIGHT = 0.17f;
    private static final float SHADOW_DOWN = 0.15f;
    private static final float SHADOW_BEHIND = 0.9f;
    private static final float SHADOW_BLUR = 0.035f;
    private static final int SHADOW_RING = 8;
    private static final float SHADOW_CORE = 0.52f; // of the backdrop's brightness
    private static final float SHADOW_EDGE = 0.80f;

    // The light: it shines up out of the slot onto the chosen cart, as light scattered in the air (one shape, added to
    // the picture: as wide as the slot where it leaves it and only a little wider at its end, brightest at the slot
    // and along its axis, with slow faint streaks). aPosition: across the beam (-1..1) and along it (0 at the slot,
    // 1 at its end). Widths are in halves of the screen's height, so the beam keeps its shape on any screen.
    private static final float SLOT_HALF_WIDTH = 0.62f; // in the scene's units: the cart is 1 wide
    private static final float SLOT_LIP = 0.045f; // the slot's height above the screen's bottom edge (-1..1)
    private static final float BEAM_TOP = -1f + SLOT_LIP;
    private static final float BEAM_BOTTOM = 0.86f;
    private static final float BEAM_TOP_HALF_WIDTH = SLOT_HALF_WIDTH / HALF_HEIGHT;
    private static final float BEAM_BOTTOM_HALF_WIDTH = BEAM_TOP_HALF_WIDTH * 1.22f;
    private static final String BEAM_VERTEX_SHADER =
        "uniform float uAspect;\n"
        + "attribute vec2 aPosition;\n"
        + "varying vec2 vBeam;\n"
        + "void main() {\n"
        + "  vBeam = aPosition;\n"
        + "  float halfWidth = mix(" + BEAM_TOP_HALF_WIDTH + ", " + BEAM_BOTTOM_HALF_WIDTH + ", aPosition.y);\n"
        + "  gl_Position = vec4(aPosition.x * halfWidth / uAspect,\n"
        + "      mix(" + BEAM_TOP + ", " + BEAM_BOTTOM + ", aPosition.y), 0.0, 1.0);\n"
        + "}\n";
    private static final String BEAM_FRAGMENT_SHADER =
        "precision mediump float;\n"
        + "uniform float uTime;\n"
        + "uniform float uStrength;\n"
        + "varying vec2 vBeam;\n"
        + "void main() {\n"
        + "  float across = 1.0 - abs(vBeam.x);\n"
        + "  float core = across * across * (3.0 - 2.0 * across);\n"
        + "  float streaks = 0.90 + 0.10 * sin(vBeam.x * 23.0 + uTime * 0.35) * sin(vBeam.x * 9.0 - uTime * 0.21);\n"
        + "  float along = (1.0 - vBeam.y) * (1.0 - 0.55 * vBeam.y);\n"
        // light only (alpha 0): added to what is under the stage
        + "  gl_FragColor = vec4(vec3(1.0, 0.95, 0.84) * (0.21 * core * streaks * along * uStrength), 0.0);\n"
        + "}\n";

    // Dust in the beam: a few points that rise slowly from the slot and catch the light now and then. aSeed: two places and a
    // phase, each 0..1.
    private static final int DUST_COUNT = 26;
    private static final String DUST_VERTEX_SHADER =
        "uniform float uAspect;\n"
        + "uniform float uTime;\n"
        + "uniform float uStrength;\n"
        + "uniform float uPixels;\n"
        + "attribute vec3 aSeed;\n"
        + "varying float vGlow;\n"
        + "void main() {\n"
        + "  float along = fract(aSeed.y + uTime * (0.006 + 0.010 * aSeed.z));\n" // 0 at the slot, 1 at the beam's end
        + "  float halfWidth = mix(" + BEAM_TOP_HALF_WIDTH + ", " + BEAM_BOTTOM_HALF_WIDTH + ", along) * 0.8;\n"
        + "  float across = (aSeed.x * 2.0 - 1.0) + 0.10 * sin(uTime * (0.11 + 0.2 * aSeed.z) + aSeed.z * 40.0);\n"
        + "  gl_Position = vec4(across * halfWidth / uAspect,\n"
        + "      mix(" + BEAM_TOP + ", " + BEAM_BOTTOM + ", along), 0.0, 1.0);\n"
        + "  float twinkle = pow(0.5 + 0.5 * sin(uTime * (0.6 + 1.1 * aSeed.z) + aSeed.x * 50.0), 6.0);\n"
        + "  float inside = (1.0 - abs(across)) * smoothstep(0.0, 0.08, along) * (1.0 - along);\n"
        + "  vGlow = (0.10 + 0.90 * twinkle) * inside * uStrength;\n"
        + "  gl_PointSize = uPixels * (1.4 + 2.2 * aSeed.z);\n"
        + "}\n";
    private static final String DUST_FRAGMENT_SHADER =
        "precision mediump float;\n"
        + "varying float vGlow;\n"
        + "void main() {\n"
        + "  float soft = 1.0 - smoothstep(0.1, 0.5, length(gl_PointCoord - vec2(0.5)));\n"
        + "  gl_FragColor = vec4(vec3(1.0, 0.96, 0.86) * (0.55 * vGlow * soft), 0.0);\n"
        + "}\n";

    /** A cart for the row: what the picker shows for one game. */
    static final class Card {
        /** Tells a cart from the others across changes of the row (its game), so it keeps its place. */
        final String key;
        final Bitmap label;
        final Bitmap back;

        Card(String key, Bitmap label, Bitmap back) {
            this.key = key;
            this.label = label;
            this.back = back;
        }
    }

    /** A cart in the row. Made on the main thread; its place, turn and textures are the GL thread's. */
    private static final class Slot {
        final Card card;

        // GL thread only
        int labelTexture;
        int backTexture;
        int textureGeneration = -1;
        /** 0 when new to the row, 1 once it has slid in. */
        float appear;
        float angle;

        Slot(Card card) {
            this.card = card;
        }
    }

    /** The row as the main thread last set it: never changed, replaced whole. */
    private static final class Row {
        final Slot[] slots;
        final int chosen;

        Row(Slot[] slots, int chosen) {
            this.slots = slots;
            this.chosen = chosen;
        }
    }

    private final FloatBuffer vertices;
    private final ShortBuffer indices;
    private final int indexCount;
    private final Bitmap body;
    /** The sticker's and the back code's rectangles in the body's texture: u0 v0 u1 v1. */
    private final float[] labelRect = new float[4];
    private final float[] backRect = new float[4];
    private final Handler main = new Handler(Looper.getMainLooper());

    // Shared with the GL thread
    private volatile Row row = new Row(new Slot[0], 0);
    /** A seating was asked for (seat): it starts with the next frame drawn. */
    private volatile boolean seatWanted;
    private volatile Runnable whenSeated;

    // GL thread only
    private int program;
    private int flatProgram;
    private int shadowProgram;
    private int beamProgram;
    private int dustProgram;
    /** Counts GL contexts: a texture made in an earlier one is gone. */
    private int generation;
    private int bodyTexture;
    private float aspect = 1f;
    private int heightPixels = 1;
    private final float[] projection = new float[16];
    private final float[] model = new float[16];
    private final float[] shadowModel = new float[16];
    private final float[] scratch = new float[16];
    private final FloatBuffer quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer dust;
    /** The row's place: the index (between two while it slides) at the screen's centre. */
    private float centre;
    private long lastFrameMs;
    /** When the first frame was drawn (0 before it): the stage's clock. */
    private long stageStartMs;
    /** When the chosen cart's seating started (0: it is not being seated), and the turn it had then. */
    private long seatStartMs;
    private float seatFromAngle;
    private boolean clickDue;
    /** How much the slot's light is on (0..1): its opening glows with it. */
    private float slotGlow;

    /** A stage, or null when the app has no cart model (or it can't be read). */
    static CartStage create(Context context) {
        ByteBuffer mesh;
        try (InputStream in = context.getAssets().open(MESH_ASSET)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] chunk = new byte[16384];
            int read;
            while ((read = in.read(chunk)) > 0) {
                bytes.write(chunk, 0, read);
                if (bytes.size() > MAX_MESH_BYTES) {
                    throw new IOException("too large");
                }
            }
            mesh = ByteBuffer.wrap(bytes.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
        } catch (IOException e) {
            Log.i(TAG, "No cart model (" + e + "): no cart on the top screen");
            return null;
        }
        if (mesh.capacity() < MESH_HEADER_BYTES || mesh.getInt(0) != MESH_MAGIC) {
            Log.w(TAG, "The cart model is not a mesh this build reads");
            return null;
        }
        Bitmap body;
        try (InputStream in = context.getAssets().open(BODY_ASSET)) {
            body = android.graphics.BitmapFactory.decodeStream(in);
        } catch (IOException e) {
            body = null;
        }
        if (body == null) {
            Log.w(TAG, "No cart texture: no cart on the top screen");
            return null;
        }
        float[] rects = new float[8];
        for (int i = 0; i < 8; i++) {
            rects[i] = mesh.getFloat(12 + i * 4);
        }
        int vertexCount = mesh.getInt(4);
        int indexCount = mesh.getInt(8);
        long size = MESH_HEADER_BYTES + (long) vertexCount * VERTEX_FLOATS * 4 + (long) indexCount * 2;
        if (vertexCount < 3 || vertexCount > 65535 || indexCount < 3 || indexCount % 3 != 0 || size > mesh.capacity()) {
            Log.w(TAG, "The cart model's sizes don't fit its file");
            return null;
        }
        FloatBuffer vertices = ByteBuffer.allocateDirect(vertexCount * VERTEX_FLOATS * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer();
        mesh.position(MESH_HEADER_BYTES);
        for (int i = 0; i < vertexCount * VERTEX_FLOATS; i++) {
            vertices.put(mesh.getFloat());
        }
        ShortBuffer indices = ByteBuffer.allocateDirect(indexCount * 2).order(ByteOrder.nativeOrder()).asShortBuffer();
        for (int i = 0; i < indexCount; i++) {
            int index = mesh.getShort() & 0xFFFF;
            if (index >= vertexCount) {
                Log.w(TAG, "The cart model points past its vertices");
                return null;
            }
            indices.put((short) index);
        }
        return new CartStage(context, vertices, indices, indexCount, body, rects);
    }

    private CartStage(Context context, FloatBuffer vertices, ShortBuffer indices, int indexCount, Bitmap body, float[] rects) {
        super(context);
        this.body = body;
        System.arraycopy(rects, 0, labelRect, 0, 4);
        System.arraycopy(rects, 4, backRect, 0, 4);
        this.vertices = vertices;
        this.indices = indices;
        this.indexCount = indexCount;
        // The dust's places: fixed, from a small generator (the same dust every time)
        dust = ByteBuffer.allocateDirect(DUST_COUNT * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        int random = 0x1F2E3D4C;
        for (int i = 0; i < DUST_COUNT * 3; i++) {
            random = random * 1664525 + 1013904223;
            dust.put((random >>> 8) / (float) (1 << 24));
        }
        setEGLContextClientVersion(3); // the app needs OpenGL ES 3.2 anyway (the manifest)
        setEGLConfigChooser(CartStage::chooseConfig);
        // see-through, over the window: the picker's ground shows where nothing is drawn (the view must not be
        // overlapped by others, which would be under it)
        getHolder().setFormat(android.graphics.PixelFormat.TRANSLUCENT);
        setZOrderOnTop(true);
        setRenderer(this);
        setRenderMode(RENDERMODE_CONTINUOUSLY);
    }

    /** Smooth edges (4 samples) where the device has them, else a plain 8-bit config; with alpha and a depth buffer. */
    private static EGLConfig chooseConfig(EGL10 egl, EGLDisplay display) {
        final int EGL_OPENGL_ES3_BIT = 0x40;
        for (int samples : new int[] {4, 0}) {
            int[] attributes = {
                EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8, EGL10.EGL_DEPTH_SIZE, 16,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                EGL10.EGL_SAMPLE_BUFFERS, samples > 0 ? 1 : 0, EGL10.EGL_SAMPLES, samples,
                EGL10.EGL_NONE,
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            if (egl.eglChooseConfig(display, attributes, configs, 1, count) && count[0] > 0) {
                return configs[0];
            }
        }
        throw new IllegalArgumentException("No OpenGL ES 3 config");
    }

    /** The sticker's width over its height in the cart's texture (and on the cart): what a label is drawn for. */
    float labelAspect() {
        return (labelRect[2] - labelRect[0]) / (labelRect[3] - labelRect[1]);
    }

    /**
     * The games in the row, left to right, and which is chosen. A game that was already there keeps its cart where
     * it is (the row slides to its new place); a new one slides in.
     */
    void setCarts(List<Card> cards, int chosen) {
        Row old = row;
        Slot[] slots = new Slot[cards.size()];
        for (int i = 0; i < slots.length; i++) {
            Card card = cards.get(i);
            Slot kept = null;
            for (Slot slot : old.slots) {
                if (slot.card.key.equals(card.key) && slot.card.label == card.label) {
                    kept = slot;
                }
            }
            slots[i] = kept != null ? kept : new Slot(card);
        }
        row = new Row(slots, Math.max(0, Math.min(chosen, slots.length - 1)));
        // The carts that left: their textures go, on the GL thread, if its context is still the one that made them
        for (Slot slot : old.slots) {
            boolean stays = false;
            for (Slot kept : slots) {
                stays |= kept == slot;
            }
            if (!stays) {
                queueEvent(() -> {
                    if (slot.textureGeneration == generation) {
                        GLES20.glDeleteTextures(2, new int[] {slot.labelTexture, slot.backTexture}, 0);
                    }
                    slot.textureGeneration = -1;
                });
            }
        }
    }

    /** Another cart of the row is chosen: the row slides to it. */
    void choose(int index) {
        Row current = row;
        if (index >= 0 && index < current.slots.length && index != current.chosen) {
            row = new Row(current.slots, index);
        }
    }

    /**
     * The chosen game is to be played: its cart turns to face the front and is pushed into the slot, with a soft
     * click. whenSeated runs on the main thread once it is home (about half a second later), only if the stage is
     * drawing; a caller that must go on regardless keeps a timer of its own.
     */
    void seat(Runnable whenSeated) {
        this.whenSeated = whenSeated;
        seatWanted = true;
    }

    /**
     * A game is starting: the stage stops drawing, its GL context (with every texture) goes, and it lets go of the
     * carts' labels, so nothing of the picker is held while the game runs.
     */
    void release() {
        row = new Row(new Slot[0], 0);
        whenSeated = null;
        onPause();
    }

    // --- drawing (GL thread) ----------------------------------------------------------------------

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        // A new context: the textures of the last one are gone with it
        generation++;
        bodyTexture = texture(body);
        program = link(VERTEX_SHADER, FRAGMENT_SHADER);
        flatProgram = link(FLAT_VERTEX_SHADER, FLAT_FRAGMENT_SHADER);
        shadowProgram = link(SHADOW_VERTEX_SHADER, FLAT_FRAGMENT_SHADER);
        beamProgram = link(BEAM_VERTEX_SHADER, BEAM_FRAGMENT_SHADER);
        dustProgram = link(DUST_VERTEX_SHADER, DUST_FRAGMENT_SHADER);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
        aspect = height > 0 ? (float) width / height : 1f;
        heightPixels = Math.max(height, 1);
        Matrix.perspectiveM(projection, 0, FOV_DEGREES, aspect, 1f, 20f);
    }

    private static int texture(Bitmap picture) {
        int[] texture = new int[1];
        GLES20.glGenTextures(1, texture, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, picture, 0);
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D);
        return texture[0];
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        GLES20.glClearColor(0f, 0f, 0f, 0f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        if (program == 0 || flatProgram == 0 || shadowProgram == 0 || beamProgram == 0 || dustProgram == 0) {
            return;
        }

        long now = SystemClock.uptimeMillis();
        float step = lastFrameMs == 0 ? 0f : Math.min(0.1f, (now - lastFrameMs) / 1000f);
        lastFrameMs = now;
        Row current = row;
        if (current.slots.length == 0) {
            drawSlot();
            return;
        }
        if (stageStartMs == 0) {
            // The first frame: the chosen cart is in its place, the others slide in beside it
            stageStartMs = now;
            centre = current.chosen;
            current.slots[current.chosen].appear = 1f;
        }
        float seconds = (now - stageStartMs) / 1000f;
        if (seatWanted) {
            seatWanted = false;
            seatStartMs = now;
            seatFromAngle = current.slots[current.chosen].angle;
            clickDue = true;
        }
        // Seconds into the seating, or negative when there is none
        float seat = seatStartMs != 0 ? (now - seatStartMs) / 1000f : -1f;
        if (clickDue && seat >= SEAT_CLICK_AT) {
            clickDue = false;
            main.post(CartStage::playClick);
        }
        Runnable seated = whenSeated;
        if (seated != null && seat >= SEAT_DONE) {
            whenSeated = null;
            main.post(seated);
        }

        // The row slides toward the chosen cart
        centre += (current.chosen - centre) * (1f - (float) Math.exp(-SLIDE_RATE * step));
        // The slot's light comes on as the stage opens, and flares for a moment as a cart seats
        float light = smooth(seconds / LIGHT_ON);
        slotGlow = light;
        if (seat >= SEAT_CLICK_AT) {
            light *= 1f + 0.35f * (float) Math.exp(-(seat - SEAT_CLICK_AT) / 0.14f);
        }

        // The chosen cart's shadow and the beam behind the carts, then the carts, then the dust and the slot's mouth
        int nearest = Math.max(0, Math.min(current.slots.length - 1, Math.round(centre)));
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < current.slots.length; i++) {
                Slot slot = current.slots[i];
                float offset = i - centre;
                float chosenness = Math.max(0f, 1f - Math.abs(offset));
                if (pass == 0) {
                    advance(slot, i == current.chosen, chosenness, seconds, seat, step);
                    if (i != nearest) {
                        continue;
                    }
                }
                if (slot.appear < 0.002f) {
                    continue; // not in yet
                }
                pose(slot, offset, chosenness, seconds, i == current.chosen ? seat : -1f);
                if (pass == 0) {
                    drawShadow(chosenness * Math.min(1f, light));
                } else {
                    drawCart(slot, SIDE_BRIGHTNESS + (1f - SIDE_BRIGHTNESS) * chosenness * (0.55f + 0.45f * light),
                        chosenness * light);
                }
            }
            if (pass == 0) {
                drawBeam(seconds, light);
            }
        }
        drawDust(seconds, light);
        drawSlot();
    }

    private static float smooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3f - 2f * t);
    }

    /**
     * A frame's change to a cart: sliding in if it is new to the row; turning if it is the chosen one, or to face the
     * front if it is being seated (seat: seconds into the seating, negative for none); else coming to face front.
     */
    private void advance(Slot slot, boolean chosen, float chosenness, float seconds, float seat, float step) {
        slot.appear += (1f - slot.appear) * (1f - (float) Math.exp(-APPEAR_RATE * step));
        if (chosen && seat >= 0f) {
            float front = Math.round(seatFromAngle / 360f) * 360f;
            slot.angle = seatFromAngle + (front - seatFromAngle) * smooth(seat / SEAT_TURN);
        } else if (chosen && chosenness > 0.6f) {
            slot.angle += SPIN_DEGREES_PER_SECOND * smooth(seconds / SPIN_UP) * step;
        } else {
            float front = Math.round(slot.angle / 360f) * 360f;
            slot.angle += (front - slot.angle) * (1f - (float) Math.exp(-7f * step));
        }
    }

    /** A cart's height at a time into its seating, from the height it floated at: the drop, the push, the give. */
    private static float seatHeight(float seat, float from) {
        if (seat < SEAT_DROP_END) {
            // Down, faster as it goes, to just short of home
            float t = seat / SEAT_DROP_END;
            return from + (SLOT_Y + 0.20f - from) * t * t;
        }
        if (seat < SEAT_PUSH_END) {
            float t = (seat - SEAT_DROP_END) / (SEAT_PUSH_END - SEAT_DROP_END);
            return SLOT_Y + 0.20f * (1f - t) * (1f - t);
        }
        // The spring gives it back a little, and it settles
        float t = (seat - SEAT_PUSH_END) / SEAT_SETTLE;
        return SLOT_Y + 0.04f * (float) (Math.exp(-3.5f * t) * Math.sin(Math.PI * Math.min(t, 1f) * 1.5f));
    }

    /**
     * A cart's place and turn: offset is its distance from the screen's centre in carts, chosenness how much it is
     * the one in the middle (1 there, 0 from the next place on), seat the seconds into its seating (negative: none).
     */
    private void pose(Slot slot, float offset, float chosenness, float seconds, float seat) {
        float x = offset * ROW_SPACING + Math.signum(offset == 0f ? 1f : offset) * (1f - slot.appear) * APPEAR_FROM;
        float floating = REST_Y + BOB_HEIGHT * (float) Math.sin(2 * Math.PI * seconds / BOB_SECONDS);
        float y = SIDE_Y + ((seat < 0f ? floating : seatHeight(seat, floating)) - SIDE_Y) * chosenness;
        float scale = SIDE_SCALE + (1f - SIDE_SCALE) * chosenness;
        // Leaning back a little while it floats, upright as it goes into the slot
        float tilt = 8f * chosenness * (seat < 0f ? 1f : 1f - smooth(seat / SEAT_TURN));
        float turn = slot.angle - SIDE_TURN_DEGREES * Math.max(-1f, Math.min(1f, offset));
        Matrix.setIdentityM(model, 0);
        Matrix.translateM(model, 0, x, y, -CAMERA_DISTANCE - SIDE_BACK * (1f - chosenness));
        Matrix.rotateM(model, 0, tilt, 1f, 0f, 0f);
        Matrix.rotateM(model, 0, turn, 0f, 1f, 0f);
        Matrix.scaleM(model, 0, scale, scale, scale);
    }

    private void drawShadow(float strength) {
        if (strength <= 0.01f) {
            return;
        }
        GLES20.glUseProgram(shadowProgram);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(shadowProgram, "uProjection"), 1, false, projection, 0);
        int modelLocation = GLES20.glGetUniformLocation(shadowProgram, "uModel");
        int color = GLES20.glGetUniformLocation(shadowProgram, "uColor");
        int position = GLES20.glGetAttribLocation(shadowProgram, "aPosition");
        vertices.position(0);
        GLES20.glEnableVertexAttribArray(position);
        GLES20.glVertexAttribPointer(position, 3, GLES20.GL_FLOAT, false, VERTEX_FLOATS * 4, vertices);
        indices.position(0);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA); // black with alpha, premultiplied
        for (int copy = 0; copy <= SHADOW_RING; copy++) {
            // The dark copy in the middle first, then the ring of lighter ones: each pixel keeps the first
            boolean core = copy == 0;
            double angle = 2 * Math.PI * copy / SHADOW_RING;
            float x = SHADOW_RIGHT + (core ? 0f : SHADOW_BLUR * (float) Math.cos(angle));
            float y = -SHADOW_DOWN + (core ? 0f : SHADOW_BLUR * (float) Math.sin(angle));
            Matrix.setIdentityM(scratch, 0);
            Matrix.translateM(scratch, 0, x, y, -SHADOW_BEHIND);
            Matrix.multiplyMM(shadowModel, 0, scratch, 0, model, 0);
            float dark = (1f - (core ? SHADOW_CORE : SHADOW_EDGE)) * strength;
            GLES20.glUniformMatrix4fv(modelLocation, 1, false, shadowModel, 0);
            GLES20.glUniform4f(color, 0f, 0f, 0f, dark);
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indices);
        }
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisableVertexAttribArray(position);
    }

    private void drawBeam(float seconds, float strength) {
        if (strength <= 0.01f) {
            return;
        }
        GLES20.glUseProgram(beamProgram);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(beamProgram, "uAspect"), aspect);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(beamProgram, "uTime"), seconds);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(beamProgram, "uStrength"), strength);
        int position = GLES20.glGetAttribLocation(beamProgram, "aPosition");
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        GLES20.glEnableVertexAttribArray(position);
        flatQuad(position, -1f, 0f, 1f, 1f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void drawDust(float seconds, float strength) {
        if (strength <= 0.01f) {
            return;
        }
        GLES20.glUseProgram(dustProgram);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dustProgram, "uAspect"), aspect);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dustProgram, "uTime"), seconds);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dustProgram, "uStrength"), strength);
        // The points' size follows the screen's (about 3 to 7 pixels on a 1080-line panel)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(dustProgram, "uPixels"), heightPixels / 540f);
        int seed = GLES20.glGetAttribLocation(dustProgram, "aSeed");
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE);
        dust.position(0);
        GLES20.glEnableVertexAttribArray(seed);
        GLES20.glVertexAttribPointer(seed, 3, GLES20.GL_FLOAT, false, 0, dust);
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, DUST_COUNT);
        GLES20.glDisableVertexAttribArray(seed);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void drawCart(Slot slot, float brightness, float uplight) {
        if (slot.textureGeneration != generation) {
            slot.labelTexture = texture(slot.card.label);
            slot.backTexture = texture(slot.card.back);
            slot.textureGeneration = generation;
        }
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uProjection"), 1, false, projection, 0);
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uModel"), 1, false, model, 0);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uBrightness"), brightness);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uUplight"), uplight);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "uLabelRect"), 1, labelRect, 0);
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "uBackRect"), 1, backRect, 0);
        int[] textures = {bodyTexture, slot.labelTexture, slot.backTexture};
        String[] samplers = {"uBody", "uLabel", "uBack"};
        for (int unit = textures.length - 1; unit >= 0; unit--) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[unit]);
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, samplers[unit]), unit);
        }
        int stride = VERTEX_FLOATS * 4;
        String[] names = {"aPosition", "aNormal", "aUv"};
        int[] sizes = {3, 3, 2};
        int offset = 0;
        int[] locations = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            locations[i] = GLES20.glGetAttribLocation(program, names[i]);
            if (locations[i] >= 0) {
                vertices.position(offset);
                GLES20.glEnableVertexAttribArray(locations[i]);
                GLES20.glVertexAttribPointer(locations[i], sizes[i], GLES20.GL_FLOAT, false, stride, vertices);
            }
            offset += sizes[i];
        }
        indices.position(0);
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, indices);
        for (int location : locations) {
            if (location >= 0) {
                GLES20.glDisableVertexAttribArray(location);
            }
        }
    }

    /** The slot's mouth along the bottom edge, over the cart: a dark opening with a lighter lip above it. */
    private void drawSlot() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glUseProgram(flatProgram);
        int position = GLES20.glGetAttribLocation(flatProgram, "aPosition");
        int color = GLES20.glGetUniformLocation(flatProgram, "uColor");
        // As wide as the cart and a little more, in the screen's own coordinates (-1..1)
        float halfWidth = SLOT_HALF_WIDTH / (HALF_HEIGHT * aspect);
        float top = -1f + SLOT_LIP;
        GLES20.glEnableVertexAttribArray(position);
        flatQuad(position, -halfWidth - 0.012f, -1f, halfWidth + 0.012f, top + 0.012f);
        GLES20.glUniform4f(color, 0.30f, 0.32f, 0.37f, 1f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        flatQuad(position, -halfWidth, -1f, halfWidth, top);
        // The opening glows with the light inside it
        GLES20.glUniform4f(color, 0.02f + 0.80f * slotGlow, 0.02f + 0.74f * slotGlow, 0.03f + 0.60f * slotGlow, 1f);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        GLES20.glDisableVertexAttribArray(position);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
    }

    private void flatQuad(int position, float left, float bottom, float right, float top) {
        quad.position(0);
        quad.put(left).put(bottom).put(right).put(bottom).put(left).put(top).put(right).put(top);
        quad.position(0);
        GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, quad);
    }

    private static int link(String vertexSource, String fragmentSource) {
        int vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource);
        int fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource);
        if (vertex == 0 || fragment == 0) {
            return 0;
        }
        int linked = GLES20.glCreateProgram();
        GLES20.glAttachShader(linked, vertex);
        GLES20.glAttachShader(linked, fragment);
        GLES20.glLinkProgram(linked);
        int[] status = new int[1];
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Shader link failed: " + GLES20.glGetProgramInfoLog(linked));
            GLES20.glDeleteProgram(linked);
            return 0;
        }
        return linked;
    }

    private static int compile(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, source);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile failed: " + GLES20.glGetShaderInfoLog(shader));
            GLES20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    // --- the click -------------------------------------------------------------------------------

    private static final int CLICK_RATE = 44100;
    private static final float CLICK_SECONDS = 0.09f;
    private static final float CLICK_VOLUME = 0.30f;

    /**
     * A cart seating in its slot, softly: a muted tick (a short breath of noise and a mid tone, eased in over a
     * millisecond so it has no hard edge) over a low knock of the plastic, then a fainter second tick as the latch
     * catches.
     */
    private static short[] clickSamples() {
        int count = (int) (CLICK_RATE * CLICK_SECONDS);
        short[] samples = new short[count];
        int noise = 0x2545F491; // a fixed seed: the same click every time
        for (int i = 0; i < count; i++) {
            float t = (float) i / CLICK_RATE;
            noise = noise * 1664525 + 1013904223;
            float hiss = (noise >> 16) / 32768f;
            float value = tick(t, hiss, 1f);
            float second = t - 0.034f;
            if (second >= 0f) {
                value += tick(second, hiss, 0.40f);
            }
            value += 0.60f * (float) (Math.exp(-t / 0.016f) * Math.sin(2 * Math.PI * 240 * t));
            samples[i] = (short) (Math.max(-1f, Math.min(1f, value * CLICK_VOLUME)) * 32767);
        }
        return samples;
    }

    private static float tick(float t, float hiss, float level) {
        float attack = Math.min(1f, t / 0.0012f);
        return level * attack * (float) (0.28f * hiss * Math.exp(-t / 0.0030f)
            + 0.55f * Math.exp(-t / 0.007f) * Math.sin(2 * Math.PI * 1450 * t)
            + 0.12f * Math.exp(-t / 0.004f) * Math.sin(2 * Math.PI * 2900 * t));
    }

    private static void playClick() {
        try {
            short[] samples = clickSamples();
            AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(CLICK_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(samples.length * 2)
                .build();
            track.write(samples, 0, samples.length);
            track.play();
            Log.i(TAG, "Click played");
            new Handler(Looper.getMainLooper()).postDelayed(track::release, 600);
        } catch (RuntimeException e) {
            // No sound is no loss: the cart still slots in
            Log.w(TAG, "No click: " + e);
        }
    }
}
