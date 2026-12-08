# Languages

IdleO is written in English, in the code. A translation is one file here, `<language>.json` (`de.json`, `pt-BR.json`), and nothing else: the four sites, the API's errors, emails, notices, PDFs and the Windows app all read it (ADR 0066). With no file, there is only English and none of this costs anything.

A file maps English to the translation. `{0}`, `{1}` stand for what changes, and may move:

```json
{
  "Add credit": "Guthaben aufladen",
  "The smallest top-up is {0}.": "Die kleinste Aufladung beträgt {0}."
}
```

## Adding one

1. `python3 scripts/words.py de` writes `locales/de.json` with every English string found in the code and an empty translation. Run it again later: it adds what's new, drops what's gone and keeps what's translated.
2. Have a person translate it. An empty translation is shown in English.
3. Add the language to the markets that use it (docs/runbooks/markets.md).

Numbers, money, dates and plurals aren't in the file: they're written by `Intl`, or Java's and Windows' own, from the account's language. Nobody's own words are translated: a laptop's name, a message to support or an admin's reason.
