//! The text counter: tokens, words and characters. It shares nothing with the keyboard
//! engine, so counting a long text never makes a key wait.

use std::sync::{Arc, Mutex};

use memmap2::{Mmap, MmapOptions};
use tactus_tokens::{O200k, Tokenizer};
use unicode_segmentation::UnicodeSegmentation;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct TextCounts {
    /// `None` while no tokenizer is loaded.
    pub tokens: Option<u32>,
    /// Words as Unicode splits them (UAX #29): "don't" is one, "e-mail" two.
    pub words: u32,
    /// What the reader sees as one character: an emoji with its modifiers is one.
    pub characters: u32,
}

#[derive(Default, uniffi::Object)]
pub struct TextStats {
    tokenizer: Mutex<Option<Box<dyn Tokenizer>>>,
}

#[uniffi::export]
impl TextStats {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::default()
    }

    /// Maps the packed `o200k_base` vocabulary that is at `offset` of the open file `fd`
    /// (inside the APK). The descriptor can be closed afterwards.
    pub fn load_tokenizer(&self, fd: i32, offset: u64, length: u64) -> bool {
        let Ok(length) = usize::try_from(length) else { return false };
        // SAFETY: the APK is not rewritten while the app runs; an update installs
        // another file and restarts the process.
        let map: Result<Mmap, _> = unsafe { MmapOptions::new().offset(offset).len(length).map(fd) };
        let Some(tokenizer) = map.ok().and_then(O200k::new) else { return false };
        *self.tokenizer.lock().unwrap() = Some(Box::new(tokenizer));
        true
    }

    pub fn unload_tokenizer(&self) {
        *self.tokenizer.lock().unwrap() = None;
    }

    pub fn count(&self, text: String) -> TextCounts {
        let number = |n: usize| u32::try_from(n).unwrap_or(u32::MAX);
        TextCounts {
            tokens: self.tokenizer.lock().unwrap().as_ref().map(|t| number(t.count(&text))),
            words: number(text.unicode_words().count()),
            characters: number(text.graphemes(true).count()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::fd::AsRawFd;

    #[test]
    fn words_and_characters() {
        let counts = TextStats::new().count("¿Qué tal? I don't know 👨‍👩‍👧.".to_string());
        assert_eq!((counts.tokens, counts.words, counts.characters), (None, 5, 25));
    }

    #[test]
    fn tokenizer_mapped_at_an_offset() {
        // As in the APK: the vocabulary starts in the middle of a bigger file.
        let vocabulary = include_bytes!("../../../app/src/main/assets/o200k_base.bin");
        let path = std::env::temp_dir().join(format!("tactus-stats-{}", std::process::id()));
        std::fs::write(&path, [&[7u8; 1001][..], vocabulary, &[7u8; 13]].concat()).unwrap();
        let file = std::fs::File::open(&path).unwrap();

        let stats = TextStats::new();
        assert!(!stats.load_tokenizer(file.as_raw_fd(), 0, 100));
        assert!(stats.load_tokenizer(file.as_raw_fd(), 1001, vocabulary.len() as u64));
        drop(file);
        std::fs::remove_file(path).unwrap();
        assert_eq!(stats.count("hello world".to_string()).tokens, Some(2));
        stats.unload_tokenizer();
        assert_eq!(stats.count("hello world".to_string()).tokens, None);
    }
}
