package emu.nds;

/**
 * The DS 3D geometry engine: the command FIFO at {@code 0x04000400}, the four matrix stacks, the
 * vertex pipeline and a software rasteriser that fills the 256x192 3D buffer the main 2D engine
 * shows as BG0.
 *
 * <p>Modelled: matrix mode/push/pop/store/restore/load/multiply/scale/translate, vertices (16 and
 * 10 bit, XY/XZ/YZ planes and differences), vertex colours, polygon attributes (alpha, front/back
 * surface flags), triangle/quad lists and strips, the viewport, gamma-free 15-bit colour output,
 * W-less Z depth testing and buffer swapping.
 *
 * <p>Not modelled: texture mapping, lighting, toon/highlight shading, fog, edge marking, the
 * clipping volume (a polygon with a vertex behind the camera is dropped instead of clipped), and
 * translucent sorting. Those limits are documented in the README.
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
        primitive = 0;
        inList = false;
        listCount = 0;
        stripToggle = 0;
    }

    /** True once at least one frame has been swapped into {@link #front}. */
    public boolean hasContent() {
        return hasContent;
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
        vertex.color = color15ToArgb(vertexColor);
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

        void copy(Vertex other) {
            x = other.x;
            y = other.y;
            z = other.z;
            color = other.color;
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
        float[] position = matrices[1];
        float[] projection = matrices[0];
        float x = vertex.x;
        float y = vertex.y;
        float z = vertex.z;
        float cx = x * position[0] + y * position[4] + z * position[8] + position[12];
        float cy = x * position[1] + y * position[5] + z * position[9] + position[13];
        float cz = x * position[2] + y * position[6] + z * position[10] + position[14];
        float cw = x * position[3] + y * position[7] + z * position[11] + position[15];

        float px = cx * projection[0] + cy * projection[4] + cz * projection[8] + cw * projection[12];
        float py = cx * projection[1] + cy * projection[5] + cz * projection[9] + cw * projection[13];
        float pz = cx * projection[2] + cy * projection[6] + cz * projection[10] + cw * projection[14];
        float pw = cx * projection[3] + cy * projection[7] + cz * projection[11] + cw * projection[15];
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
                int color = 0xFF000000 | (red << 16) | (green << 8) | blue;
                int old = back[index];
                if (translucent && (old >>> 24) != 0) {
                    int inverseAlpha = 255 - alpha;
                    red = (red * alpha + ((old >>> 16) & 0xFF) * inverseAlpha) / 255;
                    green = (green * alpha + ((old >>> 8) & 0xFF) * inverseAlpha) / 255;
                    blue = (blue * alpha + (old & 0xFF) * inverseAlpha) / 255;
                    color = 0xFF000000 | (red << 16) | (green << 8) | blue;
                }
                back[index] = color;
                depth[index] = depthValue;
            }
        }
    }

    /** SWAP_BUFFERS: the finished picture becomes visible and the back buffer starts empty. */
    private void swapBuffers() {
        System.arraycopy(back, 0, front, 0, front.length);
        java.util.Arrays.fill(back, 0);
        java.util.Arrays.fill(depth, Integer.MAX_VALUE);
        hasContent = true;
    }
}
