//! Russian on a Russian phone, the game's own English everywhere else.
//!
//! The game writes its words where they are needed, in three ways: interface text, die-cut
//! headings and the instruments' own letters. Each of the three asks [`tr`] just before drawing.

use bevy::prelude::*;
use std::borrow::Cow;
use std::collections::HashMap;
use std::sync::{LazyLock, Mutex};

const TABLE: &str = include_str!("ru.txt");

struct Part {
    /// Upper case, to be found whatever the case on screen.
    text: String,
    /// Whether what stands before this piece has to be a number.
    number: bool,
}

struct Pattern {
    head: String,
    parts: Vec<Part>,
    ru: String,
}

struct Table {
    exact: HashMap<&'static str, &'static str>,
    folded: HashMap<String, &'static str>,
    patterns: Vec<Pattern>,
}

static RUSSIAN: LazyLock<bool> =
    LazyLock::new(|| std::env::var("RUGBURN_LANG").is_ok_and(|l| l.starts_with("ru")));

static WORDS: LazyLock<Table> = LazyLock::new(|| {
    let mut table = Table {
        exact: HashMap::new(),
        folded: HashMap::new(),
        patterns: Vec::new(),
    };
    for line in TABLE.lines() {
        if line.starts_with('#') {
            continue;
        }
        let Some((en, ru)) = line.split_once('~') else {
            continue;
        };
        if en.contains("{}") || en.contains("{#}") {
            table.patterns.push(pattern(en, ru));
        } else {
            table.exact.insert(en, ru);
            table.folded.entry(en.to_ascii_uppercase()).or_insert(ru);
        }
    }
    // The pattern that says most is tried first.
    table.patterns.sort_by_key(|p| {
        std::cmp::Reverse(p.head.len() + p.parts.iter().map(|x| x.text.len()).sum::<usize>())
    });
    table
});

fn pattern(en: &str, ru: &str) -> Pattern {
    let mut head = None;
    let mut parts = Vec::new();
    let mut rest = en;
    let mut number = false;
    loop {
        let any = rest.find("{}").map(|at| (at, 2, false));
        let digits = rest.find("{#}").map(|at| (at, 3, true));
        let next = [any, digits].into_iter().flatten().min_by_key(|x| x.0);
        let text = next.map_or(rest, |(at, ..)| &rest[..at]).to_ascii_uppercase();
        match head {
            None => head = Some(text),
            Some(_) => parts.push(Part { text, number }),
        }
        let Some((at, width, digits)) = next else {
            break;
        };
        number = digits;
        rest = &rest[at + width..];
    }
    Pattern {
        head: head.unwrap_or_default(),
        parts,
        ru: ru.into(),
    }
}

impl Pattern {
    /// What stands in the gaps of `text`, whose upper case is `upper`.
    fn read<'a>(&self, text: &'a str, upper: &str) -> Option<Vec<&'a str>> {
        if !upper.starts_with(&self.head) {
            return None;
        }
        let mut at = self.head.len();
        let mut found = Vec::new();
        for (index, part) in self.parts.iter().enumerate() {
            let last = index + 1 == self.parts.len();
            let end = if last {
                if !upper[at..].ends_with(&part.text) {
                    return None;
                }
                upper.len() - part.text.len()
            } else {
                at + upper.get(at..)?.find(&part.text)?
            };
            let gap = text.get(at..end)?;
            if gap.is_empty()
                || (part.number
                    && !gap
                        .chars()
                        .all(|c| c.is_ascii_digit() || "+-.,:%".contains(c)))
            {
                return None;
            }
            found.push(gap);
            at = end + part.text.len();
        }
        (at == upper.len()).then_some(found)
    }
}

fn shouted(text: &str) -> bool {
    text.chars().any(char::is_alphabetic) && !text.chars().any(char::is_lowercase)
}

fn look_up(text: &str, depth: u8) -> Option<String> {
    let words = &*WORDS;
    if let Some(ru) = words.exact.get(text) {
        return Some((*ru).into());
    }
    let upper = text.to_ascii_uppercase();
    // A list such as "12 cars, 6 min" is its items.
    let list = || {
        if depth >= 3 || !text.contains(", ") {
            return None;
        }
        let items: Option<Vec<String>> = text
            .split(", ")
            .map(|item| look_up(item, depth + 1))
            .collect();
        items.map(|items| items.join(", "))
    };
    let found = if let Some(ru) = words.folded.get(&upper) {
        Some((*ru).to_string())
    } else if let Some(ru) = list() {
        Some(ru)
    } else if depth < 3 {
        words.patterns.iter().find_map(|pattern| {
            let gaps = pattern.read(text, &upper)?;
            let gaps: Vec<String> = gaps
                .into_iter()
                .map(|gap| look_up(gap, depth + 1).unwrap_or_else(|| gap.into()))
                .collect();
            Some(fill(&pattern.ru, &gaps))
        })
    } else {
        None
    };
    found.map(|ru| if shouted(text) { ru.to_uppercase() } else { ru })
}

/// Puts the gaps into `{}` in order, or by number into `{1}`, `{2}`.
fn fill(ru: &str, gaps: &[String]) -> String {
    let mut out = String::new();
    let mut next = 0;
    let mut rest = ru;
    while let Some(open) = rest.find('{') {
        let Some(close) = rest[open..].find('}') else {
            break;
        };
        out.push_str(&rest[..open]);
        let inside = &rest[open + 1..open + close];
        let index = inside.parse::<usize>().map_or_else(
            |_| {
                next += 1;
                next - 1
            },
            |n| n.saturating_sub(1),
        );
        out.push_str(gaps.get(index).map_or("", String::as_str));
        rest = &rest[open + close + 1..];
    }
    out.push_str(rest);
    out
}

/// `text` as the player reads it.
pub fn tr(text: &str) -> Cow<'_, str> {
    if !*RUSSIAN || !text.bytes().any(|b| b.is_ascii_alphabetic()) {
        return Cow::Borrowed(text);
    }
    static SEEN: LazyLock<Mutex<HashMap<String, Option<String>>>> = LazyLock::new(Mutex::default);
    let Ok(mut seen) = SEEN.lock() else {
        return Cow::Borrowed(text);
    };
    if let Some(known) = seen.get(text) {
        return known.clone().map_or(Cow::Borrowed(text), Cow::Owned);
    }
    // Clocks and speeds make new strings for ever.
    if seen.len() > 4000 {
        seen.clear();
    }
    let ru = look_up(text, 0);
    if ru.is_none() && std::env::var_os("RUGBURN_UNTRANSLATED").is_some() {
        println!("UNTRANSLATED {text:?}");
    }
    seen.insert(text.into(), ru.clone());
    ru.map_or(Cow::Borrowed(text), Cow::Owned)
}

/// The words of a file, `\n` for a line break.
fn translate(
    mut texts: Query<&mut Text, Changed<Text>>,
    mut spans: Query<&mut TextSpan, Changed<TextSpan>>,
) {
    for mut text in &mut texts {
        if let Cow::Owned(ru) = tr(&text.0) {
            text.0 = ru;
        }
    }
    for mut span in &mut spans {
        if let Cow::Owned(ru) = tr(&span.0) {
            span.0 = ru;
        }
    }
}

pub fn plugin(app: &mut App) {
    if *RUSSIAN {
        app.add_systems(PostUpdate, translate.before(bevy::ui::UiSystems::Prepare));
    }
}
