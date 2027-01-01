package antikristianos.pzoptpreloader;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.jar.*;
import java.util.zip.ZipException;

/** Reads the subscribed original; no foreign implementation is shipped in this mod. */
public final class Payload {
    public final Path root;
    public final Properties build;
    public final Set<String> targets;
    private static final String ITEM_TAG = "zombie/scripting/objects/ItemTag";
    private final boolean serverItemTags;
    public final Map<String, Path> classes = new TreeMap<>();
    public final Map<String, Path> media = new TreeMap<>();
    public final Map<String, Path> resources = new TreeMap<>();
    final Map<String,String> originalClassHashes=new TreeMap<>();
    private byte[] serverVehicleZones;
    private Map<String,byte[]> prepared;
    private Map<String,byte[]> emitted;
    private boolean serverEmission;
    private Set<String> omitted=Set.of();
    private Properties effectiveBuild;
    private boolean shoreLighting;
    private boolean uiStencil;
    private ManualAdpCompatibility.Kind manualAdp=ManualAdpCompatibility.Kind.ABSENT;
    private static final ThreadLocal<Payload> VERIFIED = new ThreadLocal<>();
    public static Payload discovered()throws Exception {
        Path root=discover();Payload cached=VERIFIED.get();VERIFIED.remove();
        return cached!=null&&cached.root.equals(root)?cached:new Payload(root);
    }
    public byte[] baseClassBytes(String name)throws IOException {
        byte[] bytes=prepared==null?Files.readAllBytes(classes.get(name)):prepared.get(name);
        if(bytes==null)throw new IOException("Missing prepared definition: "+name);return bytes.clone();
    }
    private FasterConditions.Selection conditions;

    public synchronized void prepare(String actual)throws IOException {
        if(prepared!=null)return;
        Map<String,byte[]> candidate=Compatibility.prepare(this,actual);
        Properties metadata=actual.equals(build.getProperty("revision"))?null:Compatibility.effectiveBuild(this,actual);
        ManualAdpCompatibility.Kind installedManualAdp=Compatibility.isCurrent(actual)&&Compatibility.extendedSource(this)&&!RuntimeState.server
            ?ManualAdpCompatibility.detect():ManualAdpCompatibility.Kind.ABSENT;
        if(installedManualAdp!=ManualAdpCompatibility.Kind.ABSENT){
            Properties owned=new Properties();owned.putAll(metadata==null?build:metadata);
            owned.setProperty("overrides",String.join(",",Arrays.stream(owned.getProperty("overrides","").split(","))
                .filter(name->!name.equals(ManualAdpCompatibility.SIMULATION)).toList()));
            metadata=owned;
        }
        boolean restoreStartup=!RuntimeState.server&&Compatibility.isCurrent(actual)&&Compatibility.extendedSource(this);
        if(restoreStartup){
            StartupScreens.retainNativeLogos(candidate);
            Properties owned=new Properties();owned.putAll(metadata==null?build:metadata);
            owned.setProperty("overrides",String.join(",",Arrays.stream(owned.getProperty("overrides","").split(",")).filter(name->!StartupScreens.nativeLogo(name)).toList()));metadata=owned;
        }
        prepared=candidate;effectiveBuild=metadata;shoreLighting=Compatibility.isCurrent(actual)&&Compatibility.extendedSource(this);manualAdp=installedManualAdp;
        uiStencil=UiStencilRepair.enabled(actual,Compatibility.extendedSource(this),RuntimeState.server);
    }
    public String originalClassHash(String name){return originalClassHashes.get(name);}
    public Set<String> classNames(){return Collections.unmodifiableSet(emitted!=null?emitted.keySet():prepared==null?classes.keySet():prepared.keySet());}
    public boolean hasClass(String name){return emitted!=null?emitted.containsKey(name):prepared==null?classes.containsKey(name):prepared.containsKey(name);}
    public void prepareEarlyEmission(Map<String,byte[]> loaded) throws IOException {
        prepareEarlyEmission(loaded,false);
    }
    public void prepareEarlyEmission(Map<String,byte[]> loaded,boolean server) throws IOException {
        prepareEarlyEmission(loaded, server, loaded.keySet());
    }
    void prepareEarlyEmission(Map<String, byte[]> loaded, boolean server, Set<String> alreadyLoaded) throws IOException {
        Map<String,byte[]> definitions=new TreeMap<>();
        for (String name:classNames()) definitions.put(name,classBytes(name,server));
        if(NativeSource.hasAgentConditions(this)){
            EarlyClassAdapter.retainLoadedLuaConversion(definitions,loaded);
            EarlyClassAdapter.omitLoadedCoreAgentDonor(definitions,loaded);
        }
        if (!server && ModelLifetimeRepair.applies(this)) ModelLifetimeRepair.prepare(definitions);
        EarlyClassAdapter adapter=EarlyClassAdapter.prepare(definitions,loaded);
        if(NativeSource.is(this))omitted=NativeSource.omitVanilla(definitions);
        try (JarFile game=new JarFile(Compatibility.gameJar().toFile())) { ClassReferences.verify(definitions,game); }
        conditions=FasterConditions.prepare(this, definitions, alreadyLoaded, server);
        emitted=definitions;serverEmission=server;adapter.activate();
        if (FasterConditions.supports(this))
            System.out.println("[PZOptPreloader] Faster conditions: " + (!conditions.available() ? "unavailable"
                : conditions.targets().isEmpty() ? "off" : conditions.methods() + " changed methods in "
                    + conditions.targets().size() + " classes, " + conditions.skipped().size() + " classes retained"));
    }
    public boolean manualAdpPhysics(){return manualAdp!=ManualAdpCompatibility.Kind.ABSENT;}
    public boolean manualAdpOptimizedPhysics(){return manualAdp==ManualAdpCompatibility.Kind.OPTCOMPAT;}
    public static final Set<String> SERVER_TARGETS = Set.of(
        "zombie/scripting/ScriptParser", "zombie/iso/FishSchoolManager",
        "zombie/scripting/objects/Item", "zombie/MapCollisionData", "zombie/iso/IsoMetaCell",
        "zombie/iso/worldgen/WorldGenUtils", "se/krka/kahlua/luaj/compiler/LuaCompiler",
        "se/krka/kahlua/j2se/KahluaTableImpl");

    public Payload(Path directory) throws IOException {
        root = directory.toRealPath();
        SourcePolicy.requireAllowed(root);
        build = new Properties();
        try (InputStream input = Files.newInputStream(root.resolve("pzopt/build-info.properties"))) { build.load(input); }
        String list = build.getProperty("overrides", "");
        if (list.isBlank()) throw new IOException("PZ Optimization build information has no override list");
        targets = Set.copyOf(Arrays.asList(list.split(",")));
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String relative = root.relativize(file).toString().replace(File.separatorChar, '/');
                if (!runtimeFile(relative)) continue;
                Path actual = file.toRealPath();
                if (!actual.startsWith(root)) throw new IOException("Payload file leaves its source directory: " + file);
                if(NativeSource.is(this)&&relative.startsWith("pzopt/overrides/"))relative=relative.substring("pzopt/overrides/".length());
                if (relative.endsWith(".class")) classes.put(relative.substring(0, relative.length() - 6), file);
                else if (relative.startsWith("media/")) media.put(relative.toLowerCase(Locale.ROOT), file);
                else if (relative.startsWith("pzopt/")) resources.put(relative, file);
            }
        }
        for (String target : targets) if (!classes.containsKey(target)) throw new IOException("Missing override: " + target);
        // Item uses TagSet on newer builds. Its indexed tags must be selected before schema capture.
        serverItemTags = NativeSource.builtFor423(this) && classes.containsKey("pzopt/TagSet");
        if (serverItemTags && !targets.contains(ITEM_TAG))
            throw new IOException("PZO TagSet requires its matching ItemTag override");
        Path manifest = root.resolve("pzopt-files.txt");
        if (Files.isRegularFile(manifest)) {
            for (String line : Files.readAllLines(manifest)) {
                if (line.isBlank() || line.startsWith("#")) continue;
                Path required = root.resolve(line.replace('\\', '/')).normalize();
                if (!required.startsWith(root) || required.equals(root) || line.contains(":")) throw new IOException("Unsafe manifest file: " + line);
                if (!runtimeFile(root.relativize(required).toString().replace(File.separatorChar, '/'))) continue;
                if (!Files.isRegularFile(required) || !required.toRealPath().startsWith(root)) throw new IOException("Missing or unsafe manifest file: " + line);
            }
        }
    }

    /** Shared by discovery and retained originals; upstream installation tools are never runtime inputs. */
    static boolean runtimeFile(String relative) {
        String lower=relative.toLowerCase(Locale.ROOT);
        if(lower.startsWith("pzopt/agent/")||lower.startsWith("pzopt/branches/")
            ||lower.startsWith("pzopt/uninstall/")||lower.startsWith("pzopt/licenses/"))return false;
        for(String extension:List.of(".cmd",".bat",".ps1",".bash",".sh"))if(lower.endsWith(extension))return false;
        return relative.endsWith(".class")||relative.startsWith("media/")||relative.startsWith("pzopt/")||relative.startsWith("natives/");
    }

    void activateFasterConditions() {
        if (conditions != null) conditions.activate();
    }
    boolean fasterConditionsAvailable() { return conditions != null && conditions.available(); }

    public boolean selected(String name, boolean server) {
        if (conditions != null && conditions.targets().contains(name)) return true;
        if (!server && ModelLifetimeRepair.DATA.equals(name) && ModelLifetimeRepair.applies(this)) return true;
        if(omitted.contains(name))return false;
        if(!server&&shoreLighting&&StartupScreens.nativeLogo(name))return false;
        if(!server&&manualAdpPhysics()&&name.equals(ManualAdpCompatibility.SIMULATION))return false;
        if (server && name.equals(VehicleZoneRepair.TARGET)) return serverVehicleZones != null;
        if (server && serverItemTags && name.equals(ITEM_TAG)) return true;
        Set<String> selected = server ? SERVER_TARGETS : targets;
        return selected.stream().anyMatch(target -> name.equals(target) || name.startsWith(target + "$"));
    }

    public void prepareServerVehicleZones() {
        serverVehicleZones = null;
        try (InputStream stock = Payload.class.getClassLoader().getResourceAsStream(VehicleZoneRepair.TARGET + ".class")) {
            Path downloaded = classes.get(VehicleZoneRepair.TARGET);
            if (stock != null && downloaded != null)
                serverVehicleZones = VehicleZoneRepair.serverDefinition(Files.readAllBytes(downloaded), stock.readAllBytes());
        } catch (Exception error) {
            System.err.println("[PZOptPreloader] server vehicle-zone repair unavailable: " + error);
        }
        System.out.println("[PZOptPreloader] server vehicle zones: " + (serverVehicleZones == null
            ? "Vanilla retained; no verified repaired method" : "verified repair enabled; remaining IsoMetaGrid methods stay Vanilla"));
    }

    public int serverFamilyCount() { return SERVER_TARGETS.size() + (serverItemTags ? 1 : 0) + (serverVehicleZones == null ? 0 : 1); }

    public byte[] classBytes(String name, boolean server) throws IOException {
        boolean previousNative=NativeSource.enter(this);
        try {
        if (emitted!=null&&(!server||serverEmission)) {
            byte[] bytes=emitted.get(name);
            if (bytes==null) throw new IOException("Missing emitted definition: "+name);
            return bytes.clone();
        }
        if (server && name.equals(VehicleZoneRepair.TARGET)) {
            if (serverVehicleZones == null) throw new IOException("Unverified server vehicle-zone override refused");
            return serverVehicleZones.clone();
        }
        byte[] source=baseClassBytes(name);
        if(source==null)throw new IOException("Missing prepared definition: "+name);
        if(!server&&name.equals(LuaBreakpointCostRepair.TARGET)&&NativeSource.hasCompositeRepairs(NativeSource.sourceCommit(this)))
            source=LuaBreakpointCostRepair.patch(source);
        if(!server&&shoreLighting&&NativeSource.builtFor423(this))source=BushGroundCoverage.reflectionDepth(name,source);
        if(!server&&NativeSource.is(this))source=IssueSafetyRepair.patch(name,source);
        if(!server&&NativeSource.retainLighting(this)&&Build423Compatibility.supportsRevision(Compatibility.runtimeRevision()))
            source=RippleWorkerRepair.patch(name,source);
        if(!server&&NativeSource.builtFor423(this))source=VehicleLightOriginRepair.patch(name,source);
        if(!server&&NativeSource.retainLighting(this)&&NativeSource.hasCompositeRepairs(NativeSource.sourceCommit(this)))
            source=VoxelCanopySky.patch(name,source);
        if(!server&&NativeSource.is(this))source=ViewpointAnimationRepair.patch(name,source);
        if(!server&&NativeSource.is(this))source=ViewpointSkeletonRepair.patch(name,source);
        if(!server&&NativeSource.is(this))source=ViewpointTextureRepair.patch(name,source);
        if(!server&&NativeSource.currentFeatures(this))source=SeatedIsoDepthRepair.patch(name,source);
        if(!server&&NativeSource.is(this))source=SsrHashExtentRepair.patch(name,source);
        if(!server&&NativeSource.is(this))source=FogDepthCopyRepair.patch(name,source);
        if(!server&&manualAdp==ManualAdpCompatibility.Kind.STANDARD)source=ManualAdpCompatibility.keepManualPhysics(name,source);
        byte[] bytes = VehicleZoneRepair.patch(name,source);
        if (server && name.equals("zombie/MapCollisionData") && NativeSource.builtFor423(this)
                && !selected("zombie/popman/ZombiePopulationManager", true))
            return ServerPopulationSaveRepair.patch(bytes);
        if(server)return bytes;
        if(shoreLighting)bytes=StartupScreens.patch(name,bytes);
        if(!server&&NativeSource.builtFor423(this))bytes=StartupScreens.patchInitialFocus(name,bytes);
        if(shoreLighting)bytes=PhysicalShadowSources.patch(name,ShoreCloudRepair.patch(name,StandingObjectCutaway.patch(name,SchedulerProgressRepair.patch(name,ShoreWeatherRepair.patch(name,bytes)))));
        if(shoreLighting&&ShoreBloodRepair.applies(this))bytes=ShoreBloodRepair.patch(name,bytes);
        if(shoreLighting)bytes=PuddleFootprintRepair.patch(name,PuddleMatrixRepair.patch(name,WallReflectionRepair.patch(name,ShoreReceiverRepair.patch(name,TextureSamplingRepair.patch(name,ShoreFloorRepair.patch(name,bytes,NativeSource.is(this)))))));
        if(shoreLighting)bytes=StandingObjectCutaway.depthScope(name,bytes);
        if(shoreLighting)bytes=BushGroundCoverage.patch(name,bytes);
        if(NativeSource.currentFeatures(this))bytes=VehicleVegetationRepair.patch(name,bytes);
        if(shoreLighting&&NativeSource.currentFeatures(this))bytes=ViewpointNativePresentationRepair.patch(name,bytes);
        bytes=UiMoveReplayRepair.patch(name, RainTileRepair.patch(name, RainRippleRepair.patch(name, bytes)));
        if(shoreLighting)bytes=OffscreenReflectionRepair.patch(name,DoorShadowRepair.patch(name,ShoreReflectionRepair.patch(name,UiDependencyRepair.patch(name,bytes))));
        if(NativeSource.is(this))bytes=SplitScreenPacketRepair.patch(name,bytes,NativeSource.sourceCommit(this));
        if(NativeSource.currentFeatures(this)){
            boolean hairProfile=NativeSource.BUILD_423_HAIR_COMMIT.equals(NativeSource.sourceCommit(this));
            if(hairProfile)bytes=SquareLightCacheRepair.patch(name,bytes);
            if(hairProfile && shoreLighting)bytes=OpenShelterRepair.patch(name,bytes);
            if(hairProfile && WindowReflectionRepair.TARGET.equals(name))bytes=WindowReflectionRepair.patch(bytes);
            if(hairProfile && AmbientLightRepair.TARGET.equals(name))bytes=AmbientLightRepair.patch(bytes);
            if(hairProfile && VehicleModelCacheRepair.TARGET.equals(name))
                bytes=VehicleModelCacheRepair.patch(bytes);
            if(hairProfile)bytes=ClientResourceRepair.patch(name,bytes);
            bytes=NativeVehicleCharactersRepair.patch(name,bytes,hairProfile);
        }
        if(NativeSource.is(this))bytes=SplitScreenHdrRepair.patch(name,bytes,NativeSource.sourceCommit(this));
        if(SnowTrackTintRepair.targets(name)&&Build423Compatibility.supports(this,Compatibility.runtimeRevision()))
            bytes=SnowTrackTintRepair.patch(name,bytes,NativeSource.hasBranchRepairs(NativeSource.sourceCommit(this)));
        if(name.startsWith("pzopt/GroundTracks")&&NativeSource.hasBranchRepairs(NativeSource.sourceCommit(this)))
            bytes=SnowTrackMaskRepair.patch(name,bytes);
        if(shoreLighting&&NativeSource.hasCompositeRepairs(NativeSource.sourceCommit(this))){
            if(name.equals(TreeCanopyAo.TARGET))bytes=BushContactAo.patch(name,TreeCanopyAo.patch(bytes));
            if(name.equals(BushContactAo.JOB))bytes=BushContactAo.patch(name,bytes);
        }
        return uiStencil?UiStencilRepair.patch(name,bytes):bytes;
        } finally {NativeSource.leave(previousNative);}
    }

    public Path cacheJar(Path configDirectory, boolean server) throws IOException {
        Path directory = configDirectory.resolve("PZOptPreloader").resolve(Long.toString(ProcessHandle.current().pid()))
            .resolve(server ? "server" : "client");
        return writeHelperJar(directory, server);
    }

    Path writeHelperJar(Path directory, boolean server) throws IOException {
        Files.createDirectories(directory);
        // Upstream ignores resources from a file named pzopt.jar when checking stock classes.
        Path jar = directory.resolve("pzopt.jar");
        VisualExclusions.prepareMedia(this,directory);
        writeHelperEntries(jar, helperEntries(server));
        return jar;
    }

    Path reuseHelperJar(Path cache, Path process, boolean server) throws IOException {
        VisualExclusions.prepareMedia(this, process);
        Map<String, byte[]> entries = helperEntries(server);
        MessageDigest sha256;
        try { sha256 = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        for (var entry : entries.entrySet()) {
            sha256.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
            sha256.update((byte) 0);
            sha256.update(HexFormat.of().parseHex(Compatibility.hash(entry.getValue())));
        }
        // HotSpot's Windows classpath append has a shorter path limit than Java file I/O.
        Path directory = cache.resolve(HexFormat.of().formatHex(sha256.digest(), 0, 12));
        StorageMigration.ensureDirectory(directory);
        // PZO recognizes the helper by its filename when it examines stock class resources.
        Path jar = directory.resolve("pzopt.jar");
        if (helperJarMatches(jar, entries)) return jar;
        Path lockPath = directory.resolve("publish.lock");
        try (FileChannel publisher = FileChannel.open(lockPath, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = publisher.tryLock()) {
            if (lock == null) throw new IOException("Helper JAR is in use; repair deferred: " + jar);
            if (helperJarMatches(jar, entries)) return jar;
            Path temporary = Files.createTempFile(directory, "pzopt-", ".tmp");
            try {
                writeHelperEntries(temporary, entries);
                if (!InstalledClasspath.matches(temporary, entries)) throw new IOException("Generated helper JAR verification failed");
                Files.move(temporary, jar, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temporary); }
        }
        return jar;
    }

    private Map<String, byte[]> helperEntries(boolean server) throws IOException {
        Map<String, byte[]> entries = new TreeMap<>();
        for (String name : classNames()) {
            if (!server && manualAdpPhysics() && name.equals(ManualAdpCompatibility.SIMULATION)) continue;
            if (server && !name.startsWith("pzopt/") && !selected(name, true)) continue;
            entries.put(name + ".class", classBytes(name, server));
        }
        for (var entry : resources.entrySet()) {
            byte[] bytes = entry.getKey().equals("pzopt/build-info.properties") && effectiveBuild != null
                ? stableBuildInfo() : Files.readAllBytes(entry.getValue());
            entries.put(entry.getKey(), bytes);
        }
        return entries;
    }

    private static void writeHelperEntries(Path jar, Map<String, byte[]> entries) throws IOException {
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var entry : entries.entrySet()) {
                JarEntry member = new JarEntry(entry.getKey());
                member.setTime(0);
                output.putNextEntry(member);
                output.write(entry.getValue());
                output.closeEntry();
            }
        }
    }

    private byte[] stableBuildInfo() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        effectiveBuild.store(output, null);
        byte[] properties = output.toByteArray();
        int newline = 0;
        // Properties.store prepends a comment with the current time. Keep its property escaping.
        while (properties[newline] != '\n') newline++;
        return Arrays.copyOfRange(properties, newline + 1, properties.length);
    }

    private static boolean helperJarMatches(Path jar, Map<String, byte[]> entries) throws IOException {
        if (!Files.exists(jar, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!StorageMigration.plain(jar).isRegularFile()) throw new IOException("Unsafe helper JAR: " + jar);
        try { return InstalledClasspath.matches(jar, entries); }
        catch (ZipException | EOFException corrupt) { return false; }
    }

    public static Path discover() throws Exception {
        String revision = String.valueOf(Class.forName("zombie.GitVersion").getField("REVISION").get(null));
        String explicit = System.getProperty("pzoptpreloader.source");
        if(explicit!=null&&!explicit.isBlank()){
            try{return verifiedSource(Path.of(explicit),revision);}
            catch(SourceUnavailable failure){
                Path retained=SourceHistory.selected(SourcePaths.sourceConfig(),revision,List.of(failure));
                if(retained!=null)return retained;throw failure;
            }
        }
        LinkedHashSet<Path> anchors = new LinkedHashSet<>();
        anchors.add(Path.of(System.getProperty("user.dir")));
        anchors.add(Path.of(Payload.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        for (String entry : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (!entry.isBlank()) anchors.add(Path.of(entry).toAbsolutePath());
        }
        return discover(List.of(), SourcePaths.installationDirectory(), revision);
    }

    public static Path discover(Collection<Path> workshopCandidates, Path configSource, String revision) throws IOException {
        LinkedHashSet<Path> candidates = new LinkedHashSet<>();
        candidates.add(configSource);
        SourceUnavailable failure = new SourceUnavailable("missing", "No PZ Optimization payload found; install the matching GitHub release in " + configSource);
        List<SourceUnavailable> rejected=new ArrayList<>();
        for (Path candidate : candidates) {
            try { return verifiedSource(candidate, revision); }
            catch (SourceUnavailable error) {
                rejected.add(error);
                if (!error.reason.equals("missing")) failure = error;
            }
        }
        if(failure.candidate==null)failure=new SourceUnavailable(failure.reason,failure.getMessage(),configSource);
        Path retained=SourceHistory.selected(configSource.toAbsolutePath().normalize().getParent(),revision,rejected);
        if(retained!=null)return retained;
        throw failure;
    }

    public static Path verifiedSource(Path candidate, String revision) throws SourceUnavailable {
        Path root;
        try { root = normalizeSource(candidate); }
        catch (IOException error) { throw new SourceUnavailable("missing", error.getMessage(),candidate); }
        try {
            Payload payload = new Payload(root);
            if (!Compatibility.supports(payload,revision))
                throw new SourceUnavailable("incompatible", "PZ Optimization targets revision " + payload.build.getProperty("revision") + "; installed game is " + revision + "; source=" + root);
            if (!payload.classes.containsKey("pzopt/Overrides")) throw new IOException("Missing pzopt/Overrides.class");
            payload.prepare(revision); VERIFIED.set(payload);
            return root;
        } catch (SourceUnavailable error) { throw new SourceUnavailable(error.reason,error.getMessage(),root); }
        catch (IOException | RuntimeException error) { throw new SourceUnavailable("invalid", error.toString(),root); }
    }

    public static final class SourceUnavailable extends IOException {
        public final String reason;
        public final Path candidate;
        public SourceUnavailable(String reason,String message){this(reason,message,null);}
        public SourceUnavailable(String reason,String message,Path candidate){super(message);this.reason=reason;this.candidate=candidate;}
    }

    private static Path normalizeSource(Path candidate) throws IOException {
        for (Path path : List.of(candidate, candidate.resolve("pzopt-classes"),
                candidate.resolve("mods/PZ_Optimization/42/pzopt-classes"),
                candidate.resolve("mods/PZ_Optimization/42.21/pzopt-classes"))) {
            if (Files.isRegularFile(path.resolve("pzopt/build-info.properties"))) return path.toRealPath();
        }
        throw new IOException("No PZ Optimization payload at " + candidate);
    }
}
