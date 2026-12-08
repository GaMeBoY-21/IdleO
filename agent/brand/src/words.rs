//! The one translation layer of the Windows app (ADR 0066), the same files and the same rules as the sites' and the server's
//! (`locales/README.md`). The programs say everything in English; what a host reads goes through [`say`] as it's shown, and a
//! window's page through [`script`], which does the same to everything the page draws. In English neither does anything.
use std::fmt::Write as _;
use std::sync::OnceLock;

/// English to the translation, with `{0}` for what changes.
type Table = &'static [(&'static str, &'static str)];

include!(concat!(env!("OUT_DIR"), "/locales.rs"));

static SPOKEN: OnceLock<Option<(&'static str, Table)>> = OnceLock::new();

/// Sets the language once, from Windows' own name for it (`de-DE`): that one if there's a file for it, else its language alone,
/// else English.
pub fn speak(locale: &str) {
    let _ = SPOKEN.set(find(LOCALES, locale));
}

fn find(locales: &'static [(&'static str, Table)], locale: &str) -> Option<(&'static str, Table)> {
    let whole = locale.to_lowercase();
    let alone = whole.split('-').next().unwrap_or_default().to_owned();
    let of = |name: &str| locales.iter().find(|(language, _)| *language == name).copied();
    of(&whole).or_else(|| of(&alone))
}

fn spoken() -> Option<(&'static str, Table)> {
    SPOKEN.get().copied().flatten()
}

/// The text in the host's language, or as it is when there's no translation of it.
#[must_use]
pub fn say(english: &str) -> String {
    spoken().map_or_else(|| english.to_owned(), |(_, table)| translate(table, english, 0))
}

fn translate(table: Table, english: &str, depth: u8) -> String {
    if let Some((_, translated)) = table.iter().find(|(from, _)| *from == english) {
        return (*translated).to_owned();
    }
    if depth > 3 {
        return english.to_owned();
    }
    // The sentence that says most of it itself: "{0} is paused" before "{0} {1}".
    let best = table
        .iter()
        .filter(|(from, _)| from.contains('{'))
        .filter_map(|(from, translated)| holes(from, english).map(|filled| (from.len(), *translated, filled)))
        .max_by_key(|(said, ..)| *said);
    let Some((_, translated, filled)) = best else {
        return english.to_owned();
    };
    let mut out = translated.to_owned();
    for (hole, value) in filled {
        out = out.replace(&format!("{{{hole}}}"), &translate(table, value, depth + 1));
    }
    out
}

/// What fills each of the sentence's holes, if the text is that sentence.
fn holes<'a>(sentence: &str, text: &'a str) -> Option<Vec<(char, &'a str)>> {
    let mut filled = Vec::new();
    let mut rest = text;
    let mut parts = sentence.split('{');
    rest = rest.strip_prefix(parts.next()?)?;
    let parts: Vec<&str> = parts.collect();
    for (index, part) in parts.iter().enumerate() {
        let mut letters = part.chars();
        let hole = letters.next()?;
        let after = letters.as_str().strip_prefix('}')?;
        let last = index + 1 == parts.len();
        let end = if last { rest.ends_with(after).then(|| rest.len() - after.len())? } else { rest.find(after)? };
        if end == 0 {
            return None;
        }
        filled.push((hole, &rest[..end]));
        rest = &rest[end + after.len()..];
    }
    rest.is_empty().then_some(filled)
}

/// The language a page is in, for its `lang`.
#[must_use]
pub fn language() -> &'static str {
    spoken().map_or("en", |(language, _)| language)
}

/// The script that puts a page in the host's language as it draws, before the page's own; nothing in English.
#[must_use]
pub fn script() -> String {
    spoken().map_or_else(String::new, |(_, table)| format!("var WORDS = {};\n{PAGE}\n", json(table)))
}

const PAGE: &str = include_str!("../assets/words.js");

/// A letter as JavaScript's `\u003c`. Every one we escape fits in four digits.
fn escape(out: &mut String, letter: char) {
    let _ = write!(out, "\\u{:04x}", u32::from(letter));
}

/// The table as JavaScript, safe inside a `<script>`.
fn json(table: Table) -> String {
    let text = |value: &str| {
        let mut out = String::from('"');
        for letter in value.chars() {
            match letter {
                '"' | '\\' | '<' | '\u{2028}' | '\u{2029}' => escape(&mut out, letter),
                control if control.is_control() => escape(&mut out, control),
                plain => out.push(plain),
            }
        }
        out.push('"');
        out
    };
    let pairs: Vec<String> = table.iter().map(|(from, to)| format!("{}:{}", text(from), text(to))).collect();
    format!("{{{}}}", pairs.join(","))
}

#[cfg(test)]
mod tests {
    use super::*;

    static GERMAN: Table = &[
        ("Paused until {0}", "Pausiert bis {0}"),
        ("{0} earned {1} today", "{1} hat {0} heute verdient"),
        ("tomorrow", "morgen"),
        ("Say \"hi\" </script>", "Sag \"hallo\""),
    ];

    #[test]
    fn a_sentence_keeps_what_changes_and_may_move_it() {
        assert_eq!(translate(GERMAN, "Paused until 18:30", 0), "Pausiert bis 18:30");
        assert_eq!(translate(GERMAN, "Paused until tomorrow", 0), "Pausiert bis morgen");
        assert_eq!(translate(GERMAN, "Laptop earned €4.00 today", 0), "€4.00 hat Laptop heute verdient");
        assert_eq!(translate(GERMAN, "Something else", 0), "Something else");
    }

    #[test]
    fn windows_own_name_for_a_language_finds_its_file() {
        static FILES: &[(&str, Table)] = &[("de", GERMAN), ("pt-br", &[])];
        assert_eq!(find(FILES, "de-AT").map(|(name, _)| name), Some("de"));
        assert_eq!(find(FILES, "pt-BR").map(|(name, _)| name), Some("pt-br"));
        assert_eq!(find(FILES, "en-IN"), None);
    }

    #[test]
    fn a_translation_cant_end_the_pages_script() {
        assert!(!json(GERMAN).contains("</script>"));
    }
}
