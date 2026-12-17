package antikristianos.pzoptpreloader;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Passes the current invocation to a helper that waits for the full JVM exit. */
public final class ClientRestart {
    private ClientRestart() { }

    static void schedule() throws Exception {
        ProcessHandle process = ProcessHandle.current();
        List<String> command = currentCommand(process.info());
        Instant start = process.info().startInstant().orElseThrow(() -> new IOException("Game process start time unavailable"));
        Path javaBin = Path.of(System.getProperty("java.home"), "bin");
        Path java = javaBin.resolve(isWindows() ? "javaw.exe" : "java");
        if (isWindows() && !Files.isRegularFile(java)) java = javaBin.resolve("java.exe");
        Path classes = Path.of(ClientRestart.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<String> helper = new ArrayList<>(List.of(java.toString(), "--disable-@files", "-cp", classes.toString(),
            ClientRestart.class.getName(), Long.toString(process.pid()), start.toString()));
        helper.addAll(command);
        new ProcessBuilder(helper).redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    static List<String> currentCommand(ProcessHandle.Info info) throws IOException {
        String executable = info.command().orElseThrow(() -> new IOException("Game launcher unavailable"));
        List<String> command = new ArrayList<>();
        command.add(executable);
        if (isWindows()) command.addAll(windowsArguments());
        else command.addAll(Arrays.asList(info.arguments().orElseThrow(() -> new IOException("Game arguments unavailable"))));
        return command;
    }

    private static boolean isWindows() { return System.getProperty("os.name", "").startsWith("Windows"); }

    private static List<String> windowsArguments() throws IOException {
        // Windows ProcessHandle exposes the executable but omits argv. Use the OS parser
        // so paths and switches supplied by Steam or a custom launcher survive the restart.
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32.dll", arena);
            SymbolLookup shell = SymbolLookup.libraryLookup("shell32.dll", arena);
            var getCommandLine = linker.downcallHandle(kernel.findOrThrow("GetCommandLineW"), FunctionDescriptor.of(ValueLayout.ADDRESS));
            var parse = linker.downcallHandle(shell.findOrThrow("CommandLineToArgvW"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            var free = linker.downcallHandle(kernel.findOrThrow("LocalFree"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MemorySegment count = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment line = (MemorySegment) getCommandLine.invokeExact();
            MemorySegment argv = (MemorySegment) parse.invokeExact(line, count);
            if (argv.equals(MemorySegment.NULL)) throw new IOException("Windows could not read the game command line");
            try {
                int length = count.get(ValueLayout.JAVA_INT, 0);
                MemorySegment entries = argv.reinterpret(length * ValueLayout.ADDRESS.byteSize());
                List<String> arguments = new ArrayList<>();
                for (int i = 1; i < length; i++) {
                    MemorySegment argument = entries.getAtIndex(ValueLayout.ADDRESS, i).reinterpret(65536);
                    arguments.add(argument.getString(0, StandardCharsets.UTF_16LE));
                }
                return arguments;
            } finally {
                free.invoke(argv);
            }
        } catch (Throwable failure) {
            throw new IOException("Could not capture Windows launcher arguments", failure);
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 3) throw new IllegalArgumentException("Expected parent identity and game command");
        long pid = Long.parseLong(args[0]);
        Instant start = Instant.parse(args[1]);
        ProcessHandle.of(pid).filter(process -> process.info().startInstant().map(start::equals).orElse(true))
            .ifPresent(process -> process.onExit().join());
        new ProcessBuilder(Arrays.asList(args).subList(2, args.length)).inheritIO().start();
    }
}
