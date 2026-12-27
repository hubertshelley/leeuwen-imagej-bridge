package bridge;

import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.util.Set;
import static bridge.Main.*;

/** SDK adapter. Fiji owns both the threshold calculation and the pixel mapping. */
final class Threshold {
    private static void require(boolean ok) {
        if (!ok) throw new Failure("invalid_input", "图像元数据、参数或选区无效");
    }

    static JsonObject apply(JsonObject req, Job job, Extensions adapter) throws IOException {
        Path home = adapter.directory();
        AutoFilter filter = adapter.filter;
        job.check();
        text(req, "task_id");
        JsonObject params = req.has("params") ? req.getAsJsonObject("params") : new JsonObject();
        require(Set.of("method").containsAll(params.keySet()));
        String method = params.has("method") ? text(params, "method") : (filter == null ? "Otsu" : filter.args().get(0));
        require(filter == null ? Set.of("Otsu", "Triangle", "Mean", "Yen").contains(method) : filter.args().contains(method));
        JsonArray artifacts = req.getAsJsonArray("artifacts");
        require(artifacts.size() == 1);
        JsonObject input = artifacts.get(0).getAsJsonObject();
        require(text(input, "kind").equals("raw_frame") && text(input, "role").equals("input"));
        JsonObject meta = input.getAsJsonObject("frame");
        int bpp = switch (text(meta, "format")) {
            case "gray8" -> 1;
            case "gray16" -> 2;
            default -> throw new Failure("unsupported", "仅支持 Gray8 / Gray16");
        };
        require(new JsonPrimitive(false).equals(meta.get("color")) && new JsonPrimitive(false).equals(meta.get("has_alpha")));
        int w = Math.toIntExact(number(meta.get("width")));
        int h = Math.toIntExact(number(meta.get("height")));
        require(w > 0 && h > 0);
        long size = (long) w * h * bpp;
        if (size > 128L * 1024 * 1024 || size > number(req.get("budget_bytes")))
            throw new Failure("budget_exceeded", "超过图像预算或 128 MiB 上限");
        require(number(input.get("byte_len")) == size);
        int[] r = {0, 0, w, h};
        if (req.has("roi") && !req.get("roi").isJsonNull()) {
            JsonArray roi = req.getAsJsonArray("roi");
            require(roi.size() == 4);
            for (int i = 0; i < 4; i++) r[i] = Math.toIntExact(number(roi.get(i)));
            require(r[0] < r[2] && r[2] <= w && r[1] < r[3] && r[3] <= h);
        }
        Path dir = Path.of(text(req, "task_dir")).toRealPath();
        // Only a flat input file in the host-created task directory is accepted.
        String name = text(input, "path");
        if (!name.matches("[a-zA-Z0-9_-][a-zA-Z0-9_.-]*") || !Files.isRegularFile(dir.resolve(name), LinkOption.NOFOLLOW_LINKS))
            throw new Failure("security_violation", "不允许的输入路径");
        byte[] bytes = new byte[(int)size];
        try (var stream = Files.newInputStream(dir.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
            require(stream.readNBytes(bytes, 0, bytes.length) == size && stream.read() == -1);
        }
        if (input.has("sha256") && !Fiji.sha(bytes).equals(text(input, "sha256")))
            throw new Failure("security_violation", "输入摘要不匹配");

        int width = r[2] - r[0], height = r[3] - r[1];
        Object plane = bpp == 1 ? new byte[width * height] : new short[width * height];
        ByteBuffer raw = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < height; y++) {
            job.check();
            raw.position(((y + r[1]) * w + r[0]) * bpp);
            if (plane instanceof byte[] p) raw.get(p, y * width, width);
            else raw.asShortBuffer().get((short[]) plane, y * width, width);
        }
        Integer threshold = null;
        if (filter == null) threshold = Fiji.execute(home, width, height, plane, method);
        else filter.execute(home, width, height, plane, method);
        for (int y = 0; y < height; y++) {
            job.check();
            raw.position(((y + r[1]) * w + r[0]) * bpp);
            if (plane instanceof byte[] p) raw.put(p, y * width, width);
            else raw.asShortBuffer().put((short[]) plane, y * width, width);
        }
        JsonObject output = new JsonObject();
        output.addProperty("role", "output");
        output.addProperty("kind", "raw_frame");
        output.addProperty("path", "output.raw");
        output.addProperty("byte_len", size);
        output.addProperty("sha256", Fiji.sha(bytes));
        output.add("frame", meta);
        JsonObject details = new JsonObject();
        details.addProperty("plugin", filter == null ? Fiji.ENTRY : filter.type());
        details.addProperty("plugin_sha256", filter == null ? Fiji.PLUGIN_HASH : Fiji.RUNTIME_HASH);
        details.addProperty("method", method);
        if (threshold != null) details.addProperty("threshold", threshold);
        JsonObject result = new JsonObject();
        JsonArray files = new JsonArray();
        files.add(output);
        result.add("artifacts", files);
        result.add("metadata", details);
        result.addProperty("summary", filter != null ? "ImageJ " + filter.type() + " · " + method : "Fiji Auto Threshold · " + method + " · 阈值 " + threshold);
        job.check();
        Path dest = dir.resolve("output.raw");
        try (var sink = Files.newOutputStream(dest, StandardOpenOption.CREATE_NEW)) {
            sink.write(bytes);
            job.check();
        }
        return result;
    }
}
