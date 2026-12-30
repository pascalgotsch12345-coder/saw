import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Grim Bypass Trigger Bot
 *
 * Watches a folder for new or changed files and runs a custom command
 * whenever a file is created or modified. The command string may contain
 * %s, which is replaced with the full path of the changed file.
 *
 * Usage:
 *   java -jar GrimBypassBot.jar <directory> [-c "command with %s"] [--no-recursive]
 */
public final class GrimBypassBot {

    /** Ignore repeated events for the same file inside this window (milliseconds). */
    private static final long DEBOUNCE_MS = 300L;

    private final Path root;
    private final String command;
    private final boolean recursive;
    private final Map<Path, Long> lastRun = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "grim-command");
        t.setDaemon(true);
        return t;
    });

    private GrimBypassBot(Path root, String command, boolean recursive) {
        this.root = root;
        this.command = command;
        this.recursive = recursive;
    }

    public static void main(String[] args) throws Exception {
        String path = null;
        String command = "echo File changed: %s";
        boolean recursive = true;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-c":
                case "--command":
                    if (i + 1 >= args.length) {
                        System.err.println("Missing value for " + arg);
                        usage();
                        System.exit(1);
                    }
                    command = args[++i];
                    break;
                case "--no-recursive":
                    recursive = false;
                    break;
                case "-h":
                case "--help":
                    usage();
                    return;
                default:
                    if (arg.startsWith("-")) {
                        System.err.println("Unknown option: " + arg);
                        usage();
                        System.exit(1);
                    }
                    if (path == null) {
                        path = arg;
                    } else {
                        System.err.println("Unexpected argument: " + arg);
                        usage();
                        System.exit(1);
                    }
            }
        }

        if (path == null) {
            usage();
            System.exit(1);
        }

        Path root = Paths.get(path).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            System.err.println("Not a directory: " + root);
            System.exit(1);
        }

        new GrimBypassBot(root, command, recursive).run();
    }

    private void run() throws IOException, InterruptedException {
        WatchService watcher = FileSystems.getDefault().newWatchService();
        Map<WatchKey, Path> keys = new HashMap<>();
        register(root, watcher, keys);

        System.out.println("[grim] watching  : " + root);
        System.out.println("[grim] command   : " + command);
        System.out.println("[grim] recursive : " + recursive);
        System.out.println("[grim] press Ctrl+C to stop");

        try {
            while (true) {
                WatchKey key = watcher.take();
                Path dir = keys.get(key);
                if (dir == null) {
                    continue;
                }

                for (WatchEvent<?> event : key.pollEvents()) {
                    WatchEvent.Kind<?> kind = event.kind();

                    if (kind == StandardWatchEventKinds.OVERFLOW) {
                        System.out.println("[grim] overflow - some events may have been lost");
                        continue;
                    }

                    Path name = (Path) event.context();
                    Path child = dir.resolve(name);

                    if (Files.isDirectory(child)) {
                        if (recursive && kind == StandardWatchEventKinds.ENTRY_CREATE) {
                            register(child, watcher, keys);
                        }
                        continue;
                    }

                    if (kind == StandardWatchEventKinds.ENTRY_CREATE
                            || kind == StandardWatchEventKinds.ENTRY_MODIFY) {
                        trigger(child, kind);
                    }
                }

                if (!key.reset()) {
                    keys.remove(key);
                    if (keys.isEmpty()) {
                        System.out.println("[grim] no directories left to watch");
                        break;
                    }
                }
            }
        } finally {
            watcher.close();
            executor.shutdown();
            executor.awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    private void register(Path dir, WatchService watcher, Map<WatchKey, Path> keys) throws IOException {
        if (recursive) {
            Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) throws IOException {
                    registerSingle(d, watcher, keys);
                    return FileVisitResult.CONTINUE;
                }
            });
        } else {
            registerSingle(dir, watcher, keys);
        }
    }

    private void registerSingle(Path dir, WatchService watcher, Map<WatchKey, Path> keys) throws IOException {
        WatchKey key = dir.register(watcher,
                StandardWatchEventKinds.ENTRY_CREATE,
                StandardWatchEventKinds.ENTRY_MODIFY);
        keys.put(key, dir);
    }

    private void trigger(Path file, WatchEvent.Kind<?> kind) {
        long now = System.currentTimeMillis();
        Long last = lastRun.get(file);
        if (last != null && now - last < DEBOUNCE_MS) {
            return;
        }
        lastRun.put(file, now);

        String label = (kind == StandardWatchEventKinds.ENTRY_CREATE) ? "created" : "modified";
        System.out.println("[grim] " + label + ": " + file);

        executor.submit(() -> execute(file));
    }

    private void execute(Path file) {
        String cmd = command.replace("%s", file.toString());
        try {
            ProcessBuilder pb;
            if (isWindows()) {
                pb = new ProcessBuilder("cmd.exe", "/c", cmd);
            } else {
                pb = new ProcessBuilder("sh", "-c", cmd);
            }
            pb.inheritIO();
            Process process = pb.start();
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                System.out.println("[grim] command exited with code " + exitCode);
            }
        } catch (IOException e) {
            System.out.println("[grim] failed to run command: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static void usage() {
        System.out.println("Usage: java -jar GrimBypassBot.jar <directory> [-c \"command with %s\"] [--no-recursive]");
        System.out.println();
        System.out.println("  <directory>        folder to watch");
        System.out.println("  -c, --command      command to run on create/modify");
        System.out.println("                     %s is replaced with the full path of the changed file");
        System.out.println("                     default: echo File changed: %s");
        System.out.println("  --no-recursive     watch only the given folder, not its sub folders");
        System.out.println("  -h, --help         show this help");
    }
}