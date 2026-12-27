package bridge;

import com.google.gson.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** SDK v1: stdin stays responsive to cancel while ImageJ runs on a single worker. */
public final class Main {
    static final int LIMIT = 4 * 1024 * 1024;
    static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).disableHtmlEscaping().create();
    private final JsonObject manifest;
    private final JsonArray commands;
    private final AtomicReference<Job> active = new AtomicReference<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final PrintStream out = new PrintStream(System.out, true, StandardCharsets.UTF_8);

    Main() throws IOException {
        manifest = Extensions.manifest();
        commands = manifest.getAsJsonArray("commands");
    }

    static final class Failure extends RuntimeException {
        final String code;
        Failure(String code, String message) { super(message); this.code = code; }
    }

    static String text(JsonObject obj, String key) {
        JsonElement v = obj.get(key);
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString() || v.getAsString().isBlank())
            throw new Failure("invalid_input", "缺少有效的 " + key);
        return v.getAsString();
    }

    static long number(JsonElement v) {
        if (v == null || !v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber() || !v.getAsString().matches("[0-9]{1,19}"))
            throw new Failure("invalid_input", "需要非负整数");
        return Long.parseLong(v.getAsString());
    }

    static final class Job {
        final String id;
        final long started = System.nanoTime();
        final long timeout;
        volatile boolean cancelled;
        Job(String id, long timeout) { this.id = id; this.timeout = timeout; }
        void check() {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new Failure("cancelled", "任务已取消");
            if (timeout > 0 && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) >= timeout)
                throw new Failure("cancelled", "任务超时");
        }
    }

    private void respond(String id, JsonElement result, Failure error) {
        JsonObject frame = new JsonObject();
        frame.addProperty("type", "response");
        frame.addProperty("request_id", id);
        frame.addProperty("protocol_version", "1.0.0");
        frame.addProperty("ok", error == null);
        if (error == null) frame.add("payload", result);
        else {
            JsonObject detail = new JsonObject();
            detail.addProperty("code", error.code);
            detail.addProperty("message", error.getMessage());
            frame.add("error", detail);
        }
        String line = JSON.toJson(frame);
        if (line.getBytes(StandardCharsets.UTF_8).length > LIMIT) {
            respond(id, null, new Failure("budget_exceeded", "响应帧过大"));
        } else out.println(line);
    }

    private void run(Job job, JsonObject payload) {
        JsonElement result = null;
        Failure error = null;
        try {
            result = switch (text(payload, "command_id")) {
                case "fiji.auto_threshold" -> Threshold.apply(payload, job, Extensions.directory());
                default -> throw new Failure("unsupported", "未适配该扩展");
            };
        } catch (Failure e) {
            error = e;
        } catch (IOException e) {
            error = new Failure("failed", "无法读取输入或创建输出文件");
        } catch (RuntimeException e) {
            error = new Failure("invalid_input", "无效的图像请求");
        } finally {
            active.compareAndSet(job, null);
        }
        respond(job.id, result, error);
    }

    private void receive(String line) {
        String id = "";
        try {
            JsonObject req = JSON.fromJson(line, JsonObject.class);
            String key = text(req, "request_id");
            if (key.length() > 512) throw new Failure("invalid_input", "请求 ID 过长");
            id = key;
            if (!text(req, "protocol_version").matches("1\\.[0-9]+\\.[0-9]+"))
                throw new Failure("unsupported", "仅支持 SDK v1");
            String op = text(req, "op");
            JsonObject p = req.getAsJsonObject("payload");
            switch (op) {
                case "handshake" -> {
                    JsonObject hs = new JsonObject();
                    hs.addProperty("protocol_version", "1.0.0");
                    hs.add("package_id", manifest.get("id"));
                    hs.add("version", manifest.get("version"));
                    hs.add("capabilities", manifest.get("capabilities"));
                    hs.addProperty("max_concurrency", 1);
                    respond(id, hs, null);
                }
                case "list" -> respond(id, manifest.get("commands"), null);
                case "describe", "run" -> {
                    String commandId = text(p, "command_id");
                    JsonObject command = null;
                    for (var entry : commands) {
                        if (text(entry.getAsJsonObject(), "id").equals(commandId)) command = entry.getAsJsonObject();
                    }
                    if (command == null) throw new Failure("unsupported", "扩展未安装或校验失败，请检查 Bridge 状态");
                    if (op.equals("describe")) { respond(id, command, null); return; }
                    Job job = new Job(id, p.has("timeout_ms") ? number(p.get("timeout_ms")) : 0);
                    if (!active.compareAndSet(null, job)) throw new Failure("failed", "已有运行中的任务");
                    worker.execute(() -> run(job, p));
                }
                case "cancel" -> {
                    String target = text(p, "target_request_id");
                    Job job = active.get();
                    if (job != null && job.id.equals(target)) job.cancelled = true;
                    respond(id, new JsonObject(), null);
                }
                default -> throw new Failure("unsupported", "未知操作");
            }
        } catch (Failure e) {
            respond(id, null, e);
        } catch (RuntimeException | StackOverflowError e) {
            respond(id, null, new Failure("invalid_input", "无效的请求帧"));
        }
    }

    private void listen() throws IOException {
        var in = new BufferedInputStream(System.in);
        byte[] bytes = new byte[LIMIT];
        int n = 0;
        try {
            for (int c; (c = in.read()) != -1;) {
                if (c == '\n') {
                    try {
                        receive(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, n)).toString());
                    } catch (java.nio.charset.CharacterCodingException e) {
                        respond("", null, new Failure("invalid_input", "无效的 UTF-8"));
                    }
                    n = 0;
                } else if (n == LIMIT) {
                    respond("", null, new Failure("budget_exceeded", "控制帧超过 4 MiB"));
                    return;
                } else bytes[n++] = (byte)c;
            }
        } finally {
            Job job = active.get();
            if (job != null) job.cancelled = true;
            worker.shutdownNow();
        }
    }

    public static void main(String[] args) throws IOException {
        System.setProperty("java.awt.headless", "true");
        if (args.length > 0) {
            try { Extensions.manage(args); }
            catch (IOException | RuntimeException e) {
                System.err.println("Bridge: " + e.getMessage());
                System.exit(1);
            }
            return;
        }
        Main server = new Main();
        System.setOut(System.err); // Third-party diagnostics must not corrupt JSON-Lines.
        server.listen();
    }
}
