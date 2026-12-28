//! Opening an address in the person's default browser: the approval page, the dashboard, a help page.

/// How to open `url` in the person's default browser on this system, as a program and its arguments.
#[must_use]
pub fn command(os: &str, url: &str) -> (&'static str, Vec<String>) {
    match os {
        "macos" => ("open", vec![url.to_owned()]),
        "windows" => ("explorer.exe", vec![url.to_owned()]),
        _ => ("xdg-open", vec![url.to_owned()]),
    }
}

/// Whether `url` is a web page's address and nothing else. `explorer.exe`, `open` and `xdg-open` start whatever they're
/// given, a program's path included, and some of the addresses opened come from the server (a link to approve): none of
/// them may run anything (ADR 0094).
#[must_use]
pub fn is_web_address(url: &str) -> bool {
    let rest = url.strip_prefix("https://").or_else(|| url.strip_prefix("http://"));
    rest.is_some_and(|rest| !rest.is_empty() && !rest.starts_with('/'))
        // No space, quote, backslash or comma: `explorer.exe` reads a comma as the end of one argument.
        && url.bytes().all(|c| c.is_ascii_alphanumeric() || b"-._~:/?#[]@!$&()*+;=%".contains(&c))
}

/// Opens `url` in the default browser; false if it isn't a web page's address, or there is no browser to open (a
/// headless machine), in which case the caller shows the address for the person to open anywhere.
#[must_use]
pub fn open(url: &str) -> bool {
    if !is_web_address(url) {
        return false;
    }
    let os = if cfg!(windows) {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    };
    let (program, args) = command(os, url);
    std::process::Command::new(program)
        .args(args)
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .spawn()
        .is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_system_has_its_opener() {
        assert_eq!(command("macos", "http://x/").0, "open");
        assert_eq!(command("linux", "http://x/").0, "xdg-open");
        assert_eq!(command("windows", "http://x/").0, "explorer.exe");
        assert_eq!(command("linux", "http://x/?a=1&b=2").1, ["http://x/?a=1&b=2"]);
    }

    #[test]
    fn only_a_web_pages_address_is_ever_opened() {
        for page in
            ["https://host.idleo.in/link?code=AB12-CD34", "http://192.168.1.20:3000/hosting/#new", "http://[::1]:3003/"]
        {
            assert!(is_web_address(page), "{page}");
        }
        for other in [
            r"C:\Windows\System32\cmd.exe",
            r"\\attacker\share\run.exe",
            "file:///C:/Windows/System32/calc.exe",
            "ms-msdt:/id PCWDiagnostic",
            "calc.exe",
            "https://",
            "https:///C:/a.exe",
            "https://example.com/,/select,C:/a.exe",
            "https://example.com/ & calc",
            "https://example.com/\"--flag",
            "",
        ] {
            assert!(!is_web_address(other), "{other}");
            assert!(!open(other), "{other}");
        }
    }
}
