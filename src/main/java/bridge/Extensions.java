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
    // Plugin data is not part of the installed SDK package. Host removal or
    // replacement of the launcher must never delete the user's extensions.
    private static final Path LIB = ROOT.resolve("lib");
    private static final Path DATA = dataRoot(ROOT);
    private static final Path STORE = DATA.resolve("extensions");
    private static final String FIJI = "https://sites.imagej.net/Fiji/";
    private static final String IMAGEJ = "https://repo.maven.apache.org/maven2/net/imagej/ij/1.54p/";
    private static final java.util.List<Extensions> ADAPTERS = adapters();
    private static java.util.List<Extensions> adapters() {
        var result = new java.util.ArrayList<Extensions>();
        result.add(new Extensions(KEY, null));
        try (var in = Extensions.class.getResourceAsStream("/imagej-filters.json")) {
            var filters = Main.JSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), AutoFilter[].class);
            for (var filter : filters) result.add(new Extensions(filter.id(), filter));
        } catch (IOException error) { throw new java.io.UncheckedIOException(error); }
        return java.util.List.copyOf(result);
    }
    final String id;
    final AutoFilter filter;
    private final String version;
    private final Path base, active;
    private Extensions(String id, AutoFilter filter) {
        this.id = id;
        this.filter = filter;
        this.version = filter == null ? "1.18.0" : "1.54p";
        this.base = STORE.resolve(id);
        this.active = base.resolve(version);
    }
    static Extensions find(String id) {
        return ADAPTERS.stream().filter(a -> a.id.equals(id)).findFirst()
                .orElseThrow(() -> new Main.Failure("unsupported", "未适配该扩展"));
    }
    private String official() { return filter == null ? FIJI : IMAGEJ; }
    private JsonObject declaration() throws IOException {
        return filter == null ? resource("/auto-threshold.json") : filter.declaration(id);
    }
    private void verify(Path path) {
        if (filter == null) Fiji.verify(path); else Fiji.runtime(path);
    }
    private void probe(Path path) throws IOException {
        verify(path);
        if (filter != null && !AutoFilter.discover(path).contains(filter))
            throw new IOException("菜单或双位深试算与适配目录不一致：" + id);
    }
    private String name() { return filter == null ? "Fiji Auto Threshold" : "ImageJ " + filter.type(); }
    private static Path dataRoot(Path root) {
        Path pkg = root.getParent();
        boolean installed = pkg != null && pkg.endsWith("installed/leeuwen.imagej-bridge");
        Path store = installed ? pkg.getParent().getParent() : root;
        String suffix = installed ? "leeuwen.imagej-bridge" : "";
        Path data = store.resolve("plugin-data").resolve(suffix);
        // Older installations keep their existing files in place, without a migration.
        Path legacy = store.resolve("provider-data").resolve(suffix);
        return !Files.exists(data, LinkOption.NOFOLLOW_LINKS) && Files.exists(legacy, LinkOption.NOFOLLOW_LINKS)
                ? legacy : data;
    }
    private static Path location() {
        try {
            return Path.of(Extensions.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toRealPath().getParent();
        } catch (Exception e) { throw new IllegalStateException("Cannot locate Bridge package", e); }
    }

    Path directory() { return directory(DATA); }
    private Path directory(Path data) {
        Path store = data.resolve("extensions"), parent = store.resolve(id), dir = parent.resolve(version);
        if (Files.isSymbolicLink(data.getParent()) || Files.isSymbolicLink(data) || Files.isSymbolicLink(store)
                || Files.isSymbolicLink(parent) || Files.isSymbolicLink(dir))
            throw new Main.Failure("security_violation", "扩展目录不允许符号链接");
        return dir;
    }
    private static JsonObject resource(String name) throws IOException {
        try (var in = Extensions.class.getResourceAsStream(name)) {
            return Main.JSON.fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
        }
    }

    private static JsonObject catalog(Extensions changed, boolean enabled) throws IOException {
        return buildCatalog(adapter -> adapter == changed ? enabled : adapter.state() == State.ENABLED);
    }
    private interface Selection { boolean include(Extensions adapter) throws IOException; }
    private static JsonObject buildCatalog(Selection selection) throws IOException {
        var m = resource("/manifest.json");
        var contributions = new com.google.gson.JsonArray();
        for (var adapter : ADAPTERS) {
            if (!selection.include(adapter)) continue;
            var ext = adapter.declaration();
            m.getAsJsonArray("commands").addAll(ext.getAsJsonArray("commands"));
            contributions.addAll(ext.getAsJsonArray("contributes"));
        }
        if (!contributions.isEmpty()) m.add("contributes", contributions);
        return m;
    }
    static JsonObject manifest() throws IOException { return catalog(null, false); }

    // Read only the enabled ids, never executable paths or metadata, from the
    // atomic SDK catalog. Actual command declarations come from this binary.
    private boolean published() throws IOException {
        Path path = ROOT.resolve("manifest.json");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
        try (var reader = Files.newBufferedReader(path)) {
            var m = Main.JSON.fromJson(reader, JsonObject.class);
            for (var cmd : m.getAsJsonArray("commands"))
                if (id.equals(Main.text(cmd.getAsJsonObject(), "id"))) return true;
            return false;
        }
    }

    private void publish(boolean enabled) throws IOException {
        Path tmp = Files.createTempFile(ROOT, ".catalog-", ".tmp");
        try {
            Files.writeString(tmp, Main.JSON.toJson(catalog(this, enabled)) + "\n");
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

    private void install(Plan plan) throws IOException, InterruptedException {
        directory();
        Files.createDirectories(base);
        Path stage = Files.createTempDirectory(base, ".stage-");
        boolean promoted = false;
        try {
            if (plan.site() != null && (filter == null || !plan.bundled())) {
                var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
                if (filter == null) fetch(client, stage.resolve(Fiji.PLUGIN), plan.plugin(), 18539, Fiji.PLUGIN_HASH);
                else fetch(client, stage.resolve(Fiji.RUNTIME), plan.runtime(), 2586953, Fiji.RUNTIME_HASH);
            } else if (filter == null) {
                Fiji.verify(plan.plugins(), plan.jars());
                Files.copy(plan.plugins().resolve(Fiji.PLUGIN), stage.resolve(Fiji.PLUGIN), LinkOption.NOFOLLOW_LINKS);
            }
            if (plan.jars() != null) {
                Fiji.runtime(plan.jars());
                Files.copy(plan.jars().resolve(Fiji.RUNTIME), stage.resolve(Fiji.RUNTIME), LinkOption.NOFOLLOW_LINKS);
            }
            probe(stage);
            if (Files.exists(active)) {
                probe(directory());
                publish(true);
                return;
            }
            Files.move(stage, active, ATOMIC_MOVE);
            promoted = true;
            try { publish(true); }
            catch (IOException | RuntimeException e) { Files.move(active, stage, ATOMIC_MOVE); promoted = false; throw e; }
        } finally { if (!promoted) clearFiles(stage); }
    }

    private void remove() throws IOException {
        directory();
        if (!Files.exists(active)) { publish(false); return; }
        Path backup = base.resolve(".remove-" + java.util.UUID.randomUUID());
        Files.move(active, backup, ATOMIC_MOVE);
        try { publish(false); }
        catch (IOException | RuntimeException e) { Files.move(backup, active, ATOMIC_MOVE); throw e; }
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

    State state() throws IOException {
        if (!Files.isDirectory(directory())) return State.ABSENT;
        try { verify(directory()); }
        catch (Main.Failure e) { return State.INVALID; }
        return published() ? State.ENABLED : State.DISABLED;
    }

    record Plan(Extensions adapter, Path plugins, Path jars, String site) {
        static Plan of(Extensions adapter, String mode, String input) throws IOException {
            if (input.isBlank() || input.codePoints().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("请填写有效更新站或选择离线文件");
            if (mode.equals("--site")) {
                String site = Extensions.site(input);
                // The standard ImageJ source is packaged. Only the optional Fiji plugin
                // or an explicitly selected alternative ImageJ site needs a download.
                Path jars = adapter.filter == null || site.equals(IMAGEJ) ? LIB : null;
                if (jars != null) Fiji.runtime(jars);
                return new Plan(adapter, null, jars, site);
            }
            if (!mode.equals("--offline")) throw new IllegalArgumentException("未指定更新源");
            Path path = Path.of(input).toAbsolutePath().normalize();
            if (Files.isSymbolicLink(path)) throw new IOException("请选择实际文件或目录，不支持符号链接");
            Path selected = null;
            if (!Files.isDirectory(path)) {
                String name = path.getFileName().toString();
                if (!name.equals(Fiji.PLUGIN) && !name.equals(Fiji.RUNTIME))
                    throw new IOException("未适配该文件，请选 " + Fiji.PLUGIN + " 或 " + Fiji.RUNTIME);
                selected = path;
                path = path.getParent();
            }
            if (adapter.filter != null) {
                if (selected != null && !selected.endsWith(Fiji.RUNTIME)) throw new IOException("此命令只需 " + Fiji.RUNTIME);
                Path jars = selected == null && Files.isDirectory(path.resolve("jars")) ? path.resolve("jars") : path;
                Fiji.runtime(jars);
                return new Plan(adapter, null, jars.toRealPath(), null);
            }
            Path plugins = path, jars = path;
            // Accept flat bundles and an explicitly selected Fiji tree, never walk unrelated files.
            if (!(Files.exists(path.resolve(Fiji.PLUGIN)) && Files.exists(path.resolve(Fiji.RUNTIME)))) {
                Path root = path.endsWith("plugins") || path.endsWith("jars") ? path.getParent() : path;
                if (Files.isDirectory(root.resolve("plugins")) || Files.isDirectory(root.resolve("jars"))) {
                    plugins = root.resolve("plugins");
                    jars = root.resolve("jars");
                }
            }
            if (selected != null && !selected.equals(plugins.resolve(Fiji.PLUGIN)) && !selected.equals(jars.resolve(Fiji.RUNTIME)))
                throw new IOException("所选文件不在适配目录中");
            if (!Files.exists(jars.resolve(Fiji.RUNTIME), LinkOption.NOFOLLOW_LINKS)
                    && (selected == null || !selected.endsWith(Fiji.RUNTIME))) jars = LIB;
            Fiji.verify(plugins, jars);
            return new Plan(adapter, plugins.toRealPath(), jars.toRealPath(), null);
        }
        String plugin() { return site != null ? site + "plugins/" + Fiji.PLUGIN + "-20230114120435" : plugins.resolve(Fiji.PLUGIN).toString(); }
        boolean bundled() { return LIB.equals(jars); }
        String runtime() {
            if (bundled()) return "Bridge 内置  ·  " + Fiji.RUNTIME;
            if (jars != null) return jars.resolve(Fiji.RUNTIME).toString();
            return site + "jars/" + Fiji.RUNTIME + "-20250219110715";
        }
        String describe() {
            String first = adapter.filter == null ? "Fiji Auto Threshold 1.18.0  ·  GPL-3.0-or-later\n" + plugin() + "\nSHA-256  " + Fiji.PLUGIN_HASH
                    : adapter.name() + " · 安装前验证原版菜单、接口及 Gray8/16 试算";
            return first + "\n\nImageJ 1.54p  ·  公有领域（上游声明）\n" + runtime() + "\nSHA-256  " + Fiji.RUNTIME_HASH
                    + "\n\n安装到：" + adapter.directory() + "\n仅核对完整性，不代表发布者签名或许可审查。";
        }
    }
    // Structured response used only by the plugin's native manager, not SDK stdout.
    private JsonObject managerState() throws IOException {
        JsonObject status = new JsonObject();
        var ext = declaration();
        var spec = ext.getAsJsonArray("commands").get(0).getAsJsonObject();
        if (!id.equals(Main.text(spec, "id"))) throw new IOException("适配声明不匹配");
        status.addProperty("java", Runtime.version().feature());
        status.addProperty("id", id);
        String label = Main.text(ext.getAsJsonArray("contributes").get(0).getAsJsonObject(), "title");
        status.addProperty("name", label);
        status.addProperty("version", version);
        status.addProperty("route", (filter == null ? "处理 → 阈值与分割 → " : filter.transform() ? "处理 → 变换 → " : "处理 → 滤波 → ") + label);
        status.addProperty("official_site", official());
        status.addProperty("license", filter == null ? "GPL-3.0-or-later" : "公有领域（上游声明）");
        status.addProperty("formats", "单帧 Gray8 / Gray16 · 最大 128 MiB · 支持预览与矩形 ROI");
        var methods = new com.google.gson.JsonArray();
        for (var option : spec.getAsJsonArray("params").get(0).getAsJsonObject().getAsJsonObject("kind").getAsJsonArray("options")) {
            String value = option.getAsString();
            methods.add(filter == null ? value : filter.methodLabel(value));
        }
        status.add("methods", methods);
        status.addProperty("state", state().name());
        status.addProperty("directory", directory().toString());
        status.addProperty("plugin", filter == null ? Fiji.PLUGIN : "");
        status.addProperty("runtime", Fiji.RUNTIME);
        status.add("keywords", ext.getAsJsonArray("contributes").get(0).getAsJsonObject().get("keywords"));
        return status;
    }

    static void manage(String[] args) throws IOException {
        // Called only by the package installer, before publishing the staged copy.
        if (args.length == 2 && args[0].equals("restore-catalog")) {
            Path previous = Path.of(args[1]).toRealPath();
            Path manifest = previous.resolve("manifest.json");
            if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) || Files.size(manifest) > Main.LIMIT)
                throw new IOException("无效的旧版插件清单");
            Set<String> ids = new java.util.HashSet<>();
            try (var reader = Files.newBufferedReader(manifest)) {
                var old = Main.JSON.fromJson(reader, JsonObject.class);
                if (!Main.text(resource("/manifest.json"), "id").equals(Main.text(old, "id")))
                    throw new IOException("旧包标识不匹配");
                for (var c : old.getAsJsonArray("commands")) ids.add(Main.text(c.getAsJsonObject(), "id"));
            }
            Path data = dataRoot(previous);
            System.out.println(buildCatalog(adapter -> {
                if (!ids.contains(adapter.id)) return false;
                try { adapter.probe(adapter.directory(data)); }
                catch (IOException | Main.Failure unavailable) {
                    System.err.println("跳过不可用的扩展：" + adapter.id);
                    return false;
                }
                return true;
            }));
            return;
        }
        if (args.length == 2 && args[0].equals("discover")) {
            var path = Path.of(args[1]);
            if (Files.isDirectory(path.resolve("jars"))) path = path.resolve("jars");
            System.out.println(new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(AutoFilter.discover(path)));
            return;
        }
        // The adapter list is local to the backend, distinct from installed SDK commands.
        if (Arrays.equals(args, new String[]{"catalog"})) {
            var adapters = new com.google.gson.JsonArray();
            for (var adapter : ADAPTERS) adapters.add(adapter.managerState());
            System.out.println(adapters);
            return;
        }
        if (Arrays.equals(args, new String[]{"--manager-state"})) {
            System.out.println(find(KEY).managerState());
            return;
        }
        if (Arrays.equals(args, new String[]{"status"})) {
            System.out.println(manifest());
            for (var adapter : ADAPTERS) System.err.println(adapter.id + ": " + adapter.state());
            return;
        }
        if (args.length < 2)
            throw new IllegalArgumentException("catalog | status | plan/install ID [--site URL|--offline DIR] | enable/disable/remove ID (changes require --confirm)");
        Extensions adapter = find(args[1]);
        String action = args[0];
        Plan plan = null;
        if (action.equals("plan") || action.equals("install")) {
            int length = args.length - (action.equals("install") ? 1 : 0);
            if (length == 2) plan = Plan.of(adapter, "--site", adapter.official());
            else if (length == 4) plan = Plan.of(adapter, args[2], args[3]);
            else throw new IllegalArgumentException("请使用默认官方源、--site HTTPS 或 --offline 文件");
            System.out.println(plan.describe());
            if (action.equals("plan")) return;
        } else if (args.length != 3 || !Set.of("enable", "disable", "remove").contains(action)) {
            throw new IllegalArgumentException("Unknown Bridge operation");
        }
        if (!"--confirm".equals(args[args.length - 1])) throw new IllegalArgumentException("需要 --confirm");
        adapter.change(action, plan);
        System.out.println(action + ": " + adapter.id);
    }

    void change(String action, Plan plan) throws IOException {
        directory();
        Files.createDirectories(DATA);
        try (var channel = java.nio.channels.FileChannel.open(DATA.resolve(".manage.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Another Bridge management operation is running");
            switch (action) {
                case "install" -> install(plan);
                case "enable" -> { probe(directory()); publish(true); }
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
