//! The packed vocabulary the app ships must count exactly like `tiktoken-rs`.

use tactus_tokens::{O200k, Tokenizer};

const VOCABULARY: &[u8] = include_bytes!("../../../app/src/main/assets/o200k_base.bin");

fn compare(texts: impl IntoIterator<Item = String>) {
    let ours = O200k::new(VOCABULARY).expect("a packed vocabulary");
    let reference = tiktoken_rs::o200k_base().unwrap();
    for text in texts {
        assert_eq!(ours.count(&text), reference.encode_ordinary(&text).len(), "for {text:?}");
    }
}

#[test]
fn everyday_text() {
    compare(
        [
            "",
            "a",
            "Hola, ¿qué tal? El niño cantó una canción en el jardín.",
            "I don't think they'll've seen DON'T or I'M written like that.",
            "1234567890 3.14 1.000.000 €25 100% 2026-12-20",
            "fn main() {\n    println!(\"{}\", 1 + 1);\n}\n",
            "https://example.com/a/b?c=d#e user@example.com",
            "  leading and trailing   ",
            "a  b\t\tc \n\n\n d \r\n e\n   ",
            "你好，世界。こんにちは 안녕하세요 Привет مرحبا नमस्ते",
            "😀 👨‍👩‍👧‍👦 🇪🇸 e\u{301} \u{a0}\u{3000}x",
            "<|endoftext|> <|im_start|>",
        ]
        .map(String::from),
    );
}

#[test]
fn long_pieces_use_the_queue() {
    compare([
        "a".repeat(5_000),
        "ab".repeat(700),
        "=".repeat(900),
        "ñandúpingüino".repeat(60),
        " ".repeat(2_000),
        "\n".repeat(400),
    ]);
}

#[test]
fn random_mixtures() {
    const PARTS: &[&str] = &[
        "a", "e", "s", "t", "A", "Z", "ñ", "é", "ß", "ǅ", "ʰ", "中", "の", "한", "1", "9", "½", " ", " ", " ",
        "  ", "\n", "\r", "\t", "\u{a0}", "\u{85}", "\u{2028}", "'", "'s", "'LL", "ſ", ".", ",", "/", "-", "_",
        "\u{301}", "\u{200d}", "😀", "the", "ing", "que", "ción",
    ];
    // A fixed seed: a failure can be repeated.
    let mut state = 0x2545_f491_4f6c_dd1d_u64;
    let mut random = move |below: usize| {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        (state % below as u64) as usize
    };
    compare((0..20_000).map(|_| (0..random(60)).map(|_| PARTS[random(PARTS.len())]).collect()));
}
