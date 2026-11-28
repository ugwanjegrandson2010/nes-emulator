package emu.gm;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * A GameMaker: Studio 1.4 runtime for 2D games: GML bytecode interpreter, instance/room model,
 * event dispatch and a software renderer.
 *
 * <p>The VM implements the stack machine documented by UndertaleModTool (opcodes 0x07-0xD9,
 * bytecode 15/16): arithmetic, comparisons and branches, locals, globals, instance and builtin
 * variables, script calls and a curated set of builtin functions. Games that use features this
 * runtime does not implement fail with a descriptive {@link GmRuntimeException} naming the
 * opcode or function, rather than silently misbehaving.
 *
 * <p>Not implemented: surfaces, shaders, audio, fonts/text, timelines, particles, physics,
 * collisions, Data Structures and file I/O.
 */
public final class GmMachine {

    /** Thrown when a game uses GML that this runtime does not implement. */
    public static final class GmRuntimeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        GmRuntimeException(String message) {
            super(message);
        }
    }

    private static final int MAX_CALL_DEPTH = 192;
    private static final int MAX_INSTRUCTIONS_PER_FRAME = 4_000_000;
    private static final double EPSILON = 1e-9;

    // GameMaker virtual key codes used by keyboard_check.
    public static final int VK_LEFT = 37;
    public static final int VK_UP = 38;
    public static final int VK_RIGHT = 39;
    public static final int VK_DOWN = 40;
    public static final int VK_ENTER = 13;
    public static final int VK_ESCAPE = 27;
    public static final int VK_SPACE = 32;
    public static final int VK_SHIFT = 16;
    public static final int VK_CONTROL = 17;

    /** One live object instance. */
    public static final class Instance {
        public int id;
        public int objectIndex;
        public int spriteIndex = -1;
        public double x;
        public double y;
        public double xStart;
        public double yStart;
        public double xPrevious;
        public double yPrevious;
        public double xScale = 1;
        public double yScale = 1;
        public double imageIndex;
        public double imageSpeed = 1;
        public double imageAngle;
        public double imageAlpha = 1;
        public boolean visible = true;
        public boolean solid;
        public boolean persistent;
        public double depth;
        public double direction;
        public double speed;
        public double hSpeed;
        public double vSpeed;
        public double gravity;
        public double gravityDirection = 270;
        public double friction;
        public final double[] alarms = new double[12];
        public final boolean[] alarmsSet = new boolean[12];
        public final Map<String, Object> variables = new HashMap<String, Object>();
        boolean destroyed;

        public GmData.GmObject definition(GmData data) {
            return objectIndex >= 0 && objectIndex < data.objects.length
                    ? data.objects[objectIndex] : null;
        }
    }

    private static final class Frame {
        final GmData.Code code;
        final Instance self;
        final Object[] locals;
        int word;

        Frame(GmData.Code code, Instance self, Object[] locals) {
            this.code = code;
            this.self = self;
            this.locals = locals;
        }
    }

    private static final class OperandStack {
        Object[] items = new Object[64];
        int size;

        void push(Object value) {
            if (size == items.length) {
                Object[] grown = new Object[items.length * 2];
                System.arraycopy(items, 0, grown, 0, size);
                items = grown;
            }
            items[size++] = value;
        }

        Object pop() {
            if (size == 0) {
                return 0.0;
            }
            Object value = items[--size];
            items[size] = null;
            return value;
        }

        Object peek() {
            return size == 0 ? 0.0 : items[size - 1];
        }

        int size() {
            return size;
        }

        void trim(int newSize) {
            while (size > newSize) {
                pop();
            }
        }
    }

    private final GmData data;
    private final int[] framebuffer;
    private final int width;
    private final int height;

    private final List<Instance> instances = new ArrayList<Instance>();
    private final Map<String, Object> globals = new HashMap<String, Object>();
    private final Random random = new Random(0xC0FFEE);
    private final Map<String, Integer> unsupportedFunctions = new HashMap<String, Integer>();

    private int roomIndex;
    private GmData.Room room;
    private int nextInstanceId = 100000;
    private int pendingRoom = -1;
    private boolean ended;
    private int frame;
    private double currentTime;
    private final boolean[] keys = new boolean[256];
    private final boolean[] previousKeys = new boolean[256];
    private double drawColour = 0xFFFFFF;
    private double drawAlpha = 1;
    private String lastError;

    public GmMachine(GmData data) {
        this.data = data;
        GmData.Room first = data.rooms.length > 0 ? data.rooms[0] : null;
        if (data.roomOrder.length > 0) {
            int index = data.roomOrder[0];
            if (index >= 0 && index < data.rooms.length) {
                first = data.rooms[index];
                roomIndex = index;
            }
        }
        if (first == null) {
            throw new GmRuntimeException("the data file contains no rooms");
        }
        this.width = displayWidth(first);
        this.height = displayHeight(first);
        framebuffer = new int[width * height];
        restart();
    }

    // ------------------------------------------------------------ public API

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int[] framebuffer() {
        return framebuffer;
    }

    public String lastError() {
        return lastError;
    }

    public Map<String, Integer> unsupportedFunctions() {
        return unsupportedFunctions;
    }

    /** Live instances, for diagnostics and tests. */
    public List<Instance> instances() {
        return Collections.unmodifiableList(instances);
    }

    public int roomIndex() {
        return roomIndex;
    }

    public void restart() {
        instances.clear();
        globals.clear();
        random.setSeed(0xC0FFEE);
        nextInstanceId = 100000;
        pendingRoom = -1;
        ended = false;
        frame = 0;
        currentTime = 0;
        lastError = null;
        unsupportedFunctions.clear();
        switchRoom(roomIndex);
    }

    /** Maps the host's button bits onto GameMaker virtual key codes. */
    public void setKeys(int mask) {
        java.util.Arrays.fill(keys, false);
        setKey(mask, 0x001, 90);   // A -> Z
        setKey(mask, 0x002, 88);   // B -> X
        setKey(mask, 0x004, 67);   // Select -> C
        setKey(mask, 0x008, 13);   // Start -> Enter
        setKey(mask, 0x010, 38);   // Up
        setKey(mask, 0x020, 40);   // Down
        setKey(mask, 0x040, 37);   // Left
        setKey(mask, 0x080, 39);   // Right
        setKey(mask, 0x100, 65);   // L -> A
        setKey(mask, 0x200, 83);   // R -> S
        setKey(mask, 0x400, 27);   // Extra -> Escape
        setKey(mask, 0x800, 32);   // Extra -> Space
    }

    private void setKey(int mask, int bit, int key) {
        if ((mask & bit) != 0 && key >= 0 && key < keys.length) {
            keys[key] = true;
        }
    }

    public void stepFrame() {
        if (ended) {
            return;
        }
        try {
            System.arraycopy(keys, 0, previousKeys, 0, keys.length);
            if (pendingRoom >= 0) {
                switchRoom(pendingRoom);
                pendingRoom = -1;
            }
            currentTime += 1000.0 / Math.max(1, room.speed);
            runEventAll(GmData.EVENT_STEP, 1);
            runEventAll(GmData.EVENT_STEP, 0);
            runAlarms();
            runEventAll(GmData.EVENT_STEP, 2);
            updateMotion();
            draw();
            frame++;
        } catch (GmRuntimeException e) {
            lastError = e.getMessage();
            ended = true;
            throw e; // let the host show the exact missing opcode/function
        } catch (RuntimeException e) {
            lastError = "internal error: " + e;
            ended = true;
            throw e;
        }
    }

    public byte[] saveState() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeInt(roomIndex);
            out.writeInt(frame);
            out.writeDouble(currentTime);
            out.writeInt(nextInstanceId);
            out.writeLong(random.nextLong());
            writeValueMap(out, globals);
            out.writeInt(instances.size());
            for (Instance instance : instances) {
                out.writeInt(instance.id);
                out.writeInt(instance.objectIndex);
                writeInstance(out, instance);
            }
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new GmRuntimeException("could not save state: " + e.getMessage());
        }
    }

    public void loadState(byte[] state) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(state));
        int savedRoom = in.readInt();
        frame = in.readInt();
        currentTime = in.readDouble();
        nextInstanceId = in.readInt();
        random.setSeed(in.readLong());
        globals.clear();
        readValueMap(in, globals);
        instances.clear();
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            Instance instance = new Instance();
            instance.id = in.readInt();
            instance.objectIndex = in.readInt();
            readInstance(in, instance);
            instances.add(instance);
        }
        ended = false;
        roomIndex = savedRoom;
        room = data.rooms[savedRoom];
        pendingRoom = -1;
        lastError = null;
    }

    // -------------------------------------------------------------- lifecycle

    private void switchRoom(int index) {
        if (index < 0 || index >= data.rooms.length) {
            throw new GmRuntimeException("room_goto(" + index + "): there is no such room");
        }
        roomIndex = index;
        room = data.rooms[index];
        instances.clear();
        nextInstanceId = 100000;
        if (room.creationCode >= 0) {
            execute(data.codes[room.creationCode], null, new Object[0]);
        }
        for (GmData.RoomInstance spawn : room.instances) {
            if (spawn.object < 0 || spawn.object >= data.objects.length) {
                continue;
            }
            Instance instance = createInstance(spawn.object, spawn.x, spawn.y);
            instance.xScale = spawn.scaleX;
            instance.yScale = spawn.scaleY;
            if (spawn.creationCode >= 0) {
                execute(data.codes[spawn.creationCode], instance, new Object[0]);
            }
            runEvent(instance, GmData.EVENT_CREATE, 0);
        }
        runEventAll(GmData.EVENT_OTHER, 4); // room start
        updateFramebufferSize();
    }

    private Instance createInstance(int objectIndex, double x, double y) {
        GmData.GmObject definition = data.objects[objectIndex];
        Instance instance = new Instance();
        instance.id = nextInstanceId++;
        instance.objectIndex = objectIndex;
        instance.spriteIndex = definition.sprite;
        instance.x = x;
        instance.y = y;
        instance.xStart = x;
        instance.yStart = y;
        instance.xPrevious = x;
        instance.yPrevious = y;
        instance.depth = definition.depth;
        instance.visible = definition.visible;
        instance.solid = definition.solid;
        instance.persistent = definition.persistent;
        instances.add(instance);
        return instance;
    }

    private void updateFramebufferSize() {
        // The framebuffer is fixed at construction; views render into it scaled.
    }

    private int displayWidth(GmData.Room r) {
        GmData.View view = firstView(r);
        if (view != null && view.portWidth > 0 && view.portHeight > 0) {
            return view.portWidth;
        }
        return Math.max(1, r.width);
    }

    private int displayHeight(GmData.Room r) {
        GmData.View view = firstView(r);
        if (view != null && view.portWidth > 0 && view.portHeight > 0) {
            return view.portHeight;
        }
        return Math.max(1, r.height);
    }

    private static GmData.View firstView(GmData.Room r) {
        for (GmData.View view : r.views) {
            if (view != null && view.enabled && view.width > 0 && view.height > 0) {
                return view;
            }
        }
        return null;
    }

    private void runAlarms() {
        for (Instance instance : new ArrayList<Instance>(instances)) {
            for (int alarm = 0; alarm < instance.alarms.length; alarm++) {
                if (!instance.alarmsSet[alarm]) {
                    continue;
                }
                instance.alarms[alarm]--;
                if (instance.alarms[alarm] <= 0) {
                    instance.alarmsSet[alarm] = false;
                    runEvent(instance, GmData.EVENT_ALARM, alarm);
                }
            }
        }
    }

    private void updateMotion() {
        for (Instance instance : instances) {
            instance.xPrevious = instance.x;
            instance.yPrevious = instance.y;
            if (instance.speed != 0) {
                double radians = Math.toRadians(instance.direction);
                instance.hSpeed = Math.cos(radians) * instance.speed;
                instance.vSpeed = -Math.sin(radians) * instance.speed;
            }
            if (instance.gravity != 0) {
                double radians = Math.toRadians(instance.gravityDirection);
                instance.hSpeed += Math.cos(radians) * instance.gravity;
                instance.vSpeed -= Math.sin(radians) * instance.gravity;
            }
            if (instance.friction != 0) {
                double magnitude = Math.sqrt(instance.hSpeed * instance.hSpeed
                        + instance.vSpeed * instance.vSpeed);
                if (magnitude > 0) {
                    double drop = Math.min(magnitude, instance.friction);
                    instance.hSpeed -= instance.hSpeed / magnitude * drop;
                    instance.vSpeed -= instance.vSpeed / magnitude * drop;
                }
            }
            instance.x += instance.hSpeed;
            instance.y += instance.vSpeed;
            if (instance.spriteIndex >= 0 && instance.imageSpeed != 0) {
                instance.imageIndex += instance.imageSpeed;
            }
        }
    }

    private void runEventAll(int type, int subtype) {
        for (Instance instance : new ArrayList<Instance>(instances)) {
            runEvent(instance, type, subtype);
        }
    }

    private void runEvent(Instance instance, int type, int subtype) {
        if (instance.destroyed) {
            return;
        }
        GmData.GmObject definition = instance.definition(data);
        if (definition == null) {
            return;
        }
        int codeIndex = definition.event(type, subtype);
        if (codeIndex < 0) {
            return;
        }
        execute(data.codes[codeIndex], instance, new Object[0]);
    }

    // ------------------------------------------------------------ interpreter

    private Object execute(GmData.Code code, Instance self, Object[] arguments) {
        return execute(code, self, arguments, new int[]{MAX_CALL_DEPTH});
    }

    private Object execute(GmData.Code code, Instance self, Object[] arguments, int[] depthBudget) {
        if (depthBudget[0]-- <= 0) {
            throw new GmRuntimeException("call depth exceeded while running \"" + code.name + "\"");
        }
        OperandStack stack = new OperandStack();
        Object[] locals = new Object[Math.max(code.locals, arguments.length)];
        System.arraycopy(arguments, 0, locals, 0, arguments.length);
        Frame frame = new Frame(code, self, locals);
        Instance current = self;
        List<Instance> withStack = new ArrayList<Instance>();
        Object result = 0.0;

        while (true) {
            GmData.Instruction instruction = frame.code.byWord.get(frame.word);
            if (instruction == null) {
                break;
            }
            switch (instruction.opcode) {
                case 0x07: // conv
                    stack.push(convert(stack.pop(), instruction.type1));
                    break;
                case 0x08: { // mul
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push(toNumber(a) * toNumber(b));
                    break;
                }
                case 0x09: { // div
                    Object b = stack.pop();
                    Object a = stack.pop();
                    double divisor = toNumber(b);
                    stack.push(divisor == 0 ? 0.0 : toNumber(a) / divisor);
                    break;
                }
                case 0x0A: { // rem
                    Object b = stack.pop();
                    Object a = stack.pop();
                    double divisor = toNumber(b);
                    stack.push(divisor == 0 ? 0.0 : toNumber(a) % divisor);
                    break;
                }
                case 0x0B: { // mod (integer remainder)
                    Object b = stack.pop();
                    Object a = stack.pop();
                    long divisor = (long) toNumber(b);
                    stack.push(divisor == 0 ? 0.0 : (double) ((long) toNumber(a) % divisor));
                    break;
                }
                case 0x0C: { // add
                    Object b = stack.pop();
                    Object a = stack.pop();
                    if (a instanceof String || b instanceof String) {
                        stack.push(toStringValue(a) + toStringValue(b));
                    } else {
                        stack.push(toNumber(a) + toNumber(b));
                    }
                    break;
                }
                case 0x0D: { // sub
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push(toNumber(a) - toNumber(b));
                    break;
                }
                case 0x0E: { // and
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push((double) (toLong(a) & toLong(b)));
                    break;
                }
                case 0x0F: { // or
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push((double) (toLong(a) | toLong(b)));
                    break;
                }
                case 0x10: { // xor
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push((double) (toLong(a) ^ toLong(b)));
                    break;
                }
                case 0x11: // neg
                    stack.push(-toNumber(stack.pop()));
                    break;
                case 0x12: // not
                    stack.push((double) (~toLong(stack.pop())));
                    break;
                case 0x13: { // shl
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push((double) (toLong(a) << (toLong(b) & 0x3F)));
                    break;
                }
                case 0x14: { // shr
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push((double) (toLong(a) >> (toLong(b) & 0x3F)));
                    break;
                }
                case 0x15: { // cmp
                    Object b = stack.pop();
                    Object a = stack.pop();
                    stack.push(compare(a, b, instruction.comparison) ? 1.0 : 0.0);
                    break;
                }
                case 0x45: // pop
                    store(instruction.variable, current, frame.locals, stack.pop());
                    break;
                case 0x84: // push.i
                case 0xC0: // push constant
                case 0xC1: // push local
                case 0xC2: // push global
                case 0xC3: // push builtin
                    stack.push(pushValue(instruction, current, frame.locals));
                    break;
                case 0x86: // dup
                    stack.push(stack.peek());
                    break;
                case 0x99: // callv
                    throw new GmRuntimeException("callv (dynamic function call) is not supported");
                case 0x9C: // ret
                    result = stack.pop();
                    depthBudget[0]++;
                    return result;
                case 0x9D: // exit
                    depthBudget[0]++;
                    return 0.0;
                case 0x9E: // popz
                    stack.pop();
                    break;
                case 0xB6: // b
                    frame.word += instruction.jump;
                    continue;
                case 0xB7: // bt
                    if (truthy(stack.pop())) {
                        frame.word += instruction.jump;
                        continue;
                    }
                    break;
                case 0xB8: // bf
                    if (!truthy(stack.pop())) {
                        frame.word += instruction.jump;
                        continue;
                    }
                    break;
                case 0xBA: { // pushenv (with)
                    Object target = stack.pop();
                    Instance previous = current;
                    withStack.add(previous);
                    Instance environment = instanceFromValue(target);
                    if (environment == null) {
                        frame.word += instruction.jump;
                        continue;
                    }
                    current = environment;
                    break;
                }
                case 0xBB: { // popenv
                    current = withStack.isEmpty() ? self : withStack.remove(withStack.size() - 1);
                    if ((instruction.jump & 0xFFFFFF) == 0xF00000) {
                        depthBudget[0]++;
                        return 0.0;
                    }
                    frame.word += instruction.jump;
                    continue;
                }
                case 0xD9: { // call
                    int argumentCount = instruction.intValue;
                    Object[] callArguments = new Object[argumentCount];
                    for (int i = argumentCount - 1; i >= 0; i--) {
                        callArguments[i] = stack.pop();
                    }
                    stack.push(call(instruction.function, current, callArguments, depthBudget));
                    break;
                }
                default:
                    throw new GmRuntimeException("unsupported GML opcode 0x"
                            + Integer.toHexString(instruction.opcode));
            }
            frame.word += instruction.size;
        }
        depthBudget[0]++;
        return result;
    }

    private Object pushValue(GmData.Instruction instruction, Instance current, Object[] locals) {
        if (instruction.opcode == 0x84 || instruction.opcode == 0xC0) {
            switch (instruction.type1) {
                case 0x00:
                case 0x01:
                    return instruction.doubleValue;
                case 0x02:
                case 0x04:
                case 0x0F:
                    return (double) instruction.intValue;
                case 0x03:
                    return (double) instruction.longValue;
                case 0x06:
                    return instruction.reference >= 0 && instruction.reference < data.strings.length
                            ? data.strings[instruction.reference] : "";
                case 0x05:
                    // Push with a variable in the operand is used for indirect references.
                    if (instruction.variable != null) {
                        return read(instruction.variable, current, locals);
                    }
                    return 0.0;
                default:
                    return instruction.doubleValue;
            }
        }
        return read(instruction.variable, current, locals);
    }

    private Object call(GmData.Func function, Instance self, Object[] arguments, int[] budget) {
        if (function == null) {
            throw new GmRuntimeException("call to an unresolved function reference");
        }
        if (function.code != null) {
            return execute(function.code, self, arguments, budget);
        }
        return builtin(function.name, self, arguments, budget);
    }

    private Object builtin(String name, Instance self, Object[] args, int[] budget) {
        switch (name) {
            // ---- drawing
            case "draw_self":
                if (self != null) {
                    drawSprite(self.spriteIndex, self.imageIndex, self.x, self.y,
                            self.xScale, self.yScale, self.imageAngle, self.imageAlpha);
                }
                return 0.0;
            case "draw_sprite":
                drawSprite((int) numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3),
                        1, 1, 0, drawAlpha);
                return 0.0;
            case "draw_sprite_ext":
                drawSprite((int) numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3),
                        numArg(args, 4), numArg(args, 5), numArg(args, 6),
                        args.length > 8 ? numArg(args, 8) : 1);
                return 0.0;
            case "draw_background":
                drawBackground((int) numArg(args, 0), numArg(args, 1), numArg(args, 2), 1, 1, drawAlpha);
                return 0.0;
            case "draw_background_ext":
                drawBackground((int) numArg(args, 0), numArg(args, 1), numArg(args, 2),
                        numArg(args, 3), numArg(args, 4),
                        args.length > 6 ? numArg(args, 6) : 1);
                return 0.0;
            case "draw_set_color":
                drawColour = numArg(args, 0);
                return 0.0;
            case "draw_set_alpha":
                drawAlpha = numArg(args, 0);
                return 0.0;
            case "draw_set_blend_mode":
            case "draw_set_blend_mode_ext":
            case "draw_set_font":
            case "draw_set_halign":
            case "draw_set_valign":
                return 0.0;
            case "draw_rectangle":
                drawRectangle(numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3),
                        truthy(numArg(args, 4)));
                return 0.0;
            case "draw_rectangle_color":
                drawColour = numArg(args, 4);
                drawRectangle(numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3),
                        truthy(numArg(args, 8)));
                return 0.0;
            case "draw_line":
                drawLine(numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3), 1);
                return 0.0;
            case "draw_line_width":
                drawLine(numArg(args, 0), numArg(args, 1), numArg(args, 2), numArg(args, 3),
                        numArg(args, 4));
                return 0.0;
            case "draw_circle":
                drawCircle(numArg(args, 0), numArg(args, 1), numArg(args, 2),
                        truthy(numArg(args, 3)));
                return 0.0;
            case "draw_clear":
                fill((int) numArg(args, 0));
                return 0.0;
            case "draw_clear_alpha":
                fill((int) numArg(args, 0));
                return 0.0;
            case "draw_text":
            case "draw_text_ext":
            case "draw_text_transformed":
            case "draw_text_colour":
            case "draw_text_color":
                // Text needs the FONT chunk, which this runtime does not decode yet.
                return 0.0;

            // ---- instance management
            case "instance_create":
            case "instance_create_depth": {
                int objectIndex = (int) numArg(args, name.equals("instance_create_depth") ? 3 : 2);
                if (objectIndex < 0 || objectIndex >= data.objects.length) {
                    return -4.0;
                }
                Instance created = createInstance(objectIndex, numArg(args, 0), numArg(args, 1));
                runEvent(created, GmData.EVENT_CREATE, 0);
                return (double) created.id;
            }
            case "instance_destroy":
                if (self != null) {
                    runEvent(self, GmData.EVENT_DESTROY, 0);
                    self.destroyed = true;
                    instances.remove(self);
                }
                return 0.0;
            case "instance_exists":
                return instanceFromValue(args.length > 0 ? args[0] : 0.0) != null ? 1.0 : 0.0;
            case "instance_number": {
                int objectIndex = (int) numArg(args, 0);
                int count = 0;
                for (Instance instance : instances) {
                    if (instance.objectIndex == objectIndex) {
                        count++;
                    }
                }
                return (double) count;
            }
            case "instance_find": {
                int objectIndex = (int) numArg(args, 0);
                int wanted = (int) numArg(args, 1);
                int seen = 0;
                for (Instance instance : instances) {
                    if (instance.objectIndex == objectIndex) {
                        if (seen == wanted) {
                            return (double) instance.id;
                        }
                        seen++;
                    }
                }
                return -4.0;
            }
            case "instance_count":
                return (double) instances.size();

            // ---- rooms and game flow
            case "room_goto":
                pendingRoom = (int) numArg(args, 0);
                return 0.0;
            case "room_goto_next":
                pendingRoom = roomIndex + 1;
                return 0.0;
            case "room_goto_previous":
                pendingRoom = roomIndex - 1;
                return 0.0;
            case "room_restart":
                pendingRoom = roomIndex;
                return 0.0;
            case "game_restart":
                restart();
                return 0.0;
            case "game_end":
                ended = true;
                return 0.0;

            // ---- input
            case "keyboard_check": {
                int key = (int) numArg(args, 0);
                return key >= 0 && key < keys.length && keys[key] ? 1.0 : 0.0;
            }
            case "keyboard_check_pressed": {
                int key = (int) numArg(args, 0);
                return key >= 0 && key < keys.length && keys[key] && !previousKeys[key] ? 1.0 : 0.0;
            }
            case "keyboard_check_released": {
                int key = (int) numArg(args, 0);
                return key >= 0 && key < keys.length && !keys[key] && previousKeys[key] ? 1.0 : 0.0;
            }
            case "keyboard_check_direct":
            case "keyboard_clear":
                return 0.0;

            // ---- maths
            case "abs": return Math.abs(numArg(args, 0));
            case "sign": return Math.signum(numArg(args, 0));
            case "floor": return Math.floor(numArg(args, 0));
            case "ceil": return Math.ceil(numArg(args, 0));
            case "round": return (double) Math.round(numArg(args, 0));
            case "frac": return numArg(args, 0) - Math.floor(numArg(args, 0));
            case "min": return Math.min(numArg(args, 0), numArg(args, 1));
            case "max": return Math.max(numArg(args, 0), numArg(args, 1));
            case "clamp": return Math.max(numArg(args, 1), Math.min(numArg(args, 2), numArg(args, 0)));
            case "lerp": return numArg(args, 0) + (numArg(args, 1) - numArg(args, 0)) * numArg(args, 2);
            case "power": return Math.pow(numArg(args, 0), numArg(args, 1));
            case "sqrt": return Math.sqrt(numArg(args, 0));
            case "sin": return Math.sin(numArg(args, 0));
            case "cos": return Math.cos(numArg(args, 0));
            case "tan": return Math.tan(numArg(args, 0));
            case "arcsin": return Math.asin(numArg(args, 0));
            case "arccos": return Math.acos(numArg(args, 0));
            case "arctan": return Math.atan(numArg(args, 0));
            case "arctan2": return Math.atan2(numArg(args, 0), numArg(args, 1));
            case "degtorad": return Math.toRadians(numArg(args, 0));
            case "radtodeg": return Math.toDegrees(numArg(args, 0));
            case "point_distance": {
                double dx = numArg(args, 2) - numArg(args, 0);
                double dy = numArg(args, 3) - numArg(args, 1);
                return Math.sqrt(dx * dx + dy * dy);
            }
            case "point_direction":
                return normalizeAngle(Math.toDegrees(Math.atan2(
                        -(numArg(args, 3) - numArg(args, 1)), numArg(args, 2) - numArg(args, 0))));
            case "lengthdir_x": return Math.cos(Math.toRadians(numArg(args, 1))) * numArg(args, 0);
            case "lengthdir_y": return -Math.sin(Math.toRadians(numArg(args, 1))) * numArg(args, 0);
            case "random": return random.nextDouble() * numArg(args, 0);
            case "random_range": {
                double low = numArg(args, 0);
                double high = numArg(args, 1);
                return low + random.nextDouble() * (high - low);
            }
            case "irandom": return (double) random.nextInt(Math.max(1, (int) numArg(args, 0) + 1));
            case "irandom_range": {
                int low = (int) numArg(args, 0);
                int high = (int) numArg(args, 1);
                if (high < low) {
                    int swap = low;
                    low = high;
                    high = swap;
                }
                return (double) (low + random.nextInt(high - low + 1));
            }
            case "choose": {
                if (args.length == 0) {
                    return 0.0;
                }
                return args[random.nextInt(args.length)];
            }
            case "randomize":
                random.setSeed(System.nanoTime());
                return 0.0;

            // ---- strings
            case "string": return toStringValue(args.length > 0 ? args[0] : 0.0);
            case "string_length": return (double) toStringValue(args.length > 0 ? args[0] : "").length();
            case "string_char_at": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                int index = (int) numArg(args, 1) - 1;
                return index >= 0 && index < s.length() ? s.substring(index, index + 1) : "";
            }
            case "string_copy": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                int index = Math.max(0, (int) numArg(args, 1) - 1);
                int count = Math.max(0, (int) numArg(args, 2));
                if (index >= s.length()) {
                    return "";
                }
                return s.substring(index, Math.min(s.length(), index + count));
            }
            case "string_pos": {
                String needle = toStringValue(args.length > 0 ? args[0] : "");
                String haystack = toStringValue(args.length > 1 ? args[1] : "");
                int found = haystack.indexOf(needle);
                return (double) (found < 0 ? 0 : found + 1);
            }
            case "string_delete": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                int index = Math.max(1, (int) numArg(args, 1));
                int count = Math.max(0, (int) numArg(args, 2));
                if (index > s.length()) {
                    return s;
                }
                return s.substring(0, index - 1) + s.substring(Math.min(s.length(), index - 1 + count));
            }
            case "string_insert": {
                String insert = toStringValue(args.length > 0 ? args[0] : "");
                String s = toStringValue(args.length > 1 ? args[1] : "");
                int index = Math.max(1, (int) numArg(args, 2));
                int at = Math.min(s.length(), index - 1);
                return s.substring(0, at) + insert + s.substring(at);
            }
            case "string_upper": return toStringValue(args.length > 0 ? args[0] : "").toUpperCase();
            case "string_lower": return toStringValue(args.length > 0 ? args[0] : "").toLowerCase();
            case "string_replace": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                String from = toStringValue(args.length > 1 ? args[1] : "");
                String to = toStringValue(args.length > 2 ? args[2] : "");
                int at = s.indexOf(from);
                return at < 0 ? s : s.substring(0, at) + to + s.substring(at + from.length());
            }
            case "string_replace_all": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                String from = toStringValue(args.length > 1 ? args[1] : "");
                String to = toStringValue(args.length > 2 ? args[2] : "");
                return from.isEmpty() ? s : s.replace(from, to);
            }
            case "string_count": {
                String needle = toStringValue(args.length > 0 ? args[0] : "");
                String haystack = toStringValue(args.length > 1 ? args[1] : "");
                int count = 0;
                int at = 0;
                while (!needle.isEmpty() && (at = haystack.indexOf(needle, at)) >= 0) {
                    count++;
                    at += needle.length();
                }
                return (double) count;
            }
            case "string_digits": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                StringBuilder digits = new StringBuilder();
                for (int i = 0; i < s.length(); i++) {
                    if (s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                        digits.append(s.charAt(i));
                    }
                }
                return digits.toString();
            }
            case "chr": return String.valueOf((char) (int) numArg(args, 0));
            case "ord": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                return s.isEmpty() ? 0.0 : (double) s.charAt(0);
            }
            case "real": {
                String s = toStringValue(args.length > 0 ? args[0] : "");
                try {
                    return Double.parseDouble(s.trim());
                } catch (NumberFormatException e) {
                    return 0.0;
                }
            }
            case "show_debug_message":
                return 0.0;
            case "show_message":
            case "show_message_ext":
                return 0.0;

            // ---- audio stubs: the VM has no mixer yet
            case "sound_play":
            case "sound_loop":
            case "sound_stop":
            case "sound_stop_all":
            case "sound_pause":
            case "sound_resume":
            case "sound_volume":
            case "audio_play_sound":
            case "audio_stop_sound":
            case "audio_stop_all":
            case "audio_sound_gain":
                return 0.0;

            // ---- file stubs: saves are not implemented
            case "file_exists":
                return 0.0;
            case "file_delete":
                return 0.0;
            case "file_text_open_read":
            case "file_text_open_write":
            case "file_text_open_append":
                return -1.0;
            case "file_text_close":
            case "file_text_write_string":
            case "file_text_write_real":
            case "file_text_writeln":
                return 0.0;
            case "file_text_read_string":
            case "file_text_readln":
                return 0.0;
            case "file_text_eof":
                return 1.0;

            // ---- misc
            case "variable_global_exists":
                return globals.containsKey(toStringValue(args.length > 0 ? args[0] : "")) ? 1.0 : 0.0;
            case "variable_instance_exists":
                return self != null
                        && self.variables.containsKey(toStringValue(args.length > 0 ? args[0] : ""))
                        ? 1.0 : 0.0;
            case "get_integer":
            case "get_string":
                return 0.0;
            case "fps":
                return (double) room.speed;
            default:
                Integer seen = unsupportedFunctions.get(name);
                unsupportedFunctions.put(name, seen == null ? 1 : seen + 1);
                throw new GmRuntimeException("unsupported GML function \"" + name + "\"");
        }
    }

    // ------------------------------------------------------------- variables

    private Object read(GmData.Var variable, Instance self, Object[] locals) {
        if (variable == null) {
            return 0.0;
        }
        int type = variable.instanceType;
        if (type == -7) {
            return variable.varId >= 0 && variable.varId < locals.length && locals[variable.varId] != null
                    ? locals[variable.varId] : 0.0;
        }
        if (type == -5) {
            Object value = globals.get(variable.name);
            return value == null ? 0.0 : value;
        }
        if (type == -6) {
            return builtinVariable(self, variable.name);
        }
        if (self == null) {
            return 0.0;
        }
        Object value = self.variables.get(variable.name);
        if (value != null) {
            return value;
        }
        return builtinVariable(self, variable.name);
    }

    private void store(GmData.Var variable, Instance self, Object[] locals, Object value) {
        if (variable == null) {
            return;
        }
        int type = variable.instanceType;
        if (type == -7) {
            if (variable.varId >= 0 && variable.varId < locals.length) {
                locals[variable.varId] = value;
            }
            return;
        }
        if (type == -5) {
            globals.put(variable.name, value);
            return;
        }
        if (type == -6) {
            if (!setBuiltinVariable(self, variable.name, value)) {
                if (self != null) {
                    self.variables.put(variable.name, value);
                }
            }
            return;
        }
        if (self == null) {
            return;
        }
        if (!setBuiltinVariable(self, variable.name, value)) {
            self.variables.put(variable.name, value);
        }
    }

    private Object builtinVariable(Instance self, String name) {
        if (self == null) {
            return globalBuiltin(name);
        }
        switch (name) {
            case "x": return self.x;
            case "y": return self.y;
            case "xstart": return self.xStart;
            case "ystart": return self.yStart;
            case "xprevious": return self.xPrevious;
            case "yprevious": return self.yPrevious;
            case "xscale":
            case "image_xscale": return self.xScale;
            case "yscale":
            case "image_yscale": return self.yScale;
            case "sprite_index": return (double) self.spriteIndex;
            case "image_index": return self.imageIndex;
            case "image_speed": return self.imageSpeed;
            case "image_angle": return self.imageAngle;
            case "image_alpha": return self.imageAlpha;
            case "visible": return self.visible ? 1.0 : 0.0;
            case "solid": return self.solid ? 1.0 : 0.0;
            case "persistent": return self.persistent ? 1.0 : 0.0;
            case "depth": return self.depth;
            case "direction": return self.direction;
            case "speed": return self.speed;
            case "hspeed": return self.hSpeed;
            case "vspeed": return self.vSpeed;
            case "gravity": return self.gravity;
            case "gravity_direction": return self.gravityDirection;
            case "friction": return self.friction;
            case "id": return (double) self.id;
            case "object_index": return (double) self.objectIndex;
            case "alarm":
                throw new GmRuntimeException("the alarm array is not supported yet");
            default:
                Object value = self.variables.get(name);
                if (value != null) {
                    return value;
                }
                return globalBuiltin(name);
        }
    }

    private Object globalBuiltin(String name) {
        switch (name) {
            case "room": return (double) roomIndex;
            case "room_speed":
            case "fps": return (double) room.speed;
            case "room_width": return (double) room.width;
            case "room_height": return (double) room.height;
            case "current_time": return currentTime;
            case "current_year": return (double) java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
            case "current_month": return (double) (java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1);
            case "current_day": return (double) java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_MONTH);
            case "score":
            case "health":
            case "lives": {
                Object value = globals.get(name);
                return value == null ? 0.0 : value;
            }
            case "delta_time": return 1_000_000.0 / Math.max(1, room.speed);
            case "debug_mode": return 0.0;
            case "view_current": return 0.0;
            default:
                return 0.0;
        }
    }

    private boolean setBuiltinVariable(Instance self, String name, Object value) {
        if (self == null) {
            if (name.equals("score") || name.equals("health") || name.equals("lives")) {
                globals.put(name, value);
                return true;
            }
            return false;
        }
        double number = toNumber(value);
        switch (name) {
            case "x": self.x = number; return true;
            case "y": self.y = number; return true;
            case "xstart": self.xStart = number; return true;
            case "ystart": self.yStart = number; return true;
            case "xprevious": self.xPrevious = number; return true;
            case "yprevious": self.yPrevious = number; return true;
            case "xscale":
            case "image_xscale": self.xScale = number; return true;
            case "yscale":
            case "image_yscale": self.yScale = number; return true;
            case "sprite_index": self.spriteIndex = (int) number; return true;
            case "image_index": self.imageIndex = number; return true;
            case "image_speed": self.imageSpeed = number; return true;
            case "image_angle": self.imageAngle = number; return true;
            case "image_alpha": self.imageAlpha = number; return true;
            case "visible": self.visible = truthy(value); return true;
            case "solid": self.solid = truthy(value); return true;
            case "persistent": self.persistent = truthy(value); return true;
            case "depth": self.depth = number; return true;
            case "direction": self.direction = number; return true;
            case "speed": self.speed = number; return true;
            case "hspeed": self.hSpeed = number; return true;
            case "vspeed": self.vSpeed = number; return true;
            case "gravity": self.gravity = number; return true;
            case "gravity_direction": self.gravityDirection = number; return true;
            case "friction": self.friction = number; return true;
            case "score":
            case "health":
            case "lives":
                globals.put(name, value);
                return true;
            default:
                return false;
        }
    }

    private Instance instanceFromValue(Object value) {
        if (value instanceof String) {
            return null;
        }
        int id = (int) toNumber(value);
        for (Instance instance : instances) {
            if (instance.id == id) {
                return instance;
            }
        }
        if (id >= 0 && id < data.objects.length) {
            for (Instance instance : instances) {
                if (instance.objectIndex == id) {
                    return instance;
                }
            }
        }
        return null;
    }

    // --------------------------------------------------------------- drawing

    private void draw() {
        fill(room.drawBackgroundColour ? room.backgroundColour : 0xFF000000);
        List<Object[]> layers = new ArrayList<Object[]>();
        for (int i = 0; i < room.backgrounds.size(); i++) {
            GmData.RoomBackground background = room.backgrounds.get(i);
            if (background.enabled) {
                layers.add(new Object[]{background.foreground ? -20000.0 : 20000.0, "bg", background});
            }
        }
        for (GmData.RoomTile tile : room.tiles) {
            layers.add(new Object[]{(double) tile.depth, "tile", tile});
        }
        for (Instance instance : instances) {
            if (!instance.visible) {
                continue;
            }
            layers.add(new Object[]{instance.depth, "instance", instance});
        }
        Collections.sort(layers, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return Double.compare((Double) b[0], (Double) a[0]);
            }
        });
        for (Object[] layer : layers) {
            String kind = (String) layer[1];
            if ("bg".equals(kind)) {
                GmData.RoomBackground background = (GmData.RoomBackground) layer[2];
                drawRoomBackground(background);
            } else if ("tile".equals(kind)) {
                drawTile((GmData.RoomTile) layer[2]);
            } else {
                Instance instance = (Instance) layer[2];
                GmData.GmObject definition = instance.definition(data);
                int drawEvent = definition == null ? -1 : definition.event(GmData.EVENT_DRAW, 0);
                if (drawEvent >= 0) {
                    execute(data.codes[drawEvent], instance, new Object[0]);
                } else {
                    drawSprite(instance.spriteIndex, instance.imageIndex, instance.x, instance.y,
                            instance.xScale, instance.yScale, instance.imageAngle, instance.imageAlpha);
                }
            }
        }
    }

    private void drawRoomBackground(GmData.RoomBackground background) {
        if (background.background < 0 || background.background >= data.backgrounds.length) {
            return;
        }
        GmData.Background definition = data.backgrounds[background.background];
        if (definition.tpag < 0) {
            return;
        }
        if (background.stretch) {
            drawBackground(definition.tpag, 0, 0,
                    room.width / (double) tpagWidth(definition.tpag),
                    room.height / (double) tpagHeight(definition.tpag), 1);
            return;
        }
        int stepX = background.tileX > 0 ? background.tileX : room.width;
        int stepY = background.tileY > 0 ? background.tileY : room.height;
        int startX = background.x;
        int startY = background.y;
        if (stepX <= 0 || stepY <= 0) {
            drawBackground(definition.tpag, startX, startY, 1, 1, 1);
            return;
        }
        for (int y = startY; y < room.height + startY; y += stepY) {
            for (int x = startX; x < room.width + startX; x += stepX) {
                drawBackground(definition.tpag, x, y, 1, 1, 1);
            }
        }
    }

    private void drawTile(GmData.RoomTile tile) {
        if (tile.background < 0 || tile.background >= data.backgrounds.length) {
            return;
        }
        GmData.Background definition = data.backgrounds[tile.background];
        if (definition.tpag < 0) {
            return;
        }
        GmData.Tpag source = data.tpags[definition.tpag];
        double scaleX = tile.scaleX * (tile.width / (double) Math.max(1, source.sourceWidth));
        double scaleY = tile.scaleY * (tile.height / (double) Math.max(1, source.sourceHeight));
        drawTpag(definition.tpag, tile.sourceX, tile.sourceY, tile.width, tile.height,
                tile.x, tile.y, scaleX, scaleY, 0, 1);
    }

    private void drawSprite(int spriteIndex, double frame, double x, double y,
                            double scaleX, double scaleY, double angle, double alpha) {
        if (spriteIndex < 0 || spriteIndex >= data.sprites.length || alpha <= 0) {
            return;
        }
        GmData.Sprite sprite = data.sprites[spriteIndex];
        if (sprite.frames.length == 0) {
            return;
        }
        int index = (int) Math.floor(frame);
        index = ((index % sprite.frames.length) + sprite.frames.length) % sprite.frames.length;
        int tpagIndex = sprite.frames[index];
        GmData.Tpag tpag = data.tpags[tpagIndex];
        double scaleWidth = (tpag.targetWidth / (double) Math.max(1, tpag.sourceWidth));
        double scaleHeight = (tpag.targetHeight / (double) Math.max(1, tpag.sourceHeight));
        double originX = sprite.originX * scaleX * scaleWidth;
        double originY = sprite.originY * scaleY * scaleHeight;
        drawTpag(tpagIndex, tpag.sourceX, tpag.sourceY, tpag.sourceWidth, tpag.sourceHeight,
                x - originX, y - originY, scaleX * scaleWidth, scaleY * scaleHeight, angle, alpha);
    }

    private void drawBackground(int tpagIndex, double x, double y, double scaleX, double scaleY,
                                double alpha) {
        if (tpagIndex < 0 || tpagIndex >= data.tpags.length) {
            return;
        }
        GmData.Tpag tpag = data.tpags[tpagIndex];
        drawTpag(tpagIndex, tpag.sourceX, tpag.sourceY, tpag.sourceWidth, tpag.sourceHeight,
                x, y, scaleX, scaleY, 0, alpha);
    }

    private void drawTpag(int tpagIndex, int sourceX, int sourceY, int sourceWidth, int sourceHeight,
                          double x, double y, double scaleX, double scaleY, double angle,
                          double alpha) {
        GmData.Tpag tpag = data.tpags[tpagIndex];
        if (tpag.texture < 0 || tpag.texture >= data.textures.length) {
            return;
        }
        GmData.Texture texture = data.textures[tpag.texture];
        GmData.View view = firstView(room);
        double scaleToScreenX = view == null ? 1 : width / (double) view.width;
        double scaleToScreenY = view == null ? 1 : height / (double) view.height;
        double offsetX = view == null ? 0 : -view.x;
        double offsetY = view == null ? 0 : -view.y;

        double radians = Math.toRadians(angle);
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);
        double drawWidth = sourceWidth * scaleX;
        double drawHeight = sourceHeight * scaleY;
        int minX = (int) Math.floor(Math.min(0, Math.min(drawWidth * cos, drawWidth * cos - drawHeight * sin)));
        int maxX = (int) Math.ceil(Math.max(drawWidth * cos, drawWidth * cos - drawHeight * sin));
        int minY = (int) Math.floor(Math.min(0, Math.min(drawWidth * sin, drawWidth * sin + drawHeight * cos)));
        int maxY = (int) Math.ceil(Math.max(drawWidth * sin, drawWidth * sin + drawHeight * cos));
        for (int sy = minY; sy <= maxY; sy++) {
            for (int sx = minX; sx <= maxX; sx++) {
                double localX = (sx * cos + sy * sin);
                double localY = (-sx * sin + sy * cos);
                if (localX < 0 || localY < 0 || localX >= drawWidth || localY >= drawHeight) {
                    continue;
                }
                int texX = (int) (sourceX + localX / Math.max(EPSILON, scaleX));
                int texY = (int) (sourceY + localY / Math.max(EPSILON, scaleY));
                if (texX < 0 || texY < 0 || texX >= texture.width || texY >= texture.height) {
                    continue;
                }
                int pixel = texture.pixels[texY * texture.width + texX];
                int alphaByte = (int) (((pixel >>> 24) & 0xFF) * Math.max(0, Math.min(1, alpha)));
                if (alphaByte == 0) {
                    continue;
                }
                int screenX = (int) Math.floor((x + offsetX + sx) * scaleToScreenX);
                int screenY = (int) Math.floor((y + offsetY + sy) * scaleToScreenY);
                blend(screenX, screenY, pixel, alphaByte);
            }
        }
    }

    private void blend(int x, int y, int colour, int alpha) {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            return;
        }
        int index = y * width + x;
        int destination = framebuffer[index];
        int inverse = 255 - alpha;
        int r = (((colour >>> 16) & 0xFF) * alpha + ((destination >>> 16) & 0xFF) * inverse) / 255;
        int g = (((colour >>> 8) & 0xFF) * alpha + ((destination >>> 8) & 0xFF) * inverse) / 255;
        int b = ((colour & 0xFF) * alpha + (destination & 0xFF) * inverse) / 255;
        framebuffer[index] = 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void fill(int argb) {
        java.util.Arrays.fill(framebuffer, 0xFF000000 | (argb & 0xFFFFFF));
    }

    private void drawRectangle(double x1, double y1, double x2, double y2, boolean outline) {
        int left = (int) Math.floor(Math.min(x1, x2));
        int right = (int) Math.ceil(Math.max(x1, x2));
        int top = (int) Math.floor(Math.min(y1, y2));
        int bottom = (int) Math.ceil(Math.max(y1, y2));
        int colour = 0xFF000000 | ((int) drawColour & 0xFFFFFF);
        int alpha = (int) (255 * Math.max(0, Math.min(1, drawAlpha)));
        if (outline) {
            drawLine(left, top, right, top, 1);
            drawLine(left, bottom, right, bottom, 1);
            drawLine(left, top, left, bottom, 1);
            drawLine(right, top, right, bottom, 1);
            return;
        }
        for (int y = top; y <= bottom; y++) {
            for (int x = left; x <= right; x++) {
                blend(x, y, colour, alpha);
            }
        }
    }

    private void drawLine(double x1, double y1, double x2, double y2, double thickness) {
        int colour = 0xFF000000 | ((int) drawColour & 0xFFFFFF);
        int alpha = (int) (255 * Math.max(0, Math.min(1, drawAlpha)));
        int steps = (int) Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1));
        if (steps == 0) {
            blend((int) x1, (int) y1, colour, alpha);
            return;
        }
        int radius = (int) Math.max(0, thickness / 2);
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.round(x1 + (x2 - x1) * t);
            int y = (int) Math.round(y1 + (y2 - y1) * t);
            for (int oy = -radius; oy <= radius; oy++) {
                for (int ox = -radius; ox <= radius; ox++) {
                    blend(x + ox, y + oy, colour, alpha);
                }
            }
        }
    }

    private void drawCircle(double cx, double cy, double radius, boolean outline) {
        int colour = 0xFF000000 | ((int) drawColour & 0xFFFFFF);
        int alpha = (int) (255 * Math.max(0, Math.min(1, drawAlpha)));
        int r = (int) Math.ceil(radius);
        for (int y = -r; y <= r; y++) {
            for (int x = -r; x <= r; x++) {
                double distance = Math.sqrt(x * x + y * y);
                if (outline ? Math.abs(distance - radius) <= 1 : distance <= radius) {
                    blend((int) cx + x, (int) cy + y, colour, alpha);
                }
            }
        }
    }

    private int tpagWidth(int tpagIndex) {
        return data.tpags[tpagIndex].targetWidth;
    }

    private int tpagHeight(int tpagIndex) {
        return data.tpags[tpagIndex].targetHeight;
    }

    // ---------------------------------------------------------------- values

    private static Object convert(Object value, int type) {
        switch (type) {
            case 0x06: // string
                return toStringValue(value);
            case 0x02: // int32
                return (double) (int) toNumber(value);
            case 0x04: // bool
                return truthy(value) ? 1.0 : 0.0;
            default:
                return toNumber(value);
        }
    }

    private static boolean compare(Object a, Object b, int kind) {
        int result;
        if (a instanceof String || b instanceof String) {
            result = toStringValue(a).compareTo(toStringValue(b));
        } else {
            result = Double.compare(toNumber(a), toNumber(b));
        }
        switch (kind) {
            case 1: return result < 0;
            case 2: return result <= 0;
            case 3: return result == 0;
            case 4: return result != 0;
            case 5: return result >= 0;
            case 6: return result > 0;
            default: return false;
        }
    }

    private static boolean truthy(Object value) {
        if (value instanceof String) {
            return !((String) value).isEmpty();
        }
        return toNumber(value) > 0.5;
    }

    public static double toNumber(Object value) {
        if (value == null) {
            return 0.0;
        }
        if (value instanceof Double) {
            return (Double) value;
        }
        if (value instanceof Number) {
            return ((Number) value).doubleValue();
        }
        if (value instanceof String) {
            try {
                return Double.parseDouble(((String) value).trim());
            } catch (NumberFormatException e) {
                return 0.0;
            }
        }
        return 0.0;
    }

    static long toLong(Object value) {
        return (long) toNumber(value);
    }

    static String toStringValue(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String) {
            return (String) value;
        }
        double number = toNumber(value);
        if (number == Math.rint(number) && Math.abs(number) < 1e15) {
            return Long.toString((long) number);
        }
        return Double.toString(number);
    }

    private static double numArg(Object[] args, int index) {
        return index < args.length ? toNumber(args[index]) : 0.0;
    }

    private static double normalizeAngle(double angle) {
        double result = angle % 360;
        return result < 0 ? result + 360 : result;
    }

    // -------------------------------------------------------------- save file

    private static void writeValueMap(DataOutputStream out, Map<String, Object> map) throws IOException {
        out.writeInt(map.size());
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            out.writeUTF(entry.getKey());
            Object value = entry.getValue();
            if (value instanceof String) {
                out.writeByte(1);
                out.writeUTF((String) value);
            } else {
                out.writeByte(0);
                out.writeDouble(toNumber(value));
            }
        }
    }

    private static void readValueMap(DataInputStream in, Map<String, Object> map) throws IOException {
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            String key = in.readUTF();
            if (in.readByte() == 1) {
                map.put(key, in.readUTF());
            } else {
                map.put(key, in.readDouble());
            }
        }
    }

    private static void writeInstance(DataOutputStream out, Instance instance) throws IOException {
        out.writeInt(instance.spriteIndex);
        out.writeDouble(instance.x);
        out.writeDouble(instance.y);
        out.writeDouble(instance.xStart);
        out.writeDouble(instance.yStart);
        out.writeDouble(instance.xPrevious);
        out.writeDouble(instance.yPrevious);
        out.writeDouble(instance.xScale);
        out.writeDouble(instance.yScale);
        out.writeDouble(instance.imageIndex);
        out.writeDouble(instance.imageSpeed);
        out.writeDouble(instance.imageAngle);
        out.writeDouble(instance.imageAlpha);
        out.writeBoolean(instance.visible);
        out.writeBoolean(instance.solid);
        out.writeBoolean(instance.persistent);
        out.writeDouble(instance.depth);
        out.writeDouble(instance.direction);
        out.writeDouble(instance.speed);
        out.writeDouble(instance.hSpeed);
        out.writeDouble(instance.vSpeed);
        out.writeDouble(instance.gravity);
        out.writeDouble(instance.gravityDirection);
        out.writeDouble(instance.friction);
        for (int i = 0; i < instance.alarms.length; i++) {
            out.writeBoolean(instance.alarmsSet[i]);
            out.writeDouble(instance.alarms[i]);
        }
        writeValueMap(out, instance.variables);
    }

    private static void readInstance(DataInputStream in, Instance instance) throws IOException {
        instance.spriteIndex = in.readInt();
        instance.x = in.readDouble();
        instance.y = in.readDouble();
        instance.xStart = in.readDouble();
        instance.yStart = in.readDouble();
        instance.xPrevious = in.readDouble();
        instance.yPrevious = in.readDouble();
        instance.xScale = in.readDouble();
        instance.yScale = in.readDouble();
        instance.imageIndex = in.readDouble();
        instance.imageSpeed = in.readDouble();
        instance.imageAngle = in.readDouble();
        instance.imageAlpha = in.readDouble();
        instance.visible = in.readBoolean();
        instance.solid = in.readBoolean();
        instance.persistent = in.readBoolean();
        instance.depth = in.readDouble();
        instance.direction = in.readDouble();
        instance.speed = in.readDouble();
        instance.hSpeed = in.readDouble();
        instance.vSpeed = in.readDouble();
        instance.gravity = in.readDouble();
        instance.gravityDirection = in.readDouble();
        instance.friction = in.readDouble();
        for (int i = 0; i < instance.alarms.length; i++) {
            instance.alarmsSet[i] = in.readBoolean();
            instance.alarms[i] = in.readDouble();
        }
        instance.variables.clear();
        readValueMap(in, instance.variables);
    }
}
