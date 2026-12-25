package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import me.zed_0xff.zombie_buddy.Agent;
import net.bytebuddy.jar.asm.*;
import zombie.ZomboidFileSystem;

/** Storage locations shared by the client and the servers using the same game profile. */
public final class RuntimeStorage {
    private static volatile StorageMigration migration;
    private static volatile Path root;
    private static volatile Path aotDirectory;
    private static FileLock helperUse;

    private RuntimeStorage() { }

    static void start(String revision) throws IOException {
        if (!Build423Compatibility.supportsRevision(revision) || System.getProperty("pzoptpreloader.source") != null) return;
        Path profile = SourceHistory.canonicalLocation(SourcePaths.configDirectory());
        StorageMigration selected = new StorageMigration(profile, SourceHistory.canonicalLocation(Agent.configDir()));
        selected.start();
        migration = selected;
        root = selected.root;
        if (System.getProperty("pzopt.userOptionsFile") == null) {
            System.setProperty("pzopt.userOptionsFile", root.resolve("pzopt/options.ini").toString());
        }
        Runtime.getRuntime().addShutdownHook(new Thread(RuntimeStorage::retireCaches, "PZOptPreloader-storage"));
    }

    static void ready() {
        StorageMigration current = migration;
        if (current != null) {
            try { current.ready(); }
            catch (IOException error) { System.err.println("[PZOptPreloader] storage checkpoint: " + error); }
        }
    }

    static Path sourceConfig(Path legacy) {
        return root == null ? legacy : root.resolve("sources");
    }

    static boolean managedConfig(Path config) {
        return root != null && root.resolve("sources").equals(config.toAbsolutePath().normalize());
    }

    static synchronized JarFile openHelperJar(Payload payload, boolean server) throws IOException {
        if (root == null) return new JarFile(payload.cacheJar(Agent.configDir(), server).toFile());
        String role = server ? "server" : "client";
        Path cache = root.resolve("cache/helpers").resolve(role);
        try (FileChannel channel = cacheLock(role); FileLock guard = channel.lock()) {
            Path file = payload.reuseHelperJar(cache, processDirectory(role), server);
            FileChannel lease = StorageMigration.lockChannel(file.resolveSibling("publish.lock"));
            JarFile jar;
            try {
                helperUse = lease.lock(0, Long.MAX_VALUE, true);
                jar = new JarFile(file.toFile());
            } catch (IOException | RuntimeException error) {
                lease.close();
                throw error;
            }
            // The JVM can resolve further classes from this JAR long after the preload returns.
            // Keep the shared lock until the OS closes this process's handles.
            try { StorageMigration.removeUnusedHelpers(cache, file.getParent()); }
            catch (IOException error) { System.err.println("[PZOptPreloader] " + role + " helper cleanup deferred: " + error); }
            return jar;
        }
    }

    private static Path processDirectory(String role) throws IOException {
        ProcessHandle process = ProcessHandle.current();
        long start = process.info().startInstant().orElseThrow(() -> new IOException("Process start time unavailable")).toEpochMilli();
        return root.resolve("cache/processes").resolve(process.pid() + "-" + start).resolve(role);
    }

    private static FileChannel cacheLock(String role) throws IOException {
        Path state = root.resolve("state");
        StorageMigration.ensureDirectory(state);
        return StorageMigration.lockChannel(state.resolve(role + "-cache.lock"));
    }

    static synchronized LauncherAot.Result prepareAot(Path launcher, List<String> arguments, String commit, boolean enabled) throws Exception {
        Path directory = aotDirectory(launcher);
        if (root == null) return LauncherAot.prepare(launcher, directory, arguments, commit, enabled);
        try (FileChannel channel = cacheLock("client"); FileLock guard = channel.lock()) {
            Path processes = root.resolve("cache/processes");
            Set<Path> current = StorageMigration.cacheReferences(launcher.getParent(), arguments);
            StorageMigration.recordAotReferences(processDirectory("client"), current);
            LauncherAot.Result result = LauncherAot.prepare(launcher, directory, arguments, commit, enabled);
            if (result.cache() != null) {
                try {
                    Set<Path> preserve = StorageMigration.launcherPins(launcher);
                    preserve.addAll(StorageMigration.activeAotReferences(processes));
                    preserve.addAll(current);
                    preserve.add(result.cache());
                    StorageMigration.removeUnreferencedAot(directory, preserve);
                } catch (IOException | org.json.JSONException error) {
                    System.err.println("[PZOptPreloader] AOT cleanup deferred: " + error);
                }
            }
            return result;
        }
    }

    static Path aotDirectory(Path launcher) throws IOException {
        if (root == null) return Agent.configDir().resolve("PZOptPreloader/aot");
        Path path = launcher.toRealPath();
        Path directory = root.resolve("cache/aot").resolve(Compatibility.hash(path.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        StorageMigration.ensureDirectory(directory);
        aotDirectory = directory;
        return directory;
    }

    static boolean managingAot(Path directory) { return directory.equals(aotDirectory); }

    static Path aotBootstrapDirectory(Path directory) {
        return managingAot(directory) ? root.resolve("state/aot-bootstrap") : null;
    }

    public static String pzoCacheDirectory(ZomboidFileSystem fileSystem) {
        return root == null ? fileSystem.getCacheDir() : root.toString();
    }

    static byte[] routeWriters(String className, byte[] input) {
        if (root == null) return input;
        String writerMethod;
        switch (className) {
            case "pzopt/CacheDir", "pzopt/GroundState", "pzopt/Lod", "pzopt/LodCensus" -> writerMethod = null;
            case "pzopt/Updater" -> writerMethod = "cacheFile";
            case "pzopt/VehicleLightLog" -> writerMethod = "frame";
            case "zombie/iso/fboRenderChunk/FBORenderCell" -> writerMethod = "pzoptPoolFile";
            default -> { return input; }
        }
        ClassReader reader = new ClassReader(input);
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                MethodVisitor visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (writerMethod != null && !name.equals(writerMethod)) return visitor;
                return new MethodVisitor(Opcodes.ASM9, visitor) {
                    @Override public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean itf) {
                        if (opcode == Opcodes.INVOKEVIRTUAL && owner.equals("zombie/ZomboidFileSystem")
                                && name.equals("getCacheDir") && descriptor.equals("()Ljava/lang/String;")) {
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, "antikristianos/pzoptpreloader/RuntimeStorage",
                                "pzoCacheDirectory", "(Lzombie/ZomboidFileSystem;)Ljava/lang/String;", false);
                        } else {
                            super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    private static void retireCaches() {
        try {
            StorageMigration.removeDeadProcesses(root.resolve("cache/processes"));
        } catch (IOException error) {
            System.err.println("[PZOptPreloader] cache cleanup deferred: " + error);
        }
    }
}
