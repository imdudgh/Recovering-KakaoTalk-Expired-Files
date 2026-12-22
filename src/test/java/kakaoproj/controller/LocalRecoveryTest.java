package kakaoproj.controller;

import org.apache.commons.imaging.Imaging;
import org.apache.commons.imaging.formats.jpeg.JpegImageMetadata;
import org.apache.commons.imaging.formats.jpeg.exif.ExifRewriter;
import org.apache.commons.imaging.formats.tiff.constants.ExifTagConstants;
import org.apache.commons.imaging.formats.tiff.constants.TiffTagConstants;
import org.apache.commons.imaging.formats.tiff.write.TiffOutputSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LocalRecoveryTest {
    private static final FileTime DATE = FileTime.from(
            LocalDateTime.of(2019, 3, 4, 15, 6, 7).atZone(ZoneId.systemDefault()).toInstant());
    private static final String FOLDER = "2019.03.04/";

    @TempDir
    Path temp;
    private Path from;
    private Path to;

    @BeforeEach
    void createFolders() throws IOException {
        from = Files.createDirectory(temp.resolve("contents"));
        to = Files.createDirectory(temp.resolve("result"));
    }

    @Test
    void datesPhotoAndKeepsItsPixels() throws Exception {
        byte[] jpeg = jpeg(1);
        source("a/photo", jpeg);
        assertEquals(1, LocalRecovery.recover(from, to).recovered);

        Path output = to.resolve(FOLDER + "photo.jpeg");
        assertEquals("2019:03:04 15:06:07", dateTaken(output));
        assertEquals(DATE, Files.getLastModifiedTime(output));
        assertArrayEquals(pixels(jpeg), pixels(Files.readAllBytes(output)));
        assertArrayEquals(jpeg, Files.readAllBytes(from.resolve("a/photo")));
    }

    @Test
    void neverOverwritesAnExistingDateTaken() throws Exception {
        byte[] jpeg = withExif(jpeg(1), "2015:01:02 03:04:05");
        source("photo", jpeg);
        LocalRecovery.recover(from, to);
        assertArrayEquals(jpeg, Files.readAllBytes(to.resolve(FOLDER + "photo.jpeg")));
        assertEquals(DATE, Files.getLastModifiedTime(to.resolve(FOLDER + "photo.jpeg")));
    }

    @Test
    void fillsBlankDateAndKeepsOtherExif() throws Exception {
        source("blank", withExif(jpeg(1), "0000:00:00 00:00:00"));
        source("missing", withExif(jpeg(1), null));
        LocalRecovery.recover(from, to);
        for (String name : new String[]{"blank", "missing"}) {
            Path output = to.resolve(FOLDER + name + ".jpeg");
            assertEquals("2019:03:04 15:06:07", dateTaken(output));
            assertEquals("TestCam", metadata(output)
                    .findExifValueWithExactMatch(TiffTagConstants.TIFF_TAG_MAKE).getStringValue());
        }
    }

    @Test
    void copiesDamagedJpegAndVideoUnchanged() throws Exception {
        byte[] damaged = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x7F, 0x7F, 'E', 'x', 'i', 'f', 0, 0, 9};
        byte[] video = "\0\0\0\u0018ftypmp42\0\0\0\0mp42isom".getBytes(StandardCharsets.ISO_8859_1);
        source("damaged", damaged);
        source("video", video);
        assertEquals(2, LocalRecovery.recover(from, to).recovered);
        assertArrayEquals(damaged, Files.readAllBytes(to.resolve(FOLDER + "damaged.jpeg")));
        assertArrayEquals(video, Files.readAllBytes(to.resolve(FOLDER + "video.mp4")));
        assertEquals(DATE, Files.getLastModifiedTime(to.resolve(FOLDER + "video.mp4")));
    }

    @Test
    void clashingNamesAreAllKeptAndStableOnRerun() throws Exception {
        for (int i = 0; i < 60; i++) {
            source("dir" + i + "/same", jpeg(i));
        }
        source("x/SAME", jpeg(100));
        source("x/unique", jpeg(101));
        source("x/empty", new byte[0]);

        LocalRecovery.Result result = LocalRecovery.recover(from, to);
        assertEquals(62, result.recovered);
        assertEquals(1, result.skippedEmpty);
        assertEquals(0, result.failed);
        Map<String, Integer> first = outputs();
        assertEquals(62, first.size());
        assertTrue(first.containsKey(FOLDER + "unique.jpeg"));
        assertEquals(61, first.keySet().stream()
                .filter(name -> name.matches("(?i)2019\\.03\\.04/same_[0-9a-f]{6}\\.jpeg")).count());

        LocalRecovery.recover(from, to);
        assertEquals(first, outputs());
    }

    @Test
    void ignoresOutputSavedInsideTheSourceFolder() throws Exception {
        source("photo", jpeg(1));
        to = Files.createDirectory(from.resolve("result"));
        LocalRecovery.recover(from, to);
        assertEquals(1, LocalRecovery.recover(from, to).recovered);
        assertEquals(1, outputs().size());
    }

    @Test
    void usbFileWithoutDeviceDateGetsNoInventedDate() throws Exception {
        source("photo", jpeg(1));
        FileHandler.fileTransform(from.resolve("photo"), to.toString(), null);
        assertArrayEquals(jpeg(1), Files.readAllBytes(to.resolve(FOLDER + "photo.jpeg")));
        assertNotEquals(DATE, Files.getLastModifiedTime(to.resolve(FOLDER + "photo.jpeg")));
    }

    private void source(String name, byte[] content) throws IOException {
        Path file = from.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        Files.setLastModifiedTime(file, DATE);
    }

    /** Relative output path to content hash. */
    private Map<String, Integer> outputs() throws IOException {
        try (Stream<Path> paths = Files.walk(to)) {
            Map<String, Integer> outputs = new TreeMap<>();
            for (Path path : paths.filter(Files::isRegularFile).collect(Collectors.toList())) {
                outputs.put(to.relativize(path).toString().replace('\\', '/'),
                        java.util.Arrays.hashCode(Files.readAllBytes(path)));
            }
            return outputs;
        }
    }

    private static byte[] jpeg(int seed) throws IOException {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < 32 * 32; i++) {
            image.setRGB(i % 32, i / 32, (seed + 1) * 2654435 + i * 77);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    private static byte[] withExif(byte[] jpeg, String dateTaken) throws IOException {
        TiffOutputSet exif = new TiffOutputSet();
        exif.getOrCreateRootDirectory().add(TiffTagConstants.TIFF_TAG_MAKE, "TestCam");
        if (dateTaken != null) {
            exif.getOrCreateExifDirectory().add(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL, dateTaken);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new ExifRewriter().updateExifMetadataLossless(jpeg, out, exif);
        return out.toByteArray();
    }

    private static JpegImageMetadata metadata(Path jpeg) throws IOException {
        return (JpegImageMetadata) Imaging.getMetadata(Files.readAllBytes(jpeg));
    }

    private static String dateTaken(Path jpeg) throws IOException {
        return metadata(jpeg).findExifValueWithExactMatch(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL).getStringValue();
    }

    private static int[] pixels(byte[] jpeg) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(jpeg));
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }
}
