package bridge;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Adapter for deterministic, in-place ImageJ PlugInFilters. No user-supplied class names. */
record AutoFilter(String type, String title, List<String> args, List<String> keywords) {
    private static final Pattern MENU = Pattern.compile("^\\w+=\"([^\"]+)\",ij\\.plugin\\.filter\\.(\\w+)\\(\"(\\w+)\"\\)\\s*$");

    // Build the offline index from the pinned runtime. Only reviewed filter families
    // may be loaded; menu labels and method arguments come from IJ_Props.txt.
    record Family(String id, String title, List<String> aliases) {}
    private static final Map<String,Family> FAMILIES = Map.of(
        "Shadows", new Family("ij.shadows", "方向阴影", List.of("阴影", "浮雕", "方向增强")),
        "ImageMath", new Family("ij.math", "灰度数学变换", List.of("对数", "指数", "平方", "平方根", "开方", "Image Math")),
        "Transformer", new Family("ij.flip", "水平与垂直翻转", List.of("水平翻转", "垂直翻转", "镜像", "Flip")));

    String id() { return FAMILIES.get(type).id(); }

    static List<AutoFilter> discover(Path home) throws IOException {
        var url = Fiji.runtime(home);
        var menus = new LinkedHashMap<String,LinkedHashMap<String,String>>();
        try (var jar = new JarFile(home.resolve(Fiji.RUNTIME).toFile())) {
            var menu = jar.getJarEntry("IJ_Props.txt");
            if (menu == null) throw new IOException("ImageJ 缺少菜单声明");
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    jar.getInputStream(menu), java.nio.charset.StandardCharsets.ISO_8859_1))) {
                for (String line; (line = reader.readLine()) != null;) {
                    var m = MENU.matcher(line);
                    if (!m.matches() || m.group(1).contains("...")) continue;
                    String type = m.group(2), arg = m.group(3);
                    if (!FAMILIES.containsKey(type) || Set.of("demo", "macro", "nan", "abs", "reciprocal", "right", "left").contains(arg)) continue;
                    menus.computeIfAbsent(type, k -> new LinkedHashMap<>()).put(arg, m.group(1));
                }
            }
        }
        List<AutoFilter> result = new ArrayList<>();
        try (var loader = new URLClassLoader(new java.net.URL[]{url}, ClassLoader.getPlatformClassLoader())) {
            for (var entry : menus.entrySet()) {
                String type = entry.getKey();
                Family family = FAMILIES.get(type);
                var terms = new LinkedHashSet<>(family.aliases());
                var methods = new ArrayList<String>();
                var candidate = new AutoFilter(type, family.title(), methods, List.of());
                for (var item : entry.getValue().entrySet()) {
                    methods.add(item.getKey());
                    try { candidate.testMethod(loader, item.getKey()); }
                    catch (IOException unsupported) { methods.remove(methods.size()-1); continue; }
                    terms.add(item.getValue());
                }
                if (!methods.isEmpty()) result.add(new AutoFilter(type, family.title(), List.copyOf(methods), List.copyOf(terms)));
            }
        }
        result.sort(Comparator.comparing(AutoFilter::id));
        return result;
    }

    private String className() { return "ij.plugin.filter." + type; }

    private static final Map<String, String> LABELS = Map.ofEntries(
            Map.entry("fliph", "水平翻转"), Map.entry("flipv", "垂直翻转"),
            Map.entry("log", "对数"), Map.entry("exp", "指数"),
            Map.entry("sqr", "平方"), Map.entry("sqrt", "平方根"),
            Map.entry("north", "北"), Map.entry("northeast", "东北"),
            Map.entry("east", "东"), Map.entry("southeast", "东南"),
            Map.entry("south", "南"), Map.entry("southwest", "西南"),
            Map.entry("west", "西"), Map.entry("northwest", "西北"));
    String methodLabel(String arg) { return LABELS.getOrDefault(arg, arg); }
    boolean transform() { return type.equals("Transformer") || type.equals("ImageMath"); }
    JsonObject declaration(String id) {
        String name = "ImageJ · " + title;
        var param = Map.of("key", "method", "label", "操作", "description", type,
                "kind", Map.of("type", "enum", "options", args, "default", 0));
        var command = Map.of("id", id, "title", name, "group", transform() ? "ImageJ / 变换" : "ImageJ / 滤波", "description",
                "ImageJ 1.54p · " + type + " · 矩形范围独立处理，范围外不变。",
                "capability", "image_filter", "input_formats", List.of("gray8", "gray16"),
                "output_kind", "frame", "supports_roi", true, "supports_preview", true, "params", List.of(param));
        var terms = new LinkedHashSet<>(keywords);
        terms.addAll(args);
        var labels = new LinkedHashMap<String, String>();
        for (var arg : args) labels.put(arg, methodLabel(arg));
        var contribution = Map.of("command", id, "title", title, "order", 140, "keywords", terms,
                "option_labels", Map.of("method", labels),
                "locations", List.of(transform() ? "process.transform" : "process.filters", "canvas.context", "canvas.roi.context", "toolbar.tools", "inspector.analysis"));
        return Main.JSON.toJsonTree(Map.of("commands", List.of(command), "contributes", List.of(contribution))).getAsJsonObject();
    }

    private void testMethod(ClassLoader loader, String arg) throws IOException {
        byte[] bytes = new byte[63];
        short[] words = new short[63];
        for (int i=0; i<63; i++) {
            bytes[i]=(byte)(i*13+3);
            words[i]=(short)(i*1291+1);
        }
        var a=bytes.clone();
        var b=words.clone();
        run(loader,9,7,bytes,arg);
        run(loader,9,7,words,arg);
        if (Arrays.equals(a,bytes) || Arrays.equals(b,words)) throw new IOException("滤镜试算无有效变化：" + arg);
    }

    void execute(Path home, int width, int height, Object pixels, String method) throws IOException {
        try (var loader = new URLClassLoader(new java.net.URL[]{Fiji.runtime(home)}, ClassLoader.getPlatformClassLoader())) {
            run(loader,width,height,pixels,method);
        }
    }
    private void run(ClassLoader loader, int w, int h, Object pixels, String method) throws IOException {
        if (!args.contains(method)) throw new IOException("不支持此方法");
        try {
            Class<?> api = loader.loadClass("ij.plugin.filter.PlugInFilter");
            Class<?> ip = loader.loadClass("ij.process.ImageProcessor");
            Class<?> image = loader.loadClass("ij.ImagePlus");
            boolean gray8 = pixels instanceof byte[];
            Object processor = loader.loadClass(gray8 ? "ij.process.ByteProcessor" : "ij.process.ShortProcessor")
                    .getConstructor(int.class, int.class, pixels.getClass(), java.awt.image.ColorModel.class)
                    .newInstance(w,h,pixels,null);
            Object input = image.getConstructor(String.class,ip).newInstance("input",processor);
            Object plugin = loader.loadClass(className()).asSubclass(api).getConstructor().newInstance();
            int flags = (int)api.getMethod("setup",String.class,image).invoke(plugin,method,input);
            if ((flags & api.getField(gray8 ? "DOES_8G" : "DOES_16").getInt(null)) == 0 || (flags & api.getField("DONE").getInt(null)) != 0)
                throw new IOException("ImageJ 拒绝当前输入");
            api.getMethod("run",ip).invoke(plugin,processor);
            if (image.getMethod("getProcessor").invoke(input) != processor || ip.getMethod("getPixels").invoke(processor) != pixels
                    || (int)ip.getMethod("getWidth").invoke(processor)!=w || (int)ip.getMethod("getHeight").invoke(processor)!=h)
                throw new IOException("非原位滤镜或输出尺寸已改变");
        } catch (ReflectiveOperationException | LinkageError | ClassCastException ex) {
            throw new IOException("无法以无界面模式运行 " + type + ": " + method, ex);
        }
    }
}
