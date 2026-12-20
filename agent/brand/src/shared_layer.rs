//! What a host is told about their other Linux apps (ADR 0081): WSL runs every distribution on one Linux kernel, so they share it
//! with renters' jobs. Said once by setup, and always on the IdleO window's Settings tab, in the same words.

/// The most names said; the rest are counted.
const NAMED: usize = 4;

/// The two sentences, naming the apps; none when there are none.
#[must_use]
pub fn words(apps: &[String]) -> Option<String> {
    let names = match apps {
        [] => return None,
        few if few.len() <= NAMED => few.join(", "),
        many => format!("{} and {} more", many[..NAMED].join(", "), many.len() - NAMED),
    };
    Some(format!(
        "IdleO shares Windows' Linux layer with your other Linux apps ({names}). Keep no personal files inside them, or remove the ones you don't use."
    ))
}

#[cfg(test)]
mod tests {
    use super::words;

    #[test]
    fn the_apps_are_named_and_a_long_list_is_counted() {
        let apps = |count: usize| (1..=count).map(|n| format!("App{n}")).collect::<Vec<_>>();
        assert_eq!(words(&[]), None);
        assert!(words(&apps(2)).unwrap().starts_with(
            "IdleO shares Windows' Linux layer with your other Linux apps (App1, App2). Keep no personal files"
        ));
        assert!(words(&apps(6)).unwrap().contains("(App1, App2, App3, App4 and 2 more)"));
    }
}
