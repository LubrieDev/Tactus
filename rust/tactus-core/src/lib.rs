mod dictionary;
mod engine;
mod stats;
mod touch;

pub use dictionary::Language;
pub use engine::{AppliedCorrection, EditAction, Key, KeyboardEngine, ShiftState, Suggestions};
pub use stats::{TextCounts, TextStats};
pub use touch::{KeyAlternative, KeyRect, TouchModel};

uniffi::setup_scaffolding!();

#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}
