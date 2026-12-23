package srctracer.tools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class ToolsUtils {

    public static Path findProjectRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.exists(dir.resolve("settings.gradle.kts"))) return dir;
            dir = dir.getParent();
        }
        throw new RuntimeException("Cannot find project root (no settings.gradle.kts found)");
    }

    /**
     * Kills the process and all its descendants (e.g. the z3 started by KeY), which would otherwise keep running.
     * The process is killed first, so it cannot react to the end of a child by starting the next one.
     */
    public static void destroyProcessTree(Process process) {
        // once the process is dead, its descendants can no longer be found on Linux
        List<ProcessHandle> descendants = process.descendants().toList();
        process.destroyForcibly();
        // on Windows, this also finds a child started since the first snapshot
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        descendants.forEach(ProcessHandle::destroyForcibly);
    }

}
