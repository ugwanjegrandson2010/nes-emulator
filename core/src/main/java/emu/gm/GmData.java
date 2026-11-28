package emu.gm;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parser for GameMaker: Studio 1.x {@code data.win} files (bytecode 15 and 16).
 *
 * <p>The format is a {@code FORM} container of named chunks with absolute 32-bit pointers, as
 * documented by the UndertaleModTool project. This class reads the chunks a 2D game needs to
 * boot: general info, strings, code, functions, variables, scripts, objects, rooms, sprites,
 * backgrounds, texture page items and embedded texture pages. Audio, fonts, shaders, sequences
 * and physics shapes are deliberately not decoded.
 *
 * <p>Only the subset that runs on the GameMaker 1.4 VM is accepted. Newer (YYC or GameMaker 2)
 * files are rejected with an explanatory {@link GmFormatException} instead of being misread.
 */
public final class GmData {

    /** GameMaker event types (indices into an object's event table). */
    public static final int EVENT_CREATE = 0;
    public static final int EVENT_DESTROY = 1;
    public static final int EVENT_ALARM = 2;
    public static final int EVENT_STEP = 3;
    public static final int EVENT_COLLISION = 4;
    public static final int EVENT_KEYBOARD = 5;
    public static final int EVENT_MOUSE = 6;
    public static final int EVENT_OTHER = 7;
    public static final int EVENT_DRAW = 8;
    public static final int EVENT_KEYPRESS = 9;
    public static final int EVENT_KEYRELEASE = 10;
    public static final int EVENT_TRIGGER = 11;

    public final byte[] file;
    public final String fileName;
    public final int bytecodeVersion;

    public String[] strings = new String[0];
    public Code[] codes = new Code[0];
    public Func[] functions = new Func[0];
    public Var[] variables = new Var[0];
    public Script[] scripts = new Script[0];
    public GmObject[] objects = new GmObject[0];
    public Room[] rooms = new Room[0];
    public Sprite[] sprites = new Sprite[0];
    public Background[] backgrounds = new Background[0];
    public Tpag[] tpags = new Tpag[0];
    public Texture[] textures = new Texture[0];
    public int[] roomOrder = new int[0];

    private final Map<Integer, Instruction> byAddress = new HashMap<Integer, Instruction>();
    private final Map<Integer, String> stringByAddress = new HashMap<Integer, String>();
    private final Map<String, Integer> codeIndexByName = new HashMap<String, Integer>();

    /** One decoded VM instruction. */
    public static final class Instruction {
        public final int address;   // absolute byte address in the data file
        public final int word;      // index within the code's instruction blob, in 4-byte words
        public final int opcode;
        public final int type1;
        public final int type2;
        public final int comparison;
        public final int jump;
        public final int size;      // size in 4-byte words
        public final double doubleValue;
        public final long longValue;
        public final int intValue;
        public final int reference; // raw second dword for variable/function/string instructions
        public Var variable;
        public Func function;

        Instruction(int address, int word, int opcode, int type1, int type2, int comparison,
                    int jump, int size, double doubleValue, long longValue, int intValue,
                    int reference) {
            this.address = address;
            this.word = word;
            this.opcode = opcode;
            this.type1 = type1;
            this.type2 = type2;
            this.comparison = comparison;
            this.jump = jump;
            this.size = size;
            this.doubleValue = doubleValue;
            this.longValue = longValue;
            this.intValue = intValue;
            this.reference = reference;
        }
    }

    public static final class Code {
        public String name;
        public int locals;
        public int arguments;
        public int blobAddress;
        public Instruction[] instructions = new Instruction[0];
        final Map<Integer, Instruction> byWord = new HashMap<Integer, Instruction>();
    }

    public static final class Var {
        public String name;
        public int instanceType;
        public int varId;
    }

    public static final class Func {
        public String name;
        public Code code; // non-null when the function is a user script
    }

    public static final class Script {
        public String name;
        public int codeIndex;
    }

    public static final class GmObject {
        public String name;
        public int sprite = -1;
        public boolean visible = true;
        public boolean solid;
        public int depth;
        public boolean persistent;
        public int parent = -1;
        public final Map<Integer, Integer> events = new HashMap<Integer, Integer>();

        public int event(int type, int subtype) {
            Integer code = events.get(key(type, subtype));
            return code == null ? -1 : code;
        }
    }

    public static final class Sprite {
        public String name;
        public int width;
        public int height;
        public int originX;
        public int originY;
        public int[] frames = new int[0]; // texture page item indices
    }

    public static final class Background {
        public String name;
        public int tpag = -1;
    }

    public static final class Tpag {
        public int sourceX;
        public int sourceY;
        public int sourceWidth;
        public int sourceHeight;
        public int targetX;
        public int targetY;
        public int targetWidth;
        public int targetHeight;
        public int boundingWidth;
        public int boundingHeight;
        public int texture = -1;
    }

    public static final class Texture {
        public int width;
        public int height;
        public int[] pixels;
    }

    public static final class RoomBackground {
        public boolean enabled;
        public boolean foreground;
        public int background = -1;
        public int x;
        public int y;
        public int tileX;
        public int tileY;
        public int speedX;
        public int speedY;
        public boolean stretch;
    }

    public static final class RoomInstance {
        public int x;
        public int y;
        public int object = -1;
        public int id;
        public int creationCode = -1;
        public float scaleX = 1f;
        public float scaleY = 1f;
        public int colour = 0xFFFFFFFF;
    }

    public static final class RoomTile {
        public int x;
        public int y;
        public int background = -1;
        public int sourceX;
        public int sourceY;
        public int width;
        public int height;
        public int depth;
        public int instanceId;
        public float scaleX = 1f;
        public float scaleY = 1f;
        public int colour = 0xFFFFFFFF;
    }

    public static final class View {
        public boolean enabled;
        public int x;
        public int y;
        public int width;
        public int height;
        public int portX;
        public int portY;
        public int portWidth;
        public int portHeight;
        public int borderX;
        public int borderY;
        public int speedX;
        public int speedY;
        public int object = -1;
    }

    public static final class Room {
        public String name;
        public int width;
        public int height;
        public int speed;
        public boolean persistent;
        public int backgroundColour;
        public boolean drawBackgroundColour;
        public int creationCode = -1;
        public final List<RoomBackground> backgrounds = new ArrayList<RoomBackground>();
        public final List<RoomInstance> instances = new ArrayList<RoomInstance>();
        public final List<RoomTile> tiles = new ArrayList<RoomTile>();
        public View[] views = new View[0];
    }

    private final Map<String, int[]> chunks = new LinkedHashMap<String, int[]>();

    private GmData(byte[] file) throws GmFormatException {
        this.file = file;
        if (file.length < 16 || !"FORM".equals(ascii(0, 4))) {
            throw new GmFormatException("not a GameMaker data file (missing FORM header)");
        }
        int formLength = readInt(4);
        int end = Math.min(file.length, 8 + formLength);
        int pos = 8;
        while (pos + 8 <= end) {
            String name = ascii(pos, 4);
            int length = readInt(pos + 4);
            int body = pos + 8;
            if (length < 0 || body + length > file.length) {
                throw new GmFormatException("chunk " + name + " extends past the end of the file");
            }
            chunks.put(name, new int[]{body, length});
            pos = body + length;
        }
        int[] gen8 = chunk("GEN8");
        if (gen8 == null) {
            throw new GmFormatException("data file has no GEN8 chunk");
        }
        int p = gen8[0];
        p++; // "debugger disabled" flag
        bytecodeVersion = file[p++] & 0xFF;
        if (bytecodeVersion < 15 || bytecodeVersion > 16) {
            throw new GmFormatException("unsupported GameMaker bytecode version " + bytecodeVersion
                    + " (this core reads GameMaker: Studio 1.4 data files, versions 15 and 16)");
        }
        p += 2; // padding
        int fileNameField = p;
        p += 4; // runner file name
        p += 4; // configuration
        p += 12; // last object, last tile, game id
        p += 16; // DirectPlay GUID
        p += 4; // game name
        p += 16; // version (major, minor, release, build)
        p += 8; // default window size
        p += 4; // info flags
        p += 4; // licence CRC
        p += 16; // licence MD5
        p += 8; // timestamp
        p += 4; // display name
        p += 8; // active targets
        p += 8; // function classifications
        p += 4; // Steam app id
        if (bytecodeVersion >= 14) {
            p += 4; // debugger port
        }
        fileName = string(readInt(fileNameField));
        int roomCount = readInt(p);
        if (roomCount < 0 || roomCount > 1_000_000) {
            roomCount = 0;
        }
        roomOrder = new int[Math.max(0, roomCount)];
        for (int i = 0; i < roomOrder.length; i++) {
            roomOrder[i] = readInt(p + 4 + i * 4);
        }

        readStrings();
        readTpag();
        readTextures();
        readSprites();
        readBackgrounds();
        readCode();
        readScripts();
        readFunctions();
        readVariables();
        readObjects();
        readRooms();
        resolveScriptCodes();
    }

    public static GmData read(byte[] file) throws GmFormatException {
        return new GmData(file);
    }

    public Code codeNamed(String name) {
        Integer index = codeIndexByName.get(name);
        return index == null ? null : codes[index];
    }

    // ---------------------------------------------------------------- chunks

    private void readStrings() throws GmFormatException {
        int[] chunk = chunk("STRG");
        if (chunk == null) {
            strings = new String[]{""};
            return;
        }
        int[] pointers = pointers(chunk[0]);
        strings = new String[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int ptr = pointers[i];
            if (ptr == 0) {
                strings[i] = "";
                continue;
            }
            int length = readInt(ptr);
            if (length < 0 || ptr + 4 + length > file.length) {
                throw new GmFormatException("string " + i + " is out of bounds");
            }
            strings[i] = new String(file, ptr + 4, length, StandardCharsets.UTF_8);
            stringByAddress.put(ptr, strings[i]);
        }
    }

    private void readTpag() throws GmFormatException {
        int[] chunk = chunk("TPAG");
        if (chunk == null) {
            return;
        }
        int[] pointers = pointers(chunk[0]);
        tpags = new Tpag[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Tpag t = new Tpag();
            t.sourceX = readShort(p);
            t.sourceY = readShort(p + 2);
            t.sourceWidth = readShort(p + 4);
            t.sourceHeight = readShort(p + 6);
            t.targetX = readShort(p + 8);
            t.targetY = readShort(p + 10);
            t.targetWidth = readShort(p + 12);
            t.targetHeight = readShort(p + 14);
            t.boundingWidth = readShort(p + 16);
            t.boundingHeight = readShort(p + 18);
            t.texture = readShort(p + 20);
            tpags[i] = t;
        }
    }

    private void readTextures() throws GmFormatException {
        int[] chunk = chunk("TXTR");
        if (chunk == null) {
            return;
        }
        int[] pointers = pointers(chunk[0]);
        textures = new Texture[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            p += 4; // scaled flag
            int blob = readInt(p);
            if (blob == 0) {
                throw new GmFormatException("externally stored texture pages are not supported");
            }
            int aligned = (blob + 0x7F) & ~0x7F;
            GmPng.Image image = GmPng.decode(file, aligned);
            Texture texture = new Texture();
            texture.width = image.width;
            texture.height = image.height;
            texture.pixels = image.pixels;
            textures[i] = texture;
        }
    }

    private void readSprites() throws GmFormatException {
        int[] chunk = chunk("SPRT");
        if (chunk == null) {
            return;
        }
        Map<Integer, Integer> tpagByAddress = new HashMap<Integer, Integer>();
        int[] tpagChunk = chunk("TPAG");
        if (tpagChunk != null) {
            int[] pointers = pointers(tpagChunk[0]);
            for (int i = 0; i < pointers.length; i++) {
                tpagByAddress.put(pointers[i], i);
            }
        }
        int[] pointers = pointers(chunk[0]);
        sprites = new Sprite[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Sprite s = new Sprite();
            s.name = string(readInt(p));
            s.width = readInt(p + 4);
            s.height = readInt(p + 8);
            p += 12;
            p += 16; // margins left, right, bottom, top
            p += 12; // transparent, smooth, preload
            p += 4; // bounding-box mode
            p += 4; // separate masks flag
            s.originX = readInt(p);
            s.originY = readInt(p + 4);
            p += 8;
            int special = readInt(p);
            if (special == -1) {
                throw new GmFormatException("sprite \"" + s.name
                        + "\" uses a SWF, Spine or vector format, which this core does not read");
            }
            if (special < 0 || special > 100000) {
                throw new GmFormatException("sprite \"" + s.name + "\" has an invalid frame count");
            }
            s.frames = new int[special];
            for (int frame = 0; frame < special; frame++) {
                int framePointer = readInt(p + 4 + frame * 4);
                Integer index = tpagByAddress.get(framePointer);
                if (index == null) {
                    throw new GmFormatException("sprite \"" + s.name
                            + "\" points at a texture page item that is not in the TPAG chunk");
                }
                s.frames[frame] = index;
            }
            sprites[i] = s;
        }
    }

    private void readBackgrounds() throws GmFormatException {
        int[] chunk = chunk("BGND");
        if (chunk == null) {
            return;
        }
        Map<Integer, Integer> tpagByAddress = new HashMap<Integer, Integer>();
        int[] tpagChunk = chunk("TPAG");
        if (tpagChunk != null) {
            int[] pointers = pointers(tpagChunk[0]);
            for (int i = 0; i < pointers.length; i++) {
                tpagByAddress.put(pointers[i], i);
            }
        }
        int[] pointers = pointers(chunk[0]);
        backgrounds = new Background[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Background b = new Background();
            b.name = string(readInt(p));
            Integer index = tpagByAddress.get(readInt(p + 16));
            b.tpag = index == null ? -1 : index;
            backgrounds[i] = b;
        }
    }

    private void readCode() throws GmFormatException {
        int[] chunk = chunk("CODE");
        if (chunk == null || chunk[1] == 0) {
            throw new GmFormatException("data file contains no GML code (it may be a YYC build)");
        }
        int[] pointers = pointers(chunk[0]);
        codes = new Code[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Code code = new Code();
            code.name = string(readInt(p));
            int length = readInt(p + 4);
            code.locals = readShort(p + 8);
            int arguments = readShort(p + 10);
            if ((arguments & 0x8000) != 0) {
                arguments &= 0x7FFF;
            }
            code.arguments = arguments;
            int relativeField = p + 12;
            code.blobAddress = relativeField + readInt(relativeField);
            if (length > 0) {
                decode(code, length);
            }
            codes[i] = code;
            if (!codeIndexByName.containsKey(code.name)) {
                codeIndexByName.put(code.name, i);
            }
        }
    }

    private void decode(Code code, int length) throws GmFormatException {
        int end = code.blobAddress + length;
        if (code.blobAddress < 0 || end > file.length) {
            throw new GmFormatException("code \"" + code.name + "\" points outside the file");
        }
        int address = code.blobAddress;
        List<Instruction> instructions = new ArrayList<Instruction>();
        while (address < end) {
            Instruction instruction = decodeInstruction(address, code.blobAddress);
            instructions.add(instruction);
            byAddress.put(instruction.address, instruction);
            for (int extra = 4; extra < instruction.size * 4; extra += 4) {
                byAddress.put(instruction.address + extra, instruction);
            }
            address += instruction.size * 4;
        }
        code.instructions = instructions.toArray(new Instruction[0]);
        for (Instruction instruction : code.instructions) {
            code.byWord.put(instruction.word, instruction);
        }
    }

    private Instruction decodeInstruction(int address, int blob) throws GmFormatException {
        int word = readInt(address);
        int opcode = (word >>> 24) & 0xFF;
        int b2 = (word >>> 16) & 0xFF;
        int b1 = (word >>> 8) & 0xFF;
        int index = (address - blob) / 4;
        int type1 = 0;
        int type2 = 0;
        int comparison = 0;
        int jump = 0;
        int size = 1;
        double doubleValue = 0;
        long longValue = 0;
        int intValue = 0;
        int reference = 0;

        switch (opcode) {
            case 0x11: // neg
            case 0x12: // not
            case 0x86: // dup
            case 0x9C: // ret
            case 0x9D: // exit
            case 0x9E: // popz
            case 0x99: // callv
                type1 = b2;
                break;
            case 0x07: // conv
            case 0x08: // mul
            case 0x09: // div
            case 0x0A: // rem
            case 0x0B: // mod
            case 0x0C: // add
            case 0x0D: // sub
            case 0x0E: // and
            case 0x0F: // or
            case 0x10: // xor
            case 0x13: // shl
            case 0x14: // shr
                type1 = b2 & 0x0F;
                type2 = (b2 >>> 4) & 0x0F;
                break;
            case 0x15: // cmp
                comparison = b1;
                break;
            case 0xB6: // b
            case 0xB7: // bt
            case 0xB8: // bf
            case 0xBA: // pushenv
            case 0xBB: // popenv
                jump = signedJump(word & 0xFFFFFF);
                break;
            case 0x45: // pop
                type1 = b2 & 0x0F;
                if (type1 != 0x0F) {
                    reference = readInt(address + 4);
                    size = 2;
                }
                break;
            case 0x84: { // push.i
                intValue = (short) (word & 0xFFFF);
                type1 = 0x0F;
                break;
            }
            case 0xC0: // push
            case 0xC1: // push.l
            case 0xC2: // push.g
            case 0xC3: // push.b
                type1 = b2;
                switch (type1) {
                    case 0x00: // double
                        doubleValue = Double.longBitsToDouble(readLong(address + 4));
                        size = 3;
                        break;
                    case 0x01: // float
                        doubleValue = Float.intBitsToFloat(readInt(address + 4));
                        size = 2;
                        break;
                    case 0x02: // int32
                    case 0x04: // boolean
                    case 0x05: // variable
                    case 0x06: // string
                    case 0x0A: // unsigned int
                        reference = readInt(address + 4);
                        intValue = reference;
                        size = 2;
                        break;
                    case 0x03: // int64
                        longValue = readLong(address + 4);
                        size = 3;
                        break;
                    case 0x0F: // int16 packed in the instruction word
                        intValue = (short) (word & 0xFFFF);
                        break;
                    default:
                        throw new GmFormatException("unknown push data type 0x"
                                + Integer.toHexString(type1) + " at 0x" + Integer.toHexString(address));
                }
                break;
            case 0xD9: // call
                intValue = word & 0xFFFF;
                reference = readInt(address + 4);
                size = 2;
                break;
            default:
                throw new GmFormatException("unsupported GML opcode 0x"
                        + Integer.toHexString(opcode) + " at 0x" + Integer.toHexString(address));
        }
        return new Instruction(address, index, opcode, type1, type2, comparison, jump, size,
                doubleValue, longValue, intValue, reference);
    }

    private void readScripts() throws GmFormatException {
        int[] chunk = chunk("SCPT");
        if (chunk == null) {
            return;
        }
        int[] pointers = pointers(chunk[0]);
        scripts = new Script[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Script script = new Script();
            script.name = string(readInt(p));
            script.codeIndex = readInt(p + 4);
            scripts[i] = script;
        }
    }

    private void readFunctions() throws GmFormatException {
        int[] chunk = chunk("FUNC");
        if (chunk == null) {
            return;
        }
        int count = readInt(chunk[0]);
        if (count < 0 || count > (chunk[1] - 4) / 12) {
            throw new GmFormatException("FUNC chunk has an invalid function count");
        }
        functions = new Func[count];
        for (int i = 0; i < count; i++) {
            int p = chunk[0] + 4 + i * 12;
            Func function = new Func();
            function.name = string(readInt(p));
            functions[i] = function;
            resolveChain(p + 4, function);
        }
    }

    private void readVariables() throws GmFormatException {
        int[] chunk = chunk("VARI");
        if (chunk == null || chunk[1] == 0) {
            return;
        }
        if (chunk[1] < 12) {
            throw new GmFormatException("VARI chunk is too small");
        }
        int count = (chunk[1] - 12) / 20;
        variables = new Var[count];
        for (int i = 0; i < count; i++) {
            int p = chunk[0] + 12 + i * 20;
            Var variable = new Var();
            variable.name = string(readInt(p));
            variable.instanceType = readInt(p + 4);
            variable.varId = readInt(p + 8);
            variables[i] = variable;
            resolveChain(p + 12, variable);
        }
    }

    /** Follows GameMaker's reference chain from a VARI/FUNC entry to every instruction using it. */
    private void resolveChain(int entryPosition, Object target) throws GmFormatException {
        int occurrences = readInt(entryPosition);
        int address = readInt(entryPosition + 4);
        if (occurrences <= 0 || address <= 0) {
            return;
        }
        for (int i = 0; i < occurrences; i++) {
            Instruction instruction = byAddress.get(address);
            if (instruction == null) {
                return;
            }
            if (target instanceof Var) {
                instruction.variable = (Var) target;
            } else {
                instruction.function = (Func) target;
            }
            int next = readInt(address);
            if (next == 0) {
                return;
            }
            address += next;
        }
    }

    private void readObjects() throws GmFormatException {
        int[] chunk = chunk("OBJT");
        if (chunk == null) {
            return;
        }
        int[] pointers = pointers(chunk[0]);
        objects = new GmObject[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            GmObject object = new GmObject();
            object.name = string(readInt(p));
            object.sprite = readInt(p + 4);
            object.visible = readInt(p + 8) != 0;
            object.solid = readInt(p + 12) != 0;
            object.depth = readInt(p + 16);
            object.persistent = readInt(p + 20) != 0;
            object.parent = readInt(p + 24);
            p += 28;
            p += 4; // texture mask
            p += 4; // uses physics
            p += 4; // sensor
            p += 4; // collision shape
            p += 4; // density
            p += 4; // restitution
            p += 4; // group
            p += 4; // linear damping
            p += 4; // angular damping
            int vertexCount = readInt(p);
            p += 4 + Math.max(0, vertexCount) * 8;
            p += 4; // friction
            p += 4; // awake
            p += 4; // kinematic
            int eventsPointer = readInt(p);
            if (eventsPointer == 0) {
                objects[i] = object;
                continue;
            }
            int[] eventTypes = pointers(eventsPointer);
            for (int type = 0; type < eventTypes.length; type++) {
                if (eventTypes[type] == 0) {
                    continue;
                }
                int[] events = pointers(eventTypes[type]);
                for (int subtype = 0; subtype < events.length; subtype++) {
                    if (events[subtype] == 0) {
                        continue;
                    }
                    int event = events[subtype];
                    int actions = readInt(event + 4);
                    if (actions == 0) {
                        continue;
                    }
                    int[] actionPointers = pointers(actions);
                    if (actionPointers.length == 0) {
                        continue;
                    }
                    int codeIndex = readInt(actionPointers[0] + 32);
                    if (codeIndex >= 0 && codeIndex < codes.length) {
                        object.events.put(key(type, subtype), codeIndex);
                    }
                }
            }
            objects[i] = object;
        }
    }

    private void readRooms() throws GmFormatException {
        int[] chunk = chunk("ROOM");
        if (chunk == null) {
            return;
        }
        int[] pointers = pointers(chunk[0]);
        rooms = new Room[pointers.length];
        for (int i = 0; i < pointers.length; i++) {
            int p = pointers[i];
            Room room = new Room();
            room.name = string(readInt(p));
            room.width = readInt(p + 8);
            room.height = readInt(p + 12);
            room.speed = readInt(p + 16);
            room.persistent = readInt(p + 20) != 0;
            int rawColour = readInt(p + 24);
            room.backgroundColour = 0xFF000000
                    | ((rawColour & 0xFF) << 16) | (rawColour & 0xFF00) | ((rawColour >>> 16) & 0xFF);
            room.drawBackgroundColour = readInt(p + 28) != 0;
            room.creationCode = readInt(p + 32);
            int backgroundsPointer = readInt(p + 40);
            int viewsPointer = readInt(p + 44);
            int instancesPointer = readInt(p + 48);
            int tilesPointer = readInt(p + 52);
            if (backgroundsPointer != 0) {
                int[] items = pointers(backgroundsPointer);
                for (int item : items) {
                    if (item == 0) {
                        continue;
                    }
                    RoomBackground background = new RoomBackground();
                    background.enabled = readInt(item) != 0;
                    background.foreground = readInt(item + 4) != 0;
                    background.background = readInt(item + 8);
                    background.x = readInt(item + 12);
                    background.y = readInt(item + 16);
                    background.tileX = readInt(item + 20);
                    background.tileY = readInt(item + 24);
                    background.speedX = readInt(item + 28);
                    background.speedY = readInt(item + 32);
                    background.stretch = readInt(item + 36) != 0;
                    room.backgrounds.add(background);
                }
            }
            if (viewsPointer != 0) {
                int[] items = pointers(viewsPointer);
                room.views = new View[items.length];
                for (int v = 0; v < items.length; v++) {
                    int item = items[v];
                    View view = new View();
                    if (item != 0) {
                        view.enabled = readInt(item) != 0;
                        view.x = readInt(item + 4);
                        view.y = readInt(item + 8);
                        view.width = readInt(item + 12);
                        view.height = readInt(item + 16);
                        view.portX = readInt(item + 20);
                        view.portY = readInt(item + 24);
                        view.portWidth = readInt(item + 28);
                        view.portHeight = readInt(item + 32);
                        view.borderX = readInt(item + 36);
                        view.borderY = readInt(item + 40);
                        view.speedX = readInt(item + 44);
                        view.speedY = readInt(item + 48);
                        view.object = readInt(item + 52);
                    }
                    room.views[v] = view;
                }
            }
            if (instancesPointer != 0) {
                int[] items = pointers(instancesPointer);
                for (int item : items) {
                    if (item == 0) {
                        continue;
                    }
                    RoomInstance instance = new RoomInstance();
                    instance.x = readInt(item);
                    instance.y = readInt(item + 4);
                    instance.object = readInt(item + 8);
                    instance.id = readInt(item + 12);
                    instance.creationCode = readInt(item + 16);
                    instance.scaleX = Float.intBitsToFloat(readInt(item + 20));
                    instance.scaleY = Float.intBitsToFloat(readInt(item + 24));
                    instance.colour = readInt(item + 28);
                    room.instances.add(instance);
                }
            }
            if (tilesPointer != 0) {
                int[] items = pointers(tilesPointer);
                for (int item : items) {
                    if (item == 0) {
                        continue;
                    }
                    RoomTile tile = new RoomTile();
                    tile.x = readInt(item);
                    tile.y = readInt(item + 4);
                    tile.background = readInt(item + 8);
                    tile.sourceX = readInt(item + 12);
                    tile.sourceY = readInt(item + 16);
                    tile.width = readInt(item + 20);
                    tile.height = readInt(item + 24);
                    tile.depth = readInt(item + 28);
                    tile.instanceId = readInt(item + 32);
                    tile.scaleX = Float.intBitsToFloat(readInt(item + 36));
                    tile.scaleY = Float.intBitsToFloat(readInt(item + 40));
                    tile.colour = readInt(item + 44);
                    room.tiles.add(tile);
                }
            }
            rooms[i] = room;
        }
    }

    private void resolveScriptCodes() {
        for (Script script : scripts) {
            if (script.codeIndex >= 0 && script.codeIndex < codes.length) {
                Code code = codes[script.codeIndex];
                for (Func function : functions) {
                    if (function.name != null && function.name.equals(script.name)) {
                        function.code = code;
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private int[] chunk(String name) {
        return chunks.get(name);
    }

    private int[] pointers(int position) throws GmFormatException {
        int count = readInt(position);
        if (count < 0 || count > 5_000_000) {
            throw new GmFormatException("invalid list count " + count + " at 0x"
                    + Integer.toHexString(position));
        }
        int[] pointers = new int[count];
        if (position + 4 + count * 4 > file.length) {
            throw new GmFormatException("list at 0x" + Integer.toHexString(position)
                    + " extends past the end of the file");
        }
        for (int i = 0; i < count; i++) {
            pointers[i] = readInt(position + 4 + i * 4);
        }
        return pointers;
    }

    private String string(int pointer) {
        if (pointer <= 0) {
            return "";
        }
        String value = stringByAddress.get(pointer);
        return value == null ? "" : value;
    }

    private int readInt(int position) throws GmFormatException {
        if (position < 0 || position + 4 > file.length) {
            throw new GmFormatException("read outside the data file at 0x"
                    + Integer.toHexString(position));
        }
        return (file[position] & 0xFF) | ((file[position + 1] & 0xFF) << 8)
                | ((file[position + 2] & 0xFF) << 16) | ((file[position + 3] & 0xFF) << 24);
    }

    private int readShort(int position) throws GmFormatException {
        if (position < 0 || position + 2 > file.length) {
            throw new GmFormatException("read outside the data file at 0x"
                    + Integer.toHexString(position));
        }
        return (file[position] & 0xFF) | ((file[position + 1] & 0xFF) << 8);
    }

    private long readLong(int position) throws GmFormatException {
        long low = readInt(position) & 0xFFFFFFFFL;
        long high = readInt(position + 4) & 0xFFFFFFFFL;
        return low | (high << 32);
    }

    private String ascii(int position, int length) {
        return new String(file, position, length, StandardCharsets.US_ASCII);
    }

    static int key(int type, int subtype) {
        return (type << 16) | (subtype & 0xFFFF);
    }

    private static int signedJump(int value) {
        if (value != 0xF00000 && (value & 0x400000) != 0) {
            value |= 0x800000;
        }
        if ((value & 0x800000) != 0) {
            value |= 0xFF000000;
        }
        return value;
    }
}
