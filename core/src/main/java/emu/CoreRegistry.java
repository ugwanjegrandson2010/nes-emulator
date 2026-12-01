package emu;

import emu.a26.A26Core;
import emu.dc.DcCore;
import emu.gb.GbCore;
import emu.gm.GmCore;
import emu.gba.GbaCore;
import emu.nds.NdsCore;
import emu.nes.NesCore;
import emu.pm.PmCore;
import emu.sg.SgCore;
import emu.sms.SmsCore;
import emu.snes.SnesCore;
import emu.vb.VbCore;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Maps ROM file extensions to emulation cores. Adding another system (Game Boy, SNES, ...) means
 * writing one {@link EmulatorCore} and registering it here; nothing in the UI changes.
 */
public final class CoreRegistry {

    public interface Factory {
        EmulatorCore create();
    }

    private static final Map<String, Factory> CORES = new LinkedHashMap<String, Factory>();
    private static final Map<String, String> DISPLAY_NAMES = new LinkedHashMap<String, String>();

    private CoreRegistry() {
    }

    public static void register(String extension, String displayName, Factory factory) {
        String key = extension.toLowerCase(Locale.US);
        CORES.put(key, factory);
        DISPLAY_NAMES.put(key, displayName);
    }

    static {
        register("nes", "NES / Famicom", new Factory() {
            @Override
            public EmulatorCore create() {
                return new NesCore();
            }
        });
        register("gb", "Game Boy", new Factory() {
            @Override
            public EmulatorCore create() {
                return new GbCore();
            }
        });
        register("gbc", "Game Boy Color", new Factory() {
            @Override
            public EmulatorCore create() {
                return new GbCore();
            }
        });
        register("gba", "Game Boy Advance", new Factory() {
            @Override
            public EmulatorCore create() {
                return new GbaCore();
            }
        });
        register("sfc", "Super Nintendo", new Factory() {
            @Override
            public EmulatorCore create() {
                return new SnesCore();
            }
        });
        register("smc", "Super Nintendo", new Factory() {
            @Override
            public EmulatorCore create() {
                return new SnesCore();
            }
        });
        register("nds", "Nintendo DS", new Factory() {
            @Override
            public EmulatorCore create() {
                return new NdsCore();
            }
        });
        register("ds", "Nintendo DS", new Factory() {
            @Override
            public EmulatorCore create() {
                return new NdsCore();
            }
        });
        register("win", "GameMaker 1.x", new Factory() {
            @Override
            public EmulatorCore create() {
                return new GmCore();
            }
        });
        register("vb", "Virtual Boy", new Factory() {
            @Override
            public EmulatorCore create() {
                return new VbCore();
            }
        });
        register("vboy", "Virtual Boy", new Factory() {
            @Override
            public EmulatorCore create() {
                return new VbCore();
            }
        });
        register("min", "Pokémon Mini", new Factory() {
            @Override
            public EmulatorCore create() {
                return new PmCore();
            }
        });
        register("gdi", "Dreamcast", new Factory() {
            @Override
            public EmulatorCore create() {
                return new DcCore();
            }
        });
        register("sms", "Sega Master System", new Factory() {
            @Override
            public EmulatorCore create() {
                return new SmsCore(false);
            }
        });
        register("gg", "Sega Game Gear", new Factory() {
            @Override
            public EmulatorCore create() {
                return new SmsCore(true);
            }
        });
        register("a26", "Atari 2600", new Factory() {
            @Override
            public EmulatorCore create() {
                return new A26Core();
            }
        });
        register("sg", "Sega SG-1000", new Factory() {
            @Override
            public EmulatorCore create() {
                return new SgCore();
            }
        });
    }

    /** Case-insensitive lookup by extension, without the dot. Returns null when unsupported. */
    public static EmulatorCore createFor(String extension) {
        Factory factory = CORES.get(extension.toLowerCase(Locale.US));
        return factory == null ? null : factory.create();
    }

    public static EmulatorCore createForFileName(String fileName) {
        String name = fileName.toLowerCase(Locale.US);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            return null;
        }
        return createFor(name.substring(dot + 1));
    }

    public static String coreNameFor(String extension) {
        return DISPLAY_NAMES.get(extension.toLowerCase(Locale.US));
    }

    public static String[] supportedExtensions() {
        return CORES.keySet().toArray(new String[0]);
    }

    public static boolean isSupported(String fileName) {
        return createForFileName(fileName) != null;
    }
}
