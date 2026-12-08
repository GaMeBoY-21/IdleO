package com.idleo.controlplane.billing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.Words;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Every document a renter can be given, a tax invoice, a receipt and a credit note, in currencies with two, no and three
 * decimals, to people whose names are in different scripts: each amount as its currency writes it, every letter drawn, and
 * nothing past the page's edge.
 */
class EveryInvoicePdfTests {

    private static final float PAGE_WIDTH = 595.28f;

    private final JsonMapper json = JsonMapper.builder().build();
    private final InvoicePdf pdf = new InvoicePdf(new Words());

    /** Reads the page back: whether a glyph was missing, and how far right and down anything is. */
    private static final class Reader extends PDFTextStripper {
        final List<String> missing = new ArrayList<>();
        float right;
        float lowest = Float.MAX_VALUE;

        @Override
        protected void showGlyph(Matrix at, PDFont font, int code, Vector moved) throws IOException {
            if (font instanceof PDType0Font drawn && drawn.codeToGID(code) == 0) {
                missing.add(String.valueOf(font.toUnicode(code)));
            }
            right = Math.max(right, at.getTranslateX() + moved.getX() * at.getScalingFactorX());
            lowest = Math.min(lowest, at.getTranslateY());
            super.showGlyph(at, font, code, moved);
        }
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            INR | IN | Asha Rao               | ₹1,00,000.00 | ₹1,18,000.00
            INR | IN | आशा राव                 | ₹1,00,000.00 | ₹1,18,000.00
            INR | IN | ஆஷா ராவ்                | ₹1,00,000.00 | ₹1,18,000.00
            USD | US | José Núñez-O'Brien     | $100,000.00  | $118,000.00
            USD | UA | Олександра Шевченко     | $100,000.00  | $118,000.00
            USD | KR | 김민서                   | $100,000.00  | $118,000.00
            JPY | JP | 佐藤 さくら               | ¥10,000,000  | ¥11,800,000
            BHD | BH | فاطمة الخليفة            | BHD 10,000.000 | BHD 11,800.000
            BHD | BH | Κωνσταντίνος Παπαδόπουλος | BHD 10,000.000 | BHD 11,800.000
            """)
    void isDrawnWhole(String currency, String country, String name, String taxable, String total) throws Exception {
        for (var title : List.of("Tax invoice", "Receipt", "Credit note")) {
            var document = document(title, currency, country, name);
            var reader = new Reader();
            String text;
            int pages;
            try (var read = Loader.loadPDF(pdf.render(document))) {
                text = reader.getText(read).replace(' ', ' ');
                pages = read.getNumberOfPages();
            }
            assertThat(pages).isEqualTo(1);
            assertThat(reader.missing).as("letters with no glyph, in " + name).isEmpty();
            assertThat(reader.right).as("how far right it reaches").isLessThan(PAGE_WIDTH - 40);
            assertThat(reader.lowest).as("how far down").isGreaterThan(40);
            assertThat(text).contains(title).contains(taxable).contains(total);
            assertThat(text)
                    .doesNotContain("null", "NaN", "{", "}", "upi)", ".0%")
                    .doesNotContainPattern("(?m)(Tax number|Against|Reason:|GSTIN|SAC|State) *$");
            if (!currency.equals("INR")) {
                assertThat(text).doesNotContain("₹", "GSTIN", "Place of supply");
            }
        }
    }

    private ObjectNode document(String title, String currency, String country, String name) {
        var india = country.equals("IN");
        var root = json.createObjectNode();
        root.put("title", title).put("number", "IDL/2026-27/000042").put("issuedAt", "2026-10-24T22:30:00Z");
        root.put("currency", currency);
        if (title.equals("Receipt")) {
            root.put("notice", "This is not a tax invoice.");
        }
        var seller = root.putObject("seller");
        seller.put("name", "IdleO (development placeholder)").put("address", "Not a real address\nDevelopment only");
        var buyer = root.putObject("buyer");
        buyer.put("accountId", "0199f0a2-7c1e-7d3a-9b2f-3c4d5e6f7a8b").put("name", name);
        buyer.put("address", (name + " ").repeat(9) + "\n560001");
        var totals = root.putObject("totals");
        totals.put("taxablePaise", 10_000_000L).put("totalPaise", 11_800_000L);
        var line = root.putArray("lines").addObject().put("description", "IdleO credit top-up");
        var payment = root.putObject("payment");
        if (india) {
            seller.put("gstin", "29AAAAA0000A1Z5").put("stateCode", "29").put("state", "Karnataka");
            buyer.put("businessName", name).put("gstin", "29BBBBB1111B1Z6");
            root.put("placeOfSupply", "29 Karnataka");
            line.put("sac", "998439").put("gstPercent", 18);
            totals.put("cgstPaise", 900_000L).put("sgstPaise", 900_000L);
            payment.put("razorpayPaymentId", "pay_TestSample0001").put("method", "upi");
        } else {
            root.put("taxName", "VAT");
            seller.put("taxId", "XX123456789");
            buyer.put("country", java.util.Locale.of("", country).getDisplayCountry(java.util.Locale.ENGLISH));
            totals.put("salesTax", 1_800_000L);
            payment.put("stripePaymentId", "pi_TestSample0001").put("method", "card");
        }
        if (title.equals("Credit note")) {
            root.putObject("creditNote").put("against", "IDL/2026-27/000041").put("reason", "A refund after a report.");
            root.remove("payment");
        }
        root.put("closedLoop", "IdleO credit is spent only on IdleO; it can't be withdrawn as cash or transferred.");
        return root;
    }
}
