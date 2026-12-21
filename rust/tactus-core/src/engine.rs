use std::collections::BTreeSet;
use std::sync::{Arc, Mutex, MutexGuard};

use crate::dictionary::{self, Language, Tap};
use crate::touch::KeyAlternative;

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum Key {
    /// `value` in lowercase: the engine applies the capitals. `alternatives` are the keys
    /// the user may have meant (see `TouchModel::alternatives`); empty if unknown.
    Text { value: String, alternatives: Vec<KeyAlternative> },
    Shift,
    Backspace,
    Space,
    Enter,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, uniffi::Enum)]
pub enum ShiftState {
    #[default]
    Off,
    Once,
    Locked,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum EditAction {
    /// Replaces the composing (underlined) word. Empty deletes it.
    Compose { text: String },
    /// Also replaces the composing word, if there is one.
    Commit { text: String },
    DeleteBackward,
    /// Deletes `count` UTF-16 units before the cursor (what `deleteSurroundingText` counts).
    DeleteBefore { count: u32 },
    Enter,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Suggestions {
    pub words: Vec<String>,
    /// `words[0]` will replace the typed word on space or punctuation, and
    /// `words[1]` is what was typed as is, so it can be picked.
    pub autocorrect: bool,
}

/// The word autocorrection just replaced.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct AppliedCorrection {
    pub original: String,
    pub corrected: String,
}

/// The last thing the engine corrected, to undo it if Backspace comes right after.
#[derive(Debug, Clone)]
struct Correction {
    original: String,
    corrected: String,
    taps: Vec<Tap>,
    inserted: String,
}

#[derive(Debug)]
struct State {
    word: String,
    taps: Vec<Tap>,
    shift: ShiftState,
    language: Language,
    predictions: bool,
    /// User setting: without it there are suggestions, but what was typed is never replaced.
    autocorrect: bool,
    /// The current word came back from an undone correction: it is kept as is.
    keep_literal: bool,
    last_correction: Option<Correction>,
    /// Words the user has defended (undid their correction or picked what was typed), in
    /// lowercase: they are not corrected again.
    user_words: BTreeSet<String>,
}

impl Default for State {
    fn default() -> Self {
        Self {
            word: String::new(),
            taps: Vec::new(),
            shift: ShiftState::Off,
            language: Language::Spanish,
            predictions: true,
            autocorrect: true,
            keep_literal: false,
            last_correction: None,
            user_words: BTreeSet::new(),
        }
    }
}

impl State {
    fn press(&mut self, key: Key) -> Vec<EditAction> {
        let undo = self.last_correction.take();
        match key {
            Key::Text { value, alternatives } => {
                let text = self.apply_shift(value);
                if self.predictions && text.chars().all(char::is_alphabetic) {
                    for c in text.chars() {
                        self.taps.push(tap(c, &alternatives));
                    }
                    self.word.push_str(&text);
                    vec![EditAction::Compose { text: self.word.clone() }]
                } else {
                    // Punctuation, numbers or fields without prediction: everything is committed.
                    vec![EditAction::Commit { text: self.finish_word(&text) }]
                }
            }
            Key::Shift => {
                self.shift = match self.shift {
                    ShiftState::Off => ShiftState::Once,
                    ShiftState::Once => ShiftState::Locked,
                    ShiftState::Locked => ShiftState::Off,
                };
                vec![]
            }
            Key::Backspace => {
                if self.word.pop().is_some() {
                    self.taps.pop();
                    self.keep_literal = false;
                    vec![EditAction::Compose { text: self.word.clone() }]
                } else if let Some(undo) = undo {
                    // Undo the autocorrection: what was typed comes back, composing, and is not
                    // corrected again.
                    let count = undo.inserted.encode_utf16().count() as u32;
                    self.user_words.insert(undo.original.to_lowercase());
                    self.word = undo.original;
                    self.taps = undo.taps;
                    self.keep_literal = true;
                    vec![
                        EditAction::DeleteBefore { count },
                        EditAction::Compose { text: self.word.clone() },
                    ]
                } else {
                    vec![EditAction::DeleteBackward]
                }
            }
            Key::Space => vec![EditAction::Commit { text: self.finish_word(" ") }],
            Key::Enter => {
                // No correction: Enter usually sends, and a correction could not be undone.
                let mut actions = Vec::with_capacity(2);
                if !self.word.is_empty() {
                    actions.push(EditAction::Commit { text: self.take_word() });
                }
                actions.push(EditAction::Enter);
                actions
            }
        }
    }

    /// Commits the current word, corrected if needed, followed by `separator`.
    fn finish_word(&mut self, separator: &str) -> String {
        let correction = self.correction();
        let original = self.word.clone();
        let taps = std::mem::take(&mut self.taps);
        let word = self.take_word();
        match correction {
            Some(corrected) => {
                let inserted = corrected.clone() + separator;
                self.last_correction = Some(Correction { original, corrected, taps, inserted: inserted.clone() });
                inserted
            }
            None => word + separator,
        }
    }

    fn take_word(&mut self) -> String {
        self.taps.clear();
        self.keep_literal = false;
        std::mem::take(&mut self.word)
    }

    fn correction(&self) -> Option<String> {
        if !self.predictions || !self.autocorrect || self.keep_literal || self.word.is_empty() {
            return None;
        }
        if self.user_words.contains(&self.word.to_lowercase()) {
            return None;
        }
        dictionary::correction(self.language, &self.word, &self.taps).filter(|c| *c != self.word)
    }

    fn apply_shift(&mut self, value: String) -> String {
        match self.shift {
            ShiftState::Off => value,
            ShiftState::Locked => value.to_uppercase(),
            ShiftState::Once => {
                let upper = value.to_uppercase();
                // Shift is only consumed if the key had letters.
                if upper != value {
                    self.shift = ShiftState::Off;
                }
                upper
            }
        }
    }
}

fn tap(c: char, alternatives: &[KeyAlternative]) -> Tap {
    let mut tap = Tap::exact(c);
    tap.alternatives = alternatives
        .iter()
        .filter_map(|a| {
            let mut chars = a.text.chars();
            let letter = chars.next()?;
            chars.next().is_none().then(|| (dictionary::fold_char(letter), a.cost))
        })
        .collect();
    tap
}

#[derive(Debug, Default, uniffi::Object)]
pub struct KeyboardEngine {
    state: Mutex<State>,
}

#[uniffi::export]
impl KeyboardEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        dictionary::warm_up(Language::Spanish);
        Arc::new(Self::default())
    }

    pub fn press(&self, key: Key) -> Vec<EditAction> {
        self.state().press(key)
    }

    pub fn pick_suggestion(&self, word: String) -> Vec<EditAction> {
        let mut state = self.state();
        // Picking what was typed as is, when a correction was proposed, defends it.
        if word == state.word && state.correction().is_some() {
            state.user_words.insert(word.to_lowercase());
        }
        state.take_word();
        state.last_correction = None;
        vec![EditAction::Commit { text: word + " " }]
    }

    pub fn suggestions(&self, limit: u32) -> Suggestions {
        let state = self.state();
        let limit = limit as usize;
        if !state.predictions || state.word.is_empty() || limit == 0 {
            return Suggestions { words: vec![], autocorrect: false };
        }
        let mut words = Vec::with_capacity(limit);
        let correction = state.correction();
        if let Some(c) = &correction {
            words.push(c.clone());
            words.push(state.word.clone());
        }
        for w in dictionary::suggest(state.language, &state.word, limit + 2) {
            if words.len() >= limit {
                break;
            }
            if !words.contains(&w) {
                words.push(w);
            }
        }
        words.truncate(limit);
        Suggestions { words, autocorrect: correction.is_some() }
    }

    /// The correction the last key applied, if any.
    pub fn last_correction(&self) -> Option<AppliedCorrection> {
        self.state()
            .last_correction
            .as_ref()
            .map(|c| AppliedCorrection { original: c.original.clone(), corrected: c.corrected.clone() })
    }

    /// One word per line, to keep them between sessions.
    pub fn export_user_words(&self) -> String {
        self.state().user_words.iter().cloned().collect::<Vec<_>>().join("\n")
    }

    pub fn import_user_words(&self, data: String) {
        let mut state = self.state();
        state.user_words = data
            .lines()
            .map(str::trim)
            .filter(|w| !w.is_empty() && w.chars().all(char::is_alphabetic))
            .map(str::to_lowercase)
            .collect();
    }

    pub fn shift_state(&self) -> ShiftState {
        self.state().shift
    }

    pub fn set_shift(&self, shift: ShiftState) {
        self.state().shift = shift;
    }

    /// Off in passwords, emails and URLs; autocorrection goes with it.
    pub fn set_predictions_enabled(&self, enabled: bool) {
        let mut state = self.state();
        state.predictions = enabled;
        if !enabled {
            state.take_word();
        }
    }

    /// The dictionary to suggest and correct with. Loading one the first time takes a moment.
    pub fn set_language(&self, language: Language) {
        dictionary::warm_up(language);
        let mut state = self.state();
        if state.language != language {
            state.language = language;
            state.take_word();
            state.last_correction = None;
        }
    }

    pub fn set_autocorrect_enabled(&self, enabled: bool) {
        self.state().autocorrect = enabled;
    }

    /// Call it when the field changes or the cursor leaves the word.
    pub fn reset(&self) {
        let mut state = self.state();
        state.take_word();
        state.last_correction = None;
    }
}

impl KeyboardEngine {
    fn state(&self) -> MutexGuard<'_, State> {
        // A panic with the lock held must not leave the keyboard unusable.
        self.state.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text(s: &str) -> Key {
        Key::Text { value: s.into(), alternatives: vec![] }
    }
    fn type_word(e: &KeyboardEngine, word: &str) {
        for c in word.chars() {
            e.press(text(&c.to_string()));
        }
    }
    fn compose(s: &str) -> Vec<EditAction> {
        vec![EditAction::Compose { text: s.into() }]
    }
    fn commit(s: &str) -> Vec<EditAction> {
        vec![EditAction::Commit { text: s.into() }]
    }

    #[test]
    fn letters_compose_and_space_commits() {
        let e = KeyboardEngine::new();
        assert_eq!(e.press(text("n")), compose("n"));
        assert_eq!(e.press(text("o")), compose("no"));
        assert_eq!(e.press(Key::Space), commit("no "));
        assert_eq!(e.press(Key::Space), commit(" "));
    }

    #[test]
    fn backspace_edits_word_then_deletes() {
        let e = KeyboardEngine::new();
        e.press(text("a"));
        assert_eq!(e.press(Key::Backspace), compose(""));
        assert_eq!(e.press(Key::Backspace), vec![EditAction::DeleteBackward]);
    }

    #[test]
    fn shift_once_then_locked() {
        let e = KeyboardEngine::new();
        e.press(Key::Shift);
        assert_eq!(e.press(text("ñ")), compose("Ñ"));
        assert_eq!(e.press(text("u")), compose("Ñu"));
        assert_eq!(e.shift_state(), ShiftState::Off);

        e.press(Key::Shift);
        e.press(Key::Shift);
        assert_eq!(e.shift_state(), ShiftState::Locked);
        e.press(text("a"));
        assert_eq!(e.shift_state(), ShiftState::Locked);
    }

    #[test]
    fn shift_once_survives_symbols() {
        let e = KeyboardEngine::new();
        e.press(Key::Shift);
        e.press(text("1"));
        assert_eq!(e.shift_state(), ShiftState::Once);
    }

    #[test]
    fn punctuation_commits_word() {
        let e = KeyboardEngine::new();
        type_word(&e, "sí");
        assert_eq!(e.press(text(",")), commit("sí,"));
    }

    #[test]
    fn enter_commits_word_without_correcting() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        assert_eq!(
            e.press(Key::Enter),
            vec![EditAction::Commit { text: "tambien".into() }, EditAction::Enter]
        );
        assert_eq!(e.press(Key::Enter), vec![EditAction::Enter]);
    }

    #[test]
    fn without_predictions_everything_commits() {
        let e = KeyboardEngine::new();
        e.set_predictions_enabled(false);
        assert_eq!(e.press(text("x")), commit("x"));
        assert_eq!(e.press(Key::Backspace), vec![EditAction::DeleteBackward]);
        assert!(e.suggestions(3).words.is_empty());
    }

    #[test]
    fn suggestions_follow_current_word() {
        let e = KeyboardEngine::new();
        assert!(e.suggestions(3).words.is_empty());
        type_word(&e, "graci");
        let s = e.suggestions(3);
        assert!(!s.autocorrect);
        assert_eq!(s.words[0], "gracias");
        assert_eq!(e.pick_suggestion("gracias".into()), commit("gracias "));
        assert!(e.suggestions(3).words.is_empty());
    }

    #[test]
    fn space_applies_the_correction_shown() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        let s = e.suggestions(3);
        assert!(s.autocorrect);
        assert_eq!(s.words[..2], ["también".to_string(), "tambien".to_string()]);
        assert_eq!(e.press(Key::Space), commit("también "));
    }

    #[test]
    fn without_autocorrect_suggests_but_keeps_what_was_typed() {
        let e = KeyboardEngine::new();
        e.set_autocorrect_enabled(false);
        type_word(&e, "tambien");
        let s = e.suggestions(3);
        assert!(!s.autocorrect);
        assert!(s.words.contains(&"también".to_string()));
        assert_eq!(e.press(Key::Space), commit("tambien "));
    }

    #[test]
    fn neighbouring_key_is_corrected_with_touch_data() {
        let e = KeyboardEngine::new();
        type_word(&e, "graci");
        e.press(text("a"));
        // The tap landed on the d, near the s.
        let near_s = vec![
            KeyAlternative { text: "d".into(), cost: 0.0 },
            KeyAlternative { text: "s".into(), cost: 1.5 },
        ];
        e.press(Key::Text { value: "d".into(), alternatives: near_s });
        assert_eq!(e.press(Key::Space), commit("gracias "));
    }

    #[test]
    fn the_n_also_types_the_ñ() {
        let e = KeyboardEngine::new();
        type_word(&e, "manana");
        assert_eq!(e.suggestions(3).words[0], "mañana");
        assert_eq!(e.press(Key::Space), commit("mañana "));
    }

    #[test]
    fn english_dictionary() {
        let e = KeyboardEngine::new();
        e.set_language(Language::English);
        type_word(&e, "dont");
        assert_eq!(e.press(Key::Space), commit("don't "));
        type_word(&e, "i");
        assert_eq!(e.press(Key::Space), commit("I "));
        type_word(&e, "tambien");
        assert_eq!(e.press(Key::Space), commit("tambien "));
        type_word(&e, "beacuse");
        assert_eq!(e.press(Key::Space), commit("because "));

        e.set_language(Language::Spanish);
        type_word(&e, "tambien");
        assert_eq!(e.press(Key::Space), commit("también "));
    }

    #[test]
    fn backspace_right_after_undoes_the_correction() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        assert_eq!(e.press(text(".")), commit("también."));
        assert_eq!(
            e.press(Key::Backspace),
            vec![EditAction::DeleteBefore { count: 8 }, EditAction::Compose { text: "tambien".into() }]
        );
        // What was restored is respected: it is not corrected again.
        assert!(!e.suggestions(3).autocorrect);
        assert_eq!(e.press(Key::Space), commit("tambien "));
    }

    #[test]
    fn defended_words_are_learned() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        e.press(Key::Space);
        assert_eq!(
            e.last_correction(),
            Some(AppliedCorrection { original: "tambien".into(), corrected: "también".into() })
        );
        e.press(Key::Backspace);
        e.press(Key::Space);
        type_word(&e, "Tambien");
        assert!(!e.suggestions(3).autocorrect);

        let other = KeyboardEngine::new();
        other.import_user_words(e.export_user_words());
        type_word(&other, "tambien");
        assert_eq!(other.press(Key::Space), commit("tambien "));
    }

    #[test]
    fn picking_the_literal_word_learns_it() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        e.pick_suggestion("tambien".into());
        type_word(&e, "tambien");
        assert_eq!(e.press(Key::Space), commit("tambien "));
    }

    #[test]
    fn undo_is_only_available_immediately() {
        let e = KeyboardEngine::new();
        type_word(&e, "tambien");
        e.press(Key::Space);
        e.press(Key::Space);
        assert_eq!(e.press(Key::Backspace), vec![EditAction::DeleteBackward]);
    }
}
