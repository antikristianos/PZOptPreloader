package antikristianos.pzoptpreloader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Durable, ordered transition from the old profile and Buddy paths. */
final class StorageMigration {
    private enum Phase { NEW, PRUNED, COPIED, USED, COMPLETE }

    private final Path profile;
    private final Path buddy;
    final Path root;
    private final Path journal;
    private final Path inventory;
    private final Path owner;
    private final Path emptyCleanup;

    StorageMigration(Path profile, Path buddy) {
        this.profile = profile;
        this.buddy = buddy.resolve("PZOptPreloader");
        root = profile.resolve("mod_storage/PZOptPreloader");
        journal = root.resolve("state/migration-v1");
        inventory = root.resolve("state/migration-files-v1.json");
        owner = root.resolve("state/migration-owner-v1");
        emptyCleanup = root.resolve("state/migration-empty-cleanup-v1");
    }

    void start() throws IOException {
        if (phase() == Phase.COMPLETE && Files.isRegularFile(emptyCleanup, NOFOLLOW_LINKS)) return;
        ensureDirectory(journal.getParent());
        try (FileChannel channel = lockChannel(journal.resolveSibling("migration.lock")); FileLock guard = channel.lock()) {
            Phase before = phase();
            if (before == Phase.COMPLETE) {
                finishEmptyCleanup();
                return;
            }
            if (before == Phase.COPIED || before == Phase.USED && importingProcessAlive()) return;
            Path legacyState = profile.resolve("PZOptPreloader");
            if (Files.exists(legacyState, NOFOLLOW_LINKS) || Files.exists(profile.resolve("PZ_Optimization"), NOFOLLOW_LINKS)) {
                ensureDirectory(legacyState);
                try (FileChannel install = lockChannel(legacyState.resolve("install.lock"));
                     FileLock installer = install.tryLock();
                     FileChannel source = lockChannel(legacyState.resolve("source.lock"));
                     FileLock inUse = installer == null ? null : source.tryLock()) {
                    if (inUse == null) {
                        if (before == Phase.USED) return;
                        throw new IOException("Legacy PZO installation is in use");
                    }
                    advance(before);
                }
            } else {
                advance(before);
            }
            if (phase() == Phase.COMPLETE) finishEmptyCleanup();
        }
    }

    private void finishEmptyCleanup() {
        if (Files.isRegularFile(emptyCleanup, NOFOLLOW_LINKS)) return;
        try {
            cleanupEmptyBuddyFolders();
            if (!cleanupLegacyLocks()) return;
            write(emptyCleanup, "COMPLETE");
            System.out.println("[PZOptPreloader] storage migration empty legacy cleanup complete");
        } catch (IOException error) {
            System.err.println("[PZOptPreloader] empty legacy cleanup deferred: " + error);
        }
    }

    private void cleanupEmptyBuddyFolders() throws IOException {
        if (!Files.exists(buddy, NOFOLLOW_LINKS)) return;
        Path launcher = LauncherAot.activeLauncher();
        List<Path> references = new ArrayList<>();
        if (launcher != null) {
            for (Path reference : launcherPins(launcher)) references.add(SourceHistory.canonicalLocation(reference));
        }
        Path aot = buddy.resolve("aot");
        for (Path directory : List.of(aot.resolve("installed-classes"), aot.resolve("pzfb"), aot, buddy)) {
            if (references.stream().noneMatch(reference -> reference.startsWith(directory))) removeEmptyDirectory(directory);
        }
    }

    private boolean cleanupLegacyLocks() throws IOException {
        if (legacySourcePresent()) return true;
        Path legacy = profile.resolve("PZOptPreloader");
        Path history = legacy.resolve("sources");
        boolean finished = retireLock(legacy.resolve("install.lock"), () -> retireLock(legacy.resolve("source.lock"), () -> {
            if (legacySourcePresent()) return false;
            for (Path revision : children(history)) {
                if (!revision.getFileName().toString().matches("[A-Za-z0-9_-]+") || !plain(revision).isDirectory()) continue;
                if (!retireLock(revision.resolve("history.lock"), () -> true)) return false;
                removeEmptyDirectory(revision);
            }
            return true;
        }));
        if (finished) {
            removeEmptyDirectory(history);
            removeEmptyDirectory(legacy);
        }
        return finished;
    }

    private boolean legacySourcePresent() {
        return Files.exists(profile.resolve("PZ_Optimization"), NOFOLLOW_LINKS)
            || Files.exists(profile.resolve("PZ_Optimization.pending"), NOFOLLOW_LINKS);
    }

    @FunctionalInterface
    private interface Cleanup { boolean run() throws IOException; }

    private static boolean retireLock(Path path, Cleanup cleanup) throws IOException {
        if (!Files.exists(path, NOFOLLOW_LINKS)) return cleanup.run();
        BasicFileAttributes attributes = plain(path);
        if (!attributes.isRegularFile() || attributes.size() != 0) return true;
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
             FileLock guard = channel.tryLock()) {
            if (guard == null || !cleanup.run()) return false;
            if (channel.size() == 0 && plain(path).size() == 0) Files.delete(path);
            return true;
        } catch (OverlappingFileLockException busy) {
            return false;
        }
    }

    static void removeEmptyDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, NOFOLLOW_LINKS) || !plain(directory).isDirectory()) return;
        try { Files.delete(directory); }
        catch (DirectoryNotEmptyException occupied) { /* Only empty legacy scaffolding belongs to this cleanup. */ }
    }

    private void advance(Phase before) throws IOException {
        if (before == Phase.NEW) {
            removeDeadProcesses(buddy);
            pruneLegacyAot();
            pruneRedundantBackups();
            discardRegenerableReports();
            checkpoint(Phase.PRUNED);
            before = Phase.PRUNED;
        }
        if (before == Phase.PRUNED) {
            copyActiveFiles();
            ProcessHandle process = ProcessHandle.current();
            long start = process.info().startInstant().orElseThrow(() -> new IOException("Process start time unavailable")).toEpochMilli();
            write(owner, process.pid() + " " + start);
            checkpoint(Phase.COPIED);
        } else if (before == Phase.USED) {
            try {
                if (retireLegacyFiles()) {
                    checkpoint(Phase.COMPLETE);
                    Files.deleteIfExists(inventory);
                    Files.deleteIfExists(owner);
                }
            } catch (IOException error) {
                System.err.println("[PZOptPreloader] legacy storage cleanup deferred: " + error);
            }
        }
    }

    private boolean importingProcessAlive() throws IOException {
        plain(owner);
        String[] parts = Files.readString(owner).strip().split(" ");
        if (parts.length != 2 || !parts[0].matches("[1-9][0-9]{0,9}") || !parts[1].matches("[0-9]{1,15}")) {
            throw new IOException("Unknown PZO migration owner");
        }
        return ProcessHandle.of(Long.parseLong(parts[0])).filter(handle -> handle.info().startInstant()
            .map(start -> Long.toString(start.toEpochMilli()).equals(parts[1])).orElse(true)).isPresent();
    }

    void ready() throws IOException {
        if (phase() != Phase.COPIED) return;
        try (FileChannel channel = lockChannel(journal.resolveSibling("migration.lock")); FileLock guard = channel.lock()) {
            if (phase() == Phase.COPIED) checkpoint(Phase.USED);
        }
    }

    private Phase phase() throws IOException {
        if (!Files.exists(journal, NOFOLLOW_LINKS)) return Phase.NEW;
        plain(journal);
        try { return Phase.valueOf(Files.readString(journal).strip()); }
        catch (IllegalArgumentException error) { throw new IOException("Unknown PZO migration checkpoint", error); }
    }

    private void checkpoint(Phase phase) throws IOException {
        write(journal, phase.name());
        System.out.println("[PZOptPreloader] storage migration " + phase.name().toLowerCase(Locale.ROOT));
    }

    private void copyActiveFiles() throws IOException {
        ensureDirectory(root.resolve("sources"));
        JSONArray files = new JSONArray();
        boolean installed = Files.isRegularFile(profile.resolve("PZ_Optimization/pzopt/build-info.properties"), NOFOLLOW_LINKS);
        if (installed) copy(profile.resolve("PZ_Optimization"), root.resolve("sources/PZ_Optimization"), files);
        if (Files.isRegularFile(profile.resolve("PZ_Optimization.pending/pzopt/build-info.properties"), NOFOLLOW_LINKS)) {
            copy(profile.resolve("PZ_Optimization.pending"), root.resolve("sources/PZ_Optimization.pending"), files);
        }
        copy(profile.resolve("PZOptPreloader/sources"), root.resolve("sources/history"), files, new HashMap<>());
        for (String name : List.of("ground", "lod", "anims", "packs")) {
            copy(profile.resolve("pzopt").resolve(name), root.resolve("pzopt").resolve(name), files);
        }
        copy(profile.resolve("pzopt/renderchunk-pool.txt"), root.resolve("pzopt/renderchunk-pool.txt"), files);
        if (System.getProperty("pzopt.userOptionsFile") == null) {
            copy(profile.resolve("pzopt/options.ini"), root.resolve("pzopt/options.ini"), files);
        }
        Path launcher = LauncherAot.activeLauncher();
        if (launcher != null && isManagedLauncher(launcher)) {
            Path legacyAot = buddy.resolve("aot");
            Path target = root.resolve("cache/aot").resolve(Compatibility.hash(launcher.toRealPath().toString().getBytes(StandardCharsets.UTF_8)));
            for (Path reference : launcherFiles(launcher)) {
                if (legacyAot.equals(reference.getParent()) && isAot(reference)
                        || isClasspathJar(reference) && Set.of(legacyAot.resolve("installed-classes"), legacyAot.resolve("pzfb")).contains(reference.getParent())) {
                    copy(reference, target.resolve(legacyAot.relativize(reference)), files);
                }
            }
            copy(legacyAot.resolve("launcher-before-aot.json"), target.resolve("launcher-before-aot.json"), files);
        }
        write(inventory, files.toString());
    }

    private void copy(Path source, Path target, JSONArray files) throws IOException {
        copy(source, target, files, null);
    }

    private void copy(Path source, Path target, JSONArray files, Map<String, Path> objects) throws IOException {
        if (!Files.exists(source, NOFOLLOW_LINKS)) return;
        BasicFileAttributes attributes = plain(source);
        if (attributes.isDirectory()) {
            for (Path child : children(source)) {
                String name = child.getFileName().toString();
                if (!name.endsWith(".lock") && !name.startsWith(".stage-") && !name.endsWith(".tmp")) {
                    copy(child, target.resolve(child.getFileName()), files, objects);
                }
            }
            return;
        }
        if (!attributes.isRegularFile()) throw new IOException("Unexpected PZO migration entry: " + source);
        ensureDirectory(target.getParent());
        String identity = hash(source);
        boolean immutable = objects != null && relative(root.resolve("sources/history"), target).matches("[^/]+/[a-f0-9]{64}/payload/.+");
        if (!Files.exists(target, NOFOLLOW_LINKS) && immutable) {
            Path original = objects.get(identity);
            if (original != null) {
                plain(original);
                try { Files.createLink(target, original); }
                catch (UnsupportedOperationException | IOException unsupported) { /* File systems without hard links use a verified copy. */ }
            }
        }
        if (!Files.exists(target, NOFOLLOW_LINKS)) copyFile(source, target, identity);
        if (!identity.equals(hash(target))) throw new IOException("PZO migration destination differs: " + target);
        if (immutable) objects.putIfAbsent(identity, target);
        files.put(new JSONObject().put("old", source.toString()).put("new", root.relativize(target).toString()).put("sha256", identity));
    }

    private static void copyFile(Path source, Path target, String identity) throws IOException {
        Path stage = Files.createTempFile(target.getParent(), ".import-", ".tmp");
        try {
            try (var input = Files.newInputStream(source, NOFOLLOW_LINKS);
                 var output = Files.newOutputStream(stage, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                input.transferTo(output);
            }
            if (!identity.equals(hash(stage)) || !identity.equals(hash(source))) throw new IOException("Source changed during copy: " + source);
            Files.move(stage, target);
        } finally { Files.deleteIfExists(stage); }
    }

    private boolean retireLegacyFiles() throws IOException {
        plain(inventory);
        JSONArray entries = new JSONArray(Files.readString(inventory));
        Path launcher = LauncherAot.activeLauncher();
        Set<Path> pins = launcher == null ? Set.of() : launcherPins(launcher);
        Set<Path> parents = new HashSet<>();
        boolean deferred = false;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            Path source = Path.of(entry.getString("old")).toAbsolutePath().normalize();
            Path destination = root.resolve(entry.getString("new")).normalize();
            if (!ownedLegacy(source) || !destination.startsWith(root) || destination.equals(root)) throw new IOException("Invalid PZO migration inventory entry");
            if (!Files.exists(source, NOFOLLOW_LINKS)) continue;
            if (isAot(source) || isClasspathJar(source)) {
                if (pins.contains(source)) continue;
                if (processReferences(source)) {
                    deferred = true;
                    continue;
                }
            }
            String expected = entry.getString("sha256");
            if (!Files.exists(destination, NOFOLLOW_LINKS) && destination.startsWith(root.resolve("sources/PZ_Optimization.pending"))) {
                destination = root.resolve("sources/PZ_Optimization").resolve(root.resolve("sources/PZ_Optimization.pending").relativize(destination));
                if (Files.exists(destination, NOFOLLOW_LINKS) && !expected.equals(hash(destination))) continue;
            }
            if (Files.isRegularFile(destination, NOFOLLOW_LINKS) && expected.equals(hash(source))) {
                plain(destination);
                plain(source);
                Files.delete(source);
                for (Path parent = source.getParent(); ownedLegacy(parent); parent = parent.getParent()) parents.add(parent);
            }
        }
        for (Path parent : parents.stream().sorted(Comparator.comparingInt(Path::getNameCount).reversed()).toList()) {
            if (Files.exists(parent, NOFOLLOW_LINKS) && children(parent).isEmpty()) {
                plain(parent);
                try { Files.delete(parent); }
                catch (DirectoryNotEmptyException changed) { /* A writer appeared after enumeration. */ }
            }
        }
        removeDeadProcesses(buddy);
        pruneLegacyAot();
        return !deferred;
    }

    private boolean ownedLegacy(Path path) {
        return path.startsWith(profile.resolve("PZ_Optimization")) || path.startsWith(profile.resolve("PZ_Optimization.pending"))
            || path.startsWith(profile.resolve("PZOptPreloader/sources")) || path.startsWith(profile.resolve("pzopt"))
            || path.startsWith(buddy.resolve("aot"));
    }

    private void pruneLegacyAot() throws IOException {
        Path launcher = LauncherAot.activeLauncher();
        if (launcher == null || !isManagedLauncher(launcher)) return;
        Set<Path> preserve = launcherPins(launcher);
        removeUnreferencedAot(buddy.resolve("aot"), preserve);
        Path legacy = profile.resolve("pzopt/preloader-client.aot");
        if (Files.exists(legacy, NOFOLLOW_LINKS) && !preserve.contains(legacy) && !processReferences(legacy) && plain(legacy).isRegularFile()) {
            Files.delete(legacy);
        }
    }

    static Set<Path> launcherPins(Path launcher) throws IOException {
        Set<Path> preserve = new HashSet<>();
        for (Path file : children(launcher.toAbsolutePath().getParent())) {
            String name = file.getFileName().toString();
            if (name.startsWith("ProjectZomboid") && name.endsWith(".json")) preserve.addAll(launcherFiles(file));
        }
        preserve.addAll(launcherFiles(launcher));
        return preserve;
    }

    private void discardRegenerableReports() throws IOException {
        for (String name : List.of("update-releases.json", "mod-compat.txt")) {
            Path file = profile.resolve("pzopt").resolve(name);
            if (Files.exists(file, NOFOLLOW_LINKS) && plain(file).isRegularFile()) Files.delete(file);
        }
    }

    private void pruneRedundantBackups() throws IOException {
        List<Path> snapshots = new ArrayList<>();
        Path history = profile.resolve("PZOptPreloader/sources");
        for (Path revision : children(history)) {
            if (!revision.getFileName().toString().matches("[a-zA-Z0-9_-]+") || !plain(revision).isDirectory()) continue;
            for (Path entry : children(revision)) {
                if (entry.getFileName().toString().matches("[a-f0-9]{64}") && plain(entry).isDirectory()) snapshots.add(entry);
            }
        }
        if (snapshots.isEmpty()) return;
        for (Path backup : children(profile)) {
            if (!backup.getFileName().toString().matches("PZ_Optimization\\.backup-[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                    || !Files.isRegularFile(backup.resolve("pzoptpreloader-release.properties"), NOFOLLOW_LINKS)
                    || processReferences(backup)) continue;
            plain(backup);
            if (duplicateBackup(backup, snapshots)) deleteTree(backup);
        }
    }

    private static boolean duplicateBackup(Path backup, List<Path> snapshots) throws IOException {
        List<Path> files = new ArrayList<>();
        collect(backup, files);
        Map<String, String> required = new HashMap<>();
        for (Path file : files) {
            if (!plain(file).isRegularFile()) continue;
            String name = relative(backup, file);
            if (Payload.runtimeFile(name) || name.equals("pzopt-files.txt")) required.put(name, hash(file));
            else if (!name.equals("pzoptpreloader-release.properties") && !name.startsWith("pzopt/agent/")
                    && !name.startsWith("pzopt/uninstall/") && !name.startsWith("pzopt/licenses/")
                    && !Set.of("pzopt-launch.cmd", "Uninstall-PZ-Optimization.cmd", "uninstall-pz-optimization.bash").contains(name)) return false;
        }
        if (!required.containsKey("pzopt/build-info.properties") || !required.containsKey("pzopt-files.txt")) return false;
        for (Path snapshot : snapshots) {
            Path metadata = snapshot.resolve("snapshot.json");
            if (!Files.isRegularFile(metadata, NOFOLLOW_LINKS) || !plain(metadata).isRegularFile()) continue;
            JSONObject stored;
            try { stored = new JSONObject(Files.readString(metadata)).getJSONObject("files"); }
            catch (org.json.JSONException damaged) { continue; }
            if (!required.entrySet().stream().allMatch(entry -> entry.getValue().equalsIgnoreCase(stored.optString(entry.getKey())))) continue;
            boolean intact = true;
            for (var entry : required.entrySet()) {
                Path counterpart = snapshot.resolve("payload").resolve(entry.getKey());
                if (!Files.isRegularFile(counterpart, NOFOLLOW_LINKS) || !entry.getValue().equals(hash(counterpart))) { intact = false; break; }
            }
            if (intact) return true;
        }
        return false;
    }

    private static String relative(Path base, Path file) { return base.relativize(file).toString().replace('\\', '/'); }

    static Set<Path> launcherFiles(Path launcher) throws IOException {
        JSONArray args = launcherArgs(launcher);
        List<String> values = new ArrayList<>();
        if (args != null) for (int i = 0; i < args.length(); i++) values.add(args.optString(i));
        return cacheReferences(launcher.toAbsolutePath().getParent(), values);
    }

    static Set<Path> cacheReferences(Path base, List<String> arguments) {
        Set<Path> paths = new HashSet<>();
        for (String arg : arguments) {
            if (arg.startsWith("-XX:AOTCache=") || arg.startsWith("-XX:AOTCacheOutput=")) {
                paths.add(base.resolve(arg.substring(arg.indexOf('=') + 1)).normalize());
            } else if (arg.startsWith("-Djava.class.path=")) {
                for (String entry : arg.substring("-Djava.class.path=".length()).split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                    if (!entry.isBlank()) paths.add(base.resolve(entry).normalize());
                }
            }
        }
        return paths;
    }

    private static boolean isManagedLauncher(Path launcher) throws IOException {
        JSONArray args = launcherArgs(launcher);
        if (args != null) for (int i = 0; i < args.length(); i++) {
            if (args.optString(i).equals("-Dpzoptpreloader.aotManaged=true")) return true;
        }
        return false;
    }

    private static JSONArray launcherArgs(Path launcher) throws IOException {
        plain(launcher);
        return new JSONObject(Files.readString(launcher).replaceFirst("^\ufeff", "")).optJSONArray("vmArgs");
    }

    static void removeUnreferencedAot(Path directory, Set<Path> preserve) throws IOException {
        for (Path file : children(directory)) {
            if (isAot(file) && !preserve.contains(file) && !processReferences(file) && plain(file).isRegularFile()) Files.delete(file);
        }
        for (String folder : List.of("installed-classes", "pzfb")) {
            for (Path file : children(directory.resolve(folder))) {
                if (isClasspathJar(file) && !preserve.contains(file) && !processReferences(file) && plain(file).isRegularFile()) Files.delete(file);
            }
        }
    }

    static void recordAotReferences(Path process, Set<Path> paths) throws IOException {
        List<String> files = paths.stream().filter(file -> isAot(file) || isClasspathJar(file))
            .map(Path::toString).sorted().toList();
        if (files.isEmpty()) return;
        ensureDirectory(process);
        write(process.resolve("aot-pins"), new JSONArray(files).toString());
    }

    static Set<Path> activeAotReferences(Path processes) throws IOException {
        Set<Path> paths = new HashSet<>();
        for (Path process : children(processes)) {
            if (!Boolean.TRUE.equals(processAlive(process))) continue;
            Path marker = process.resolve("client/aot-pins");
            if (!Files.exists(marker, NOFOLLOW_LINKS) || !plain(marker).isRegularFile()) continue;
            JSONArray files = new JSONArray(Files.readString(marker));
            for (int i = 0; i < files.length(); i++) paths.add(Path.of(files.getString(i)).toAbsolutePath().normalize());
        }
        return paths;
    }

    static void removeUnusedHelpers(Path cache, Path selected) throws IOException {
        for (Path directory : children(cache)) {
            if (directory.equals(selected) || !directory.getFileName().toString().matches("[0-9a-f]{24}")) continue;
            try {
                if (!plain(directory).isDirectory()) continue;
                Path publish = directory.resolve("publish.lock");
                List<Path> files = children(directory);
                boolean known = true;
                for (Path file : files) {
                    String name = file.getFileName().toString();
                    BasicFileAttributes attributes = plain(file);
                    if (!attributes.isRegularFile() || !(name.equals("pzopt.jar") || name.matches("pzopt-[0-9]+\\.tmp")
                            || name.equals("publish.lock") && attributes.size() == 0)) {
                        known = false;
                        break;
                    }
                }
                if (!known) continue;
                try (FileChannel publisher = lockChannel(publish); FileLock guard = publisher.tryLock()) {
                    if (guard == null) continue;
                    for (Path file : files) if (!file.equals(publish)) {
                        plain(file);
                        Files.delete(file);
                    }
                } catch (OverlappingFileLockException active) {
                    continue;
                }
                plain(publish);
                Files.delete(publish);
                plain(directory);
                Files.delete(directory);
            } catch (IOException error) {
                System.err.println("[PZOptPreloader] previous helper files retained: " + error);
            }
        }
    }

    private static boolean isAot(Path file) {
        return file.getFileName().toString().matches("client-[a-f0-9]{24}\\.aot");
    }

    private static boolean isClasspathJar(Path file) {
        return file.getFileName().toString().matches("(?:classes|color)-[a-f0-9]{64}\\.jar");
    }

    private static boolean processReferences(Path file) {
        String path = file.toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (ManagementFactory.getRuntimeMXBean().getInputArguments().stream().anyMatch(arg -> arg.replace('\\', '/').toLowerCase(Locale.ROOT).contains(path))) return true;
        try (var processes = ProcessHandle.allProcesses()) {
            return processes.anyMatch(process -> process.info().commandLine().orElse("").replace('\\', '/').toLowerCase(Locale.ROOT).contains(path));
        }
    }

    static void removeDeadProcesses(Path directory) throws IOException {
        for (Path process : children(directory)) {
            if (!Boolean.FALSE.equals(processAlive(process))) continue;
            if (!plain(process).isDirectory()) continue;
            List<Path> roles = children(process);
            if (roles.stream().anyMatch(role -> !Set.of("client", "server").contains(role.getFileName().toString()))) continue;
            for (Path role : roles) {
                if (children(role).stream().anyMatch(file -> !Set.of("pzopt.jar", "filtered-media", "aot-pins").contains(file.getFileName().toString()))) continue;
                try { deleteTree(role); }
                catch (IOException error) { System.err.println("[PZOptPreloader] previous process files retained: " + error); }
            }
            if (children(process).isEmpty()) { plain(process); Files.delete(process); }
        }
    }

    private static Boolean processAlive(Path process) {
        String[] parts = process.getFileName().toString().split("-", 2);
        if (!parts[0].matches("[0-9]{1,10}") || parts.length == 2 && !parts[1].matches("[0-9]{1,15}")) return null;
        return ProcessHandle.of(Long.parseLong(parts[0])).filter(handle -> parts.length == 1 || handle.info().startInstant()
            .map(start -> Long.toString(start.toEpochMilli()).equals(parts[1])).orElse(true)).isPresent();
    }

    static void deleteTree(Path directory) throws IOException {
        List<Path> paths = new ArrayList<>();
        collect(directory, paths);
        for (Path path : paths) { plain(path); Files.delete(path); }
    }

    static void collect(Path path, List<Path> paths) throws IOException {
        if (plain(path).isDirectory()) for (Path child : children(path)) collect(child, paths);
        paths.add(path);
    }

    static List<Path> children(Path directory) throws IOException {
        if (!Files.exists(directory, NOFOLLOW_LINKS)) return List.of();
        if (!plain(directory).isDirectory()) throw new IOException("Expected directory: " + directory);
        try (var children = Files.list(directory)) { return children.sorted().toList(); }
    }

    static void ensureDirectory(Path directory) throws IOException {
        if (!Files.exists(directory, NOFOLLOW_LINKS)) {
            ensureDirectory(directory.getParent());
            try { Files.createDirectory(directory); }
            catch (FileAlreadyExistsException concurrent) { /* Another start created it. */ }
        }
        if (!plain(directory).isDirectory()) throw new IOException("Expected directory: " + directory);
    }

    static BasicFileAttributes plain(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        BasicFileAttributes result = attributes(absolute);
        for (Path parent = absolute.getParent(); parent != null; parent = parent.getParent()) attributes(parent);
        return result;
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        BasicFileAttributes result = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (result.isSymbolicLink() || result.isOther()) throw new IOException("Linked PZO storage path refused: " + path);
        return result;
    }

    private static String hash(Path path) throws IOException {
        if (!plain(path).isRegularFile()) throw new IOException("Expected regular file: " + path);
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        try (InputStream input = new DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), digest)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static FileChannel lockChannel(Path path) throws IOException {
        plain(path.getParent());
        return FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
    }

    private static void write(Path path, String content) throws IOException {
        plain(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), ".migration-", ".tmp");
        try {
            try (FileChannel output = FileChannel.open(temp, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                ByteBuffer bytes = StandardCharsets.UTF_8.encode(content);
                while (bytes.hasRemaining()) output.write(bytes);
                output.force(true);
            }
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
}
