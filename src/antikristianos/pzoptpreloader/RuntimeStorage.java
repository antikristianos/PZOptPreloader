package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import me.zed_0xff.zombie_buddy.Agent;
import net.bytebuddy.jar.asm.*;
import zombie.ZomboidFileSystem;

/** Storage locations shared by the client and the servers using the same game profile. */
public final class RuntimeStorage {
    private static volatile StorageMigration migration;
    private static volatile Path root;
    private static volatile Path aotDirectory;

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

    static Path processDirectory(boolean server) throws IOException {
        String role = server ? "server" : "client";
        if (root == null) return Agent.configDir().resolve("PZOptPreloader").resolve(Long.toString(ProcessHandle.current().pid())).resolve(role);
        ProcessHandle process = ProcessHandle.current();
        long start = process.info().startInstant().orElseThrow(() -> new IOException("Process start time unavailable")).toEpochMilli();
        Path directory = root.resolve("cache/processes").resolve(process.pid() + "-" + start).resolve(role);
        StorageMigration.ensureDirectory(directory);
        return directory;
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
            Path launcher = LauncherAot.activeLauncher();
            Path aot = aotDirectory;
            if (launcher == null || aot == null) return;
            Set<Path> preserve = StorageMigration.launcherFiles(launcher);
            List<String> current = ManagementFactory.getRuntimeMXBean().getInputArguments();
            // Only retire previous files once this process has booted with the selected cache.
            boolean usingSelected = preserve.stream().anyMatch(path -> current.contains("-XX:AOTCache=" + path));
            if (usingSelected) StorageMigration.removeUnreferencedAot(aot, StorageMigration.launcherPins(launcher));
        } catch (IOException error) {
            System.err.println("[PZOptPreloader] cache cleanup deferred: " + error);
        }
    }
}
