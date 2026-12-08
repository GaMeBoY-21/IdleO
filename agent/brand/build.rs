//! The translations (ADR 0066, locales/README.md) as a table the programs carry: every `locales/<language>.json`, only what's
//! translated. With no file there is only English, and the table is empty.
use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::path::Path;

fn main() {
    let folder = Path::new(env!("CARGO_MANIFEST_DIR")).join("../../locales");
    println!("cargo::rerun-if-changed={}", folder.display());
    let mut languages: BTreeMap<String, BTreeMap<String, String>> = BTreeMap::new();
    for entry in std::fs::read_dir(&folder).into_iter().flatten().flatten() {
        let path = entry.path();
        if path.extension().is_some_and(|extension| extension == "json") {
            let name = path.file_stem().unwrap_or_default().to_string_lossy().to_lowercase();
            let text = std::fs::read_to_string(&path).expect("a translation can be read");
            let mut words: BTreeMap<String, String> =
                serde_json::from_str(&text).expect("a translation is a JSON object of text");
            words.retain(|_, translated| !translated.trim().is_empty());
            languages.insert(name, words);
        }
    }
    let mut out = String::from("static LOCALES: &[(&str, Table)] = &[\n");
    for (language, words) in languages {
        writeln!(out, "    ({language:?}, &[").expect("text can be written to");
        for (english, translated) in words {
            writeln!(out, "        ({english:?}, {translated:?}),").expect("text can be written to");
        }
        out.push_str("    ]),\n");
    }
    out.push_str("];\n");
    let target = Path::new(&std::env::var_os("OUT_DIR").expect("cargo says where")).join("locales.rs");
    std::fs::write(target, out).expect("the table can be written");
}
