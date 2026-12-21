//! OpenAI's `o200k_base`: split the text with its pattern, then byte-pair encode each piece.

use std::cmp::Reverse;
use std::collections::BinaryHeap;

use regex::Regex;

use crate::{Tokenizer, Vocabulary};

/// The published pattern, without its `\s+(?!\S)` branch: this regex engine has no
/// lookahead, and [`O200k::count`] does what that branch did.
const PATTERN: &str = concat!(
    r"[^\r\n\p{L}\p{N}]?[\p{Lu}\p{Lt}\p{Lm}\p{Lo}\p{M}]*[\p{Ll}\p{Lm}\p{Lo}\p{M}]+(?i:'s|'t|'re|'ve|'m|'ll|'d)?|",
    r"[^\r\n\p{L}\p{N}]?[\p{Lu}\p{Lt}\p{Lm}\p{Lo}\p{M}]+[\p{Ll}\p{Lm}\p{Lo}\p{M}]*(?i:'s|'t|'re|'ve|'m|'ll|'d)?|",
    r"\p{N}{1,3}|",
    r" ?[^\s\p{L}\p{N}]+[\r\n/]*|",
    r"\s*[\r\n]+|",
    r"\s+",
);

/// Above this many bytes, a piece is merged with a queue instead of rescanning it.
const SCAN_LIMIT: usize = 128;

pub struct O200k<D> {
    vocabulary: Vocabulary<D>,
    pattern: Regex,
}

impl<D: AsRef<[u8]>> O200k<D> {
    /// `None` if `data` is not a packed vocabulary.
    pub fn new(data: D) -> Option<Self> {
        Some(Self {
            vocabulary: Vocabulary::new(data)?,
            pattern: Regex::new(PATTERN).expect("a constant pattern"),
        })
    }

    fn piece(&self, piece: &[u8]) -> usize {
        if self.vocabulary.rank(piece).is_some() {
            1
        } else if piece.len() <= SCAN_LIMIT {
            self.merge_by_scanning(piece)
        } else {
            self.merge_with_queue(piece)
        }
    }

    /// Byte-pair encoding: keep joining the adjacent pair with the lowest rank.
    fn merge_by_scanning(&self, piece: &[u8]) -> usize {
        let rank = |from: usize, to: usize| self.vocabulary.rank(&piece[from..to]).unwrap_or(u32::MAX);
        let mut starts: Vec<usize> = (0..=piece.len()).collect();
        let mut pairs: Vec<u32> = (0..piece.len().saturating_sub(1)).map(|i| rank(i, i + 2)).collect();
        // `min_by_key` keeps the first of equals: the leftmost pair, as the reference does.
        while let Some((i, _)) = pairs.iter().enumerate().filter(|(_, r)| **r != u32::MAX).min_by_key(|(_, r)| **r) {
            starts.remove(i + 1);
            pairs.remove(i);
            if i < pairs.len() {
                pairs[i] = rank(starts[i], starts[i + 2]);
            }
            if i > 0 {
                pairs[i - 1] = rank(starts[i - 1], starts[i + 1]);
            }
        }
        starts.len() - 1
    }

    /// The same merges in the same order, without the quadratic cost on very long pieces.
    fn merge_with_queue(&self, piece: &[u8]) -> usize {
        const END: usize = usize::MAX;
        let length = piece.len();
        // A part is known by the byte it starts at.
        let mut next: Vec<usize> = (1..=length).collect();
        let mut previous: Vec<usize> = (0..length).map(|i| i.wrapping_sub(1)).collect();
        // The rank of each part joined with the following one.
        let mut pair = vec![u32::MAX; length];
        let mut queue = BinaryHeap::new();
        let rank = |from: usize, to: usize| self.vocabulary.rank(&piece[from..to]).unwrap_or(u32::MAX);
        for i in 0..length - 1 {
            pair[i] = rank(i, i + 2);
            if pair[i] != u32::MAX {
                queue.push(Reverse((pair[i], i)));
            }
        }
        let mut parts = length;
        while let Some(Reverse((best, i))) = queue.pop() {
            // Entries left behind by an earlier merge no longer match.
            if pair[i] != best {
                continue;
            }
            let gone = next[i];
            next[i] = next[gone];
            pair[gone] = u32::MAX;
            if next[i] < length {
                previous[next[i]] = i;
            }
            parts -= 1;
            for start in [i, previous[i]] {
                if start == END {
                    continue;
                }
                let middle = next[start];
                pair[start] = if middle < length { rank(start, next[middle]) } else { u32::MAX };
                if pair[start] != u32::MAX {
                    queue.push(Reverse((pair[start], start)));
                }
            }
        }
        parts
    }
}

impl<D: AsRef<[u8]> + Send + Sync> Tokenizer for O200k<D> {
    fn count(&self, text: &str) -> usize {
        let mut total = 0;
        let mut at = 0;
        while let Some(found) = self.pattern.find_at(text, at) {
            let mut end = found.end();
            // A run of blanks followed by something leaves its last one to it: " word".
            let run = found.as_str();
            if end < text.len() && run.chars().all(char::is_whitespace) && !run.ends_with(['\r', '\n']) {
                let last = run.chars().next_back().map_or(0, char::len_utf8);
                if run.len() > last {
                    end -= last;
                }
            }
            total += self.piece(text[found.start()..end].as_bytes());
            at = end;
        }
        total
    }
}
