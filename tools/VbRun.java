import emu.vb.VbCore;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Headless helper: run a Virtual Boy image for N frames and write the mono framebuffer to a PNG.
 *
 * <pre>
 * javac -cp build/classes -d /tmp tools/VbRun.java
 * java -cp build/classes:/tmp VbRun game.vb 120 vb-frame.png
 * </pre>
 */
public final class VbRun {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.out.println("usage: VbRun <rom.vb> <out.png> [frames]");
            return;
        }
        byte[] rom = Files.readAllBytes(Paths.get(args[0]));
        int frames = args.length > 2 ? Integer.parseInt(args[2]) : 120;

        VbCore core = new VbCore();
        core.loadRom(rom);
        long start = System.currentTimeMillis();
        for (int i = 0; i < frames; i++) {
            core.stepFrame();
        }
        long millis = Math.max(1, System.currentTimeMillis() - start);

        int width = core.width();
        int height = core.height();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, core.framebuffer(), 0, width);
        ImageIO.write(image, "png", new File(args[1]));

        System.out.printf("%s: %d frames in %d ms (%.1f fps), %dx%d%n",
                args[0], frames, millis, frames * 1000.0 / millis, width, height);
    }
}
