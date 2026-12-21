//! The packed vocabulary. All numbers are little-endian u32:
//!
//! ```text
//! "TTK1" | tokens n | slots s (a power of two) | blob length
//! offsets [n + 1]   where the bytes of the token of each rank start in the blob
//! table   [s]       open addressing by the hash of the bytes: a rank, or EMPTY
//! blob              the bytes of every token, one after another
//! ```

const MAGIC: &[u8; 4] = b"TTK1";
const HEADER: usize = 16;
const EMPTY: u32 = u32::MAX;

pub struct Vocabulary<D> {
    data: D,
    tokens: usize,
    mask: usize,
    table: usize,
    blob: usize,
}

impl<D: AsRef<[u8]>> Vocabulary<D> {
    /// `None` if the bytes are not a whole packed vocabulary.
    pub fn new(data: D) -> Option<Self> {
        let bytes = data.as_ref();
        if bytes.len() < HEADER || &bytes[..4] != MAGIC {
            return None;
        }
        let tokens = read(bytes, 4) as usize;
        let slots = read(bytes, 8) as usize;
        let blob_length = read(bytes, 12) as usize;
        if !slots.is_power_of_two() || slots <= tokens {
            return None;
        }
        let table = HEADER.checked_add(tokens.checked_add(1)?.checked_mul(4)?)?;
        let blob = table.checked_add(slots.checked_mul(4)?)?;
        if blob.checked_add(blob_length)? != bytes.len() {
            return None;
        }
        Some(Self { data, tokens, mask: slots - 1, table, blob })
    }

    /// The rank of the token made of exactly these bytes.
    pub fn rank(&self, token: &[u8]) -> Option<u32> {
        let bytes = self.data.as_ref();
        let mut slot = hash(token) as usize & self.mask;
        // The bound only matters for a damaged file with no empty slot.
        for _ in 0..=self.mask {
            let rank = read(bytes, self.table + slot * 4);
            if rank == EMPTY {
                return None;
            }
            if self.token(rank as usize) == Some(token) {
                return Some(rank);
            }
            slot = (slot + 1) & self.mask;
        }
        None
    }

    fn token(&self, rank: usize) -> Option<&[u8]> {
        if rank >= self.tokens {
            return None;
        }
        let bytes = self.data.as_ref();
        let start = read(bytes, HEADER + rank * 4) as usize;
        let end = read(bytes, HEADER + rank * 4 + 4) as usize;
        bytes.get(self.blob + start..self.blob + end)
    }
}

/// Packs the tokens, given in rank order (rank 0 first).
pub fn pack(tokens: &[Vec<u8>]) -> Vec<u8> {
    // At most half full, so that looking up what is not there stays short.
    let slots = (tokens.len() * 2).next_power_of_two();
    let mut table = vec![EMPTY; slots];
    for (rank, token) in tokens.iter().enumerate() {
        let mut slot = hash(token) as usize & (slots - 1);
        while table[slot] != EMPTY {
            slot = (slot + 1) & (slots - 1);
        }
        table[slot] = rank as u32;
    }
    let blob_length: usize = tokens.iter().map(Vec::len).sum();

    let mut out = Vec::new();
    out.extend_from_slice(MAGIC);
    for number in [tokens.len(), slots, blob_length] {
        out.extend_from_slice(&(number as u32).to_le_bytes());
    }
    let mut offset = 0u32;
    out.extend_from_slice(&offset.to_le_bytes());
    for token in tokens {
        offset += token.len() as u32;
        out.extend_from_slice(&offset.to_le_bytes());
    }
    for rank in table {
        out.extend_from_slice(&rank.to_le_bytes());
    }
    tokens.iter().for_each(|token| out.extend_from_slice(token));
    out
}

fn read(bytes: &[u8], at: usize) -> u32 {
    u32::from_le_bytes(bytes[at..at + 4].try_into().expect("four bytes"))
}

/// FNV-1a: tiny and good enough for short keys.
fn hash(bytes: &[u8]) -> u32 {
    bytes.iter().fold(0x811c_9dc5, |h, &b| (h ^ u32::from(b)).wrapping_mul(0x0100_0193))
}
