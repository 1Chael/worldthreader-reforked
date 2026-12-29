package no2.worldthreader.common.thread;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/** Watchdog-thread-only helpers for bounded debug/incident files. All best-effort. */
public final class DebugLogFiles {
    private DebugLogFiles() {}

    public static Path writeIncident(Path incidentsDir, String type, String content, int keep,
                                     long folderCapBytes, String header) {
        try {
            Files.createDirectories(incidentsDir);
            Path out = incidentsDir.resolve(System.currentTimeMillis() + "-" + sanitize(type) + ".txt.gz");
            writeGzip(out, header + "\n" + content);
            pruneIncidents(incidentsDir, Math.max(1, keep));
            pruneFolder(incidentsDir.getParent(), folderCapBytes, out);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void writeGzip(Path out, String content) throws IOException {
        if (out.getParent() != null) Files.createDirectories(out.getParent());
        try (OutputStream fos = Files.newOutputStream(out);
             var gzip = new GZIPOutputStream(new BufferedOutputStream(fos))) {
            gzip.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void pruneIncidents(Path incidentsDir, int keep) {
        try (var stream = Files.list(incidentsDir)) {
            List<Path> files = stream.filter(p -> p.getFileName().toString().endsWith(".txt.gz"))
                    .sorted(Comparator.comparingLong(DebugLogFiles::mtime).reversed()).toList();
            for (int i = keep; i < files.size(); i++) deleteQuietly(files.get(i));
        } catch (Throwable ignored) {}
    }

    /** Deletes oldest files under root (recursively) until total <= cap. Never deletes preserve. */
    public static void pruneFolder(Path root, long capBytes, Path... preserve) {
        if (root == null || !Files.isDirectory(root) || capBytes <= 0) return;
        try {
            java.util.Set<Path> keep = new java.util.HashSet<>();
            for (Path p : preserve) if (p != null) keep.add(p.toAbsolutePath().normalize());
            List<Path> files;
            try (var stream = Files.walk(root)) {
                files = stream.filter(Files::isRegularFile).sorted(Comparator.comparingLong(DebugLogFiles::mtime)).toList();
            }
            long total = 0;
            for (Path p : files) total += size(p);
            for (Path p : files) {
                if (total <= capBytes) break;
                if (keep.contains(p.toAbsolutePath().normalize())) continue;
                long sz = size(p);
                if (deleteQuietly(p)) total -= sz;
            }
        } catch (Throwable ignored) {}
    }

    public static String header(String kind, String commit) {
        return "# worldthreader " + kind + " commit=" + commit + " time=" + Instant.now();
    }

    private static String sanitize(String s) {
        return s == null ? "incident" : s.replaceAll("[^A-Za-z0-9_-]", "-");
    }
    private static long mtime(Path p) { try { return Files.getLastModifiedTime(p).toMillis(); } catch (Throwable e) { return 0L; } }
    private static long size(Path p) { try { return Files.size(p); } catch (Throwable e) { return 0L; } }
    private static boolean deleteQuietly(Path p) { try { return Files.deleteIfExists(p); } catch (Throwable e) { return false; } }
}
