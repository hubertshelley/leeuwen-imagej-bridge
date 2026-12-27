package bridge;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import static bridge.Main.Failure;

/** Only these two releases from the official repositories are admitted. No classpath scan. */
final class Fiji {
    static final String PLUGIN = "Auto_Threshold-1.18.0.jar";
    static final String RUNTIME = "ij-1.54p.jar";
    static final String ENTRY = "fiji.threshold.Auto_Threshold";
    static final String PLUGIN_HASH = "cd13304b65d5451bf873c3263b74e71736ee0d32cfe4a848732857bd1bb5c606";
    static final String RUNTIME_HASH = "2e1a09961dfb41cee66ddc821b2577a41a072566ce45a49bae69267099741e20";

    static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static URL checked(Path home, String name, long size, String hash) {
        try {
            if (Files.isSymbolicLink(home) || Files.isSymbolicLink(home.resolve(name)))
                throw new Failure("security_violation", "扩展不允许符号链接");
            Path file = home.resolve(name).toRealPath();
            if (!file.startsWith(home.toRealPath()) || !Files.isRegularFile(file) || Files.size(file) != size
                    || !sha(Files.readAllBytes(file)).equals(hash))
                throw new Failure("security_violation", "Fiji 文件校验失败：" + name);
            return file.toUri().toURL();
        } catch (IOException e) {
            throw new Failure("unsupported", "Fiji 缺少原版文件：" + name);
        }
    }

    static URL runtime(Path home) { return checked(home, RUNTIME, 2586953, RUNTIME_HASH); }
    static URL[] verify(Path home) { return verify(home, home); }
    static URL[] verify(Path plugins, Path jars) {
        return new URL[] { checked(plugins, PLUGIN, 18539, PLUGIN_HASH), runtime(jars) };
    }

    // Auto_Threshold.exec mutates the caller-owned byte[] or short[] in place.
    static int execute(Path home, int width, int height, Object pixels, String method) {
        try (var loader = new URLClassLoader(verify(home), ClassLoader.getPlatformClassLoader())) {
            Class<?> ip = loader.loadClass("ij.process.ImageProcessor");
            Class<?> processor = loader.loadClass(pixels instanceof byte[] ? "ij.process.ByteProcessor" : "ij.process.ShortProcessor");
            Object plane = processor.getConstructor(int.class, int.class, pixels.getClass(), java.awt.image.ColorModel.class)
                    .newInstance(width, height, pixels, null);
            Class<?> image = loader.loadClass("ij.ImagePlus");
            Object input = image.getConstructor(String.class, ip).newInstance("input", plane);
            Class<?> plugin = loader.loadClass(ENTRY);
            Object[] result = (Object[]) plugin.getMethod("exec", image, String.class, boolean.class, boolean.class,
                    boolean.class, boolean.class, boolean.class, boolean.class)
                    .invoke(plugin.getConstructor().newInstance(), input, method, false, false, true, false, false, false);
            if (result == null || result[1] != input || (int)result[0] < 0)
                throw new Failure("failed", "Fiji Auto Threshold 未返回有效阈值");
            return (int) result[0];
        } catch (ReflectiveOperationException | IOException | LinkageError e) {
            throw new Failure("failed", "无法执行 Fiji Auto Threshold 1.18.0：" + e.getClass().getSimpleName());
        }
    }
}
