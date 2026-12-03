package dev.qqbot.gpuagent;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minecraft 渲染客户端池：支持多个隐藏客户端并行渲染（每个槽位独立游戏目录、独立进程与任务队列）。
 * 槽位 0 沿用原有 root/game 目录；其余槽位使用 root/game-2、root/game-3…
 * 各客户端共用配置缓存目录中的内容寻址网格缓存，避免重复建网格。
 */
final class RuntimeManager implements AutoCloseable {
    private static final long STATUS_MAX_AGE_MILLIS = 5_000L;
    private final Path applicationRoot;
    private final Path root;
    private final AgentConfig config;
    private final RuntimeInstaller installer;
    private final List<Slot> slots = new ArrayList<>();
    private volatile Consumer<String> log = ignored -> {};

    private final class Slot {
        final int index;
        final Path gameDirectory;
        volatile Process process;
        volatile boolean wasRunningForPacks;
        volatile java.util.concurrent.atomic.AtomicBoolean expectedExit;
        volatile Path usedAotFile;
        volatile Path trainingAotTmp;
        volatile Path trainingAotTarget;
        final AtomicInteger completedRenderTasks = new AtomicInteger();

        Slot(int index) {
            this.index = index;
            this.gameDirectory = index == 0 ? root.resolve("game") : root.resolve("game-" + (index + 1));
        }
    }

    RuntimeManager(Path applicationRoot, AgentConfig config) {
        this.applicationRoot = applicationRoot;
        this.root = applicationRoot.resolve("runtime");
        this.config = config;
        this.installer = new RuntimeInstaller(root, config);
        int count = Math.max(1, Math.min(4, config.maxConcurrentRenders));
        for (int index = 0; index < count; index++) slots.add(new Slot(index));
    }

    int slotCount() { return slots.size(); }

    Path gameDirectory() { return slots.get(0).gameDirectory; }

    List<Path> gameDirectories() {
        List<Path> directories = new ArrayList<>();
        for (Slot slot : slots) directories.add(slot.gameDirectory);
        return directories;
    }

    Path slotBridgeDirectory(int slot) { return slots.get(slot).gameDirectory.resolve("gpu-render-runtime"); }

    /** 准备内置原版资源包（纯 Java 平滑光照引擎使用）。 */
    synchronized Path vanillaBasePack() throws Exception {
        return VanillaResourceStore.resolveBasePack(applicationRoot, config);
    }

    /** 安装/校验 Minecraft 26.3 客户端运行时。 */
    synchronized Path ensureInstalled() throws Exception {
        installer.resolveFastOrInstall();
        return minecraftClientJar();
    }

    Path minecraftClientJar() {
        return root.resolve("versions").resolve(RuntimeInstaller.MINECRAFT_VERSION).resolve(RuntimeInstaller.MINECRAFT_VERSION + ".jar");
    }

    boolean isAlive() {
        for (Slot slot : slots) if (isAlive(slot.index)) return true;
        return false;
    }

    boolean isAlive(int slot) {
        if (slot < 0 || slot >= slots.size()) return false;
        Process process = slots.get(slot).process;
        return process != null && process.isAlive();
    }

    /** 所有运行中渲染端进程的 PID（供内存看门狗统计）。 */
    synchronized List<Long> runningProcessPids() {
        LinkedHashSet<Long> pids = new LinkedHashSet<>();
        for (Slot slot : slots) {
            Process process = slot.process;
            if (process == null || !process.isAlive()) continue;
            try {
                ProcessHandle rootHandle = process.toHandle();
                pids.add(rootHandle.pid());
                rootHandle.descendants().forEach(descendant -> pids.add(descendant.pid()));
            } catch (SecurityException ignored) {
                pids.add(process.pid());
            }
        }
        return List.copyOf(pids);
    }

    void recordRenderCompleted(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= slots.size()) return;
        Slot slot = slots.get(slotIndex);
        Process process = slot.process;
        if (process != null && process.isAlive()) slot.completedRenderTasks.incrementAndGet();
    }

    int maxCompletedRenderTasks() {
        return slots.stream().mapToInt(slot -> slot.completedRenderTasks.get()).max().orElse(0);
    }

    boolean recycleDueToTaskCount(int maximumTasks) {
        return maximumTasks > 0 && slots.stream().anyMatch(slot -> slot.process != null
                && slot.process.isAlive() && slot.completedRenderTasks.get() >= maximumTasks);
    }

    RenderModels.RuntimeStatus currentStatus() {
        for (Slot slot : slots) {
            RenderModels.RuntimeStatus status = currentStatus(slot.index);
            if (status != null) return status;
        }
        return null;
    }

    RenderModels.RuntimeStatus currentStatus(int slot) {
        if (slot < 0 || slot >= slots.size()) return null;
        if (!isAlive(slot)) return null;
        try {
            RenderModels.RuntimeStatus status = Protocol.GSON.fromJson(
                    Files.readString(slots.get(slot).gameDirectory.resolve("gpu-render-runtime/status.json")),
                    RenderModels.RuntimeStatus.class);
            if (status == null || System.currentTimeMillis() - status.timestamp() > STATUS_MAX_AGE_MILLIS) return null;
            return status;
        } catch (IOException | RuntimeException ignored) { return null; }
    }

    void setLog(Consumer<String> log) { this.log = log; installer.setLog(log); }

    void setInstallProgress(Consumer<RuntimeInstaller.InstallProgress> listener) { installer.setProgress(listener); }

    RuntimeInstaller.InstallProgress installProgress() { return installer.progress(); }

    /** 停止现有客户端后导入并校验本地 Minecraft 客户端（同时更新独立引擎资源）。 */
    synchronized Path importLocalClient(Path source) throws Exception {
        if (source == null) throw new IllegalArgumentException("材质包或客户端路径不能为空");
        Path normalized = source.toAbsolutePath().normalize();
        try {
            VanillaResourceStore.importCustomBasePack(applicationRoot, normalized);
        } catch (IOException ignored) {
        }
        config.localMinecraftClientPath = normalized.toString();
        stop();
        installer.invalidateLaunchSpecCache();
        installer.install();
        return minecraftClientJar();
    }

    synchronized void ensureRunning(Duration timeout) throws Exception { ensureRunning(0, timeout); }

    synchronized void ensureRunning(int slotIndex, Duration timeout) throws Exception {
        Slot slot = slots.get(slotIndex);
        if (isAlive(slotIndex)) return;
        boolean allowAot = config.aotCacheEnabled;
        for (int attempt = 0; attempt < 2; attempt++) {
            start(slot, allowAot);
            long deadline = System.nanoTime() + timeout.toNanos();
            Path statusPath = slot.gameDirectory.resolve("gpu-render-runtime/status.json");
            boolean exitedUnexpectedly = false;
            while (System.nanoTime() < deadline) {
                if (!isAlive(slotIndex)) {
                    exitedUnexpectedly = true;
                    break;
                }
                try {
                    RenderModels.RuntimeStatus status = Protocol.GSON.fromJson(Files.readString(statusPath), RenderModels.RuntimeStatus.class);
                    if (status != null && status.ready() && System.currentTimeMillis() - status.timestamp() < 5_000) return;
                } catch (IOException | RuntimeException ignored) {}
                Thread.sleep(50);
            }
            if (exitedUnexpectedly && attempt == 0 && slot.usedAotFile != null) {
                try { Files.deleteIfExists(slot.usedAotFile); } catch (IOException ignored) {}
                slot.usedAotFile = null;
                allowAot = false;
                log.accept("Java AOT 缓存兼容回退：已清理旧缓存并重新启动渲染客户端");
                continue;
            }
            if (exitedUnexpectedly) throw new IOException("Minecraft GPU 运行时启动后意外退出");
            throw new IOException("Minecraft GPU 运行时未在限定时间内就绪");
        }
    }

    Path convertProjectionFormat(Path input, int targetVersion, Path output, Duration timeout) throws Exception {
        return LitematicVersionConverter.convert(input, targetVersion, output);
    }

    private synchronized void start(Slot slot, boolean allowAot) throws Exception {
        if (slot.process != null) {
            if (slot.process.isAlive()) return;
            // 客户端崩溃后，Java 的主进程可能已退出但其派生进程仍在；启动新客户端前先清理整棵树。
            stop(slot);
        }
        slot.completedRenderTasks.set(0);
        slot.usedAotFile = null;
        slot.trainingAotTmp = null;
        slot.trainingAotTarget = null;
        RuntimeInstaller.LaunchSpec spec = installer.resolveFastOrInstall();
        prepareSlotGameDirectory(slot);
        ResourcePackManager.syncPackFilesToSlot(slot.gameDirectory, config.resourcePacks, log);
        int maxHeapMb = Math.max(1024, Math.min(16384, config.runtimeMaxHeapMb));
        Path aotDir = root.resolve("aot");
        Path aotTarget = aotDir.resolve("mc-" + aotFingerprint(slot.gameDirectory, maxHeapMb, spec) + ".aot");
        Path aotTmp = aotDir.resolve(aotTarget.getFileName() + ".tmp");

        List<String> command = new ArrayList<>();
        command.add(javaExecutable().toString());
        command.add("-Xms256m");
        command.add("-Xmx" + maxHeapMb + "m");
        command.add("-XX:+UseG1GC");
        command.add("-XX:G1PeriodicGCInterval=15000");
        command.add("-XX:+G1PeriodicGCInvokesConcurrent");
        command.add("-XX:MaxHeapFreeRatio=25");
        command.add("-XX:MinHeapFreeRatio=10");
        command.add("-XX:+ExitOnOutOfMemoryError");
        // Exclude the 26.3 shader pipeline builder from HotSpot compilation cleanly
        // while keeping C2 JIT enabled for faster DataFixer/Codec/Registry initialization.
        command.add("-XX:CompileCommand=exclude,com/mojang/renderpearl/frontend/shaders/PipelineBuilder.*");
        command.add("--sun-misc-unsafe-memory-access=allow");
        command.add("--enable-native-access=ALL-UNNAMED");
        if (allowAot && Files.isRegularFile(aotTarget)) {
            try {
                if (Files.size(aotTarget) > 0) {
                    command.add("-XX:AOTCache=" + aotTarget);
                    slot.usedAotFile = aotTarget;
                }
            } catch (IOException ignored) {}
        }
        command.add("-Djava.library.path=" + spec.natives());
        command.add("-Dgpu.render.agent=true");
        CacheStore meshStore = new CacheStore(root.getParent(), config, log, false);
        command.add("-Dgpu.render.meshCacheDirectory=" + meshStore.directory().resolve(".mesh"));
        command.add("-Dgpu.render.resourceFingerprint=" + meshStore.resourcePackFingerprint());
        String blockItemMapOutput = System.getProperty("gpu.render.block-item-map-output");
        if (blockItemMapOutput != null && !blockItemMapOutput.isBlank()) {
            command.add("-Dgpu.render.block-item-map-output=" + blockItemMapOutput);
        }
        command.add("-Dgpu.render.nightVision=" + config.nightVisionEnabled);
        command.add("-Dgpu.render.nightVisionLevel=" + Math.max(1, Math.min(15, config.nightVisionLevel)));
        for (String argument : spec.jvmArguments()) {
            String normalized = normalizeJvmArgument(argument);
            if (!"-cp".equals(normalized) && !normalized.contains("${classpath}")) command.add(normalized);
        }
        command.add("-cp");
        command.add(String.join(System.getProperty("path.separator"), spec.classpath().stream().map(Path::toString).toList()));
        command.add(spec.mainClass());
        command.addAll(expandArguments(slot, spec.gameArguments(), spec.assetIndex()));
        command.add("--width"); command.add("1");
        command.add("--height"); command.add("1");
        if (slot.index == 0) writeLaunchDiagnostics(command, spec);
        Path bridgeDir = slot.gameDirectory.resolve("gpu-render-runtime");
        Files.deleteIfExists(bridgeDir.resolve("status.json"));
        Files.deleteIfExists(bridgeDir.resolve("shutdown.flag"));
        List<String> effectiveCommand = prepareLaunchCommand(command, System.getProperty("os.name", ""), System.getenv());
        ProcessBuilder builder = new ProcessBuilder(effectiveCommand).directory(slot.gameDirectory.toFile()).redirectErrorStream(true);
        configureRenderEnvironment(builder.environment(), System.getProperty("os.name", ""), hasLinuxRenderNode());
        try {
            slot.process = builder.start();
        } catch (IOException error) {
            throw new IOException("无法启动 Minecraft 进程（java=" + command.get(0) + "）：" + error.getMessage(), error);
        }
        Process child = slot.process;
        var expectedExit = new java.util.concurrent.atomic.AtomicBoolean();
        slot.expectedExit = expectedExit;
        Path recordedTmp = slot.trainingAotTmp;
        Path recordedTarget = slot.trainingAotTarget;
        Path recordedUsedAot = slot.usedAotFile;
        Thread reader = new Thread(() -> readLogs(slot, child), "minecraft-runtime-log-" + slot.index);
        reader.setDaemon(true);
        reader.start();
        child.onExit().thenAccept(process -> {
            int exitCode = process.exitValue();
            if (exitCode == 0 && recordedTmp != null && recordedTarget != null) {
                try {
                    if (Files.isRegularFile(recordedTmp) && Files.size(recordedTmp) > 0) {
                        Files.move(recordedTmp, recordedTarget, StandardCopyOption.REPLACE_EXISTING);
                        log.accept("已生成 Java 25 AOT 启动加速缓存：" + recordedTarget.getFileName());
                    }
                } catch (IOException ignored) {}
            } else if (recordedTmp != null) {
                try { Files.deleteIfExists(recordedTmp); } catch (IOException ignored) {}
            }
            if (exitCode != 0 && recordedUsedAot != null && !expectedExit.get()) {
                try { Files.deleteIfExists(recordedUsedAot); } catch (IOException ignored) {}
            }
            if (exitCode != 0 && !expectedExit.get()) {
                CrashLogger.runtimeExit(root, slot.index, exitCode);
                log.accept("Minecraft 26.3 渲染运行时异常退出（客户端 " + (slot.index + 1) + "，退出码 " + exitCode + "）");
            }
        });
        String aotStatus = slot.usedAotFile != null ? "，AOT 加速" : "";
        log.accept("Minecraft 26.3 渲染运行时已启动（隐藏窗口，G1GC，" + (slot.index + 1) + "/" + slots.size() + aotStatus + "）");
    }

    private static String aotFingerprint(Path gameDirectory, int maxHeapMb, RuntimeInstaller.LaunchSpec spec) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, Runtime.version().toString());
            updateDigest(digest, RuntimeInstaller.MINECRAFT_VERSION + ":" + RuntimeInstaller.FABRIC_LOADER_VERSION);
            updateDigest(digest, Integer.toString(maxHeapMb));
            for (Path entry : spec.classpath()) {
                updateDigest(digest, entry.getFileName().toString() + ":" + (Files.isRegularFile(entry) ? Files.size(entry) : 0));
            }
            Path modsDir = gameDirectory.resolve("mods");
            if (Files.isDirectory(modsDir)) {
                try (var files = Files.list(modsDir)) {
                    for (Path mod : files.filter(p -> p.getFileName().toString().endsWith(".jar"))
                            .sorted(java.util.Comparator.comparing(p -> p.getFileName().toString())).toList()) {
                        updateDigest(digest, mod.getFileName().toString() + ":" + Files.size(mod) + ":" + Files.getLastModifiedTime(mod).toMillis());
                    }
                }
            }
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (Exception error) {
            return "default";
        }
    }

    private static void updateDigest(MessageDigest digest, String value) {
        digest.update(value.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    /** Prepare independent mods; the mesh-cache property supplies a shared path on every platform. */
    private void prepareSlotGameDirectory(Slot slot) throws IOException {
        if (slot.index == 0) return;
        Files.createDirectories(slot.gameDirectory.resolve("mods"));
        installer.copyBundledMods(slot.gameDirectory);
    }

    static String normalizeJvmArgument(String argument) {
        String normalized = argument.trim();
        if (!normalized.startsWith("-D")) return normalized;
        int separator = normalized.indexOf('=');
        if (separator < 0) return normalized;
        return normalized.substring(0, separator + 1) + normalized.substring(separator + 1).trim();
    }

    private void writeLaunchDiagnostics(List<String> command, RuntimeInstaller.LaunchSpec spec) throws IOException {
        Path diagnostics = root.resolve("launch-diagnostics.txt");
        List<String> lines = new ArrayList<>();
        lines.add("generatedAt=" + Instant.now());
        lines.add("java=" + javaExecutable());
        lines.add("mainClass=" + spec.mainClass());
        lines.add("classpathEntries=" + spec.classpath().size());
        lines.add("compatibilityClassLoader=false");
        lines.add("");
        lines.add("Arguments (one argument per line):");
        for (int index = 0; index < command.size(); index++) {
            String argument = command.get(index);
            if (index > 0 && "-cp".equals(command.get(index - 1))) {
                lines.add("[" + index + "] <classpath: " + spec.classpath().size() + " entries>");
            } else {
                lines.add("[" + index + "] " + argument);
            }
        }
        lines.add("");
        lines.add("Classpath:");
        for (Path entry : spec.classpath()) lines.add(entry.toString());
        Files.write(diagnostics, lines, StandardCharsets.UTF_8);
    }

    private List<String> expandArguments(Slot slot, List<String> source, String assetIndex) {
        Map<String, String> values = new HashMap<>();
        values.put("${auth_player_name}", "GpuRenderer");
        values.put("${version_name}", RuntimeInstaller.MINECRAFT_VERSION + "-fabric");
        values.put("${game_directory}", slot.gameDirectory.toString());
        values.put("${assets_root}", root.resolve("assets").toString());
        values.put("${assets_index_name}", assetIndex);
        values.put("${auth_uuid}", "00000000000000000000000000000000");
        values.put("${auth_access_token}", "0");
        values.put("${clientid}", "0");
        values.put("${auth_xuid}", "0");
        values.put("${user_type}", "msa");
        values.put("${version_type}", "release");
        List<String> output = new ArrayList<>();
        for (String argument : source) {
            String value = argument;
            for (Map.Entry<String, String> replacement : values.entrySet()) value = value.replace(replacement.getKey(), replacement.getValue());
            if (!value.contains("${")) output.add(value);
        }
        return output;
    }

    private Path javaExecutable() throws IOException {
        List<Path> candidates = new ArrayList<>();
        if (config.javaPath != null && !config.javaPath.isBlank()) candidates.add(Path.of(config.javaPath));
        String launcher = isWindows() ? "java.exe" : "java";
        candidates.add(Path.of(System.getProperty("java.home"), "bin", launcher));
        String javaHome = System.getenv("JAVA_HOME");
        if (javaHome != null && !javaHome.isBlank()) candidates.add(Path.of(javaHome, "bin", launcher));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) return candidate;
        }
        String path = System.getenv("PATH");
        if (path != null) {
            for (String entry : path.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
                if (entry.isBlank()) continue;
                Path candidate = Path.of(entry.trim(), launcher);
                if (Files.isRegularFile(candidate)) return candidate;
            }
        }
        throw new IOException("""
                未找到可用的 Java 启动器。请在 agent.json 的 javaPath 中填写一个完整 JDK/JRE 的 Java 路径后重试。""");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    /** Linux 无桌面环境自动通过 xvfb-run 提供虚拟显示，避免无显示服务时无法创建隐藏渲染窗口。 */
    static List<String> prepareLaunchCommand(List<String> command, String osName, Map<String, String> env) {
        return prepareLaunchCommand(command, osName, env, findOnPath("xvfb-run", env == null ? null : env.get("PATH")));
    }

    static List<String> prepareLaunchCommand(List<String> command, String osName, Map<String, String> env, Path xvfbRun) {
        String os = osName == null ? "" : osName.toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("linux")) return command;
        String display = env == null ? null : env.get("DISPLAY");
        String wayland = env == null ? null : env.get("WAYLAND_DISPLAY");
        if ((display != null && !display.isBlank()) || (wayland != null && !wayland.isBlank())) return command;
        if (xvfbRun == null) return command;
        List<String> wrapped = new ArrayList<>(command.size() + 4);
        wrapped.add(xvfbRun.toString());
        wrapped.add("-a");
        wrapped.add("-s");
        wrapped.add("-screen 0 64x64x24");
        wrapped.addAll(command);
        return wrapped;
    }

    /** Linux 无硬件 GPU 渲染节点时默认允许软件 OpenGL（llvmpipe），并限制 glibc arena 数量控制原生堆膨胀。 */
    static void configureRenderEnvironment(Map<String, String> environment, String osName, boolean hasHardwareGpu) {
        String os = osName == null ? "" : osName.toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("linux") || environment == null) return;
        environment.putIfAbsent("MALLOC_ARENA_MAX", "2");
        if (!hasHardwareGpu) {
            environment.putIfAbsent("LIBGL_ALWAYS_SOFTWARE", "1");
        }
    }

    private static boolean hasLinuxRenderNode() {
        Path dri = Path.of("/dev/dri");
        if (!Files.isDirectory(dri)) return false;
        try (var entries = Files.list(dri)) {
            return entries.anyMatch(path -> path.getFileName().toString().startsWith("renderD"));
        } catch (IOException ignored) {
            return false;
        }
    }

    private static Path findOnPath(String executable, String pathEnv) {
        if (executable == null || executable.isBlank() || pathEnv == null || pathEnv.isBlank()) return null;
        for (String entry : pathEnv.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))) {
            if (entry.isBlank()) continue;
            Path candidate = Path.of(entry.trim(), executable);
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) return candidate;
        }
        return null;
    }

    private void readLogs(Slot slot, Process child) {
        Path logFile = slot.index == 0 ? root.resolve("minecraft-runtime.log") : root.resolve("minecraft-runtime-" + (slot.index + 1) + ".log");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter writer = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(line);
                writer.newLine();
                writer.flush();
                if (line.startsWith("GPU_AGENT_JSON:")) log.accept(line.substring("GPU_AGENT_JSON:".length()));
                else if (line.contains("ERROR") || line.contains("gpu-render-runtime")) log.accept("[客户端" + (slot.index + 1) + "] " + line);
            }
        } catch (IOException ignored) {}
    }

    synchronized void stop() {
        for (Slot slot : slots) stop(slot);
    }

    synchronized void recoverUnresponsive(int slotIndex, String reason) {
        Slot slot = slots.get(slotIndex);
        Process child = slot.process;
        if (child != null && child.isAlive()) captureStallDiagnostic(slotIndex, child, reason);
        stop(slot);
        try {
            Path runtimeLog = runtimeLogPath(slotIndex);
            if (Files.isRegularFile(runtimeLog)) {
                String snapshotName = runtimeLog.getFileName().toString().replace(".log", "-before-recovery.log");
                Files.copy(runtimeLog, runtimeLog.resolveSibling(snapshotName),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException error) {
            log.accept("保存重启前客户端日志失败：" + error.getMessage());
        }
        try {
            clearRenderJobs(slotIndex);
        } catch (IOException error) {
            log.accept("清理卡住客户端的任务记录失败：" + error.getMessage());
        }
        log.accept("客户端 " + (slotIndex + 1) + " 已回收，下一项排队任务将使用新客户端");
    }

    void clearRenderJobs(int slotIndex) throws IOException {
        Path bridge = slotBridgeDirectory(slotIndex);
        for (String directory : List.of("jobs", "processing", "results")) {
            Path folder = bridge.resolve(directory);
            if (!Files.isDirectory(folder)) continue;
            String suffix = "results".equals(directory) ? ".result.json" : ".job.json";
            try (var files = Files.list(folder)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    String name = file.getFileName().toString();
                    if (name.endsWith(suffix) || name.endsWith(suffix + ".tmp")) Files.deleteIfExists(file);
                }
            }
        }
    }

    private Path runtimeLogPath(int slotIndex) {
        return root.resolve(slotIndex == 0 ? "minecraft-runtime.log" : "minecraft-runtime-" + (slotIndex + 1) + ".log");
    }

    private void captureStallDiagnostic(int slotIndex, Process child, String reason) {
        Path diagnostic = root.resolve("runtime-stall.log");
        try {
            Files.createDirectories(root);
            Files.writeString(diagnostic, Instant.now() + " 客户端 " + (slotIndex + 1) + " PID=" + child.pid()
                    + "\n" + reason + "\n状态：" + currentStatus(slotIndex) + "\n", StandardCharsets.UTF_8);
            String name = isWindows() ? "jcmd.exe" : "jcmd";
            Path jcmd = javaExecutable().resolveSibling(name);
            if (!Files.isRegularFile(jcmd)) jcmd = Path.of(System.getProperty("java.home"), "bin", name);
            if (Files.isRegularFile(jcmd)) {
                Process dump = new ProcessBuilder(jcmd.toString(), String.valueOf(child.pid()), "Thread.print", "-l")
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(diagnostic.toFile())).start();
                if (!dump.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    dump.destroyForcibly();
                    Files.writeString(diagnostic, "\n线程堆栈采集超时\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);
                }
            } else {
                Files.writeString(diagnostic, "当前 Java 未提供 jcmd，无法采集客户端线程堆栈\n",
                        StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            }
            log.accept("渲染卡住诊断已保存：" + diagnostic);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException error) {
            log.accept("保存渲染卡住诊断失败：" + error.getMessage());
        }
    }

    private synchronized void stop(Slot slot) {
        slot.completedRenderTasks.set(0);
        Process child = slot.process;
        if (child == null) return;
        if (slot.expectedExit != null) slot.expectedExit.set(true);
        Path shutdownFlag = slot.gameDirectory.resolve("gpu-render-runtime/shutdown.flag");
        try {
            if (child.isAlive()) {
                Files.createDirectories(shutdownFlag.getParent());
                Files.writeString(shutdownFlag, "stop");
                long graceSeconds = slot.trainingAotTmp != null ? 15L : 6L;
                child.waitFor(graceSeconds, TimeUnit.SECONDS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
        } finally {
            try { Files.deleteIfExists(shutdownFlag); } catch (IOException ignored) {}
        }
        if (processTreeAlive(child, child.toHandle().descendants().toList())) {
            terminateProcessTree(child);
        } else {
            // 等待 onExit / reader 收尾与 AOT 缓存落盘完成后再清空句柄
            long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (System.nanoTime() < waitDeadline && slot.trainingAotTmp != null && slot.trainingAotTarget != null
                    && !Files.isRegularFile(slot.trainingAotTarget) && Files.isRegularFile(slot.trainingAotTmp)) {
                try { Thread.sleep(25); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); break; }
            }
        }
        // 只有确认退出后再清空句柄，避免状态先变成“未启动”而旧客户端仍在退出。
        slot.process = null;
    }

    /** Windows 的 destroy 只保证主进程，使用 taskkill /T 兜底回收 Fabric/GLFW 派生进程。 */
    private static void terminateProcessTree(Process process) {
        List<ProcessHandle> descendants = process.toHandle().descendants().toList();
        try {
            if (isWindows() && process.isAlive()) {
                Process killer = new ProcessBuilder("taskkill.exe", "/PID", String.valueOf(process.pid()), "/T", "/F")
                        .redirectErrorStream(true).start();
                killer.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            } else if (isWindows()) {
                // 主 Java 已崩溃时，Windows 可能仍留下 GLFW/子 Java；根句柄此时无法再覆盖它们。
                for (ProcessHandle descendant : descendants) {
                    if (!descendant.isAlive()) continue;
                    Process killer = new ProcessBuilder("taskkill.exe", "/PID", String.valueOf(descendant.pid()), "/T", "/F")
                            .redirectErrorStream(true).start();
                    killer.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
                }
            } else {
                descendants.forEach(ProcessHandle::destroy);
                process.destroy();
            }
            if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
            descendants.forEach(handle -> {
                if (handle.isAlive()) handle.destroyForcibly();
            });
            // taskkill/forcible destroy 都是异步语义；在启动下一个客户端前确认整棵进程树已经消失。
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline && processTreeAlive(process, descendants)) {
                Thread.sleep(50);
            }
            if (processTreeAlive(process, descendants)) {
                descendants.forEach(handle -> {
                    if (handle.isAlive()) handle.destroyForcibly();
                });
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            descendants.forEach(ProcessHandle::destroyForcibly);
        } catch (Exception ignored) {
            process.destroy();
            if (process.isAlive()) process.destroyForcibly();
            descendants.forEach(ProcessHandle::destroyForcibly);
        }
    }

    private static boolean processTreeAlive(Process process, List<ProcessHandle> descendants) {
        if (process.isAlive()) return true;
        return descendants.stream().anyMatch(ProcessHandle::isAlive);
    }

    @Override public void close() { stop(); }
}
