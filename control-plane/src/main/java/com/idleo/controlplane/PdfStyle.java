package com.idleo.controlplane;

import java.awt.Color;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

/**
 * How IdleO's printed documents look (ADR 0039, ADR 0060): a white page with near-black text, set in the web app's own
 * face, embedded from the jar so nothing is fetched while one renders: Inter, Regular and Bold. They are light only, with
 * the web app's type and spacing, a hairline under the letterhead, and colour only on the wordmark's lit i: its dot in
 * the light theme's darker volt, because volt itself is invisible on white.
 */
public final class PdfStyle {

    /** Dark text: the page's ink, #0B0C0E. */
    public static final Color INK = new Color(0x0B, 0x0C, 0x0E);
    /** Small headings: the quieter ink, #3C4149. */
    public static final Color LABEL = new Color(0x3C, 0x41, 0x49);
    /** The rule under the letterhead: a hairline, #E4E5E7. */
    public static final Color HAIRLINE = new Color(0xE4, 0xE5, 0xE7);
    /** The wordmark's lit dot on white: the light theme's darker volt (`live`), #4A7300. */
    private static final Color LIT = new Color(0x4A, 0x73, 0x00);

    /** The letterhead's height, and the wordmark's size in it. */
    private static final float LETTERHEAD = 22;

    private static final float WORDMARK_SIZE = 20;
    /**
     * Inter Bold's i, in its 2048 units, which the wordmark draws itself so that the dot can be lit: its stem (a plain
     * rectangle), its dot's centre and a radius 1.45 times the font's (the wordmark's dot is drawn larger, so it reads), and
     * its advance (the font has no dotless i to set instead).
     */
    private static final float[] I_STEM = {128, 0, 300, 1118};

    private static final float[] I_DOT = {278, 1418, 226};
    private static final float I_ADVANCE = 555;
    private static final float UNITS = 2048;
    /** The tight tracking headings have (-0.02 em), in points of the wordmark's size. */
    private static final float TIGHT = -0.02f * WORDMARK_SIZE;

    private PdfStyle() {}

    /** One of the embedded faces: {@code Inter-Regular.ttf} or {@code Inter-Bold.ttf}. */
    public static PDType0Font font(PDDocument pdf, String file) throws IOException {
        var resource = "/fonts/" + file;
        try (InputStream in = PdfStyle.class.getResourceAsStream(resource)) {
            return PDType0Font.load(pdf, Objects.requireNonNull(in, resource), true);
        }
    }

    /**
     * The text with a question mark for each character the face doesn't have: a name written in a script Inter lacks
     * still makes its document, and the document's own record keeps the name as it was given.
     */
    public static String printable(PDType0Font font, String text) {
        var out = new StringBuilder(text.length());
        text.codePoints().forEach(point -> {
            var character = Character.toString(point);
            try {
                font.encode(character);
                out.append(character);
            } catch (IOException | IllegalArgumentException missing) {
                out.append(Character.isSpaceChar(point) ? " " : "?");
            }
        });
        return out.toString();
    }

    /**
     * The letterhead at the top of a page: the wordmark, its i's dot lit (web/DESIGN.md "Brand"), and a hairline across
     * the page under it. Leaves the text colour at the ink, and returns the height to carry on writing from.
     */
    public static float letterhead(PDPageContentStream stream, PDType0Font bold, float top, float margin)
            throws IOException {
        var y = top - LETTERHEAD;
        var baseline = y + (LETTERHEAD - WORDMARK_SIZE * 0.72f) / 2;
        var unit = WORDMARK_SIZE / UNITS;
        stream.setNonStrokingColor(INK);
        stream.addRect(margin + I_STEM[0] * unit, baseline + I_STEM[1] * unit, I_STEM[2] * unit, I_STEM[3] * unit);
        stream.fill();
        stream.setNonStrokingColor(LIT);
        circle(stream, margin + I_DOT[0] * unit, baseline + I_DOT[1] * unit, I_DOT[2] * unit);
        stream.fill();
        stream.beginText();
        stream.setNonStrokingColor(INK);
        stream.setFont(bold, WORDMARK_SIZE);
        stream.setCharacterSpacing(TIGHT);
        stream.newLineAtOffset(margin + I_ADVANCE * unit + TIGHT, baseline);
        stream.showText("dleo");
        stream.setCharacterSpacing(0);
        stream.endText();
        y -= 12;
        stream.setStrokingColor(HAIRLINE);
        stream.setLineWidth(1f);
        stream.moveTo(margin, y);
        stream.lineTo(PDRectangle.A4.getWidth() - margin, y);
        stream.stroke();
        return y - 12;
    }

    /** A circle as four Bezier curves. */
    private static void circle(PDPageContentStream stream, float cx, float cy, float r) throws IOException {
        var k = 0.5523f * r;
        stream.moveTo(cx + r, cy);
        stream.curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r);
        stream.curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy);
        stream.curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r);
        stream.curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy);
        stream.closePath();
    }
}
