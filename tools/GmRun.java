import emu.gm.GmData;
import emu.gm.GmMachine;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;

/**
 * Runs a GameMaker: Studio 1.x data file headlessly and writes the last frame as a PNG.
 *
 * <pre>
 * javac -cp build/classes -d /tmp tools/GmRun.java
 * java -cp build/classes:/tmp GmRun data.win 120 frame.png
 * </pre>
 *
 * Prints the container summary, then either the frame output or the exact GML function/opcode the
 * runtime stopped on. Useful for measuring what a specific game still needs.
 */
public final class GmRun {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: GmRun <data.win> [frames] [out.png]");
            System.exit(2);
        }
        int frames = args.length > 1 ? Integer.parseInt(args[1]) : 60;
        String output = args.length > 2 ? args[2] : null;

        byte[] file = Files.readAllBytes(Paths.get(args[0]));
        GmData data = GmData.read(file);
        System.out.println("bytecode version : " + data.bytecodeVersion);
        System.out.println("rooms            : " + data.rooms.length);
        System.out.println("objects          : " + data.objects.length);
        System.out.println("sprites          : " + data.sprites.length);
        System.out.println("textures         : " + data.textures.length);
        System.out.println("code entries     : " + data.codes.length);
        System.out.println("functions        : " + data.functions.length);

        GmMachine machine = new GmMachine(data);
        System.out.println("frame size       : " + machine.width() + "x" + machine.height());
        machine.setKeys(0);
        for (int i = 0; i < frames; i++) {
            try {
                machine.stepFrame();
            } catch (RuntimeException e) {
                System.out.println("stopped at frame : " + i);
                System.out.println("reason           : " + e.getMessage());
                break;
            }
        }
        if (machine.lastError() == null) {
            System.out.println("ran              : " + frames + " frames, "
                    + machine.instances().size() + " instances");
        }
        Map<String, Integer> missing = machine.unsupportedFunctions();
        if (!missing.isEmpty()) {
            System.out.println("missing functions:");
            for (Map.Entry<String, Integer> entry : missing.entrySet()) {
                System.out.println("  " + entry.getKey() + " x" + entry.getValue());
            }
        }
        if (output != null) {
            BufferedImage image = new BufferedImage(machine.width(), machine.height(),
                    BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, machine.width(), machine.height(),
                    machine.framebuffer(), 0, machine.width());
            ImageIO.write(image, "png", new java.io.File(output));
            System.out.println("wrote            : " + output);
        }
    }
}
