package kakaoproj.controller;

import org.apache.tika.config.TikaConfig;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Steps shared by the local-folder and USB modes. Safe to call from several threads. */
class FileHandler {
    private static final DateTimeFormatter FOLDER_FORMAT = DateTimeFormatter.ofPattern("yyyy.MM.dd");
    private static final Detector DETECTOR = TikaConfig.getDefaultConfig().getDetector();

    /**
     * Recovers one file copied over USB.
     *
     * @param originalDate the file's modified date on the device, or null if unknown. When it is null the
     *                     date of the temporary copy picks the folder, but is never written as metadata.
     */
    static void fileTransform(Path source, String toSrc, FileTime originalDate) throws IOException {
        String extension = getExtension(source);
        if (extension.isEmpty()) {
            return;
        }

        FileTime folderDate = originalDate != null ? originalDate : Files.getLastModifiedTime(source);
        Path target = Path.of(toSrc, dateFolder(folderDate), source.getFileName() + "." + extension);
        writeRecovered(source, target, extension, originalDate, new StepTimes());
    }

    static String dateFolder(FileTime date) {
        return FOLDER_FORMAT.format(date.toInstant().atZone(ZoneId.systemDefault()));
    }

    /** Copies source to target and applies originalDate, unless it is null. */
    static void writeRecovered(Path source, Path target, String extension, FileTime originalDate, StepTimes times)
            throws IOException {
        Files.createDirectories(target.getParent());

        long start = System.nanoTime();
        byte[] withDateTaken = null;
        if (originalDate != null && extension.equals("jpeg")) {
            byte[] original = Files.readAllBytes(source);
            start = times.add(StepTimes.Step.READ_JPEG, start);
            withDateTaken = ExifDate.addDateTaken(original, source, originalDate);
            start = times.add(StepTimes.Step.EXIF, start);
        }
        if (withDateTaken != null) {
            Files.write(target, withDateTaken);
            start = times.add(StepTimes.Step.WRITE_JPEG, start);
        } else {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            start = times.add(StepTimes.Step.COPY, start);
        }

        // Must stay last: writing the content resets the modified time.
        if (originalDate != null) {
            Files.getFileAttributeView(target, BasicFileAttributeView.class)
                    .setTimes(originalDate, null, originalDate);
            times.add(StepTimes.Step.TIMESTAMP, start);
        }
    }

    /** Returns the extension for the file's signature, or "" for an empty file. */
    static String getExtension(Path file) throws IOException {
        if (Files.size(file) == 0) {
            return "";
        }
        Metadata metadata = new Metadata();
        metadata.set(Metadata.RESOURCE_NAME_KEY, file.getFileName().toString());
        try (InputStream is = TikaInputStream.get(file)) {
            return DETECTOR.detect(is, metadata).getSubtype();
        }
    }
}
