package kakaoproj.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Recovers a local copy of the contents folder with several threads.
 *
 * Every output path is decided on one thread before anything is written, so no two threads can write to the
 * same file and running it again produces the same names.
 */
class LocalRecovery {
    private static final int THREADS = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
    private static final int MIN_CODE_LENGTH = 6;

    static class Result {
        int recovered;
        int skippedEmpty;
        int failed;
        String timing;
    }

    static class SourceFile {
        final Path path;
        /** Path below the source folder, always with "/" so that names are the same on every system. */
        final String relativePath;
        final FileTime modified;
        String extension;

        SourceFile(Path path, String relativePath, FileTime modified) {
            this.path = path;
            this.relativePath = relativePath;
            this.modified = modified;
        }

        String outputPath(String code) {
            String suffix = code.isEmpty() ? "" : "_" + code;
            return FileHandler.dateFolder(modified) + "/" + path.getFileName() + suffix + "." + extension;
        }
    }

    static Result recover(Path from, Path to) throws IOException, InterruptedException {
        long begin = System.nanoTime();
        StepTimes times = new StepTimes();
        Path source = from.toRealPath();
        Path destination = to.toRealPath();
        Result result = new Result();
        List<SourceFile> files = listFiles(source, destination, result);
        times.add(StepTimes.Step.LIST, begin);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<Callable<String>> detections = new ArrayList<>();
            for (SourceFile file : files) {
                detections.add(() -> {
                    long start = System.nanoTime();
                    String extension = FileHandler.getExtension(file.path);
                    times.add(StepTimes.Step.DETECT, start);
                    return extension;
                });
            }
            List<Future<String>> extensions = pool.invokeAll(detections);

            List<SourceFile> recoverable = new ArrayList<>();
            for (int i = 0; i < files.size(); i++) {
                SourceFile file = files.get(i);
                try {
                    file.extension = extensions.get(i).get();
                    if (file.extension.isEmpty()) {
                        result.skippedEmpty++;
                    } else {
                        recoverable.add(file);
                    }
                } catch (ExecutionException e) {
                    reportFailure(file.path, e.getCause(), result);
                }
            }

            long planStart = System.nanoTime();
            List<String> outputPaths = planOutputPaths(recoverable);
            times.add(StepTimes.Step.PLAN, planStart);
            List<Callable<Void>> copies = new ArrayList<>();
            for (int i = 0; i < recoverable.size(); i++) {
                SourceFile file = recoverable.get(i);
                Path target = destination.resolve(outputPaths.get(i));
                copies.add(() -> {
                    FileHandler.writeRecovered(file.path, target, file.extension, file.modified, times);
                    return null;
                });
            }
            List<Future<Void>> written = pool.invokeAll(copies);
            for (int i = 0; i < written.size(); i++) {
                try {
                    written.get(i).get();
                    result.recovered++;
                } catch (ExecutionException e) {
                    reportFailure(recoverable.get(i).path, e.getCause(), result);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        result.timing = times.summary(THREADS, System.nanoTime() - begin);
        return result;
    }

    /**
     * Returns one output path per file, in the same order. A name is kept when it is unique; when files clash,
     * each of them gets a short code made from its original relative path.
     */
    static List<String> planOutputPaths(List<SourceFile> files) {
        Map<String, Integer> uses = new HashMap<>();
        for (SourceFile file : files) {
            uses.merge(key(file.outputPath("")), 1, Integer::sum);
        }

        // Unique names are reserved first, so a coded name can never land on one of them.
        Set<String> taken = new HashSet<>();
        uses.forEach((key, count) -> {
            if (count == 1) {
                taken.add(key);
            }
        });

        List<String> planned = new ArrayList<>();
        for (SourceFile file : files) {
            String output = file.outputPath("");
            if (uses.get(key(output)) > 1) {
                String hash = sha256(file.relativePath);
                int length = MIN_CODE_LENGTH;
                output = file.outputPath(hash.substring(0, length));
                while (!taken.add(key(output))) {
                    output = file.outputPath(hash.substring(0, ++length));
                }
            }
            planned.add(output);
        }
        return planned;
    }

    /** Windows and macOS treat names that differ only in case as the same file. */
    private static String key(String outputPath) {
        return outputPath.toLowerCase(Locale.ROOT);
    }

    private static List<SourceFile> listFiles(Path source, Path destination, Result result) throws IOException {
        List<SourceFile> files = new ArrayList<>();
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                // Don't recover our own output again when it is saved inside the source folder.
                boolean isOutput = dir.equals(destination) && !dir.equals(source);
                return isOutput ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) {
                    String relativePath = source.relativize(file).toString().replace('\\', '/');
                    files.add(new SourceFile(file, relativePath, attrs.lastModifiedTime()));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                reportFailure(file, e, result);
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparing(file -> file.relativePath));
        return files;
    }

    private static void reportFailure(Path file, Throwable cause, Result result) {
        result.failed++;
        System.err.println("Could not recover " + file + ": " + cause);
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
