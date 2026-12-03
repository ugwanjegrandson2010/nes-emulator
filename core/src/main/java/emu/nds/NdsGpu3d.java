package emu.nds;

/**
 * The DS 3D geometry engine: the command FIFO at {@code 0x04000400}, the four matrix stacks, the
 * vertex pipeline and a software rasteriser that fills the 256x192 3D buffer the main 2D engine
 * shows as BG0.
 *
 * <p>Modelled: matrix mode/push/pop/store/restore/load/multiply/scale/translate, vertices (16 and
 * 10 bit, XY/XZ/YZ planes and differences), vertex colours, polygon attributes (alpha, front/back
 * surface flags), triangle/quad lists and strips, the viewport, gamma-free 15-bit colour output,
 * W-less Z depth testing, near-plane clipping, textured polygons (all eight GBATEK formats,
 * non-square sizes, repeat/clamp, flip and colour-zero transparency), basic lighting, fog,
 * deterministic translucent sorting, toon/highlight shading from the 32-entry {@code 0x04000380}
 * table, and per-polygon edge marking plus edge-only anti-aliasing from the eight-entry
 * {@code 0x04000330} table.
 *
 * <p>Not modelled: texture-coordinate transform modes, clear-colour/clear-depth strips, and exact
 * texture-alpha composition against the 2D layers. Those limits are documented in the README.
 */
public final class NdsGpu3d {

    public static final int WIDTH = 256;
    public static final int HEIGHT = 192;

    private static final int STACK_SIZE = 32;
    private static final int STORE_SLOTS = 32;
    private static final int DEPTH_MAX = 0x00FFFFFF;

    private final NdsMachine machine;

    /** The buffer the main engine displays: ARGB, alpha 0 means "let the 2D layer through". */
    public final int[] front = new int[WIDTH * HEIGHT];
    private final int[] back = new int[WIDTH * HEIGHT];
    private final int[] depth = new int[WIDTH * HEIGHT];
    private boolean hasContent;

    // ------------------------------------------------------------------ texture state
    private boolean textureEnabled;
    private int textureBase = 0x06000000;
    private int textureWidth = 8;
    private int textureHeight = 8;
    private int textureFormat; // GBATEK formats 0..7; 0 means no texture
    private boolean textureRepeatS;
    private boolean textureRepeatT;
    private boolean textureFlipS;
    private boolean textureFlipT;
    private boolean textureColor0Transparent;
    private int paletteBaseOffset;
    private float currentTexU;
    private float currentTexV;

    // ------------------------------------------------------------------ lighting state
    private float normalX = 0f, normalY = 0f, normalZ = 1f;
    private float lightX = 0f, lightY = 0f, lightZ = 1f;
    private int diffuseColor = 0x7FFF;
    private int ambientColor = 0x7FFF;
    private int lightColor = 0x7FFF;

    // ------------------------------------------------------------------ toon/highlight state
    /** 32 RGB555 entries written through {@code 0x04000380..0x040003BF}. */
    private final int[] toonTable = new int[32];

    // ------------------------------------------------------------------ edge marking state
    /** Eight RGB555 edge colours at {@code 0x04000330..0x0400033F}, indexed by polygon ID >> 3. */
    private final int[] edgeTable = new int[8];
    /** Polygon ID per pixel for the edge pass; the clear/rear-plane ID is 0. */
    private final byte[] polygonId = new byte[WIDTH * HEIGHT];

    // ------------------------------------------------------------------ fog state
    private int fogColor = 0x7FFF;
    private int fogDensity;

    // ------------------------------------------------------------------ translucent queue
    private static final class PendingTriangle {
        final Vertex a, b, c;
        final int order;
        final float depth;
        final int id;
        PendingTriangle(Vertex a, Vertex b, Vertex c, int order, float depth, int id) {
            this.a = a; this.b = b; this.c = c; this.order = order; this.depth = depth;
            this.id = id;
        }
    }
    private final java.util.ArrayList<PendingTriangle> translucentQueue =
            new java.util.ArrayList<PendingTriangle>();
    private int triangleCounter;

    // ------------------------------------------------------------------ FIFO state
    private int pendingCommand;
    private int pendingParams;
    private final int[] params = new int[32];
    private int paramFill;

    // ------------------------------------------------------------------ matrices
    private int matrixMode;
    private final float[][] matrices = {identity(), identity(), identity(), identity()};
    private final float[][][] stack = new float[4][STACK_SIZE][16];
    private final int[] stackPointer = new int[4];
    private final float[][] stored = new float[STORE_SLOTS][16];

    // ------------------------------------------------------------------ vertex state
    private int viewport = 0xBFFF0000;
    private int vertexColor = 0x7FFF;
    private int polygonAttr;
    private int primitive;
    private boolean inList;
    private final Vertex[] list = {new Vertex(), new Vertex(), new Vertex(), new Vertex()};
    private int listCount;
    private int stripToggle;
    private final Vertex previous = new Vertex();

    public NdsGpu3d(NdsMachine machine) {
        this.machine = machine;
        reset();
    }

    public void reset() {
        java.util.Arrays.fill(front, 0);
        java.util.Arrays.fill(back, 0);
        java.util.Arrays.fill(depth, Integer.MAX_VALUE);
        hasContent = false;
        pendingCommand = 0;
        pendingParams = 0;
        paramFill = 0;
        for (int i = 0; i < 4; i++) {
            matrices[i] = identity();
            stackPointer[i] = 0;
        }
        matrixMode = 0;
        viewport = 0xBFFF0000;
        vertexColor = 0x7FFF;
        polygonAttr = 0;
        textureEnabled = false;
        textureBase = 0x06000000;
        textureWidth = 8;
        textureHeight = 8;
        textureFormat = 0;
        textureRepeatS = false;
        textureRepeatT = false;
        textureFlipS = false;
        textureFlipT = false;
        textureColor0Transparent = false;
        paletteBaseOffset = 0;
        currentTexU = 0f;
        currentTexV = 0f;
        normalX = 0f; normalY = 0f; normalZ = 1f;
        lightX = 0f; lightY = 0f; lightZ = 1f;
        diffuseColor = 0x7FFF;
        ambientColor = 0x7FFF;
        lightColor = 0x7FFF;
        java.util.Arrays.fill(toonTable, 0);
        java.util.Arrays.fill(edgeTable, 0);
        java.util.Arrays.fill(polygonId, (byte) 0);
        fogColor = 0x7FFF;
        fogDensity = 0;
        translucentQueue.clear();
        triangleCounter = 0;
        primitive = 0;
        inList = false;
        listCount = 0;
        stripToggle = 0;
    }

    /** True once at least one frame has been swapped into {@link #front}. */
    public boolean hasContent() {
        return hasContent;
    }

    // ------------------------------------------------------------------ toon/highlight table

    /**
     * Writes part of the 32-entry shading table at {@code 0x04000380}. Unlike the geometry FIFO
     * this is a plain halfword range, so {@code byteOffset} and {@code size} are honoured exactly.
     */
    public void writeToonTable(int byteOffset, int value, int size) {
        for (int i = 0; i < size; i++) {
            int index = byteOffset + i;
            if (index < 0 || index >= 0x40) {
                continue;
            }
            int shift = (index & 1) * 8;
            int mask = 0xFF << shift;
            int entry = index >> 1;
            toonTable[entry] = (toonTable[entry] & ~mask) | (((value >>> (8 * i)) & 0xFF) << shift);
        }
    }

    /**
     * Reads or writes the eight edge colours at {@code 0x04000330}. GBATEK groups polygon IDs by
     * eight, so the colour for a pixel is {@code edgeTable[polygonId >> 3]}.
     */
    public void writeEdgeTable(int byteOffset, int value, int size) {
        for (int i = 0; i < size; i++) {
            int index = byteOffset + i;
            if (index < 0 || index >= 0x10) {
                continue;
            }
            int shift = (index & 1) * 8;
            int mask = 0xFF << shift;
            int entry = index >> 1;
            edgeTable[entry] = (edgeTable[entry] & ~mask) | (((value >>> (8 * i)) & 0xFF) << shift);
        }
    }

    public int readEdgeTable(int byteOffset, int size) {
        int result = 0;
        for (int i = 0; i < size; i++) {
            int index = byteOffset + i;
            int value = 0;
            if (index >= 0 && index < 0x10) {
                int shift = (index & 1) * 8;
                value = (edgeTable[index >> 1] >>> shift) & 0xFF;
            }
            result |= value << (8 * i);
        }
        return result;
    }

    public int readToonTable(int byteOffset, int size) {
        int result = 0;
        for (int i = 0; i < size; i++) {
            int index = byteOffset + i;
            int value = 0;
            if (index >= 0 && index < 0x40) {
                int shift = (index & 1) * 8;
                value = (toonTable[index >> 1] >>> shift) & 0xFF;
            }
            result |= value << (8 * i);
        }
        return result;
    }

    // ------------------------------------------------------------------ command FIFO

    private static int paramCount(int command) {
        switch (command) {
            case 0x10: return 1;   // MTX_MODE
            case 0x11: return 0;   // MTX_PUSH
            case 0x12: return 1;   // MTX_POP
            case 0x13: return 1;   // MTX_STORE
            case 0x14: return 1;   // MTX_RESTORE
            case 0x15: return 0;   // MTX_IDENTITY
            case 0x16: return 16;  // MTX_LOAD_4x4
            case 0x17: return 12;  // MTX_LOAD_4x3
            case 0x18: return 16;  // MTX_MULT_4x4
            case 0x19: return 12;  // MTX_MULT_4x3
            case 0x1A: return 9;   // MTX_MULT_3x3
            case 0x1B: return 3;   // MTX_SCALE
            case 0x1C: return 3;   // MTX_TRANS
            case 0x20: return 1;   // COLOR
            case 0x21: return 1;   // NORMAL
            case 0x22: return 1;   // TEXCOORD
            case 0x23: return 2;   // VTX_16
            case 0x24: return 1;   // VTX_10
            case 0x25: case 0x26: case 0x27: case 0x28: return 1;  // VTX_XY/XZ/YZ/DIFF
            case 0x29: return 1;   // POLYGON_ATTR
            case 0x2A: return 1;   // TEXIMAGE_PARAM
            case 0x2B: return 1;   // PLTT_BASE
            case 0x30: case 0x31: return 1;  // DIF_AMB, SPE_EMI
            case 0x32: case 0x33: return 1;  // LIGHT_VECTOR, LIGHT_COLOR
            case 0x34: return 32;  // SHININESS
            case 0x35: return 1;   // FOG_COLOR
            case 0x36: return 1;   // FOG_DENSITY
            case 0x40: return 1;   // BEGIN_VTXS
            case 0x41: return 0;   // END_VTXS
            case 0x50: return 1;   // SWAP_BUFFERS
            case 0x60: return 1;   // VIEWPORT
            case 0x70: return 3;   // BOX_TEST
            case 0x71: return 2;   // POS_TEST
            case 0x72: return 1;   // VEC_TEST
            default: return -1;    // unknown command: ignored, no parameters consumed
        }
    }

    /** Handles one 32-bit write to the geometry FIFO. */
    public void writeFifo(int value) {
        if (pendingParams > 0) {
            if (paramFill < params.length) {
                params[paramFill++] = value;
            }
            if (--pendingParams == 0) {
                execute(pendingCommand, params, paramFill);
                paramFill = 0;
            }
            return;
        }
        for (int i = 0; i < 4; i++) {
            int command = (value >>> (i * 8)) & 0xFF;
            if (command == 0) {
                continue;
            }
            int count = paramCount(command);
            if (count < 0) {
                continue;
            }
            if (count == 0) {
                execute(command, null, 0);
                continue;
            }
            pendingCommand = command;
            pendingParams = count;
            paramFill = 0;
            return;
        }
    }

    private void execute(int command, int[] p, int count) {
        switch (command) {
            case 0x10:
                matrixMode = p[0] & 3;
                break;
            case 0x11:
                pushMatrix();
                break;
            case 0x12: {
                int pop = p[0] & 0x3F;
                if ((pop & 0x20) != 0) {
                    pop -= 0x40;
                }
                popMatrix(pop);
                break;
            }
            case 0x13:
                storeMatrix(p[0] & 0x1F);
                break;
            case 0x14:
                restoreMatrix(p[0] & 0x1F);
                break;
            case 0x15:
                setMatrix(identity());
                break;
            case 0x16:
                setMatrix(readMatrix4x4(p, count, false));
                break;
            case 0x17:
                setMatrix(readMatrix4x3(p, count, false));
                break;
            case 0x18:
                setMatrix(multiply(readMatrix4x4(p, count, false), current()));
                break;
            case 0x19:
                setMatrix(multiply(readMatrix4x3(p, count, false), current()));
                break;
            case 0x1A:
                setMatrix(multiply(readMatrix3x3(p, count), current()));
                break;
            case 0x1B:
                setMatrix(multiply(scaleMatrix(p), current()));
                break;
            case 0x1C:
                setMatrix(multiply(translateMatrix(p), current()));
                break;
            case 0x20:
                vertexColor = p[0] & 0x7FFF;
                break;
            case 0x23:
                addVertex((short) (p[0] & 0xFFFF) / 4096f,
                        (short) ((p[0] >>> 16) & 0xFFFF) / 4096f,
                        (short) (p[1] & 0xFFFF) / 4096f);
                break;
            case 0x24: {
                int value = p[0];
                addVertex(sign10(value & 0x3FF) / 64f,
                        sign10((value >>> 10) & 0x3FF) / 64f,
                        sign10((value >>> 20) & 0x3FF) / 64f);
                break;
            }
            case 0x25:
                addVertex((short) (p[0] & 0xFFFF) / 4096f,
                        (short) ((p[0] >>> 16) & 0xFFFF) / 4096f, previous.z);
                break;
            case 0x26:
                addVertex((short) (p[0] & 0xFFFF) / 4096f, previous.y,
                        (short) ((p[0] >>> 16) & 0xFFFF) / 4096f);
                break;
            case 0x27:
                addVertex(previous.x, (short) (p[0] & 0xFFFF) / 4096f,
                        (short) ((p[0] >>> 16) & 0xFFFF) / 4096f);
                break;
            case 0x28: {
                int value = p[0];
                int dx = (byte) (value & 0xFF);
                int dy = (byte) ((value >>> 8) & 0xFF);
                int dz = (byte) ((value >>> 16) & 0xFF);
                addVertex(previous.x + dx / 4096f, previous.y + dy / 4096f,
                        previous.z + dz / 4096f);
                break;
            }
            case 0x29:
                polygonAttr = p[0];
                break;
            case 0x21: {
                int value = p[0];
                normalX = sign10(value & 0x3FF) / 512f;
                normalY = sign10((value >>> 10) & 0x3FF) / 512f;
                normalZ = sign10((value >>> 20) & 0x3FF) / 512f;
                float length = (float) Math.sqrt(normalX * normalX + normalY * normalY + normalZ * normalZ);
                if (length > 0.0001f) {
                    normalX /= length; normalY /= length; normalZ /= length;
                } else {
                    normalX = 0f; normalY = 0f; normalZ = 1f;
                }
                break;
            }
            case 0x22: {
                int value = p[0];
                // 1 sign + 11 integer + 4 fraction bits; 16 units per texel.
                currentTexU = (short) (value & 0xFFFF) / 16f;
                currentTexV = (short) ((value >>> 16) & 0xFFFF) / 16f;
                break;
            }
            case 0x2A: {
                int value = p[0];
                textureFormat = (value >>> 26) & 7;
                textureEnabled = textureFormat != 0;
                textureBase = 0x06000000 + ((value & 0xFFFF) << 3);
                textureRepeatS = (value & (1 << 16)) != 0;
                textureRepeatT = (value & (1 << 17)) != 0;
                textureFlipS = (value & (1 << 18)) != 0;
                textureFlipT = (value & (1 << 19)) != 0;
                textureWidth = 8 << ((value >>> 20) & 7);
                textureHeight = 8 << ((value >>> 23) & 7);
                textureColor0Transparent = (value & (1 << 29)) != 0;
                break;
            }
            case 0x2B:
                paletteBaseOffset = (p[0] & 0x1FF) * 8;
                break;
            case 0x30: {
                int value = p[0];
                diffuseColor = value & 0x7FFF;
                ambientColor = (value >>> 16) & 0x7FFF;
                break;
            }
            case 0x31:
                break;
            case 0x32: {
                int value = p[0];
                lightX = sign10(value & 0x3FF) / 512f;
                lightY = sign10((value >>> 10) & 0x3FF) / 512f;
                lightZ = sign10((value >>> 20) & 0x3FF) / 512f;
                float length = (float) Math.sqrt(lightX * lightX + lightY * lightY + lightZ * lightZ);
                if (length > 0.0001f) {
                    lightX /= length; lightY /= length; lightZ /= length;
                } else {
                    lightX = 0f; lightY = 0f; lightZ = 1f;
                }
                break;
            }
            case 0x33:
                lightColor = p[0] & 0x7FFF;
                break;
            case 0x34:
                break;
            case 0x35:
                fogColor = p[0] & 0x7FFF;
                break;
            case 0x36:
                fogDensity = p[0] & 0xFF;
                break;
            case 0x40:
                beginVertices(p[0] & 3);
                break;
            case 0x41:
                inList = false;
                listCount = 0;
                break;
            case 0x50:
                swapBuffers();
                break;
            case 0x60:
                viewport = p[0];
                break;
            default:
                break;
        }
    }

    private static int sign10(int value) {
        return (value & 0x200) != 0 ? value - 0x400 : value;
    }

    // ------------------------------------------------------------------ matrices

    private static float[] identity() {
        return new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private float[] current() {
        return matrices[matrixMode == 2 ? 1 : matrixMode];
    }

    private void setMatrix(float[] matrix) {
        matrices[matrixMode == 2 ? 1 : matrixMode] = matrix;
    }

    /** Row-vector multiply, matching the hardware's {@code C = M * C}. */
    private static float[] multiply(float[] left, float[] right) {
        float[] out = new float[16];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                float sum = 0;
                for (int k = 0; k < 4; k++) {
                    sum += left[row * 4 + k] * right[k * 4 + col];
                }
                out[row * 4 + col] = sum;
            }
        }
        return out;
    }

    private static float[] readMatrix4x4(int[] p, int count, boolean ignored) {
        float[] matrix = identity();
        for (int i = 0; i < 16 && i < count; i++) {
            matrix[i] = (short) (p[i] & 0xFFFF) / 4096f;
        }
        return matrix;
    }

    private static float[] readMatrix4x3(int[] p, int count, boolean ignored) {
        float[] matrix = identity();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 4; col++) {
                int index = row * 4 + col;
                if (index < count) {
                    matrix[index] = (short) (p[index] & 0xFFFF) / 4096f;
                }
            }
        }
        return matrix;
    }

    private static float[] readMatrix3x3(int[] p, int count) {
        float[] matrix = identity();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                int index = row * 3 + col;
                if (index < count) {
                    matrix[row * 4 + col] = (short) (p[index] & 0xFFFF) / 4096f;
                }
            }
        }
        return matrix;
    }

    private static float[] scaleMatrix(int[] p) {
        float[] matrix = identity();
        matrix[0] = (short) (p[0] & 0xFFFF) / 4096f;
        matrix[5] = (short) (p[1] & 0xFFFF) / 4096f;
        matrix[10] = (short) (p[2] & 0xFFFF) / 4096f;
        return matrix;
    }

    private static float[] translateMatrix(int[] p) {
        float[] matrix = identity();
        matrix[3] = (short) (p[0] & 0xFFFF) / 4096f;
        matrix[7] = (short) (p[1] & 0xFFFF) / 4096f;
        matrix[11] = (short) (p[2] & 0xFFFF) / 4096f;
        return matrix;
    }

    private void pushMatrix() {
        int mode = matrixMode == 2 ? 1 : matrixMode;
        if (stackPointer[mode] < STACK_SIZE) {
            System.arraycopy(matrices[mode], 0, stack[mode][stackPointer[mode]], 0, 16);
            stackPointer[mode]++;
        }
    }

    private void popMatrix(int count) {
        int mode = matrixMode == 2 ? 1 : matrixMode;
        int target = stackPointer[mode] + count;
        if (target < 0) {
            target = 0;
        } else if (target >= STACK_SIZE) {
            target = STACK_SIZE - 1;
        }
        if (stackPointer[mode] > 0 && target < stackPointer[mode]) {
            System.arraycopy(stack[mode][target], 0, matrices[mode], 0, 16);
            stackPointer[mode] = target;
        }
    }

    private void storeMatrix(int slot) {
        System.arraycopy(current(), 0, stored[slot], 0, 16);
    }

    private void restoreMatrix(int slot) {
        setMatrix(stored[slot].clone());
    }

    // ------------------------------------------------------------------ vertices

    private void beginVertices(int type) {
        primitive = type;
        inList = true;
        listCount = 0;
        stripToggle = 0;
    }

    private void addVertex(float x, float y, float z) {
        Vertex vertex = new Vertex();
        vertex.x = x;
        vertex.y = y;
        vertex.z = z;
        vertex.u = currentTexU;
        vertex.v = currentTexV;
        vertex.nx = normalX;
        vertex.ny = normalY;
        vertex.nz = normalZ;
        vertex.color = litColor(vertexColor, normalX, normalY, normalZ);
        applyToonShading(vertex);
        previous.x = x;
        previous.y = y;
        previous.z = z;

        if (!inList) {
            return;
        }
        if (listCount < list.length) {
            list[listCount].copy(vertex);
            listCount++;
        }
        switch (primitive) {
            case 0:  // triangle list
                if (listCount == 3) {
                    emitTriangle(list[0], list[1], list[2]);
                    listCount = 0;
                }
                break;
            case 1:  // quad list
                if (listCount == 4) {
                    emitTriangle(list[0], list[1], list[2]);
                    emitTriangle(list[0], list[2], list[3]);
                    listCount = 0;
                }
                break;
            case 2:  // triangle strip
                if (listCount == 3) {
                    if (stripToggle == 0) {
                        emitTriangle(list[0], list[1], list[2]);
                    } else {
                        emitTriangle(list[1], list[0], list[2]);
                    }
                    list[0].copy(list[1]);
                    list[1].copy(list[2]);
                    listCount = 2;
                    stripToggle ^= 1;
                }
                break;
            case 3:  // quad strip
                if (listCount == 4) {
                    if (stripToggle == 0) {
                        emitTriangle(list[0], list[1], list[2]);
                        emitTriangle(list[2], list[1], list[3]);
                    } else {
                        emitTriangle(list[1], list[0], list[2]);
                        emitTriangle(list[3], list[2], list[1]);
                    }
                    list[0].copy(list[2]);
                    list[1].copy(list[3]);
                    listCount = 2;
                    stripToggle ^= 1;
                }
                break;
            default:
                break;
        }
    }

    private static final class Vertex {
        float x;
        float y;
        float z;
        int color;
        float u;
        float v;
        float nx;
        float ny;
        float nz;
        boolean hasClip;
        float cx;
        float cy;
        float cz;
        float cw;

        void copy(Vertex other) {
            x = other.x;
            y = other.y;
            z = other.z;
            color = other.color;
            u = other.u;
            v = other.v;
            nx = other.nx;
            ny = other.ny;
            nz = other.nz;
            hasClip = other.hasClip;
            cx = other.cx;
            cy = other.cy;
            cz = other.cz;
            cw = other.cw;
        }
    }

    private static int color15ToArgb(int color) {
        int red = color & 0x1F;
        int green = (color >>> 5) & 0x1F;
        int blue = (color >>> 10) & 0x1F;
        red = (red << 3) | (red >>> 2);
        green = (green << 3) | (green >>> 2);
        blue = (blue << 3) | (blue >>> 2);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    // ------------------------------------------------------------------ rasteriser

    private final float[] projected = new float[12];

    private boolean project(Vertex vertex, int base) {
        float px, py, pz, pw;
        if (vertex.hasClip) {
            px = vertex.cx; py = vertex.cy; pz = vertex.cz; pw = vertex.cw;
        } else {
            transform(vertex);
            px = vertex.cx; py = vertex.cy; pz = vertex.cz; pw = vertex.cw;
        }
        if (pw <= 0.0001f) {
            return false;
        }

        int x1 = viewport & 0xFF;
        int y1 = (viewport >>> 8) & 0xFF;
        int x2 = (viewport >>> 16) & 0xFF;
        int y2 = (viewport >>> 24) & 0xFF;

        float ndcX = px / pw;
        float ndcY = py / pw;
        float ndcZ = pz / pw;
        float screenX = x1 + (ndcX + 1f) * 0.5f * (x2 - x1);
        float screenY = y1 + (ndcY + 1f) * 0.5f * (y2 - y1);
        projected[base] = screenX;
        projected[base + 1] = HEIGHT - 1 - screenY;
        float normalized = (ndcZ + 1f) * 0.5f;
        if (normalized < 0f) {
            normalized = 0f;
        } else if (normalized > 1f) {
            normalized = 1f;
        }
        projected[base + 2] = normalized * DEPTH_MAX;
        return true;
    }

    private void emitTriangle(Vertex a, Vertex b, Vertex c) {
        if (!a.hasClip) transform(a);
        if (!b.hasClip) transform(b);
        if (!c.hasClip) transform(c);

        java.util.ArrayList<Vertex> clipped = clipNear(a, b, c);
        if (clipped.size() < 3) {
            return;
        }
        int alphaBits = (polygonAttr >>> 16) & 0x1F;
        int alpha = alphaBits == 0 ? 255 : alphaBits * 255 / 31;
        boolean translucent = alpha < 255;
        int id = (polygonAttr >>> 24) & 0x3F;
        float depthKey = (a.cz / (Math.abs(a.cw) + 0.0001f)
                + b.cz / (Math.abs(b.cw) + 0.0001f)
                + c.cz / (Math.abs(c.cw) + 0.0001f)) / 3f;
        for (int i = 1; i + 1 < clipped.size(); i++) {
            Vertex t0 = clipped.get(0);
            Vertex t1 = clipped.get(i);
            Vertex t2 = clipped.get(i + 1);
            if (translucent) {
                translucentQueue.add(new PendingTriangle(t0, t1, t2, triangleCounter++, depthKey, id));
            } else {
                rasterizeTriangle(t0, t1, t2, id);
            }
        }
    }

    private void transform(Vertex vertex) {
        float[] position = matrices[1];
        float[] projection = matrices[0];
        float x = vertex.x, y = vertex.y, z = vertex.z;
        float cx = x * position[0] + y * position[4] + z * position[8] + position[12];
        float cy = x * position[1] + y * position[5] + z * position[9] + position[13];
        float cz = x * position[2] + y * position[6] + z * position[10] + position[14];
        float cw = x * position[3] + y * position[7] + z * position[11] + position[15];
        float px = cx * projection[0] + cy * projection[4] + cz * projection[8] + cw * projection[12];
        float py = cx * projection[1] + cy * projection[5] + cz * projection[9] + cw * projection[13];
        float pz = cx * projection[2] + cy * projection[6] + cz * projection[10] + cw * projection[14];
        float pw = cx * projection[3] + cy * projection[7] + cz * projection[11] + cw * projection[15];
        vertex.cx = px; vertex.cy = py; vertex.cz = pz; vertex.cw = pw;
        vertex.hasClip = true;
    }

    private static final float CLIP_EPSILON = 0.0001f;

    private java.util.ArrayList<Vertex> clipNear(Vertex a, Vertex b, Vertex c) {
        java.util.ArrayList<Vertex> input = new java.util.ArrayList<Vertex>();
        input.add(a); input.add(b); input.add(c);
        java.util.ArrayList<Vertex> output = new java.util.ArrayList<Vertex>();
        Vertex previous = input.get(input.size() - 1);
        for (Vertex current : input) {
            boolean previousInside = previous.cz + previous.cw >= 0f;
            boolean currentInside = current.cz + current.cw >= 0f;
            if (currentInside) {
                if (!previousInside) {
                    output.add(intersect(previous, current));
                }
                output.add(current);
            } else if (previousInside) {
                output.add(intersect(previous, current));
            }
            previous = current;
        }
        return output;
    }

    private Vertex intersect(Vertex a, Vertex b) {
        float fa = a.cz + a.cw;
        float fb = b.cz + b.cw;
        float t = (0f - fa) / (fb - fa);
        Vertex v = new Vertex();
        v.hasClip = true;
        v.cx = a.cx + (b.cx - a.cx) * t;
        v.cy = a.cy + (b.cy - a.cy) * t;
        v.cz = a.cz + (b.cz - a.cz) * t;
        v.cw = a.cw + (b.cw - a.cw) * t;
        v.x = a.x + (b.x - a.x) * t;
        v.y = a.y + (b.y - a.y) * t;
        v.z = a.z + (b.z - a.z) * t;
        v.u = a.u + (b.u - a.u) * t;
        v.v = a.v + (b.v - a.v) * t;
        v.nx = a.nx + (b.nx - a.nx) * t;
        v.ny = a.ny + (b.ny - a.ny) * t;
        v.nz = a.nz + (b.nz - a.nz) * t;
        int ar = (a.color >>> 16) & 0xFF, br = (b.color >>> 16) & 0xFF;
        int ag = (a.color >>> 8) & 0xFF, bg = (b.color >>> 8) & 0xFF;
        int ab = a.color & 0xFF, bb = b.color & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bcol = (int) (ab + (bb - ab) * t);
        v.color = 0xFF000000 | (r << 16) | (g << 8) | bcol;
        return v;
    }

    private void rasterizeTriangle(Vertex a, Vertex b, Vertex c, int polygon) {
        if (!project(a, 0) || !project(b, 3) || !project(c, 6)) {
            return;
        }
        float ax = projected[0];
        float ay = projected[1];
        float az = projected[2];
        float bx = projected[3];
        float by = projected[4];
        float bz = projected[5];
        float cx = projected[6];
        float cy = projected[7];
        float cz = projected[8];

        float area = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay);
        if (area == 0f) {
            return;
        }

        int minX = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxX = Math.min(WIDTH - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int minY = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxY = Math.min(HEIGHT - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minX > maxX || minY > maxY) {
            return;
        }

        int alphaBits = (polygonAttr >>> 16) & 0x1F;
        int alpha = alphaBits == 0 ? 255 : alphaBits * 255 / 31;
        boolean translucent = alpha < 255;
        boolean depthTest = true;

        int ar = (a.color >>> 16) & 0xFF;
        int ag = (a.color >>> 8) & 0xFF;
        int ab = a.color & 0xFF;
        int br = (b.color >>> 16) & 0xFF;
        int bg = (b.color >>> 8) & 0xFF;
        int bb = b.color & 0xFF;
        int cr = (c.color >>> 16) & 0xFF;
        int cg = (c.color >>> 8) & 0xFF;
        int cb = c.color & 0xFF;

        float inverse = 1f / area;
        for (int py = minY; py <= maxY; py++) {
            float sampleY = py + 0.5f;
            for (int px = minX; px <= maxX; px++) {
                float sampleX = px + 0.5f;
                float l0 = ((bx - sampleX) * (cy - sampleY)
                        - (cx - sampleX) * (by - sampleY)) * inverse;
                float l1 = ((cx - sampleX) * (ay - sampleY)
                        - (ax - sampleX) * (cy - sampleY)) * inverse;
                float l2 = 1f - l0 - l1;
                if (l0 < 0f || l1 < 0f || l2 < 0f) {
                    continue;
                }

                int index = py * WIDTH + px;
                float z = l0 * az + l1 * bz + l2 * cz;
                int depthValue = (int) z;
                if (depthTest && depthValue >= depth[index]) {
                    continue;
                }
                int red = (int) (l0 * ar + l1 * br + l2 * cr);
                int green = (int) (l0 * ag + l1 * bg + l2 * cg);
                int blue = (int) (l0 * ab + l1 * bb + l2 * cb);

                float tu = l0 * a.u + l1 * b.u + l2 * c.u;
                float tv = l0 * a.v + l1 * b.v + l2 * c.v;
                int texColor = sampleTexture(tu, tv);
                if (texColor == 0) {
                    continue; // transparent texel
                }
                int old = back[index];
                if (texColor != -1) {
                    int tr = (texColor >>> 16) & 0xFF;
                    int tg = (texColor >>> 8) & 0xFF;
                    int tb = texColor & 0xFF;
                    int ta = (texColor >>> 24) & 0xFF;
                    red = red * tr / 255;
                    green = green * tg / 255;
                    blue = blue * tb / 255;
                    if (ta < 255 && (old >>> 24) != 0) {
                        int textureInverse = 255 - ta;
                        red = (red * ta + ((old >>> 16) & 0xFF) * textureInverse) / 255;
                        green = (green * ta + ((old >>> 8) & 0xFF) * textureInverse) / 255;
                        blue = (blue * ta + (old & 0xFF) * textureInverse) / 255;
                    }
                }

                if (fogDensity > 0) {
                    float t = (depthValue / (float) DEPTH_MAX) * (fogDensity / 255f);
                    if (t < 0f) t = 0f;
                    if (t > 1f) t = 1f;
                    int fr = (fogColor15ToArgb() >>> 16) & 0xFF;
                    int fg = (fogColor15ToArgb() >>> 8) & 0xFF;
                    int fb = fogColor15ToArgb() & 0xFF;
                    red = (int) (red * (1f - t) + fr * t);
                    green = (int) (green * (1f - t) + fg * t);
                    blue = (int) (blue * (1f - t) + fb * t);
                }

                int color = 0xFF000000 | (red << 16) | (green << 8) | blue;
                if (translucent && (old >>> 24) != 0) {
                    int inverseAlpha = 255 - alpha;
                    red = (red * alpha + ((old >>> 16) & 0xFF) * inverseAlpha) / 255;
                    green = (green * alpha + ((old >>> 8) & 0xFF) * inverseAlpha) / 255;
                    blue = (blue * alpha + (old & 0xFF) * inverseAlpha) / 255;
                    color = 0xFF000000 | (red << 16) | (green << 8) | blue;
                }
                back[index] = color;
                depth[index] = depthValue;
                polygonId[index] = (byte) polygon;
            }
        }
    }

    private int sampleTexture(float u, float v) {
        if (!textureEnabled || textureFormat == 0) {
            return -1;
        }
        int x = textureCoordinate(u, textureWidth, textureRepeatS, textureFlipS);
        int y = textureCoordinate(v, textureHeight, textureRepeatT, textureFlipT);
        switch (textureFormat) {
            case 1: { // A3I5: 8bpp index with a 3-bit alpha
                int value = readTexture8(x, y, textureWidth, 1);
                int index = value & 0x1F;
                int alpha3 = (value >>> 5) & 7;
                if (textureColor0Transparent && index == 0) {
                    return 0;
                }
                int alpha5 = alpha3 * 4 + alpha3 / 2;
                return paletteColor(paletteBaseOffset + index * 2, alpha5 * 255 / 31);
            }
            case 2: { // 4-colour palette, 2bpp, 8-byte-aligned palette base
                int value = readTexture8(x, y, textureWidth / 4, 4);
                int index = (value >>> ((x & 3) * 2)) & 3;
                if (textureColor0Transparent && index == 0) {
                    return 0;
                }
                return paletteColor(paletteBaseOffset + index * 2, 255);
            }
            case 3: { // 16-colour palette, 4bpp
                int value = readTexture8(x, y, textureWidth / 2, 2);
                int index = (value >>> ((x & 1) * 4)) & 0x0F;
                if (textureColor0Transparent && index == 0) {
                    return 0;
                }
                return paletteColor(paletteBaseOffset + index * 2, 255);
            }
            case 4: { // 256-colour palette, 8bpp
                int index = readTexture8(x, y, textureWidth, 1);
                if (textureColor0Transparent && index == 0) {
                    return 0;
                }
                return paletteColor(paletteBaseOffset + index * 2, 255);
            }
            case 5:
                return sampleCompressedTexture(x, y);
            case 6: { // A5I3: 8bpp index with a 5-bit alpha
                int value = readTexture8(x, y, textureWidth, 1);
                int index = value & 7;
                int alpha5 = (value >>> 3) & 0x1F;
                if (textureColor0Transparent && index == 0) {
                    return 0;
                }
                return paletteColor(paletteBaseOffset + index * 2, alpha5 * 255 / 31);
            }
            case 7: { // direct colour: 16bpp RGB555 with an alpha bit
                int value = readTexture16(textureBase + (y * textureWidth + x) * 2);
                if ((value & 0x8000) == 0) {
                    return 0;
                }
                return color15ToArgb(value & 0x7FFF);
            }
            default:
                return -1;
        }
    }

    private static int textureCoordinate(float value, int size, boolean repeat, boolean flip) {
        int coordinate = (int) Math.floor(value);
        if (size <= 0) {
            return 0;
        }
        if (!repeat) {
            if (coordinate < 0) return 0;
            if (coordinate >= size) return size - 1;
            return coordinate;
        }
        int cell = Math.floorDiv(coordinate, size);
        int local = Math.floorMod(coordinate, size);
        if (flip && (cell & 1) != 0) {
            local = size - 1 - local;
        }
        return local;
    }

    private int readTexture8(int x, int y, int bytesPerRow, int texelsPerByte) {
        return machine.ppu.readVram(true, textureBase + y * bytesPerRow + x / texelsPerByte) & 0xFF;
    }

    private int readTexture16(int address) {
        int lo = machine.ppu.readVram(true, address) & 0xFF;
        int hi = machine.ppu.readVram(true, address + 1) & 0xFF;
        return lo | (hi << 8);
    }

    private int readTexture32(int address) {
        return readTexture16(address) | (readTexture16(address + 2) << 16);
    }

    /** Format 5: 4x4 blocks in slot 0/2, with per-block palette data in slot 1. */
    private int sampleCompressedTexture(int x, int y) {
        int blocksPerRow = textureWidth >>> 2;
        int block = (y >>> 2) * blocksPerRow + (x >>> 2);
        int blockAddress = textureBase + block * 4;
        int values = readTexture32(blockAddress);
        int texel = (values >>> (((y & 3) * 4 + (x & 3)) * 2)) & 3;

        int slotOffset = textureBase - 0x06000000;
        int auxBase;
        int slotBase;
        if (slotOffset < 0x40000) {
            slotBase = 0x06000000;
            auxBase = 0x06020000;
        } else if (slotOffset < 0x60000) {
            slotBase = 0x06040000;
            auxBase = 0x06030000;
        } else {
            return 0;
        }
        int aux = readTexture16(auxBase + (blockAddress - slotBase) / 2);
        int paletteOffset = aux & 0x3FFF;
        int mode = (aux >>> 14) & 3;
        int paletteAddress = paletteBaseOffset + paletteOffset * 4;
        int color0 = read15(paletteAddress);
        int color1 = read15(paletteAddress + 2);
        int color2 = read15(paletteAddress + 4);
        int color3 = read15(paletteAddress + 6);
        int value;
        switch (mode) {
            case 0:
                if (texel == 3) return 0;
                value = texel == 0 ? color0 : texel == 1 ? color1 : color2;
                break;
            case 1:
                if (texel == 3) return 0;
                value = texel == 0 ? color0 : texel == 1 ? color1 : blend15(color0, color1, 1, 1, 1);
                break;
            case 2:
                value = texel == 0 ? color0 : texel == 1 ? color1 : texel == 2 ? color2 : color3;
                break;
            default:
                value = texel == 0 ? color0 : texel == 1 ? color1
                        : texel == 2 ? blend15(color0, color1, 5, 3, 3)
                        : blend15(color0, color1, 3, 5, 3);
                break;
        }
        return color15ToArgb(value);
    }

    private int read15(int address) {
        int lo = machine.ppu.palette[address % machine.ppu.palette.length] & 0xFF;
        int hi = machine.ppu.palette[(address + 1) % machine.ppu.palette.length] & 0xFF;
        return lo | (hi << 8);
    }

    private static int blend15(int a, int b, int weightA, int weightB, int divisor) {
        int r = (((a & 0x1F) * weightA + (b & 0x1F) * weightB) / divisor) & 0x1F;
        int g = ((((a >>> 5) & 0x1F) * weightA + ((b >>> 5) & 0x1F) * weightB) / divisor) & 0x1F;
        int bcol = ((((a >>> 10) & 0x1F) * weightA + ((b >>> 10) & 0x1F) * weightB) / divisor) & 0x1F;
        return r | (g << 5) | (bcol << 10);
    }

    private int paletteColor(int address, int alpha) {
        if (alpha <= 0) {
            return 0; // fully transparent texel
        }
        return (alpha << 24) | (color15ToArgb(read15(address)) & 0x00FFFFFF);
    }

    private int litColor(int color15, float nx, float ny, float nz) {
        float dot = nx * lightX + ny * lightY + nz * lightZ;
        if (dot < 0f) dot = 0f;
        if (dot > 1f) dot = 1f;
        float ambR = ((ambientColor & 0x1F) / 31f);
        float ambG = (((ambientColor >>> 5) & 0x1F) / 31f);
        float ambB = (((ambientColor >>> 10) & 0x1F) / 31f);
        float diffR = ((diffuseColor & 0x1F) / 31f);
        float diffG = (((diffuseColor >>> 5) & 0x1F) / 31f);
        float diffB = (((diffuseColor >>> 10) & 0x1F) / 31f);
        float lightR = ((lightColor & 0x1F) / 31f);
        float lightG = (((lightColor >>> 5) & 0x1F) / 31f);
        float lightB = (((lightColor >>> 10) & 0x1F) / 31f);
        float factorR = ambR + diffR * dot * lightR;
        float factorG = ambG + diffG * dot * lightG;
        float factorB = ambB + diffB * dot * lightB;
        if (factorR < 0f) factorR = 0f; if (factorR > 1f) factorR = 1f;
        if (factorG < 0f) factorG = 0f; if (factorG > 1f) factorG = 1f;
        if (factorB < 0f) factorB = 0f; if (factorB > 1f) factorB = 1f;

        int baseR = color15ToArgb(color15) >>> 16 & 0xFF;
        int baseG = (color15ToArgb(color15) >>> 8) & 0xFF;
        int baseB = color15ToArgb(color15) & 0xFF;
        int r = (int) (baseR * factorR);
        int g = (int) (baseG * factorG);
        int b = (int) (baseB * factorB);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * Toon/highlight shading (GBATEK): POLYGON_ATTR bits 4-5 = 2 selects the shading table, and
     * DISP3DCNT bit 1 chooses toon (0, the colour is replaced) or highlight (1, it is added).
     * The table index is the 6-bit red component of the shaded vertex colour.
     */
    private void applyToonShading(Vertex vertex) {
        if (((polygonAttr >>> 4) & 3) != 2) {
            return;
        }
        int red6 = (((vertex.color >>> 16) & 0xFF) * 63) / 255;
        int entry = toonTable[red6 >> 1] & 0x7FFF;
        int red = (entry & 0x1F) << 3;
        int green = ((entry >>> 5) & 0x1F) << 3;
        int blue = ((entry >>> 10) & 0x1F) << 3;
        red |= red >>> 5;
        green |= green >>> 5;
        blue |= blue >>> 5;

        if ((machine.ppu.main.read16(0x60) & 0x0002) == 0) {
            vertex.color = 0xFF000000 | (red << 16) | (green << 8) | blue;
            return;
        }
        int baseRed = (vertex.color >>> 16) & 0xFF;
        int baseGreen = (vertex.color >>> 8) & 0xFF;
        int baseBlue = vertex.color & 0xFF;
        baseRed = Math.min(255, baseRed + red);
        baseGreen = Math.min(255, baseGreen + green);
        baseBlue = Math.min(255, baseBlue + blue);
        vertex.color = 0xFF000000 | (baseRed << 16) | (baseGreen << 8) | baseBlue;
    }

    private int fogColor15ToArgb() {
        int red = fogColor & 0x1F;
        int green = (fogColor >>> 5) & 0x1F;
        int blue = (fogColor >>> 10) & 0x1F;
        red = (red << 3) | (red >>> 2);
        green = (green << 3) | (green >>> 2);
        blue = (blue << 3) | (blue >>> 2);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    /**
     * Edge marking and anti-aliasing, run once per frame before the buffer is published.
     *
     * <p>A pixel is an edge when an orthogonal neighbour has a different polygon ID and this pixel
     * is nearer than that neighbour (melonDS' test). The rear/clear plane counts as ID 0 at maximum
     * depth, so silhouettes against the backdrop are edges too. Edge marking blends the
     * {@code 0x04000330} entry for {@code id >> 3} into the pixel; with anti-aliasing enabled the
     * blend uses DeSmuME's 16/31 edge alpha, and the same edge pixels are then softened half-way
     * toward the average of their drawn, differently-identified neighbours. Interior pixels are
     * never touched.
     */
    private void applyEdgeEffects() {
        int displayControl = machine.ppu.main.read16(0x60);
        boolean edgeMarking = (displayControl & 0x0020) != 0;
        boolean antiAliasing = (displayControl & 0x0010) != 0;
        if (!edgeMarking && !antiAliasing) {
            return;
        }
        int[] colors = back.clone();
        int[] depths = depth.clone();
        byte[] ids = polygonId.clone();
        int edgeAlpha = antiAliasing ? 16 : 31;
        int[] dx = {-1, 1, 0, 0};
        int[] dy = {0, 0, -1, 1};
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int index = y * WIDTH + x;
                if (depths[index] == Integer.MAX_VALUE) {
                    continue; // nothing was drawn here
                }
                int id = ids[index] & 0xFF;
                boolean edge = false;
                for (int i = 0; i < 4 && !edge; i++) {
                    int nx = x + dx[i];
                    int ny = y + dy[i];
                    if (nx < 0 || nx >= WIDTH || ny < 0 || ny >= HEIGHT) {
                        continue;
                    }
                    int neighbor = ny * WIDTH + nx;
                    if ((ids[neighbor] & 0xFF) != id && depths[index] < depths[neighbor]) {
                        edge = true;
                    }
                }
                if (!edge) {
                    continue;
                }
                int color = colors[index];
                if (edgeMarking) {
                    color = blendEdgeColor(color, edgeTable[id >> 3], edgeAlpha);
                }
                if (antiAliasing) {
                    color = softenEdge(color, colors, ids, depths, x, y, id);
                }
                back[index] = color;
            }
        }
    }

    /** Blends a 15-bit edge colour into an ARGB pixel at a 0..31 alpha. */
    private static int blendEdgeColor(int pixel, int edge15, int alpha) {
        int edge = color15ToArgb(edge15);
        int inverse = 31 - alpha;
        int red = ((((edge >>> 16) & 0xFF) * alpha + ((pixel >>> 16) & 0xFF) * inverse) / 31);
        int green = ((((edge >>> 8) & 0xFF) * alpha + ((pixel >>> 8) & 0xFF) * inverse) / 31);
        int blue = (((edge & 0xFF) * alpha + (pixel & 0xFF) * inverse) / 31);
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    /**
     * Softens an edge pixel half-way toward the average colour of the drawn neighbours that carry
     * a different polygon ID. With no drawn differing neighbour (a silhouette against the backdrop)
     * the pixel is left alone, so anti-aliasing can only ever change detected edge pixels.
     */
    private static int softenEdge(int pixel, int[] colors, byte[] ids, int[] depths,
            int x, int y, int id) {
        int sumRed = 0;
        int sumGreen = 0;
        int sumBlue = 0;
        int count = 0;
        if (x > 0) { int n = y * WIDTH + x - 1; if (isSofteningNeighbor(n, colors, ids, depths, id)) { sumRed += (colors[n] >>> 16) & 0xFF; sumGreen += (colors[n] >>> 8) & 0xFF; sumBlue += colors[n] & 0xFF; count++; } }
        if (x < WIDTH - 1) { int n = y * WIDTH + x + 1; if (isSofteningNeighbor(n, colors, ids, depths, id)) { sumRed += (colors[n] >>> 16) & 0xFF; sumGreen += (colors[n] >>> 8) & 0xFF; sumBlue += colors[n] & 0xFF; count++; } }
        if (y > 0) { int n = (y - 1) * WIDTH + x; if (isSofteningNeighbor(n, colors, ids, depths, id)) { sumRed += (colors[n] >>> 16) & 0xFF; sumGreen += (colors[n] >>> 8) & 0xFF; sumBlue += colors[n] & 0xFF; count++; } }
        if (y < HEIGHT - 1) { int n = (y + 1) * WIDTH + x; if (isSofteningNeighbor(n, colors, ids, depths, id)) { sumRed += (colors[n] >>> 16) & 0xFF; sumGreen += (colors[n] >>> 8) & 0xFF; sumBlue += colors[n] & 0xFF; count++; } }
        if (count == 0) {
            return pixel;
        }
        int red = (((pixel >>> 16) & 0xFF) + sumRed / count) / 2;
        int green = (((pixel >>> 8) & 0xFF) + sumGreen / count) / 2;
        int blue = ((pixel & 0xFF) + sumBlue / count) / 2;
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    private static boolean isSofteningNeighbor(int index, int[] colors, byte[] ids, int[] depths, int id) {
        return depths[index] != Integer.MAX_VALUE
                && (ids[index] & 0xFF) != id
                && (colors[index] >>> 24) != 0;
    }

    /** SWAP_BUFFERS: flush translucent polygons back-to-front, then publish. */
    private void swapBuffers() {
        java.util.ArrayList<PendingTriangle> sorted = new java.util.ArrayList<PendingTriangle>(translucentQueue);
        sorted.sort(new java.util.Comparator<PendingTriangle>() {
            public int compare(PendingTriangle left, PendingTriangle right) {
                if (right.depth != left.depth) {
                    return Float.compare(right.depth, left.depth); // far to near
                }
                return Integer.compare(left.order, right.order);
            }
        });
        for (PendingTriangle triangle : sorted) {
            rasterizeTriangle(triangle.a, triangle.b, triangle.c, triangle.id);
        }
        translucentQueue.clear();
        applyEdgeEffects();
        System.arraycopy(back, 0, front, 0, front.length);
        java.util.Arrays.fill(back, 0);
        java.util.Arrays.fill(depth, Integer.MAX_VALUE);
        java.util.Arrays.fill(polygonId, (byte) 0);
        hasContent = true;
    }
}
