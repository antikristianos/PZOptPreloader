package antikristianos.pzoptpreloader;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import me.zed_0xff.zombie_buddy.Agent;
import org.json.JSONArray;
import org.json.JSONObject;

/** Own Windows client JSON lifecycle; the upstream installer and its tuning writer stay bypassed. */
public final class LauncherAot {
    private static final String AGENT_PATH = "-agentpath:";
    private static final String RECORDING_FOREGROUND = "=recording-foreground";
    private static final String BOOTSTRAP_RESOURCE = "native/windows/pzopt-aot.dll";
    public record Result(String state, String setupNotice, Path cache, boolean changed) { }
    public static volatile String status = "not checked";
    private static String setupNotice;
    private static final String MANAGED = "-Dpzoptpreloader.aotManaged=true";
    private static final String CLASSPATH = "-Djava.class.path=";
    private static final String DISARMED = "automatic cache disabled for next start";
    private static boolean checked;
    private static volatile boolean editable;
    private static Path clientLauncher;
    private static String commit;
    private static boolean modSelected = true;
    private LauncherAot() { }

    public static synchronized void startup() {
        if (checked) return;
        checked = true;
        if (RuntimeState.status.startsWith("FAILED") || RuntimeState.status.startsWith("source unavailable:")) { status = "preloader unavailable; launcher untouched"; return; }
        if (Installation.disabled()
                || !Boolean.parseBoolean(System.getProperty("pzoptpreloader.aotAuto", "true"))) {
            status = "automatic setup disabled"; return;
        }
        if (RuntimeState.detectServer(System.getProperty("sun.java.command", ""))) {
            status = "server profile excluded"; return;
        }
        Path launcher = activeLauncher();
        if (launcher == null) { status = "manual/custom launch; no active ProjectZomboid64.json"; return; }
        try {
            Payload payload = RuntimeState.payload != null ? RuntimeState.payload : new Payload(Payload.discover());
            clientLauncher = launcher.toRealPath();
            commit = payload.build.getProperty("commit", "unknown");
            reconcile();
        } catch (Exception error) {
            status = "automatic setup failed: " + error.getMessage();
            System.err.println("[PZOptPreloader] AOT: " + status);
            return;
        }
    }

    static boolean editable() { return editable; }

    private static void reconcile() {
        try {
            String options = System.getProperty("pzopt.userOptionsFile", "");
            boolean enabled = modSelected && (options.isBlank() || cacheEnabled(Path.of(options)));
            Result result = RuntimeStorage.prepareAot(clientLauncher,
                    ManagementFactory.getRuntimeMXBean().getInputArguments(), commit, enabled);
            status = result.state();
            setupNotice = result.setupNotice();
            editable = !options.isBlank() && (result.cache() != null || DISARMED.equals(status));
            System.out.println("[PZOptPreloader] AOT launcher: " + status);
        } catch (Exception error) {
            setupNotice = null;
            status = "launcher update failed: " + error;
            System.err.println("[PZOptPreloader] AOT: " + status);
        }
    }

    private static boolean cacheEnabled(Path path) throws IOException {
        if (Files.notExists(path)) return true;
        Properties saved = new Properties();
        try (InputStream input = Files.newInputStream(path)) { saved.load(input); }
        String choice = saved.getProperty("aotCache", "true").trim();
        if (choice.isEmpty() || choice.equalsIgnoreCase("true")) return true;
        if (choice.equalsIgnoreCase("false")) return false;
        throw new IOException("Invalid aotCache setting in " + path);
    }

    // Only called after UserOptions.write completed. Reset removes the key.
    public static synchronized void optionSaved(String key) {
        if (editable && modSelected && "aotCache".equals(key)) reconcile();
    }

    // Java remains loaded across a Lua reset. Only an accepted default profile
    // determines whether this launcher should still be armed on the next boot.
    public static synchronized void modsSaved(String path, zombie.modding.ActiveMods mods, boolean saved) {
        if (!saved || clientLauncher == null || RuntimeState.server || mods == null || path == null) return;
        try {
            if (mods != zombie.modding.ActiveMods.getById("default")
                    || !Path.of(path).toAbsolutePath().normalize().equals(
                        Path.of(zombie.core.Core.getMyDocumentFolder(), "mods", "default.txt").toAbsolutePath().normalize())) return;
            boolean selected = zombie.core.Core.getInstance().getOptionModsEnabled()
                    && mods.getMods().stream().anyMatch(LauncherAot::preloaderId);
            if (selected && modSelected) return;
            modSelected = selected;
            reconcile();
        } catch (RuntimeException error) {
            System.err.println("[PZOptPreloader] Default mod selection unavailable: " + error);
        }
    }

    private static boolean preloaderId(String id) {
        if (id == null) return false;
        if (id.startsWith("\\") || id.startsWith("/")) id = id.substring(1);
        return id.equals("PZOptPreloader") || id.equals("PZOptPreloader_WIP");
    }

    static Path activeLauncher() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) return null;
        String explicit = System.getProperty("pzoptpreloader.aotLauncher");
        if (explicit != null) return Path.of(explicit).toAbsolutePath().normalize();
        String command = ProcessHandle.current().info().command().orElse("");
        if (command.isEmpty()) return null;
        Path executable = Path.of(command);
        if (!executable.getFileName().toString().equalsIgnoreCase("ProjectZomboid64.exe")) return null;
        for (String arg : ProcessHandle.current().info().arguments().orElse(new String[0])) {
            if (arg.toLowerCase(Locale.ROOT).endsWith(".json")) return Path.of(arg).toAbsolutePath().normalize();
        }
        Path site = executable.resolveSibling("ProjectZomboid64.site.json");
        return Files.isRegularFile(site) ? site : executable.resolveSibling("ProjectZomboid64.json");
    }

    public static Result prepare(Path launcher, Path cacheDirectory, List<String> processArgs, String payloadCommit) throws Exception {
        return prepare(launcher, cacheDirectory, processArgs, payloadCommit, true);
    }

    static Result prepare(Path launcher, Path cacheDirectory, List<String> processArgs,
            String payloadCommit, boolean enabled) throws Exception {
        if (Runtime.version().feature() < 25) return new Result("JVM 25 required", null, null, false);
        launcher = launcher.toRealPath();
        if (!launcher.getFileName().toString().matches("(?i)ProjectZomboid64(?:\\.site)?\\.json"))
            throw new IOException("Unrecognized client launcher filename");
        byte[] original = Files.readAllBytes(launcher);
        boolean bom = original.length >= 3 && original[0] == (byte) 0xef && original[1] == (byte) 0xbb && original[2] == (byte) 0xbf;
        String text = new String(original, bom ? 3 : 0, original.length - (bom ? 3 : 0), StandardCharsets.UTF_8);
        JSONObject json = new JSONObject(text);
        if (json.getString("mainClass").replace('/', '.').equals("zombie.network.GameServer"))
            return new Result("server launcher excluded", null, null, false);
        List<String> vm = strings(json.getJSONArray("vmArgs"));
        boolean owned = vm.contains(MANAGED);
        boolean manual = vm.stream().anyMatch(value -> aotOption(value) && !(owned && managedAot(value, cacheDirectory)))
                || processArgs.stream().anyMatch(value -> aotOption(value)
                    && !(processArgs.contains(MANAGED) && managedAot(value, cacheDirectory)));
        if (vm.contains("-Dpzoptpreloader.aotAuto=false"))
            return new Result("automatic setup disabled by launcher options", null, null, false);
        if (manual && (enabled || !owned))
            return new Result("existing manual AOT options preserved", null, null, false);
        if (!enabled && !owned) return new Result(DISARMED, null, null, false);

        List<String> jars = new ArrayList<>();
        for (String entry : strings(json.getJSONArray("classpath"))) {
            Path path = launcher.getParent().resolve(entry).normalize();
            if (path.equals(launcher.getParent()) && (entry.equals(".") || entry.equals("./") || entry.equals(".\\"))) continue;
            if (enabled && (!Files.isRegularFile(path) || !entry.toLowerCase(Locale.ROOT).endsWith(".jar")))
                throw new IOException("AOT requires JAR classpath entries; cannot override " + entry);
            jars.add(path.toAbsolutePath().toString());
        }
        if (jars.isEmpty()) throw new IOException("Launcher has no JAR classpath");
        Path bootstrapDirectory = RuntimeStorage.aotBootstrapDirectory(cacheDirectory);
        if (!enabled) {
            List<String> desired = disarm(vm, jars, cacheDirectory, bootstrapDirectory);
            writeVmArgs(launcher, cacheDirectory, original, bom, text, desired);
            return new Result(manual ? "manual AOT options preserved" : DISARMED, null, null, true);
        }
        List<String> retained = vm.stream().filter(value -> !managedOption(value)
            && !(owned && bootstrapOption(value, bootstrapDirectory))).toList();
        // Explicit classpath choices remain authoritative; never silently discard another directory/resource root.
        String baseClasspath = String.join(File.pathSeparator, jars);
        for (String value : retained) if (value.startsWith("-Djava.class.path=")
                && !(owned ? previousManagedClasspath(value.substring("-Djava.class.path=".length()), jars, cacheDirectory)
                    : value.equals("-Djava.class.path=" + baseClasspath)))
            throw new IOException("Existing custom java.class.path needs manual AOT setup");
        retained = retained.stream().filter(value -> !value.startsWith("-Djava.class.path=")).toList();
        Path installedClasses = InstalledClasspath.prepare(launcher.getParent(), cacheDirectory);
        if (installedClasses != null) jars.add(0, installedClasses.toString());
        String classpath = String.join(File.pathSeparator, jars);
        StringBuilder identity = new StringBuilder(System.getProperty("java.runtime.version")).append('\n').append(payloadCommit)
                .append('\n').append(json.getJSONArray("classpath")).append('\n').append(json.opt("windows"))
                .append('\n').append(retained);
        for (String jar : jars) identity.append('\n').append(jar).append(':').append(Files.size(Path.of(jar)))
                .append(':').append(Files.getLastModifiedTime(Path.of(jar)).toMillis());
        Path ownJar = Path.of(LauncherAot.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        identity.append('\n').append(Files.isRegularFile(ownJar) ? fileHash(ownJar) : ownJar);
        identity.append('\n').append(fileHash(Path.of(Agent.class.getProtectionDomain().getCodeSource().getLocation().toURI())));
        String profile = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        Files.createDirectories(cacheDirectory);
        Path cache = cacheDirectory.toAbsolutePath().normalize().resolve("client-" + profile + ".aot");
        String useOption = "-XX:AOTCache=" + cache;
        String recordOption = "-XX:AOTCacheOutput=" + cache;
        String bootstrap = bootstrapDirectory == null ? null : prepareBootstrap(bootstrapDirectory);
        String recordingBootstrap = bootstrap == null ? null : bootstrap + RECORDING_FOREGROUND;
        // Steam can restore the stock JSON independently of the files in managed storage.
        // In that case arm a guarded training boot even if the previous archive survives.
        boolean configured = bootstrap == null || owned && (vm.contains(bootstrap) || vm.contains(recordingBootstrap));
        boolean recording = owned && processArgs.contains("-Dpzoptpreloader.aotManaged=true")
            && processArgs.contains(recordOption) && (bootstrap == null || processArgs.contains(recordingBootstrap));
        boolean using = processArgs.contains(useOption);
        boolean mapped = using && vmSharesArchive();
        boolean ready = configured && Files.isRegularFile(cache) && Files.size(cache) > 0 && (!using || mapped);
        // The JVM writes the archive after Java shutdown. Arm the next boot while this
        // recording is running so the next JVM can use the completed archive immediately.
        // Auto mode still starts normally if training was interrupted or the archive was rejected.
        boolean useNext = ready || recording;
        List<String> desired = new ArrayList<>(retained);
        if (!desired.contains("-Djava.class.path=" + classpath)) desired.add("-Djava.class.path=" + classpath);
        if (bootstrap != null) desired.add(useNext ? bootstrap : recordingBootstrap);
        desired.add("-XX:-AOTClassLinking"); desired.add("-Dpzoptpreloader.aotManaged=true");
        if (desired.stream().noneMatch(value -> value.startsWith("-Xlog:") && value.contains("aot"))) desired.add("-Xlog:aot=info");
        if (useNext) { desired.add("-XX:AOTMode=auto"); desired.add(useOption); }
        else desired.add(recordOption);
        if (desired.equals(vm)) return new Result(mapped ? "managed cache mapped: " + cache
            : useNext ? "cache use configured: " + cache : "recording configured for next start: " + cache, null, cache, false);
        writeVmArgs(launcher, cacheDirectory, original, bom, text, desired);
        String state = recording ? "recording this session; next start will use " + cache
            : ready ? "cache use prepared for a future normal start: " + cache
            : using ? "managed cache was unavailable or rejected; recording prepared for next start: " + cache
            : "cache recording prepared for a future normal start: " + cache;
        return new Result(state, owned ? null : "initial", cache, true);
    }

    private static void writeVmArgs(Path launcher, Path cacheDirectory, byte[] original, boolean bom,
            String text, List<String> desired) throws IOException {
        int[] span = vmArgsSpan(text);
        String replacement = new JSONArray(desired).toString(2);
        if (text.contains("\r\n")) replacement = replacement.replace("\n", "\r\n");
        String changed = text.substring(0, span[0]) + replacement + text.substring(span[1]);
        byte[] bytes = ((bom ? "\ufeff" : "") + changed).getBytes(StandardCharsets.UTF_8);
        // Preserve one original snapshot; never overwrite a user's later tuning or an existing backup.
        Path backup = cacheDirectory.resolve("launcher-before-aot.json");
        try { Files.write(backup, original, StandardOpenOption.CREATE_NEW); } catch (FileAlreadyExistsException ignored) { }
        Path temporary = Files.createTempFile(launcher.getParent(), ".pzopt-aot-", ".tmp");
        try {
            Files.write(temporary, bytes);
            if (!Arrays.equals(original, Files.readAllBytes(launcher))) throw new IOException("Launcher changed concurrently; update cancelled");
            try {
                try { Files.move(temporary, launcher, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, launcher, StandardCopyOption.REPLACE_EXISTING); }
            }
            catch (FileSystemException openByLauncher) {
                // Windows' native launcher retains an open JSON handle without delete sharing.
                // Keep that file identity, lock it and restore its original bytes if writing fails.
                updateOpenLauncher(launcher, original, bytes);
            }
        } finally { Files.deleteIfExists(temporary); }
    }

    public static synchronized String takeSetupNotice() { String notice = setupNotice; setupNotice = null; return notice; }
    static boolean vmSharesArchive() { return System.getProperty("java.vm.info", "").endsWith(", sharing"); }
    private static boolean previousManagedClasspath(String value, List<String> jars, Path cacheDirectory) {
        return InstalledClasspath.previousManagedClasspath(value, jars, cacheDirectory)
            || RuntimeStorage.managingAot(cacheDirectory) && InstalledClasspath.previousManagedClasspath(value, jars,
                Agent.configDir().resolve("PZOptPreloader/aot"));
    }
    static boolean aotOption(String value) { return value.startsWith("-XX:AOTCache") || value.startsWith("-XX:AOTMode=") || value.startsWith("-XX:AOTConfiguration=") || value.equals("-XX:+AOTClassLinking"); }
    static boolean managedOption(String value) { return value.startsWith("-XX:AOTCacheOutput=") || value.startsWith("-XX:AOTCache=") || value.startsWith("-XX:AOTMode=") || value.equals("-XX:-AOTClassLinking") || value.equals("-XX:+AOTClassLinking") || value.equals("-Dpzoptpreloader.aotManaged=true") || value.equals("-Xlog:aot=info"); }

    private static boolean managedAot(String value, Path directory) {
        if (value.equals("-XX:AOTMode=auto")) return true;
        if (!value.startsWith("-XX:AOTCacheOutput=") && !value.startsWith("-XX:AOTCache=")) return false;
        try {
            Path file = Path.of(value.substring(value.indexOf('=') + 1)).toAbsolutePath().normalize();
            if (file.getFileName() == null || !file.getFileName().toString().matches("client-[0-9a-f]{24}\\.aot")) return false;
            return directory.toAbsolutePath().normalize().equals(file.getParent())
                || RuntimeStorage.managingAot(directory)
                    && Agent.configDir().resolve("PZOptPreloader/aot").toAbsolutePath().normalize().equals(file.getParent());
        } catch (InvalidPathException invalid) { return false; }
    }

    private static List<String> disarm(List<String> vm, List<String> jars, Path directory, Path bootstrap) throws IOException {
        // Consult the original only for ambiguous switches. Never restore an old launcher over later edits.
        Path backup = directory.resolve("launcher-before-aot.json");
        List<String> prior = List.of();
        if (Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)) {
            String source = Files.readString(backup);
            JSONObject snapshot = new JSONObject(source.startsWith("\ufeff") ? source.substring(1) : source);
            List<String> original = strings(snapshot.getJSONArray("vmArgs"));
            if (!original.contains(MANAGED)) prior = original;
        }
        List<String> retained = new ArrayList<>();
        for (String value : vm) {
            if (value.equals(MANAGED) || bootstrapOption(value, bootstrap) || managedAot(value, directory)) continue;
            if (value.startsWith(CLASSPATH) && previousManagedClasspath(value.substring(CLASSPATH.length()), jars, directory)) {
                String base = CLASSPATH + String.join(File.pathSeparator, jars);
                if (prior.contains(base)) retained.add(base);
                continue;
            }
            if ((value.equals("-XX:-AOTClassLinking") || value.equals("-Xlog:aot=info")) && !prior.contains(value)) continue;
            retained.add(value);
        }
        return retained;
    }

    private static boolean bootstrapOption(String value, Path directory) {
        if (directory == null || !value.startsWith(AGENT_PATH)) return false;
        try {
            int end = value.endsWith(RECORDING_FOREGROUND) ? value.length() - RECORDING_FOREGROUND.length() : value.length();
            Path file = Path.of(value.substring(AGENT_PATH.length(), end));
            return directory.equals(file.getParent()) && file.getFileName().toString().matches("pzopt-aot-[0-9a-f]{24}\\.dll");
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    private static String prepareBootstrap(Path directory) throws IOException {
        byte[] binary;
        try (InputStream input = LauncherAot.class.getResourceAsStream(BOOTSTRAP_RESOURCE)) {
            if (input == null) throw new IOException("Windows AOT bootstrap missing from the Preloader JAR");
            binary = input.readAllBytes();
        }
        String identity = Compatibility.hash(binary).substring(0, 24);
        Path target = directory.resolve("pzopt-aot-" + identity + ".dll");
        if (target.toString().contains("=")) throw new IOException("The AOT bootstrap path contains '='");
        StorageMigration.ensureDirectory(directory);
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || !Arrays.equals(binary, Files.readAllBytes(target))) {
            Path temporary = Files.createTempFile(directory, ".pzopt-aot-", ".tmp");
            try {
                Files.write(temporary, binary);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        return AGENT_PATH + target;
    }

    private static void updateOpenLauncher(Path launcher, byte[] original, byte[] changed) throws IOException {
        try (FileChannel channel = FileChannel.open(launcher, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Launcher is locked; update cancelled");
            if (channel.size() != original.length) throw new IOException("Launcher changed concurrently; update cancelled");
            ByteBuffer current = ByteBuffer.allocate(original.length);
            while (current.hasRemaining() && channel.read(current) != -1) { }
            if (!Arrays.equals(current.array(), original)) throw new IOException("Launcher changed concurrently; update cancelled");
            try { writeChannel(channel, changed); }
            catch (IOException error) {
                try { writeChannel(channel, original); } catch (IOException restore) { error.addSuppressed(restore); }
                throw error;
            }
        }
    }
    private static void writeChannel(FileChannel channel, byte[] bytes) throws IOException {
        channel.position(0); ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) channel.write(buffer);
        channel.truncate(bytes.length); channel.force(true);
    }
    private static List<String> strings(JSONArray array) { List<String> list = new ArrayList<>(); for (int i = 0; i < array.length(); i++) list.add(array.getString(i)); return list; }
    private static String fileHash(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) { byte[] buffer = new byte[65536]; int n; while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n); }
        return HexFormat.of().formatHex(digest.digest());
    }
    /** Replace only the root vmArgs array; all unrelated JSON text/keys remain byte-identical. */
    static int[] vmArgsSpan(String text) throws IOException {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') depth++;
            else if (c == '}') depth--;
            else if (c == '"') {
                int start = i; i = stringEnd(text, i);
                if (depth == 1 && text.substring(start, i + 1).equals("\"vmArgs\"")) {
                    int cursor = i + 1; while (Character.isWhitespace(text.charAt(cursor))) cursor++;
                    if (text.charAt(cursor++) != ':') continue;
                    while (Character.isWhitespace(text.charAt(cursor))) cursor++;
                    if (text.charAt(cursor) != '[') throw new IOException("Root vmArgs is not an array");
                    int begin = cursor; int arrays = 0;
                    for (; cursor < text.length(); cursor++) {
                        char value = text.charAt(cursor);
                        if (value == '"') cursor = stringEnd(text, cursor);
                        else if (value == '[') arrays++;
                        else if (value == ']' && --arrays == 0) return new int[]{begin, cursor + 1};
                    }
                }
            }
        }
        throw new IOException("Root vmArgs array not found");
    }
    private static int stringEnd(String text, int start) throws IOException {
        for (int i = start + 1; i < text.length(); i++) { if (text.charAt(i) == '\\') i++; else if (text.charAt(i) == '"') return i; }
        throw new IOException("Unterminated JSON string");
    }
}
