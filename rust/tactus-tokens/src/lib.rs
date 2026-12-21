//! Token counting over a packed vocabulary.
//!
//! The whole vocabulary stays in the bytes handed to [`O200k::new`] (normally a mapped
//! file); what is allocated is only the splitting regex and, while counting, the piece
//! being merged. Special tokens such as `<|endoftext|>` are counted as plain text.

mod o200k;
mod vocabulary;

pub use o200k::O200k;
pub use vocabulary::{Vocabulary, pack};

/// A tokenizer that can say how many tokens a text is. Another encoding is another
/// implementation with its own data file.
pub trait Tokenizer: Send + Sync {
    fn count(&self, text: &str) -> usize;
}
