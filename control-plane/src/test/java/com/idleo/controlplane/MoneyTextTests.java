package com.idleo.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** MoneyText writes money as the web app's formatMoney does: both read the cases in api/money-format.json. */
class MoneyTextTests {

    @Test
    void writesEveryCaseInTheSharedFile() throws Exception {
        var cases = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of("../api/money-format.json")))
                .get("cases");
        assertThat(cases.size()).isGreaterThan(10);
        for (var one : cases) {
            var money =
                    Money.of(one.get("minorUnits").asLong(), one.get("currency").asString());
            assertThat(MoneyText.format(money))
                    .as("%s", money)
                    .isEqualTo(one.get("text").asString());
        }
    }

    @Test
    void takesTheLargestAndSmallestAmountsExactly() {
        assertThat(Rupees.format(Long.MAX_VALUE)).isEqualTo("₹92,23,37,20,36,85,47,758.07");
        assertThat(Rupees.format(Long.MIN_VALUE)).isEqualTo("−₹92,23,37,20,36,85,47,758.08");
    }

    @Test
    void anotherLanguageWritesMoneyAsItDoes() {
        assertThat(MoneyText.format(Money.of(-123_456, "EUR"), java.util.Locale.GERMANY))
                .isEqualTo("−1.234,56\u00a0€");
    }
}
