package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import net.bytebuddy.jar.asm.ClassReader;

/** Uses the reviewed PZO release's own checked method selection without starting its Java agent. */
final class FasterConditions {
    static final String AGENT = "pzopt/agent/pzopt-agent.jar";
    static final String DONORS = "pzopt/branches/";
    private static final String SERVER_OPTION = "pzoptpreloader.serverBranches";

    record Selection(boolean available, Set<String> targets, int methods, List<String> skipped, String ids) {
        private static final Selection UNAVAILABLE = new Selection(false, Set.of(), 0, List.of(), "");
        private static final Selection OFF = new Selection(true, Set.of(), 0, List.of(), "");

        void activate() {
            if (targets.isEmpty()) return;
            // PZO reads both values once in Br.<clinit>. Branch 137 reads a visibility
            // mask that FBORenderCell only maintains while Br.ON is true.
            System.setProperty("pzopt.branch.ids", ids);
            System.setProperty("pzopt.branch.mode", "solo");
        }
    }

    private FasterConditions() { }

    static boolean supports(Payload payload) {
        return NativeSource.hasBranchRepairs(NativeSource.sourceCommit(payload));
    }

    static boolean sourceInput(Payload payload, String name) {
        return supports(payload) && (name.equals(AGENT) || name.startsWith(DONORS) && name.endsWith(".class"));
    }

    static Selection prepare(Payload payload, Map<String, byte[]> definitions, Set<String> loaded, boolean server) {
        if (!supports(payload)) return Selection.UNAVAILABLE;
        try {
            Path agent = verifyInputs(payload);
            Properties settings = options();
            if (server) settings.setProperty("branches", "checked".equals(System.getProperty(SERVER_OPTION)) ? "checked" : "off");
            // Only the two supported menu modes are forwarded to the reviewed transformer.
            if (!"checked".equalsIgnoreCase(settings.getProperty("branches", "checked").trim()))
                return Selection.OFF;
            try (URLClassLoader loader = new URLClassLoader(new URL[] {agent.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
                 JarFile game = new JarFile(Compatibility.gameJar().toFile())) {
                Class<?> optionsType = loader.loadClass("pzoptagent.Settings");
                var settingsObject = accessible(optionsType.getDeclaredConstructor(Properties.class, Properties.class))
                    .newInstance(new Properties(), settings);
                String spec = (String) accessible(optionsType.getDeclaredMethod("branchSpec")).invoke(settingsObject);
                if (spec == null) return Selection.OFF;
                if (loaded.contains("pzopt/Br")) throw new IOException("PZO branch state already loaded");
                Class<?> engineType = loader.loadClass("pzoptagent.Branches");
                Object engine = accessible(engineType.getDeclaredConstructor(String.class, Path.class, Path.class))
                    .newInstance(spec, payload.root.resolve(DONORS), payload.root.resolve("pzopt/overrides"));
                // Keep the transformer's sorted index, including IDs for skipped classes.
                // Its generated methods address the same slots as the standalone loader.
                if (!"solo".equals(accessible(engineType.getDeclaredField("mode")).get(engine)))
                    throw new IOException("Unexpected PZO checked mode");
                var selected = (TreeSet<?>) accessible(engineType.getDeclaredField("ids")).get(engine);
                if (selected.isEmpty()) return Selection.OFF;
                String ids = String.join(",", selected.stream().map(Integer.class::cast).map(String::valueOf).toList());
                Set<?> candidates = (Set<?>) accessible(engineType.getDeclaredMethod("classes")).invoke(engine);
                var transform = accessible(engineType.getDeclaredMethod("form", ClassLoader.class, String.class, byte[].class));
                Map<String, byte[]> changed = new TreeMap<>();
                List<String> skipped = new ArrayList<>();
                int methodCount = 0;
                for (String name : new TreeSet<>(candidates.stream().map(String.class::cast).toList())) {
                    // Dedicated keeps its existing curated families and never enables a new render class.
                    if (server && !payload.selected(name, true)) continue;
                    // The standalone sprite donor calls pzoptStock_render, which its ordinary input never declares.
                    if (name.equals("zombie/core/sprite/GenericSpriteRenderState")) {
                        skipped.add(name);
                        continue;
                    }
                    if (loaded.contains(name) || !server && payload.manualAdpPhysics()
                            && name.equals(ManualAdpCompatibility.SIMULATION)) {
                        skipped.add(name);
                        continue;
                    }
                    var stock = game.getJarEntry(name + ".class");
                    if (stock == null) continue;
                    byte[] prepared = definitions.get(name);
                    if (prepared == null) {
                        try (var in = game.getInputStream(stock)) { prepared = in.readAllBytes(); }
                    }
                    byte[] original = payload.classes.containsKey(name) ? payload.baseClassBytes(name) : prepared;
                    if (ModelLifetimeRepair.DATA.equals(name) && ModelLifetimeRepair.applies(payload)) {
                        try (var in = game.getInputStream(stock)) { original = in.readAllBytes(); }
                    }
                    byte[] rewritten = (byte[]) transform.invoke(engine, RuntimeState.class.getClassLoader(), name, prepared);
                    if (rewritten == null || Arrays.equals(rewritten, prepared)) continue;
                    if (!name.equals(new ClassReader(rewritten).getClassName()))
                        throw new IOException("Unexpected PZO branch definition: " + name);
                    Map<String, String> before = Compatibility.methods(prepared);
                    Set<String> branches = methodChanges(before, Compatibility.methods(rewritten));
                    if (branches.isEmpty()) continue;
                    Set<String> preloaderChanges = methodChanges(Compatibility.methods(original), before);
                    if (!java.util.Collections.disjoint(branches, preloaderChanges)) {
                        skipped.add(name);
                        continue;
                    }
                    changed.put(name, rewritten);
                    methodCount += (int) branches.stream().filter(before::containsKey).count();
                }
                Map<String, byte[]> composed = new TreeMap<>(definitions);
                composed.putAll(changed);
                ClassReferences.verify(composed, game);
                definitions.putAll(changed);
                return new Selection(true, Set.copyOf(changed.keySet()), methodCount, List.copyOf(skipped), ids);
            }
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError failure) {
            Throwable cause = failure instanceof InvocationTargetException invocation ? invocation.getCause() : failure;
            System.err.println("[PZOptPreloader] Faster conditions unavailable: " + cause);
            return Selection.UNAVAILABLE;
        }
    }

    private static Set<String> methodChanges(Map<String, String> before, Map<String, String> after) {
        Set<String> changed = new TreeSet<>(before.keySet());
        changed.addAll(after.keySet());
        changed.removeIf(key -> java.util.Objects.equals(before.get(key), after.get(key)));
        return changed;
    }

    private static Properties options() throws IOException {
        String configured = System.getProperty("pzopt.userOptionsFile");
        Path file = configured == null ? SourcePaths.configDirectory().resolve("pzopt/options.ini") : Path.of(configured);
        Properties options = new Properties();
        if (Files.isRegularFile(file)) try (var input = Files.newBufferedReader(file)) { options.load(input); }
        for (String key : List.of("enabled", "catZombiesEnabled")) {
            String override = System.getProperty("pzopt." + key);
            if (override != null) options.setProperty(key, override);
        }
        return options;
    }

    private static Path verifyInputs(Payload payload) throws IOException {
        var profile = NativeSource.profile(payload);
        Path agent = verifiedFile(payload.root, AGENT, profile.getString("conditionAgentSha256"));
        var expected = profile.getJSONObject("conditionClasses");
        Path donors = payload.root.resolve(DONORS);
        try (var files = Files.walk(donors)) {
            long count = files.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".class")).count();
            if (count != expected.length()) throw new IOException("PZO branch input inventory differs");
        }
        for (String name : expected.keySet()) verifiedFile(payload.root, DONORS + name + ".class", expected.getString(name));
        return agent;
    }

    private static Path verifiedFile(Path root, String relative, String hash) throws IOException {
        Path path = root.resolve(relative).toRealPath();
        if (!path.startsWith(root) || !Files.isRegularFile(path) || !hash.equals(Compatibility.hash(Files.readAllBytes(path))))
            throw new IOException("Unreviewed Faster conditions input: " + relative);
        return path;
    }

    private static <T extends AccessibleObject> T accessible(T member) {
        member.setAccessible(true);
        return member;
    }
}
