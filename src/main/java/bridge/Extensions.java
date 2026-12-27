package bridge;

import com.google.gson.JsonObject;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import static java.nio.file.StandardCopyOption.*;

/** Only the Bridge owns the extension catalog. Management is never a task operation. */
final class Extensions {
    static final String KEY = "fiji.auto_threshold";
    private static final Path ROOT = location();
    // Provider data is not part of the installed SDK package. Host removal or
    // replacement of the launcher must never delete the user's extensions.
    private static final Path DATA = dataRoot();
    private static final Path STORE = DATA.resolve("extensions");
    private static final Path BASE = STORE.resolve(KEY);
    private static final Path ACTIVE = BASE.resolve("1.18.0");
    private static Path dataRoot() {
        Path pkg = ROOT.getParent();
        if (pkg != null && pkg.endsWith("installed/leeuwen.imagej-bridge"))
            return pkg.getParent().getParent().resolve("provider-data/leeuwen.imagej-bridge");
        return ROOT.resolve("provider-data");
    }

    private static Path location() {
        try {
            return Path.of(Extensions.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toRealPath().getParent();
        } catch (Exception e) { throw new IllegalStateException("Cannot locate Bridge package", e); }
    }

    static Path directory() {
        if (Files.isSymbolicLink(DATA.getParent()) || Files.isSymbolicLink(DATA) || Files.isSymbolicLink(STORE) || Files.isSymbolicLink(BASE) || Files.isSymbolicLink(ACTIVE))
            throw new Main.Failure("security_violation", "扩展目录不允许符号链接");
        return ACTIVE;
    }

    private static JsonObject resource(String name) throws IOException {
        try (var in = Extensions.class.getResourceAsStream(name)) {
            return Main.JSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
        }
    }

    private static JsonObject catalog(boolean installed) throws IOException {
        var m = resource("/manifest.json");
        if (installed) {
            var ext = resource("/auto-threshold.json");
            m.add("commands", ext.get("commands"));
            m.add("contributes", ext.get("contributes"));
        }
        return m;
    }

    static JsonObject manifest() throws IOException {
        if (!Files.isDirectory(directory()) || !published()) return catalog(false);
        try {
            Fiji.verify(directory());
            return catalog(true);
        } catch (Main.Failure unavailable) {
            System.err.println(unavailable.getMessage());
            return catalog(false);
        }
    }

    // Read only the enabled ids, never executable paths or metadata, from the
    // atomic SDK catalog. Actual command declarations come from this binary.
    private static boolean published() throws IOException {
        Path path = ROOT.resolve("manifest.json");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var reader = Files.newBufferedReader(path)) {
            var m = Main.JSON.fromJson(reader, JsonObject.class);
            for (var cmd : m.getAsJsonArray("commands"))
                if (KEY.equals(Main.text(cmd.getAsJsonObject(), "id"))) return true;
            return false;
        }
    }

    private static void publish(boolean enabled) throws IOException {
        Path tmp = Files.createTempFile(ROOT, ".catalog-", ".tmp");
        try {
            Files.writeString(tmp, Main.JSON.toJson(catalog(enabled)) + "\n");
            Files.move(tmp, ROOT.resolve("manifest.json"), ATOMIC_MOVE, REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static void fetch(HttpClient client, Path target, String url, int size, String digest)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var in = response.body()) {
            if (response.statusCode() != 200) throw new IOException("Download HTTP " + response.statusCode());
            byte[] data = in.readNBytes(size + 1);
            if (data.length != size || !Fiji.sha(data).equals(digest)) throw new IOException("SHA-256 mismatch: " + url);
            Files.write(target, data, StandardOpenOption.CREATE_NEW);
        }
    }

    private static void clearFiles(Path dir) throws IOException {
        // Only remove known Bridge-managed files, never recurse into arbitrary directories.
        Files.deleteIfExists(dir.resolve(Fiji.PLUGIN));
        Files.deleteIfExists(dir.resolve(Fiji.RUNTIME));
        Files.deleteIfExists(dir);
    }

    private static void install(Plan plan) throws IOException, InterruptedException {
        directory();
        Files.createDirectories(BASE);
        Path stage = Files.createTempDirectory(BASE, ".stage-");
        boolean promoted = false;
        try {
            Path source = plan.source();
            if (source == null) {
                var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
                fetch(client, stage.resolve(Fiji.PLUGIN), plan.plugin(), 18539, Fiji.PLUGIN_HASH);
                fetch(client, stage.resolve(Fiji.RUNTIME), plan.runtime(), 2586953, Fiji.RUNTIME_HASH);
            } else {
                Fiji.verify(source);
                for (String name : new String[]{Fiji.PLUGIN, Fiji.RUNTIME}) Files.copy(source.resolve(name), stage.resolve(name));
            }
            Fiji.verify(stage);
            if (Files.exists(ACTIVE)) {
                Fiji.verify(directory());
                publish(true);
                return;
            }
            Files.move(stage, ACTIVE, ATOMIC_MOVE);
            promoted = true;
            try { publish(true); }
            catch (IOException e) { Files.move(ACTIVE, stage, ATOMIC_MOVE); promoted = false; throw e; }
        } finally { if (!promoted) clearFiles(stage); }
    }

    private static void remove() throws IOException {
        directory();
        if (!Files.exists(ACTIVE)) { publish(false); return; }
        Path backup = BASE.resolve(".remove-" + java.util.UUID.randomUUID());
        Files.move(ACTIVE, backup, ATOMIC_MOVE);
        try { publish(false); }
        catch (IOException e) { Files.move(backup, ACTIVE, ATOMIC_MOVE); throw e; }
        clearFiles(backup);
    }

    static String site(String raw) {
        URI uri = URI.create(raw);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getQuery() != null || uri.getFragment() != null || !uri.normalize().equals(uri))
            throw new IllegalArgumentException("需要不含凭据、查询或片段的 HTTPS 更新站");
        return raw.endsWith("/") ? raw : raw + "/";
    }

    enum State { ABSENT, DISABLED, ENABLED, INVALID }

    static State state() throws IOException {
        if (!Files.isDirectory(directory())) return State.ABSENT;
        try { Fiji.verify(directory()); }
        catch (Main.Failure e) { return State.INVALID; }
        return published() ? State.ENABLED : State.DISABLED;
    }

    record Plan(Path source, String site) {
        static Plan of(String mode, String input) throws IOException {
            if (input.isBlank()) throw new IllegalArgumentException("请填写更新站或选择离线目录");
            if (mode.equals("--site")) return new Plan(null, Extensions.site(input));
            if (mode.equals("--offline")) {
                Path dir = Path.of(input).toRealPath();
                if (!Files.isDirectory(dir)) throw new IOException("请选择离线目录");
                return new Plan(dir, null);
            }
            throw new IllegalArgumentException("未指定更新源");
        }
        String plugin() { return source == null ? site + "plugins/" + Fiji.PLUGIN + "-20230114120435" : source.resolve(Fiji.PLUGIN).toString(); }
        String runtime() { return source == null ? site + "jars/" + Fiji.RUNTIME + "-20250219110715" : source.resolve(Fiji.RUNTIME).toString(); }
        String describe() {
            return "Fiji Auto Threshold 1.18.0  ·  GPL-3.0-or-later\n" + plugin() + "\nSHA-256  " + Fiji.PLUGIN_HASH
                    + "\n\n依赖：ImageJ 1.54p  ·  公有领域（上游声明）\n" + runtime() + "\nSHA-256  " + Fiji.RUNTIME_HASH
                    + "\n\n安装到：" + directory() + "\n仅核对完整性，不代表发布者签名或许可审查。";
        }
    }

    // Structured response used only by the provider's native manager, not SDK stdout.
    private static JsonObject managerState() throws IOException {
        JsonObject status = new JsonObject();
        status.addProperty("java", Runtime.version().feature());
        status.addProperty("state", state().name());
        status.addProperty("directory", directory().toString());
        status.addProperty("plugin", Fiji.PLUGIN);
        status.addProperty("runtime", Fiji.RUNTIME);
        return status;
    }

    static void manage(String[] args) throws IOException {
        if (Arrays.equals(args, new String[]{"--manager-state"})) {
            System.out.println(managerState());
            return;
        }
        if (Arrays.equals(args, new String[]{"status"})) {
            System.out.println(manifest());
            System.err.println(KEY + ": " + state().name().toLowerCase(java.util.Locale.ROOT));
            return;
        }
        if (args.length < 2 || !KEY.equals(args[1]))
            throw new IllegalArgumentException("status | plan/install fiji.auto_threshold --site URL|--offline DIR | enable/disable/remove fiji.auto_threshold (changes require --confirm)");
        String action = args[0];
        Plan plan = null;
        if (action.equals("plan") || action.equals("install")) {
            if (args.length != (action.equals("plan") ? 4 : 5)) throw new IllegalArgumentException("请明确指定 --site HTTPS 或 --offline DIR");
            plan = Plan.of(args[2], args[3]);
            System.out.println(plan.describe());
            if (action.equals("plan")) return;
        } else if (args.length != 3 || !Set.of("enable", "disable", "remove").contains(action)) {
            throw new IllegalArgumentException("Unknown Bridge operation");
        }
        if (!"--confirm".equals(args[args.length - 1])) throw new IllegalArgumentException("需要 --confirm");
        change(action, plan);
        System.out.println(action + ": " + KEY);
    }

    static void change(String action, Plan plan) throws IOException {
        directory();
        Files.createDirectories(DATA);
        try (var channel = java.nio.channels.FileChannel.open(DATA.resolve(".manage.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Another Bridge management operation is running");
            switch (action) {
                case "install" -> install(plan);
                case "enable" -> { Fiji.verify(directory()); publish(true); }
                case "disable" -> publish(false);
                case "remove" -> remove();
                default -> throw new IllegalArgumentException("Unknown Bridge operation");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted", e);
        }
    }
}
