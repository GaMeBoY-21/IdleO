//! Money: whole minor units of a currency (ADR 0066), never floating point, written like the web app's `formatMoney`
//! (web/src/lib/money.ts).

/// How many digits after the point a currency has (ISO 4217): 2 for nearly all, 0 for yen, 3 for dinars.
#[must_use]
pub fn fraction_digits(currency: &str) -> usize {
    match currency {
        "BIF" | "CLP" | "DJF" | "GNF" | "ISK" | "JPY" | "KMF" | "KRW" | "PYG" | "RWF" | "UGX" | "UYI" | "VND"
        | "VUV" | "XAF" | "XOF" | "XPF" => 0,
        "BHD" | "IQD" | "JOD" | "KWD" | "LYD" | "OMR" | "TND" => 3,
        _ => 2,
    }
}

/// Whole minor units of a currency as people read them, the way the web app and the control plane write them
/// (`api/money-format.json`): `₹1,23,456.78`, `$1,234.56`, `¥500`; rupees grouped the Indian way, everything else in
/// thousands, and a currency without a sign of its own by its code.
#[must_use]
pub fn format_money(minor: i64, currency: &str) -> String {
    let currency = if currency.is_empty() { "INR" } else { currency };
    let digits = fraction_digits(currency);
    let sign = if minor < 0 { "-" } else { "" };
    let text = format!("{:0>width$}", minor.unsigned_abs(), width = digits + 1);
    let (whole, fraction) = text.split_at(text.len() - digits);
    let point = if digits == 0 { "" } else { "." };
    format!("{sign}{}{}{point}{fraction}", symbol(currency), grouped(whole, currency == "INR"))
}

fn symbol(currency: &str) -> String {
    match currency {
        "INR" => "₹".to_owned(),
        "USD" => "$".to_owned(),
        "EUR" => "€".to_owned(),
        "GBP" => "£".to_owned(),
        "JPY" => "¥".to_owned(),
        "KRW" => "₩".to_owned(),
        "ILS" => "₪".to_owned(),
        "PHP" => "₱".to_owned(),
        "AUD" => "A$".to_owned(),
        "CAD" => "CA$".to_owned(),
        "NZD" => "NZ$".to_owned(),
        "HKD" => "HK$".to_owned(),
        "MXN" => "MX$".to_owned(),
        "BRL" => "R$".to_owned(),
        "CNY" => "CN¥".to_owned(),
        other => format!("{other}\u{a0}"),
    }
}

/// Digits grouped in threes, or the Indian way: three, then twos, so 1234567 is 12,34,567.
fn grouped(digits: &str, indian: bool) -> String {
    let mut groups = Vec::new();
    let mut end = digits.len();
    let mut size = 3;
    while end > 0 {
        let start = end.saturating_sub(size);
        groups.push(&digits[start..end]);
        end = start;
        size = if indian { 2 } else { 3 };
    }
    groups.reverse();
    groups.join(",")
}

/// A price an hour: `₹7.20/h`.
#[must_use]
pub fn format_per_hour(minor_per_hour: i64, currency: &str) -> String {
    format!("{}/h", format_money(minor_per_hour, currency))
}

/// An amount a person types, to minor units, exactly: in rupees `500`, `12.5` and `₹1,200.05` are 50000, 1250 and 120005.
///
/// # Errors
/// If it isn't a plain amount with at most the currency's digits after the point.
pub fn parse_money(text: &str, currency: &str) -> Result<i64, String> {
    let digits = fraction_digits(currency);
    let typed = text.trim();
    let cleaned: String =
        typed.strip_prefix(symbol(currency).trim()).unwrap_or(typed).chars().filter(|c| *c != ',').collect();
    let (whole, fraction) = cleaned.split_once('.').unwrap_or((&cleaned, ""));
    let bad = || {
        let example = if digits == 0 { "500" } else { "500 or 12.50" };
        format!("{text:?} isn't an amount in {currency}, like {example}")
    };
    if whole.is_empty()
        || fraction.len() > digits
        || ![whole, fraction].iter().all(|p| p.chars().all(|c| c.is_ascii_digit()))
    {
        return Err(bad());
    }
    format!("{whole}{fraction:0<digits$}").parse().map_err(|_| bad())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_case_the_other_clients_write_is_written_alike() {
        let file: serde_json::Value = serde_json::from_str(include_str!("../../api/money-format.json")).unwrap();
        let cases = file["cases"].as_array().unwrap();
        assert!(cases.len() > 20);
        for case in cases {
            // A terminal's minus is the keyboard's, so a figure can be copied into a sum.
            let text = case["text"].as_str().unwrap().replace('−', "-");
            assert_eq!(format_money(case["minorUnits"].as_i64().unwrap(), case["currency"].as_str().unwrap()), text);
        }
    }

    #[test]
    fn a_price_is_quoted_an_hour() {
        assert_eq!(format_per_hour(720, "INR"), "₹7.20/h");
        assert_eq!(format_per_hour(24, "USD"), "$0.24/h");
    }

    #[test]
    fn amounts_become_exact_minor_units() {
        assert_eq!(parse_money("500", "INR"), Ok(50_000));
        assert_eq!(parse_money("12.5", "INR"), Ok(1_250));
        assert_eq!(parse_money("₹1,200.05", "INR"), Ok(120_005));
        assert_eq!(parse_money("$0.07", "USD"), Ok(7));
        assert_eq!(parse_money("500", "JPY"), Ok(500));
        assert_eq!(parse_money("1.25", "BHD"), Ok(1_250));
    }

    #[test]
    fn anything_else_is_refused() {
        for text in ["", "abc", "1.234", "-5", "1e3", "₹", ".5x", "99999999999999999999"] {
            assert!(parse_money(text, "INR").is_err(), "{text}");
        }
        assert!(parse_money("7.2", "JPY").is_err());
    }
}
