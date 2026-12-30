package com.idleo.controlplane.support.internal;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * What support keeps of a file someone sent (ADR 0106): a PNG or JPEG of at most 5 MB, decoded and written anew, so
 * nothing but the picture survives (no location, no camera, nothing appended), or a plain-text log of at most 1 MB. The
 * contents decide, never the name or what the sender says it is. Anything else isn't kept.
 */
final class AttachmentCheck {

    static final int MOST_PICTURES = 3;
    static final int MOST_LOGS = 1;
    static final int MOST_PICTURE_BYTES = 5 * 1024 * 1024;
    static final int MOST_LOG_BYTES = 1024 * 1024;
    /** A 5K screenshot is 14.7 million; decoding one takes about four bytes each. */
    static final long MOST_PIXELS = 16_000_000;

    static final String TAKES = "we take PNG, JPEG and text";

    /** One decode at a time: a few large pictures at once would be most of the heap. */
    private static final Semaphore DECODING = new Semaphore(1, true);

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};

    /** A file that passed: {@code kind} {@code image} or {@code log}, and the bytes to keep. */
    record Kept(String kind, String name, String contentType, byte[] bytes) {}

    /** Why a file wasn't kept, in words for the person. */
    static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Refused(String why) {
            super(why);
        }
    }

    private AttachmentCheck() {}

    static Kept check(@Nullable String name, byte[] bytes) {
        if (starts(bytes, PNG)) {
            return picture(name, bytes, "png", "image/png");
        }
        if (starts(bytes, JPEG)) {
            return picture(name, bytes, "jpg", "image/jpeg");
        }
        return log(name, bytes);
    }

    private static boolean starts(byte[] bytes, byte[] with) {
        if (bytes.length < with.length) {
            return false;
        }
        for (int i = 0; i < with.length; i++) {
            if (bytes[i] != with[i]) {
                return false;
            }
        }
        return true;
    }

    private static Kept picture(@Nullable String name, byte[] bytes, String format, String contentType) {
        if (bytes.length > MOST_PICTURE_BYTES) {
            throw new Refused("A picture is at most 5 MB.");
        }
        DECODING.acquireUninterruptibly();
        try {
            var written = reencode(bytes, format);
            return new Kept("image", named(name, "screenshot", format), contentType, written);
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException unreadable) {
            throw new Refused("We couldn't read that picture.");
        } finally {
            DECODING.release();
        }
    }

    private static byte[] reencode(byte[] bytes, String format) throws IOException {
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException("no reader");
            }
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                // Its size is read from its header, before a pixel is: a small file can claim an enormous picture.
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels <= 0 || pixels > MOST_PIXELS) {
                    throw new Refused("That picture is too large: at most 16 million pixels.");
                }
                return write(reader.read(0), format);
            } finally {
                reader.dispose();
            }
        }
    }

    private static byte[] write(BufferedImage image, String format) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName(format).next();
        var bytes = new ByteArrayOutputStream();
        try (var out = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(out);
            var how = writer.getDefaultWriteParam();
            if (how.canWriteCompressed() && format.equals("jpg")) {
                how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                how.setCompressionQuality(0.9f);
            }
            writer.write(null, new IIOImage(image, null, null), how);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static Kept log(@Nullable String name, byte[] bytes) {
        if (bytes.length == 0 || text(bytes).isEmpty()) {
            throw new Refused("That file isn't a picture or text: " + TAKES + ".");
        }
        if (bytes.length > MOST_LOG_BYTES) {
            throw new Refused("A log is at most 1 MB.");
        }
        return new Kept("log", named(name, "log", "txt"), "text/plain", bytes);
    }

    /** The file as UTF-8 text, or empty: a zero byte or a broken sequence means it's something else. */
    private static Optional<String> text(byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0) {
                return Optional.empty();
            }
        }
        try {
            return Optional.of(StandardCharsets.UTF_8
                    .newDecoder()
                    .decode(ByteBuffer.wrap(bytes))
                    .toString());
        } catch (CharacterCodingException notText) {
            return Optional.empty();
        }
    }

    /** Its name without a path, safe to save under, ending as what it is. */
    private static String named(@Nullable String name, String otherwise, String ending) {
        var base = name == null ? "" : name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        var dot = base.lastIndexOf('.');
        base = (dot > 0 ? base.substring(0, dot) : base)
                .replaceAll("[^A-Za-z0-9._ -]", "_")
                .strip();
        base = base.length() > 60 ? base.substring(0, 60) : base;
        return (base.isEmpty() || base.startsWith(".") ? otherwise : base) + "." + ending.toLowerCase(Locale.ROOT);
    }
}
