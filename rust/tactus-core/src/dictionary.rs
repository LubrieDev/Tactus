use std::cmp::Ordering;
use std::sync::LazyLock;

// Words sorted by frequency, "word<TAB>frequency (0-255)". Source in data/NOTICE.
const SPANISH_TSV: &str = include_str!("../data/es_words.txt");
const ENGLISH_TSV: &str = include_str!("../data/en_words.txt");
const MAX_FREQ: f32 = 225.0;

// Costs in units of approximate log-probability; tuned with real taps.
/// Each frequency point below the most common word.
const FREQ_WEIGHT: f32 = 0.04;
/// A letter that was not among the keys near the tap.
const FAR_KEY: f32 = 9.0;
/// An extra tap, a missing letter or two swapped letters.
const EXTRA_TAP: f32 = 4.5;
const MISSING_LETTER: f32 = 5.5;
const TRANSPOSED: f32 = 3.5;
/// The cost of accepting a word that is not in the dictionary: a correction has to come
/// out cheaper to be applied. It grows with length because a short word gives little
/// evidence ("max" → "la", "ok" → "o").
const UNKNOWN_WORD_BASE: f32 = 4.0;
const UNKNOWN_WORD_PER_LETTER: f32 = 1.0;
const UNKNOWN_WORD_MAX: f32 = 10.0;
/// Minimum lead over the runner-up: if two words tie, nothing is corrected.
const MIN_MARGIN: f32 = 0.5;
/// How much more frequent the accented form must be to change a word that also exists
/// without the accent ("tenia" → "tenía", "mas" → "más", but not "esta" → "está").
const ACCENT_GAP: u8 = 30;
/// Up to this length, an all-caps word is taken as an acronym ("VS", "USB").
const ACRONYM_MAX_LEN: usize = 3;

/// The language of the dictionary: what is suggested and corrected.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Enum)]
pub enum Language {
    #[default]
    Spanish,
    English,
}

/// A tap: the letter that was typed and what it would cost if another nearby key was
/// meant (0 = the most likely). Without alternatives only the typed one counts.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct Tap {
    pub typed: char,
    pub alternatives: Vec<(char, f32)>,
}

impl Tap {
    pub fn exact(c: char) -> Self {
        Self { typed: fold_char(c), alternatives: vec![] }
    }

    fn cost(&self, letter: char) -> f32 {
        let direct = self.direct_cost(letter);
        if letter == 'ñ' && self.typed != 'ñ' {
            // The ñ is also typed as n, at no extra cost, like accents.
            direct.min(self.direct_cost('n'))
        } else {
            direct
        }
    }

    fn direct_cost(&self, letter: char) -> f32 {
        if let Some(&(_, cost)) = self.alternatives.iter().find(|(c, _)| *c == letter) {
            cost
        } else if letter == self.typed {
            0.0
        } else {
            FAR_KEY
        }
    }

    fn may_start_with(&self, letter: char) -> bool {
        self.cost(letter) < FAR_KEY
    }
}

struct Dictionary {
    words: Vec<(&'static str, u8)>,
    /// Indices by folded first letter, in frequency order.
    by_initial: Vec<(char, Vec<u32>)>,
    /// Indices sorted by the lowercase word, for exact lookups.
    sorted: Vec<u32>,
}

/// In English there is no ñ key, and in Spanish it is often skipped: an n also counts
/// as ñ, like accents. A ñ typed on purpose only matches a ñ.
fn as_typed(letter: char, typed: char) -> char {
    if letter == 'ñ' && typed != 'ñ' { 'n' } else { letter }
}

static SPANISH: LazyLock<Dictionary> = LazyLock::new(|| Dictionary::parse(SPANISH_TSV));
static ENGLISH: LazyLock<Dictionary> = LazyLock::new(|| Dictionary::parse(ENGLISH_TSV));

fn dictionary(language: Language) -> &'static Dictionary {
    match language {
        Language::Spanish => &SPANISH,
        Language::English => &ENGLISH,
    }
}

/// Loads a dictionary ahead of time so the first key does not wait.
pub fn warm_up(language: Language) {
    let _ = dictionary(language);
}

impl Dictionary {
    fn parse(tsv: &'static str) -> Self {
        let words: Vec<(&str, u8)> = tsv
            .lines()
            .filter_map(|line| {
                let (word, freq) = line.split_once('\t')?;
                Some((word, freq.parse().ok()?))
            })
            .collect();
        let mut by_initial: Vec<(char, Vec<u32>)> = Vec::new();
        for (i, (word, _)) in words.iter().enumerate() {
            let Some(initial) = letters(word).next() else { continue };
            match by_initial.iter_mut().find(|(c, _)| *c == initial) {
                Some((_, list)) => list.push(i as u32),
                None => by_initial.push((initial, vec![i as u32])),
            }
        }
        let mut sorted: Vec<u32> = (0..words.len() as u32).collect();
        sorted.sort_by(|&a, &b| cmp_lower(words[a as usize].0, words[b as usize].0));
        Dictionary { words, by_initial, sorted }
    }

    fn starting_with(&self, initial: char) -> &[u32] {
        self.by_initial.iter().find(|(c, _)| *c == initial).map_or(&[], |(_, l)| l)
    }

    /// Dictionary forms that match ignoring case, most frequent first.
    fn exact(&self, word: &str) -> Vec<(&'static str, u8)> {
        let start = self.sorted.partition_point(|&i| cmp_lower(self.words[i as usize].0, word) == Ordering::Less);
        let mut found: Vec<_> = self.sorted[start..]
            .iter()
            .map(|&i| self.words[i as usize])
            .take_while(|(w, _)| cmp_lower(w, word) == Ordering::Equal)
            .collect();
        found.sort_by_key(|&(_, freq)| std::cmp::Reverse(freq));
        found
    }
}

/// Ignores accents and case when comparing; if `prefix` starts with a capital, so do the suggestions.
pub fn suggest(language: Language, prefix: &str, limit: usize) -> Vec<String> {
    let folded: Vec<char> = prefix.chars().map(fold_char).collect();
    let Some(&initial) = folded.first() else { return vec![] };
    let lower = prefix.to_lowercase();
    let dict = dictionary(language);
    let mut initials = vec![initial];
    if initial == 'n' {
        initials.push('ñ');
    }
    let mut found: Vec<u32> = initials.iter().flat_map(|&c| dict.starting_with(c)).copied().collect();
    if initials.len() > 1 {
        // Keep frequency order across both lists.
        found.sort_unstable();
    }
    found
        .iter()
        .map(|&i| dict.words[i as usize].0)
        // The identical word adds nothing, but "como" must still suggest "cómo".
        .filter(|w| w.to_lowercase() != lower && starts_with_folded(w, &folded))
        .take(limit)
        .map(|w| match_case(w, prefix))
        .collect()
}

/// The word to write instead of `typed` when it is finished, if it needs correcting.
/// `taps` holds one tap per letter of `typed`.
pub fn correction(language: Language, typed: &str, taps: &[Tap]) -> Option<String> {
    let len = typed.chars().count();
    let all_caps = typed.chars().all(char::is_uppercase);
    let dict = dictionary(language);
    if len < 2 || (all_caps && len <= ACRONYM_MAX_LEN) {
        // A single letter only gets the capital it always has: "i" → "I".
        let known = if len == 1 { dict.exact(typed) } else { vec![] };
        let has_lowercase_form = known.iter().any(|(w, _)| w.chars().next().is_some_and(char::is_lowercase));
        return known.first().filter(|_| !has_lowercase_form).map(|(w, _)| w.to_string()).filter(|w| w != typed);
    }
    let known = dict.exact(typed);
    if !known.is_empty() {
        // Known word: only the capitals of proper nouns ("hamburgo") and the accents it
        // almost always carries are fixed.
        let has_lowercase_form = known.iter().any(|(w, _)| w.chars().next().is_some_and(char::is_lowercase));
        let proper = known[0].0;
        if !has_lowercase_form && proper != typed {
            return Some(match_case(proper, typed));
        }
        return accented_variant(dict, typed, known[0].1).map(|w| match_case(w, typed));
    }
    let threshold = unknown_word_cost(taps.len());
    let candidates = decode(dict, taps, 2, threshold);
    let best = candidates.first()?;
    let runner_up = candidates.get(1).map_or(f32::INFINITY, |c| c.1);
    (best.1 < threshold && runner_up - best.1 >= MIN_MARGIN).then(|| match_case(best.0, typed))
}

/// The same word with an accent, if it is much more frequent than without. A final
/// accent on -o is left alone: "realizo" and "realizó" are different tenses and both are used.
fn accented_variant(dict: &Dictionary, typed: &str, freq: u8) -> Option<&'static str> {
    let lower: Vec<char> = typed.to_lowercase().chars().collect();
    let mut best: Option<(&'static str, u8)> = None;
    for (i, &c) in lower.iter().enumerate() {
        let Some(accented) = accent(c) else { continue };
        if c == 'o' && i + 1 == lower.len() {
            continue;
        }
        let mut variant = lower.clone();
        variant[i] = accented;
        let variant: String = variant.into_iter().collect();
        for (word, f) in dict.exact(&variant) {
            if f >= freq.saturating_add(ACCENT_GAP) && best.is_none_or(|b| f > b.1) {
                best = Some((word, f));
            }
        }
    }
    best.map(|b| b.0)
}

fn accent(c: char) -> Option<char> {
    Some(match c {
        'a' => 'á',
        'e' => 'é',
        'i' => 'í',
        'o' => 'ó',
        'u' => 'ú',
        // "ano" → "año": the ñ is often typed as n.
        'n' => 'ñ',
        _ => return None,
    })
}

fn unknown_word_cost(len: usize) -> f32 {
    (UNKNOWN_WORD_BASE + UNKNOWN_WORD_PER_LETTER * len as f32).min(UNKNOWN_WORD_MAX)
}

/// The `limit` most likely words for these taps, with their cost (lower is better).
fn decode(dict: &Dictionary, taps: &[Tap], limit: usize, threshold: f32) -> Vec<(&'static str, f32)> {
    let Some(first) = taps.first() else { return vec![] };
    let n = taps.len();
    let mut best: Vec<(&'static str, f32)> = Vec::with_capacity(limit + 1);
    let mut letters: Vec<char> = Vec::with_capacity(32);
    for (initial, list) in &dict.by_initial {
        if !first.may_start_with(*initial) {
            continue;
        }
        for &i in list {
            let (word, freq) = dict.words[i as usize];
            let prior = (MAX_FREQ - freq as f32).max(0.0) * FREQ_WEIGHT;
            let budget = best.get(limit - 1).map_or(threshold + MIN_MARGIN, |b| b.1) - prior;
            if budget <= 0.0 {
                // The list is by frequency: the next ones are even more expensive.
                break;
            }
            letters.clear();
            letters.extend(self::letters(word));
            if letters.len().abs_diff(n) > max_length_change(n) {
                continue;
            }
            if let Some(spatial) = alignment_cost(taps, &letters, budget) {
                let total = spatial + prior;
                let at = best.partition_point(|b| b.1 <= total);
                if at < limit {
                    best.insert(at, (word, total));
                    best.truncate(limit);
                }
            }
        }
    }
    best
}

/// In short words, removing or adding letters turns them into other words ("ok" → "o").
fn max_length_change(len: usize) -> usize {
    match len {
        // "Alt" is not a misspelled "Al": in short words, adding or removing a letter
        // changes too much.
        0..=3 => 0,
        4 => 1,
        _ => 2,
    }
}

/// Edit distance where substituting a letter costs according to how close the tap
/// landed to that key. Returns None if it exceeds `budget`.
fn alignment_cost(taps: &[Tap], letters: &[char], budget: f32) -> Option<f32> {
    let (n, m) = (taps.len(), letters.len());
    let mut rows = vec![vec![0.0f32; m + 1]; n + 1];
    for (j, cell) in rows[0].iter_mut().enumerate() {
        *cell = j as f32 * MISSING_LETTER;
    }
    for i in 1..=n {
        rows[i][0] = i as f32 * EXTRA_TAP;
        let mut row_min = rows[i][0];
        for j in 1..=m {
            let mut cost = (rows[i - 1][j - 1] + taps[i - 1].cost(letters[j - 1]))
                .min(rows[i - 1][j] + EXTRA_TAP)
                .min(rows[i][j - 1] + MISSING_LETTER);
            if i > 1 && j > 1 {
                let swap = taps[i - 1].cost(letters[j - 2]) + taps[i - 2].cost(letters[j - 1]);
                cost = cost.min(rows[i - 2][j - 2] + TRANSPOSED + swap);
            }
            rows[i][j] = cost;
            row_min = row_min.min(cost);
        }
        if row_min > budget {
            return None;
        }
    }
    (rows[n][m] <= budget).then_some(rows[n][m])
}

/// Copies the capitals of what was typed: all caps or just the first letter. A dictionary
/// word that starts with a capital (a proper noun) always keeps it.
fn match_case(word: &str, typed: &str) -> String {
    let mut typed_chars = typed.chars().filter(|c| c.is_alphabetic());
    let first_upper = typed_chars.next().is_some_and(char::is_uppercase);
    let all_upper = first_upper && typed.chars().count() > 1 && typed_chars.all(char::is_uppercase);
    if all_upper {
        word.to_uppercase()
    } else if first_upper {
        capitalize_first(word)
    } else {
        word.to_string()
    }
}

fn starts_with_folded(word: &str, prefix: &[char]) -> bool {
    let mut chars = letters(word);
    prefix.iter().all(|&p| chars.next().is_some_and(|c| as_typed(c, p) == p))
}

/// The letters that are typed for a word: folded, without apostrophes ("don't" is typed "dont").
fn letters(word: &str) -> impl Iterator<Item = char> + '_ {
    word.chars().filter(|&c| c != '\'').map(fold_char)
}

fn cmp_lower(a: &str, b: &str) -> Ordering {
    a.chars().flat_map(char::to_lowercase).cmp(b.chars().flat_map(char::to_lowercase))
}

/// "É" → 'e'. The ñ is kept because it is a different key.
pub fn fold_char(c: char) -> char {
    match c.to_lowercase().next().unwrap_or(c) {
        'á' => 'a',
        'é' => 'e',
        'í' => 'i',
        'ó' => 'o',
        'ú' | 'ü' => 'u',
        other => other,
    }
}

fn capitalize_first(s: &str) -> String {
    let mut chars = s.chars();
    match chars.next() {
        Some(first) => first.to_uppercase().chain(chars).collect(),
        None => String::new(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Taps in the centre of each key: only the typed letter counts.
    fn exact(word: &str) -> Vec<Tap> {
        word.chars().map(Tap::exact).collect()
    }

    /// Like `exact`, but tap `i` landed between `typed` and `neighbour`.
    fn ambiguous(word: &str, i: usize, neighbour: char, cost: f32) -> Vec<Tap> {
        let mut taps = exact(word);
        let typed = taps[i].typed;
        taps[i].alternatives = vec![(typed, 0.0), (neighbour, cost)];
        taps
    }

    #[test]
    fn matches_ignoring_accents() {
        assert_eq!(suggest(Language::Spanish, "tambie", 1), vec!["también"]);
        assert_eq!(suggest(Language::Spanish, "despu", 1), vec!["después"]);
    }

    #[test]
    fn exact_word_suggests_accented_variant() {
        assert!(suggest(Language::Spanish, "como", 3).contains(&"cómo".to_string()));
    }

    #[test]
    fn keeps_capitalization() {
        assert!(suggest(Language::Spanish, "Gra", 3).contains(&"Gracias".to_string()));
        assert_eq!(suggest(Language::Spanish, "Mañ", 1), vec!["Mañana"]);
    }

    #[test]
    fn suggestions_follow_frequency() {
        assert_eq!(suggest(Language::Spanish, "d", 2), vec!["de", "del"]);
    }

    #[test]
    fn known_words_are_never_changed() {
        for w in ["como", "esta", "está", "de", "casa", "Casa"] {
            assert_eq!(correction(Language::Spanish, w, &exact(w)), None, "{w}");
        }
    }

    #[test]
    fn restores_accents() {
        assert_eq!(correction(Language::Spanish, "tambien", &exact("tambien")).as_deref(), Some("también"));
        assert_eq!(correction(Language::Spanish, "Despues", &exact("Despues")).as_deref(), Some("Después"));
    }

    #[test]
    fn fixes_a_tap_near_the_ñ() {
        // The l is next to the ñ and the tap landed near the border.
        let taps = ambiguous("pequelo", 5, 'ñ', 1.5);
        assert_eq!(correction(Language::Spanish, "pequelo", &taps).as_deref(), Some("pequeño"));
    }

    #[test]
    fn fixes_a_neighbouring_key() {
        // The tap landed on the d, near the s.
        let taps = ambiguous("graciad", 6, 's', 1.5);
        assert_eq!(correction(Language::Spanish, "graciad", &taps).as_deref(), Some("gracias"));
    }

    #[test]
    fn the_n_stands_for_the_ñ() {
        assert_eq!(correction(Language::Spanish, "pequeno", &exact("pequeno")).as_deref(), Some("pequeño"));
        assert_eq!(correction(Language::Spanish, "ano", &exact("ano")).as_deref(), Some("año"));
        assert_eq!(correction(Language::Spanish, "Espanol", &exact("Espanol")).as_deref(), Some("Español"));
        // Both are common words.
        assert_eq!(correction(Language::Spanish, "pena", &exact("pena")), None);
        assert!(suggest(Language::Spanish, "manan", 3).contains(&"mañana".to_string()));
        // A ñ typed on purpose only matches a ñ.
        assert_eq!(suggest(Language::Spanish, "Mañ", 1), vec!["Mañana"]);
    }

    #[test]
    fn english() {
        let en = |w: &str| correction(Language::English, w, &exact(w));
        assert_eq!(en("dont").as_deref(), Some("don't"));
        assert_eq!(en("im").as_deref(), Some("I'm"));
        assert_eq!(en("i").as_deref(), Some("I"));
        assert_eq!(en("teh").as_deref(), Some("the"));
        assert_eq!(en("Recieve").as_deref(), Some("Receive"));
        for w in ["the", "were", "its", "ill", "a", "o", "USB"] {
            assert_eq!(en(w), None, "{w}");
        }
        assert!(suggest(Language::English, "becau", 3).contains(&"because".to_string()));
        assert!(suggest(Language::English, "don", 5).contains(&"don't".to_string()));
    }

    #[test]
    fn fixes_extra_missing_and_swapped_letters() {
        assert_eq!(correction(Language::Spanish, "desyayuno", &exact("desyayuno")).as_deref(), Some("desayuno"));
        assert_eq!(correction(Language::Spanish, "tecaldo", &exact("tecaldo")).as_deref(), Some("teclado"));
    }

    #[test]
    fn capitalizes_proper_nouns() {
        assert_eq!(correction(Language::Spanish, "madrid", &exact("madrid")).as_deref(), Some("Madrid"));
    }

    #[test]
    fn leaves_unrelated_unknown_words_alone() {
        for w in ["xkcd", "tactus", "jsjsjs"] {
            assert_eq!(correction(Language::Spanish, w, &exact(w)), None, "{w}");
        }
    }

    #[test]
    fn keeps_all_caps() {
        assert_eq!(correction(Language::Spanish, "TAMBIEN", &exact("TAMBIEN")).as_deref(), Some("TAMBIÉN"));
    }

    #[test]
    fn adds_accents_a_known_word_almost_always_has() {
        assert_eq!(correction(Language::Spanish, "tenia", &exact("tenia")).as_deref(), Some("tenía"));
        assert_eq!(correction(Language::Spanish, "Numero", &exact("Numero")).as_deref(), Some("Número"));
        // Both forms are common, or the final accent changes the tense.
        for w in ["esta", "como", "si", "practica", "realizo", "instalo"] {
            assert_eq!(correction(Language::Spanish, w, &exact(w)), None, "{w}");
        }
    }

    #[test]
    fn leaves_acronyms_and_short_words_alone() {
        for w in ["VS", "USB", "S", "a", "Alt"] {
            assert_eq!(correction(Language::Spanish, w, &exact(w)), None, "{w}");
        }
    }
}
