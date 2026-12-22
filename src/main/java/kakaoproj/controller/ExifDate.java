package kakaoproj.controller;

import org.apache.commons.imaging.Imaging;
import org.apache.commons.imaging.common.ImageMetadata;
import org.apache.commons.imaging.formats.jpeg.JpegImageMetadata;
import org.apache.commons.imaging.formats.jpeg.exif.ExifRewriter;
import org.apache.commons.imaging.formats.tiff.TiffImageMetadata;
import org.apache.commons.imaging.formats.tiff.constants.ExifTagConstants;
import org.apache.commons.imaging.formats.tiff.write.TiffOutputDirectory;
import org.apache.commons.imaging.formats.tiff.write.TiffOutputSet;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Fills in the EXIF "date taken" (DateTimeOriginal) of JPEG files. */
class ExifDate {
    private static final DateTimeFormatter EXIF_FORMAT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss");

    /**
     * Returns the JPEG's bytes with "date taken" set, without re-encoding the image. Returns null when the
     * file should be copied unchanged: it already has a date, or its metadata can't be edited safely.
     *
     * @param jpeg the file that original was read from, named in error messages
     */
    static byte[] addDateTaken(byte[] original, Path jpeg, FileTime date) {
        try {
            ImageMetadata metadata = Imaging.getMetadata(original);
            TiffImageMetadata exif = metadata instanceof JpegImageMetadata
                    ? ((JpegImageMetadata) metadata).getExif() : null;
            if (exif != null && hasDateTaken(exif)) {
                return null;
            }

            TiffOutputSet output = exif != null ? exif.getOutputSet() : new TiffOutputSet();
            TiffOutputDirectory directory = output.getOrCreateExifDirectory();
            directory.removeField(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL);
            directory.add(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL,
                    EXIF_FORMAT.format(date.toInstant().atZone(ZoneId.systemDefault())));

            ByteArrayOutputStream result = new ByteArrayOutputStream(original.length + 1024);
            new ExifRewriter().updateExifMetadataLossless(original, result, output);
            return result.toByteArray();
        } catch (IOException | RuntimeException e) {
            // Damaged metadata must not stop the photo itself from being recovered.
            System.err.println("Could not set the EXIF date of " + jpeg + ": " + e);
            return null;
        }
    }

    /** Cameras without a set clock write blanks or zeros, which count as empty. */
    private static boolean hasDateTaken(TiffImageMetadata exif) throws IOException {
        String[] values = exif.getFieldValue(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL);
        if (values != null) {
            for (String value : values) {
                if (value.matches("(?s).*[1-9].*")) {
                    return true;
                }
            }
        }
        return false;
    }
}
