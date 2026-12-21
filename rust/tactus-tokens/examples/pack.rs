//! Writes the vocabulary the app ships, from OpenAI's `o200k_base.tiktoken`:
//!
//! ```sh
//! cargo run -p tactus-tokens --example pack -- o200k_base.tiktoken ../app/src/main/assets/o200k_base.bin
//! ```

use base64::Engine;
use base64::engine::general_purpose::STANDARD;
use sha2::{Digest, Sha256};

/// The sum OpenAI's tiktoken publishes for this file.
const SOURCE_SHA256: &str = "446a9538cb6c348e3516120d7c08b09f57c36495e2acfffe59a5bf8b0cfb1a2d";

fn main() {
    let mut arguments = std::env::args().skip(1);
    let (Some(source), Some(target)) = (arguments.next(), arguments.next()) else {
        panic!("usage: pack <o200k_base.tiktoken> <output.bin>");
    };
    let text = std::fs::read_to_string(&source).expect("readable source");
    let sum: String = Sha256::digest(text.as_bytes()).iter().map(|b| format!("{b:02x}")).collect();
    assert_eq!(sum, SOURCE_SHA256, "not the published o200k_base.tiktoken");

    let tokens: Vec<Vec<u8>> = text
        .lines()
        .enumerate()
        .map(|(line, entry)| {
            let (bytes, rank) = entry.split_once(' ').expect("token and rank");
            assert_eq!(rank.parse(), Ok(line), "ranks must be consecutive");
            STANDARD.decode(bytes).expect("base64")
        })
        .collect();
    std::fs::write(&target, tactus_tokens::pack(&tokens)).expect("writable target");
    println!("{} tokens written to {target}", tokens.len());
}
