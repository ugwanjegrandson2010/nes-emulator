package emu.test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a minimal but structurally valid GameMaker: Studio 1.4 {@code data.win} for the
 * {@code emu.gm} tests. The file has one room, one object, one sprite, one background and one
 * texture page, and its GML exercises the VM: instance/builtin/local variables, arithmetic,
 * comparisons and branches, a user script call, {@code draw_self} and room/instance boot.
 *
 * <p>Chunk layouts follow the serializers in UndertaleModTool. Every pointer is a real absolute
 * file offset, so the fixture fails the parser if any offset arithmetic is wrong.
 */
final class GmFixture {

    private static final int[] PNG = {
            -119, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 8, 0, 0, 0, 8,
            8, 6, 0, 0, 0, -60, 15, -66, -117, 0, 0, 0, 18, 73, 68, 65, 84, 120, -100, 99, 56,
            -95, -95, -15, 31, 31, 102, 24, 25, 10, 0, -25, 100, -123, -63, 108, -16, -87, 56, 0,
            0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126
    };

    private static final String[] STRINGS = {
            "", "runner.exe", "Fixture", "spr_fixture", "bg_fixture", "obj_fixture",
            "room_fixture", "gml_Object_obj_fixture_Create", "gml_Object_obj_fixture_Step",
            "gml_Object_obj_fixture_Draw", "scr_add", "draw_self", "spins", "x", "visible",
            "arg0"
    };

    private GmFixture() {
    }

    static byte[] build() {
        Buf out = new Buf();
        out.ascii("FORM");
        int formLength = out.reserveInt();

        Map<String, Integer> strings = writeStrings(out);
        writeGen8(out, strings);
        int tpagAddress = writeTpag(out);
        writeTxtr(out);
        writeSprite(out, strings, tpagAddress);
        writeBackground(out, strings, tpagAddress);
        CodeBlob[] codes = writeCode(out, strings);
        writeScripts(out, strings);
        writeFunctions(out, strings, codes);
        writeVariables(out, strings, codes);
        writeObject(out, strings, codes);
        writeRoom(out, strings);

        out.setInt(formLength, out.size() - (formLength + 4));
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ STRG

    private static Map<String, Integer> writeStrings(Buf out) {
        out.ascii("STRG");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(STRINGS.length);
        int[] slots = new int[STRINGS.length];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = out.reserveInt();
        }
        Map<String, Integer> addresses = new LinkedHashMap<String, Integer>();
        for (int i = 0; i < STRINGS.length; i++) {
            int address = out.size();
            out.setInt(slots[i], address);
            addresses.put(STRINGS[i], address);
            byte[] bytes = STRINGS[i].getBytes(StandardCharsets.UTF_8);
            out.int32(bytes.length);
            out.bytes(bytes);
        }
        out.setInt(length, out.size() - start);
        return addresses;
    }

    // ------------------------------------------------------------------ GEN8

    private static void writeGen8(Buf out, Map<String, Integer> strings) {
        out.ascii("GEN8");
        int length = out.reserveInt();
        int start = out.size();
        out.u8(0);            // debugger disabled
        out.u8(15);           // bytecode version
        out.uint16(0);          // padding
        out.int32(strings.get("runner.exe"));
        out.int32(strings.get("")); // configuration
        out.int32(100000);      // last object
        out.int32(0);           // last tile
        out.int32(1234);        // game id
        out.zeros(16);          // DirectPlay GUID
        out.int32(strings.get("")); // game name
        out.int32(1); out.int32(4); out.int32(0); out.int32(0); // version
        out.int32(160); out.int32(120); // window size
        out.int32(0);           // info flags
        out.int32(0);           // licence CRC
        out.zeros(16);          // licence MD5
        out.int64(0);           // timestamp
        out.int32(strings.get("Fixture"));
        out.int64(0);           // active targets
        out.int64(0);           // function classifications
        out.int32(-1);          // Steam app id
        out.int32(0);           // debugger port
        out.int32(1);           // room order count
        out.int32(0);           // room order[0]
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ TPAG

    private static int writeTpag(Buf out) {
        out.ascii("TPAG");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int slot = out.reserveInt();
        int address = out.size();
        out.setInt(slot, address);
        out.uint16(0);  // source x
        out.uint16(0);  // source y
        out.uint16(8);  // source width
        out.uint16(8);  // source height
        out.uint16(0);  // target x
        out.uint16(0);  // target y
        out.uint16(8);  // target width
        out.uint16(8);  // target height
        out.uint16(8);  // bounding width
        out.uint16(8);  // bounding height
        out.uint16(0);  // texture page
        out.setInt(length, out.size() - start);
        return address;
    }

    // ------------------------------------------------------------------ TXTR

    private static void writeTxtr(Buf out) {
        out.ascii("TXTR");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int slot = out.reserveInt();
        int entry = out.size();
        out.setInt(slot, entry);
        out.int32(0);            // scaled
        int blobSlot = out.reserveInt();
        // Texture blobs start on a 128-byte boundary inside the chunk.
        while (out.size() % 0x80 != 0) {
            out.u8(0);
        }
        out.setInt(blobSlot, out.size());
        for (int value : PNG) {
            out.u8(value & 0xFF);
        }
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ SPRT

    private static void writeSprite(Buf out, Map<String, Integer> strings, int tpagAddress) {
        out.ascii("SPRT");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int slot = out.reserveInt();
        int address = out.size();
        out.setInt(slot, address);
        out.int32(strings.get("spr_fixture"));
        out.int32(8);             // width
        out.int32(8);             // height
        out.int32(0); out.int32(7); out.int32(7); out.int32(0); // margins
        out.int32(0); out.int32(0); out.int32(0); // transparent, smooth, preload
        out.int32(0);             // bounding box mode
        out.int32(0);             // separate masks
        out.int32(4); out.int32(4); // origin
        out.int32(1);             // frame count
        out.int32(tpagAddress);   // frame 0 -> TPAG item
        out.int32(0);             // collision mask count
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ BGND

    private static void writeBackground(Buf out, Map<String, Integer> strings, int tpagAddress) {
        out.ascii("BGND");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int slot = out.reserveInt();
        int address = out.size();
        out.setInt(slot, address);
        out.int32(strings.get("bg_fixture"));
        out.int32(0); // transparent
        out.int32(0); // smooth
        out.int32(0); // preload
        out.int32(tpagAddress);
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ CODE

    private static final class CodeBlob {
        String name;
        int length;
        int locals;
        int arguments;
        int address;
        List<Integer> operandAddresses = new ArrayList<Integer>();
    }

    private static CodeBlob[] writeCode(Buf out, Map<String, Integer> strings) {
        out.ascii("CODE");
        int chunkLength = out.reserveInt();
        int chunkStart = out.size();
        String[] names = {
                "gml_Object_obj_fixture_Create",
                "gml_Object_obj_fixture_Step",
                "gml_Object_obj_fixture_Draw",
                "scr_add"
        };
        out.int32(names.length);
        int[] slots = new int[names.length];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = out.reserveInt();
        }
        CodeBlob[] codes = new CodeBlob[names.length];
        int[] relativeSlots = new int[names.length];
        int[] entryAddresses = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            CodeBlob blob = new CodeBlob();
            blob.name = names[i];
            int address = out.size();
            entryAddresses[i] = address;
            out.setInt(slots[i], address);
            out.int32(strings.get(names[i]));
            int lengthSlot = out.reserveInt();
            out.uint16(i == 3 ? 1 : 0);  // locals
            out.uint16(i == 3 ? 1 : 0);  // arguments
            relativeSlots[i] = out.reserveInt();
            codes[i] = blob;
            codes[i].length = lengthSlot;
        }

        // Emit instruction blobs, aligned to four bytes.
        for (int i = 0; i < codes.length; i++) {
            while (out.size() % 4 != 0) {
                out.u8(0);
            }
            CodeBlob blob = codes[i];
            blob.address = out.size();
            if (i == 0) {
                emitCreate(out, blob);
            } else if (i == 1) {
                emitStep(out, blob);
            } else if (i == 2) {
                emitDraw(out, blob);
            } else {
                emitAdd(out, blob);
            }
            int words = (out.size() - blob.address) / 4;
            // The relative offset is stored from the field's own position.
            int relativeField = entryAddresses[i] + 12;
            out.setInt(relativeSlots[i], blob.address - relativeField);
            out.setInt(blob.length, words * 4);
        }
        out.setInt(chunkLength, out.size() - chunkStart);
        return codes;
    }

    private static void emitCreate(Buf out, CodeBlob blob) {
        pushInt(out, 0);
        popVar(out, blob, "spins");
        pushInt(out, 1);
        popVar(out, blob, "visible");
    }

    private static void emitStep(Buf out, CodeBlob blob) {
        // spins = scr_add(spins)
        pushVar(out, blob, "spins");
        call(out, blob, 1);
        popVar(out, blob, "spins");
        // x = x + 2
        pushVar(out, blob, "x");
        pushInt(out, 2);
        op(out, 0x0C); // add
        popVar(out, blob, "x");
        // if (x > 100) x = 20
        pushVar(out, blob, "x");
        pushInt(out, 100);
        compare(out, 6); // GT
        int branch = out.size();
        out.int32(0xB8000000); // bf, offset patched below
        pushInt(out, 20);
        popVar(out, blob, "x");
        int after = out.size();
        int branchWord = (branch - blob.address) / 4;
        int targetWord = (after - blob.address) / 4;
        out.setInt(branch, 0xB8000000 | (targetWord - branchWord));
    }

    private static void emitDraw(Buf out, CodeBlob blob) {
        call(out, blob, 0);
    }

    private static void emitAdd(Buf out, CodeBlob blob) {
        pushLocal(out, blob, 0);
        pushInt(out, 1);
        op(out, 0x0C); // add
        op(out, 0x9C); // ret
    }

    private static void op(Buf out, int opcode) {
        out.int32(opcode << 24);
    }

    private static void pushInt(Buf out, int value) {
        out.int32((0x84 << 24) | (value & 0xFFFF));
    }

    private static void compare(Buf out, int kind) {
        out.int32((0x15 << 24) | (kind << 8));
    }

    /** Emits push of a variable reference with a placeholder operand chain slot. */
    private static void pushVar(Buf out, CodeBlob blob, String name) {
        pushReference(out, blob, name, 0xC0);
    }

    private static void pushLocal(Buf out, CodeBlob blob, int slot) {
        pushReference(out, blob, "arg0", 0xC1);
    }

    private static void pushReference(Buf out, CodeBlob blob, String name, int opcode) {
        out.int32((opcode << 24) | (5 << 16)); // type 5 = variable
        blob.operandAddresses.add(out.reserveInt());
    }

    private static void popVar(Buf out, CodeBlob blob, String name) {
        popReference(out, blob, name);
    }

    private static void popReference(Buf out, CodeBlob blob, String name) {
        out.int32((0x45 << 24) | (5 << 16));
        blob.operandAddresses.add(out.reserveInt());
    }

    private static int call(Buf out, CodeBlob blob, int argumentCount) {
        out.int32((0xD9 << 24) | argumentCount);
        int operand = out.reserveInt();
        blob.operandAddresses.add(operand);
        return operand;
    }

    // ------------------------------------------------------------------ SCPT

    private static void writeScripts(Buf out, Map<String, Integer> strings) {
        out.ascii("SCPT");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int slot = out.reserveInt();
        int address = out.size();
        out.setInt(slot, address);
        out.int32(strings.get("scr_add"));
        out.int32(3); // code index of scr_add
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ FUNC

    private static void writeFunctions(Buf out, Map<String, Integer> strings, CodeBlob[] codes) {
        out.ascii("FUNC");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(2);
        // draw_self: no call operand to link (the draw blob's call slot is the last operand)
        int drawCall = codes[2].operandAddresses.get(0);
        writeFunction(out, strings.get("draw_self"), new int[]{drawCall});
        int scriptCall = codes[1].operandAddresses.get(1);
        writeFunction(out, strings.get("scr_add"), new int[]{scriptCall});
        out.setInt(length, out.size() - start);
    }

    private static void writeFunction(Buf out, int nameAddress, int[] occurrences) {
        out.int32(nameAddress);
        out.int32(occurrences.length);
        out.int32(occurrences[0]);
    }

    // ------------------------------------------------------------------ VARI

    private static void writeVariables(Buf out, Map<String, Integer> strings, CodeBlob[] codes) {
        out.ascii("VARI");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(5); // instance variable count
        out.int32(5);
        out.int32(4); // maximum local count
        writeVariable(out, strings.get("spins"), -1, 0, new int[]{
                codes[0].operandAddresses.get(0),  // create pop
                codes[1].operandAddresses.get(0),  // step push
                codes[1].operandAddresses.get(2)   // step pop
        });
        writeVariable(out, strings.get("x"), -6, 0, new int[]{
                codes[1].operandAddresses.get(3),  // push x
                codes[1].operandAddresses.get(4),  // pop x
                codes[1].operandAddresses.get(5),  // push x
                codes[1].operandAddresses.get(6)   // pop x
        });
        writeVariable(out, strings.get("visible"), -6, 1, new int[]{
                codes[0].operandAddresses.get(1)
        });
        writeVariable(out, strings.get("arg0"), -7, 0, new int[]{
                codes[3].operandAddresses.get(0)
        });
        out.setInt(length, out.size() - start);
    }

    private static void writeVariable(Buf out, int nameAddress, int instanceType, int varId,
                                      int[] occurrences) {
        out.int32(nameAddress);
        out.int32(instanceType);
        out.int32(varId);
        out.int32(occurrences.length);
        out.int32(occurrences[0]);
        for (int i = 0; i < occurrences.length; i++) {
            int next = i + 1 < occurrences.length ? occurrences[i + 1] - occurrences[i] : 0;
            out.setInt(occurrences[i], next);
        }
    }

    // ------------------------------------------------------------------ OBJT

    private static void writeObject(Buf out, Map<String, Integer> strings, CodeBlob[] codes) {
        out.ascii("OBJT");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int objectSlot = out.reserveInt();
        int object = out.size();
        out.setInt(objectSlot, object);
        out.int32(strings.get("obj_fixture"));
        out.int32(0);  // sprite index
        out.int32(1);  // visible
        out.int32(0);  // solid
        out.int32(0);  // depth
        out.int32(0);  // persistent
        out.int32(-1); // parent
        out.int32(-1); // mask
        out.int32(0); out.int32(0); out.int32(0); // physics flags/shape
        out.int32(0); out.int32(0); out.int32(0); // density/restitution/group
        out.int32(0); out.int32(0); // damping
        out.int32(0); // vertex count
        out.int32(0); out.int32(0); out.int32(0); // friction/awake/kinematic
        int eventsSlot = out.reserveInt();
        int events = out.size();
        out.setInt(eventsSlot, events);
        // 12 event types, each a pointer list. Create=0/0, Step=3/0, Draw=8/0.
        out.int32(12);
        int[] typeSlots = new int[12];
        for (int i = 0; i < typeSlots.length; i++) {
            typeSlots[i] = out.reserveInt();
        }
        writeEventList(out, typeSlots[0], 0);
        writeEventList(out, typeSlots[3], 1);
        writeEventList(out, typeSlots[8], 2);
        for (int i = 0; i < typeSlots.length; i++) {
            if (i != 0 && i != 3 && i != 8) {
                out.setInt(typeSlots[i], 0);
            }
        }
        out.setInt(length, out.size() - start);
    }

    private static void writeEventList(Buf out, int slot, int codeIndex) {
        int address = out.size();
        out.setInt(slot, address);
        out.int32(1); // one subtype
        int eventSlot = out.reserveInt();
        int event = out.size();
        out.setInt(eventSlot, event);
        out.int32(0); // subtype
        int actionSlot = out.reserveInt();
        int actions = out.size();
        out.setInt(actionSlot, actions);
        out.int32(1);
        int action = out.reserveInt();
        int actionAddress = out.size();
        out.setInt(action, actionAddress);
        out.int32(1);   // lib id
        out.int32(603); // id
        out.int32(7);   // kind
        out.int32(0);   // relative
        out.int32(0);   // question
        out.int32(1);   // apply to
        out.int32(2);   // exe type
        out.int32(0);   // action name
        out.int32(codeIndex);
        out.int32(1);   // argument count
        out.int32(-1);  // who
        out.int32(0);   // relative
        out.int32(0);   // not
        out.int32(0);   // unknown
    }

    // ------------------------------------------------------------------ ROOM

    private static void writeRoom(Buf out, Map<String, Integer> strings) {
        out.ascii("ROOM");
        int length = out.reserveInt();
        int start = out.size();
        out.int32(1);
        int roomSlot = out.reserveInt();
        int room = out.size();
        out.setInt(roomSlot, room);
        out.int32(strings.get("room_fixture"));
        out.int32(0);   // caption
        out.int32(160); // width
        out.int32(120); // height
        out.int32(60);  // speed
        out.int32(0);   // persistent
        out.int32(0);   // background colour
        out.int32(1);   // draw background colour
        out.int32(-1);  // creation code
        out.int32(0);   // flags
        out.int32(0);   // backgrounds
        out.int32(0);   // views
        int instancesSlot = out.reserveInt();
        out.int32(0);   // tiles
        out.int32(0);   // world
        out.int32(0); out.int32(0); out.int32(160); out.int32(120); // top/left/right/bottom
        out.int32(0); out.int32(0); out.int32(0); // gravity x/y, meters per pixel

        int list = out.size();
        out.setInt(instancesSlot, list);
        out.int32(1);
        int instanceSlot = out.reserveInt();
        int instance = out.size();
        out.setInt(instanceSlot, instance);
        out.int32(20);  // x
        out.int32(30);  // y
        out.int32(0);   // object index
        out.int32(100001); // instance id
        out.int32(-1);  // creation code
        out.int32(0x3F800000); // scale x = 1
        out.int32(0x3F800000); // scale y = 1
        out.int32(0xFFFFFFFF); // colour
        out.setInt(length, out.size() - start);
    }

    // ------------------------------------------------------------------ buffer

    private static final class Buf {
        private byte[] data = new byte[1024];
        private int size;

        int size() {
            return size;
        }

        void u8(int value) {
            ensure(1);
            data[size++] = (byte) value;
        }

        void bytes(byte[] values) {
            ensure(values.length);
            System.arraycopy(values, 0, data, size, values.length);
            size += values.length;
        }

        void zeros(int count) {
            ensure(count);
            size += count;
        }

        void ascii(String value) {
            bytes(value.getBytes(StandardCharsets.US_ASCII));
        }

        void uint16(int value) {
            u8(value & 0xFF);
            u8((value >>> 8) & 0xFF);
        }

        void int32(int value) {
            u8(value & 0xFF);
            u8((value >>> 8) & 0xFF);
            u8((value >>> 16) & 0xFF);
            u8((value >>> 24) & 0xFF);
        }

        void int64(long value) {
            int32((int) value);
            int32((int) (value >>> 32));
        }

        int reserveInt() {
            int position = size;
            int32(0);
            return position;
        }

        void setInt(int position, int value) {
            data[position] = (byte) value;
            data[position + 1] = (byte) (value >>> 8);
            data[position + 2] = (byte) (value >>> 16);
            data[position + 3] = (byte) (value >>> 24);
        }

        byte[] toByteArray() {
            byte[] copy = new byte[size];
            System.arraycopy(data, 0, copy, 0, size);
            return copy;
        }

        private void ensure(int extra) {
            if (size + extra <= data.length) {
                return;
            }
            int capacity = Math.max(data.length * 2, size + extra);
            byte[] grown = new byte[capacity];
            System.arraycopy(data, 0, grown, 0, size);
            data = grown;
        }
    }
}
