package com.idleo.controlplane.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A name in each script an account can use is drawn with every one of its letters, and its document stays small (ADR 0066). */
class PdfTextTests {

    /** A glyph as a reader of the file finds it. */
    private record Glyph(String font, int id, String letter, float x) {}

    private record Drawn(int bytes, float width, List<Glyph> glyphs, List<String> written) {}

    /** Reads back every glyph the page shows. */
    private static final class Glyphs extends PDFTextStripper {
        final List<Glyph> all = new ArrayList<>();

        @Override
        protected void showGlyph(Matrix at, PDFont font, int code, Vector moved) throws IOException {
            var letter = font.toUnicode(code);
            all.add(new Glyph(
                    font.getName(),
                    ((PDType0Font) font).codeToGID(code),
                    letter == null ? "" : letter,
                    at.getTranslateX()));
            super.showGlyph(at, font, code, moved);
        }
    }

    private static Drawn draw(String text, String language) throws IOException {
        var bytes = new ByteArrayOutputStream();
        float width;
        try (var pdf = new PDDocument()) {
            var page = new PDPage();
            pdf.addPage(page);
            var inter = PdfStyle.font(pdf, "Inter-Regular.ttf");
            var letters = new PdfText(pdf, Locale.forLanguageTag(language));
            width = letters.width(inter, 10, text);
            try (var stream = new PDPageContentStream(pdf, page)) {
                letters.show(stream, inter, 10, 50, 700, text);
            }
            pdf.save(bytes);
        }
        try (var read = Loader.loadPDF(bytes.toByteArray())) {
            var glyphs = new Glyphs();
            glyphs.getText(read);
            var written = new ArrayList<String>();
            var resources = read.getPage(0).getResources();
            for (var name : resources.getPropertiesNames()) {
                written.add(resources.getProperties(name).getCOSObject().getString(COSName.ACTUAL_TEXT));
            }
            return new Drawn(bytes.size(), width, glyphs.all, written);
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "Latin, Zoë Nguyễn-Łukasz, en",
        "Greek, Ελένη Παπαδοπούλου, el",
        "Cyrillic, Юлія Шевченко, uk",
        "Devanagari, क्षितिज श्रीवास्तव, hi",
        "Bengali, শ্রেয়া চট্টোপাধ্যায়, bn",
        "Gurmukhi, ਹਰਪ੍ਰੀਤ ਸਿੰਘ, pa",
        "Gujarati, હર્ષદ ત્રિવેદી, gu",
        "Odia, ସୁଶ୍ରୀ ମହାନ୍ତି, or",
        "Tamil, லக்ஷ்மி சுப்பிரமணியன், ta",
        "Telugu, శ్రీనివాస్ రెడ్డి, te",
        "Kannada, ಕೃಷ್ಣಮೂರ್ತಿ, kn",
        "Malayalam, ശ്രീലക്ഷ്മി നായർ, ml",
        "Sinhala, ශ්‍රීමති පෙරේරා, si",
        "Meetei Mayek, ꯃꯩꯇꯩ ꯃꯌꯦꯛ, mni",
        "Ol Chiki, ᱥᱟᱱᱛᱟᱲᱤ, sat",
        "Arabic, محمد عبد الله, ar",
        "Urdu, عائشہ صدیقی, ur",
        "Hebrew, נעמי כהן, he",
        "Thai, สมชาย ใจดี, th",
        "simplified Chinese, 张伟 上海市, zh-CN",
        "traditional Chinese, 陳麗華 臺北市, zh-TW",
        "Japanese, 髙橋さくら 直樹, ja",
        "Korean, 김민준 서울특별시, ko",
        "two scripts and digits, Asha (आशा) 42 محمد, en"
    })
    void aNameIsDrawnWhole(String script, String name, String language) throws Exception {
        var drawn = draw(name, language);

        assertThat(drawn.glyphs()).isNotEmpty().allSatisfy(glyph -> {
            assertThat(glyph.id()).as("a glyph %s is missing", script).isNotZero();
            assertThat(glyph.letter()).as("a letter %s lost", script).isNotEqualTo("?");
            // A subset's name starts with its tag: only the letters it uses are in the file.
            assertThat(glyph.font()).matches("[A-Z]{6}\\+.*");
            assertThat(glyph.x()).isBetween(49f, 50 + drawn.width());
        });
        assertThat(drawn.bytes()).as("the file's size").isLessThan(60_000);
        if (drawn.glyphs().stream().anyMatch(glyph -> !glyph.font().contains("Inter"))) {
            assertThat(drawn.written())
                    .as("copied, searched and read aloud as it was written")
                    .containsExactly(name);
        }
    }

    @Test
    void hebrewAndArabicRunRightToLeft() throws Exception {
        var hebrew = draw("נעמי", "he").glyphs().stream()
                .sorted(Comparator.comparing(Glyph::x).reversed())
                .map(Glyph::letter)
                .toList();
        assertThat(String.join("", hebrew)).isEqualTo("נעמי");

        // The same letter four times: first, middle, middle and last are three shapes, joined up.
        var arabic = draw("هههه", "ar").glyphs();
        assertThat(arabic.stream().map(Glyph::id).distinct()).hasSize(3);
    }

    @Test
    void aConjunctIsOneShape() throws Exception {
        assertThat(draw("क्ष", "hi").glyphs()).hasSize(1);
    }

    @Test
    void aHanCharacterIsDrawnAsItsReaderDrawsIt() throws Exception {
        assertThat(draw("直", "ja").glyphs().getFirst().font()).contains("JP");
        assertThat(draw("直", "en-JP").glyphs().getFirst().font()).contains("JP");
        assertThat(draw("直さくら", "en").glyphs().getFirst().font()).contains("JP");
        assertThat(draw("直", "zh-CN").glyphs().getFirst().font()).contains("SC");
    }

    @Test
    void whatNoFaceHasIsAQuestionMark() throws Exception {
        assertThat(draw("Asha 🚀", "en").glyphs().stream().map(Glyph::letter)).endsWith(" ", "?");
    }

    @Test
    void aLineBreaksWithoutSpacesToo() throws Exception {
        try (var pdf = new PDDocument()) {
            var inter = PdfStyle.font(pdf, "Inter-Regular.ttf");
            for (var text : List.of(
                    "上海市浦东新区世纪大道一百号环球金融中心".repeat(4),
                    "กรุงเทพมหานคร".repeat(12),
                    "a".repeat(300),
                    "one two ".repeat(40))) {
                var letters = new PdfText(pdf, Locale.ENGLISH);
                var lines = letters.wrap(inter, 10, text, 300);
                assertThat(lines).hasSizeGreaterThan(1);
                for (var line : lines) {
                    assertThat(letters.width(inter, 10, line)).isLessThanOrEqualTo(300);
                }
                assertThat(String.join("", lines).replace(" ", "")).isEqualTo(text.replace(" ", ""));
            }
        }
    }
}
