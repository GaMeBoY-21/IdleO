package com.idleo.controlplane.billing;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.font.FontRenderContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.Character.UnicodeScript;
import java.nio.file.Files;
import java.text.Bidi;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.util.Hex;
import org.apache.pdfbox.util.Matrix;
import org.jspecify.annotations.Nullable;

/**
 * Text in a PDF, in any script an account can use (ADR 0066). What Inter has is set in Inter; the rest in Google's Noto Sans for its
 * script, from the jar ({@code control-plane/scripts/noto-fonts.sh}), a document embedding only the letters it uses. Devanagari's
 * conjuncts, Arabic's joined letters and the rest are shaped by the JDK's own text layout (HarfBuzz), and Arabic and Hebrew run
 * right to left. Beside the glyphs goes the text as it was written, so it's copied, searched and read aloud as that.
 *
 * <p>A character no face here has, an emoji say, is a question mark, and the document's own record keeps it as it was given.
 */
public final class PdfText {

    private static final Map<UnicodeScript, String> FACES = Map.ofEntries(
            Map.entry(UnicodeScript.DEVANAGARI, "Devanagari"),
            Map.entry(UnicodeScript.BENGALI, "Bengali"),
            Map.entry(UnicodeScript.GURMUKHI, "Gurmukhi"),
            Map.entry(UnicodeScript.GUJARATI, "Gujarati"),
            Map.entry(UnicodeScript.ORIYA, "Oriya"),
            Map.entry(UnicodeScript.TAMIL, "Tamil"),
            Map.entry(UnicodeScript.TELUGU, "Telugu"),
            Map.entry(UnicodeScript.KANNADA, "Kannada"),
            Map.entry(UnicodeScript.MALAYALAM, "Malayalam"),
            Map.entry(UnicodeScript.SINHALA, "Sinhala"),
            Map.entry(UnicodeScript.MEETEI_MAYEK, "MeeteiMayek"),
            Map.entry(UnicodeScript.OL_CHIKI, "OlChiki"),
            Map.entry(UnicodeScript.ARABIC, "Arabic"),
            Map.entry(UnicodeScript.HEBREW, "Hebrew"),
            Map.entry(UnicodeScript.THAI, "Thai"),
            Map.entry(UnicodeScript.HAN, "SC"),
            Map.entry(UnicodeScript.BOPOMOFO, "SC"),
            Map.entry(UnicodeScript.HIRAGANA, "JP"),
            Map.entry(UnicodeScript.KATAKANA, "JP"),
            Map.entry(UnicodeScript.HANGUL, "KR"));

    private static final String INTER = "";

    /** The size text is laid out at: a thousandth of it is a PDF's own unit. */
    private static final float EM = 1000;

    private static final FontRenderContext EXACT = new FontRenderContext(null, true, true);

    /** Each face as the JDK lays it out, made once. */
    private static final Map<String, Font> LAID_OUT = new ConcurrentHashMap<>();

    static {
        System.setProperty("java.awt.headless", "true");
        if (System.getProperty("sun.awt.fontconfig") == null) {
            // The image has no fonts and no fontconfig, and on Linux the JDK asks for one before it lays out even a
            // face of ours.
            try {
                var none = Files.createTempFile("fontconfig", ".properties");
                none.toFile().deleteOnExit();
                Files.writeString(none, "version=1\nsequence.allfonts=default\n");
                System.setProperty("sun.awt.fontconfig", none.toString());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private final PDDocument pdf;
    private final Locale reader;
    private final Map<String, PDType0Font> embedded = new HashMap<>();

    /** @param reader whose document it is, their language and their country: a Han character is drawn as theirs draws it */
    public PdfText(PDDocument pdf, Locale reader) {
        this.pdf = pdf;
        this.reader = reader;
    }

    /** Who reads a document: their language, and the country they're in. */
    public static Locale reader(Locale language, String country) {
        return new Locale.Builder().setLocale(language).setRegion(country).build();
    }

    /** A stretch in one face and direction; {@code face} is null for Inter. */
    private record Run(@Nullable String face, String text, boolean rightToLeft) {}

    /** How wide the text is, in points. */
    public float width(PDType0Font inter, float size, String text) throws IOException {
        float width = 0;
        for (var run : runs(inter, text)) {
            width += run.face() == null ? inter.getStringWidth(run.text()) / EM * size : width(run) / EM * size;
        }
        return width;
    }

    private static float width(Run run) {
        var glyphs = layout(run);
        return (float) glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
    }

    /** Draws the text from {@code x} along the baseline {@code y}. */
    public void show(PDPageContentStream stream, PDType0Font inter, float size, float x, float y, String text)
            throws IOException {
        var runs = runs(inter, text);
        boolean shaped = runs.stream().anyMatch(run -> run.face() != null);
        if (shaped) {
            var written = new COSDictionary();
            written.setString(COSName.ACTUAL_TEXT, text);
            stream.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(written));
        }
        stream.beginText();
        float at = x;
        for (var run : runs) {
            if (run.face() == null) {
                stream.setFont(inter, size);
                stream.setTextMatrix(Matrix.getTranslateInstance(at, y));
                stream.showText(run.text());
                at += inter.getStringWidth(run.text()) / EM * size;
            } else {
                at += glyphs(stream, run, size, at, y);
            }
        }
        stream.endText();
        if (shaped) {
            stream.endMarkedContent();
        }
    }

    /** One shaped run, each glyph where its script puts it. */
    @SuppressWarnings("deprecation") // PDFBox has no other way to show a glyph that isn't one character's.
    private float glyphs(PDPageContentStream stream, Run run, float size, float x, float y) throws IOException {
        var face = embedded(Objects.requireNonNull(run.face()));
        var glyphs = layout(run);
        stream.setFont(face, size);
        for (int i = 0; i < glyphs.getNumGlyphs(); i++) {
            int glyph = glyphs.getGlyphCode(i);
            if (glyph >= 0xFFFE) {
                // Joins or parts its neighbours, and is nothing itself.
                continue;
            }
            face.addGlyphsToSubset(Set.of(glyph));
            var position = glyphs.getGlyphPosition(i);
            stream.setTextMatrix(Matrix.getTranslateInstance(
                    x + (float) position.getX() / EM * size, y - (float) position.getY() / EM * size));
            stream.appendRawCommands("<" + Hex.getString(face.encodeGlyphId(glyph)) + "> Tj\n");
        }
        return (float) glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX() / EM * size;
    }

    private static java.awt.font.GlyphVector layout(Run run) {
        var text = run.text().toCharArray();
        return laidOut(Objects.requireNonNull(run.face()))
                .layoutGlyphVector(
                        EXACT,
                        text,
                        0,
                        text.length,
                        run.rightToLeft() ? Font.LAYOUT_RIGHT_TO_LEFT : Font.LAYOUT_LEFT_TO_RIGHT);
    }

    /** The lines the text breaks into to fit {@code width}, where its language lets a line end. */
    public List<String> wrap(PDType0Font inter, float size, String text, float width) throws IOException {
        var lines = new ArrayList<String>();
        var line = new StringBuilder();
        for (var piece : pieces(inter, size, text, width)) {
            if (!line.isEmpty() && width(inter, size, (line + piece).stripTrailing()) > width) {
                lines.add(line.toString().stripTrailing());
                line.setLength(0);
            }
            line.append(piece);
        }
        if (!line.toString().isBlank()) {
            lines.add(line.toString().stripTrailing());
        }
        return lines;
    }

    /** What a line can end after: a word, or a letter of one too long for a line of its own. */
    private List<String> pieces(PDType0Font inter, float size, String text, float width) throws IOException {
        var pieces = new ArrayList<String>();
        for (var word : split(BreakIterator.getLineInstance(reader), text)) {
            if (width(inter, size, word.stripTrailing()) > width) {
                pieces.addAll(split(BreakIterator.getCharacterInstance(reader), word));
            } else {
                pieces.add(word);
            }
        }
        return pieces;
    }

    private static List<String> split(BreakIterator breaks, String text) {
        breaks.setText(text);
        var pieces = new ArrayList<String>();
        for (int from = breaks.first(), to = breaks.next(); to != BreakIterator.DONE; from = to, to = breaks.next()) {
            pieces.add(text.substring(from, to));
        }
        return pieces;
    }

    /** The text's runs in the order they're drawn, left to right. */
    private List<Run> runs(PDType0Font inter, String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        boolean japanese = japanese(text);
        var bidi = new Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT);
        int count = bidi.getRunCount();
        var levels = new byte[count];
        var parts = new Object[count];
        for (int i = 0; i < count; i++) {
            levels[i] = (byte) bidi.getRunLevel(i);
            boolean rightToLeft = levels[i] % 2 == 1;
            var runs = faces(inter, text.substring(bidi.getRunStart(i), bidi.getRunLimit(i)), rightToLeft, japanese);
            parts[i] = rightToLeft ? runs.reversed() : runs;
        }
        Bidi.reorderVisually(levels, 0, parts, 0, count);
        var ordered = new ArrayList<Run>();
        for (var part : parts) {
            for (var run : (List<?>) part) {
                ordered.add((Run) run);
            }
        }
        return ordered;
    }

    /** A stretch of one direction, cut where the face changes. */
    private static List<Run> faces(PDType0Font inter, String text, boolean rightToLeft, boolean japanese) {
        var runs = new ArrayList<Run>();
        var current = new StringBuilder();
        // What every script shares (a space, a full stop, a joiner) is set with what's around it.
        String face = text.codePoints()
                .filter(point -> !shared(point))
                .mapToObj(point -> face(inter, point, japanese))
                .findFirst()
                .orElse(INTER);
        for (int point : text.codePoints().toArray()) {
            if (Character.getType(point) == Character.FORMAT && face.equals(INTER)) {
                // Says how its neighbours join or which way they run, and Inter's letters need neither.
                continue;
            }
            var wanted = shared(point) && has(inter, face, point) ? face : face(inter, point, japanese);
            if (!wanted.equals(face) && !current.isEmpty()) {
                runs.add(run(face, current, rightToLeft));
                current.setLength(0);
            }
            face = wanted;
            if (has(inter, face, point)) {
                current.appendCodePoint(point);
            } else {
                current.append(Character.isSpaceChar(point) || Character.isWhitespace(point) ? ' ' : '?');
            }
        }
        if (!current.isEmpty()) {
            runs.add(run(face, current, rightToLeft));
        }
        return runs;
    }

    private static Run run(String face, StringBuilder text, boolean rightToLeft) {
        return new Run(face.equals(INTER) ? null : face, text.toString(), rightToLeft);
    }

    /** Whether its Han characters are Japanese: one code point is drawn differently in Chinese. */
    private boolean japanese(String text) {
        return switch (reader.getLanguage()) {
            case "ja" -> true;
            case "zh" -> false;
            default ->
                reader.getCountry().equals("JP")
                        || text.codePoints()
                                .mapToObj(UnicodeScript::of)
                                .anyMatch(
                                        script -> script == UnicodeScript.HIRAGANA || script == UnicodeScript.KATAKANA);
        };
    }

    private static boolean shared(int point) {
        var script = UnicodeScript.of(point);
        return script == UnicodeScript.COMMON || script == UnicodeScript.INHERITED;
    }

    /** The face to set a character in: Inter when it has it, else its script's, else any that has it. */
    private static String face(PDType0Font inter, int point, boolean japanese) {
        if (has(inter, INTER, point)) {
            return INTER;
        }
        var own = FACES.get(UnicodeScript.of(point));
        if ("SC".equals(own) && japanese && has(inter, "JP", point)) {
            return "JP";
        }
        if (own != null && has(inter, own, point)) {
            return own;
        }
        return FACES.values().stream()
                .distinct()
                .sorted()
                .filter(each -> has(inter, each, point))
                .findFirst()
                .orElse(INTER);
    }

    private static boolean has(PDType0Font inter, String face, int point) {
        if (!face.equals(INTER)) {
            // A joiner has no glyph to show, and changes how its neighbours are drawn.
            return laidOut(face).canDisplay(point) || Character.getType(point) == Character.FORMAT;
        }
        try {
            inter.encode(Character.toString(point));
            return true;
        } catch (IOException | IllegalArgumentException missing) {
            return false;
        }
    }

    private static Font laidOut(String face) {
        return LAID_OUT.computeIfAbsent(face, name -> {
            try (var in = open(name)) {
                return Font.createFont(Font.TRUETYPE_FONT, in).deriveFont(EM);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (FontFormatException e) {
                throw new IllegalStateException("Noto Sans " + name + " in the jar isn't a font", e);
            }
        });
    }

    private PDType0Font embedded(String face) throws IOException {
        var known = embedded.get(face);
        if (known == null) {
            try (var in = open(face)) {
                known = PDType0Font.load(pdf, in, true);
            }
            embedded.put(face, known);
        }
        return known;
    }

    private static InputStream open(String face) {
        var resource = "/fonts/NotoSans" + face + ".ttf";
        return Objects.requireNonNull(PdfText.class.getResourceAsStream(resource), resource);
    }
}
