import fiji.threshold.Auto_Threshold;
import ij.ImagePlus;
import ij.process.*;
import ij.plugin.filter.*;
import java.nio.*;
import java.nio.file.*;

// Independent reference: direct, typed call to the original Fiji plugin, no Bridge classes.
class FijiReference {
    public static void main(String[] args) throws Exception {
        int w = Integer.parseInt(args[0]), h = Integer.parseInt(args[1]);
        byte[] raw = Files.readAllBytes(Path.of(args[2]));
        ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        ImageProcessor ip;
        if (raw.length == w*h) ip = new ByteProcessor(w, h, raw, null);
        else {
            short[] words = new short[w*h];
            buffer.asShortBuffer().get(words);
            ip = new ShortProcessor(w, h, words, null);
        }
        ImagePlus image = new ImagePlus("reference", ip);
        if (args[5].equals("fiji.auto_threshold")) {
            Object[] result = new Auto_Threshold().exec(image, args[3], false, false, true, false, false, false);
            System.out.println(result[0]);
        } else {
            PlugInFilter filter = switch (args[5]) {
                case "ij.math" -> new ImageMath();
                case "ij.flip" -> new Transformer();
                case "ij.shadows" -> new Shadows();
                default -> throw new IllegalArgumentException(args[5]);
            };
            filter.setup(args[3], image);
            filter.run(ip);
        }
        if (ip.getPixels() instanceof short[] words) buffer.asShortBuffer().put(words);
        Files.write(Path.of(args[4]), raw);
    }
}
