use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex, MutexGuard};

/// A key that may have been meant and how unlikely it is (0 = the most likely).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KeyAlternative {
    pub text: String,
    pub cost: f32,
}

/// A key's touch area, in view pixels. `id` identifies it within its layer
/// and is what is saved on export, so it must be stable across versions.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KeyRect {
    pub id: String,
    pub left: f32,
    pub top: f32,
    pub right: f32,
    pub bottom: f32,
}

// Offsets are stored in key units (width of the narrowest key and row
// height) so they still hold if the keyboard size changes.

/// Row samples the initial zero offset weighs, and key samples their row's offset
/// weighs. Tuned with real taps: with fewer, the first presses already move keys
/// and miss; with more, the ñ takes too long to be corrected.
const ROW_PRIOR: f32 = 10.0;
const KEY_PRIOR: f32 = 2.0;
/// Edge keys are pressed inwards: the thumb barely reaches (the ñ was pressed half a
/// key to the left). They all share what they learn, mirrored, and without data start
/// from this offset towards the centre, which weighs as much as `EDGE_PRIOR` samples.
const EDGE_INWARD: f32 = 0.15;
const EDGE_PRIOR: f32 = 10.0;
/// Past this number of samples the old ones lose weight, to adapt if the way the
/// phone is held changes.
const MAX_SAMPLES: f32 = 60.0;
const MAX_OFFSET: f32 = 0.5;
/// Central fraction of each key (in width and height) that is always its own, whatever is
/// learned: without it, an overly aggressive model could make a key impossible to press
/// even when touched in its centre. Gunawardana et al. (IUI 2010) got the best result with
/// an anchor of ~8 % of the area; 0.3 × 0.3 = 9 %.
const ANCHOR: f32 = 0.3;
/// A tap further than this from its key's centre is not taken as an attempt to press it.
const MAX_SAMPLE_DISTANCE: f32 = 1.0;
/// Wide keys (space, Shift…) are pressed anywhere: they only learn vertically.
const WIDE_KEY: f32 = 1.25;
/// Taps to wait for before accepting a key as correct: if it is deleted before, the key
/// that replaces it tells which one was meant.
const PENDING_TAPS: usize = 8;
const MAX_ERASED: usize = 16;
const EXPORT_HEADER: &str = "tactus-touch-v1";
/// Spread of taps around the learned centre, in key units. Wider than the measured
/// one (~0.2) because what matters are the taps that miss.
const TOUCH_SIGMA: f32 = 0.3;
/// Keys less likely than this are not offered as alternatives.
const MAX_ALTERNATIVE_COST: f32 = 9.0;

#[derive(Debug, Default, Clone, Copy, PartialEq)]
struct Stat {
    n: f32,
    sum_dx: f32,
    sum_dy: f32,
}

#[derive(Debug)]
struct Layout {
    keys: Vec<KeyRect>,
    row: Vec<usize>,
    unit: f32,
    min_left: f32,
    max_right: f32,
}

impl Layout {
    fn new(keys: Vec<KeyRect>) -> Self {
        let unit = keys.iter().map(|k| k.right - k.left).fold(f32::INFINITY, f32::min).max(1.0);
        let mut tops: Vec<f32> = Vec::new();
        let row = keys
            .iter()
            .map(|k| match tops.iter().position(|t| (t - k.top).abs() < 1.0) {
                Some(i) => i,
                None => {
                    tops.push(k.top);
                    tops.len() - 1
                }
            })
            .collect();
        let min_left = keys.iter().map(|k| k.left).fold(f32::INFINITY, f32::min);
        let max_right = keys.iter().map(|k| k.right).fold(f32::NEG_INFINITY, f32::max);
        Self { keys, row, unit, min_left, max_right }
    }

    /// For a normal key touching the screen edge, the sign of "inwards" in x.
    fn inward(&self, i: usize) -> Option<f32> {
        if self.is_wide(i) {
            return None;
        }
        let k = &self.keys[i];
        if k.left <= self.min_left + 1.0 {
            Some(1.0)
        } else if k.right >= self.max_right - 1.0 {
            Some(-1.0)
        } else {
            None
        }
    }

    fn is_wide(&self, i: usize) -> bool {
        let k = &self.keys[i];
        k.right - k.left > self.unit * WIDE_KEY
    }

    fn centre(&self, i: usize) -> (f32, f32) {
        let k = &self.keys[i];
        ((k.left + k.right) / 2.0, (k.top + k.bottom) / 2.0)
    }

    fn height(&self, i: usize) -> f32 {
        let k = &self.keys[i];
        (k.bottom - k.top).max(1.0)
    }

    /// Normalised distance to the centre; for wide keys the part beyond a normal key does
    /// not count, so the space bar does not lose to its neighbours for being long.
    fn centre_distance(&self, i: usize, x: f32, y: f32, (ox, oy): (f32, f32)) -> f32 {
        let k = &self.keys[i];
        let (cx, cy) = self.centre(i);
        let slack = ((k.right - k.left) - self.unit).max(0.0) / 2.0;
        let ex = ((x - cx - ox).abs() - slack).max(0.0) / self.unit;
        let ey = (y - cy - oy) / self.height(i);
        ex * ex + ey * ey
    }

    fn adjacent(&self, a: usize, b: usize) -> bool {
        let (ax, ay) = self.centre(a);
        let (bx, by) = self.centre(b);
        let slack = ((self.keys[a].right - self.keys[a].left)
            + (self.keys[b].right - self.keys[b].left)
            - 2.0 * self.unit)
            .max(0.0)
            / 2.0;
        let dx = ((ax - bx).abs() - slack).max(0.0) / self.unit;
        let dy = (ay - by).abs() / self.height(a);
        dx <= 1.6 && dy <= 1.1
    }
}

#[derive(Debug, Clone)]
struct Tap {
    layer: String,
    index: usize,
    x: f32,
    y: f32,
}

#[derive(Debug, Default)]
struct State {
    layouts: HashMap<String, Layout>,
    current: Option<String>,
    stats: HashMap<String, HashMap<String, Stat>>,
    pending: VecDeque<Tap>,
    erased: Vec<Tap>,
}

impl State {
    fn stat(&self, layer: &str, id: &str) -> Stat {
        self.stats.get(layer).and_then(|s| s.get(id)).copied().unwrap_or_default()
    }

    /// Learned offset in pixels: the key pulls towards its mean, the row towards its
    /// own and, without data, both towards zero.
    fn offsets(&self, layer: &str) -> Vec<(f32, f32)> {
        let Some(layout) = self.layouts.get(layer) else { return vec![] };
        let rows = layout.row.iter().max().map_or(0, |r| r + 1);
        let mut row_x = vec![(0.0f32, 0.0f32); rows];
        let mut row_y = vec![(0.0f32, 0.0f32); rows];
        let mut edge = (EDGE_PRIOR, EDGE_PRIOR * EDGE_INWARD);
        let stats: Vec<Stat> = layout.keys.iter().map(|k| self.stat(layer, &k.id)).collect();
        for (i, s) in stats.iter().enumerate() {
            let r = layout.row[i];
            match layout.inward(i) {
                Some(dir) => {
                    edge.0 += s.n;
                    edge.1 += dir * s.sum_dx;
                }
                None if !layout.is_wide(i) => {
                    row_x[r].0 += s.n;
                    row_x[r].1 += s.sum_dx;
                }
                None => {}
            }
            row_y[r].0 += s.n;
            row_y[r].1 += s.sum_dy;
        }
        let edge_inward = edge.1 / edge.0;
        stats
            .iter()
            .enumerate()
            .map(|(i, s)| {
                let r = layout.row[i];
                let prior_x = match layout.inward(i) {
                    Some(dir) => dir * edge_inward,
                    None => row_x[r].1 / (row_x[r].0 + ROW_PRIOR),
                };
                let prior_y = row_y[r].1 / (row_y[r].0 + ROW_PRIOR);
                let ox = if layout.is_wide(i) {
                    0.0
                } else {
                    (s.sum_dx + KEY_PRIOR * prior_x) / (s.n + KEY_PRIOR)
                };
                let oy = (s.sum_dy + KEY_PRIOR * prior_y) / (s.n + KEY_PRIOR);
                (
                    ox.clamp(-MAX_OFFSET, MAX_OFFSET) * layout.unit,
                    oy.clamp(-MAX_OFFSET, MAX_OFFSET) * layout.height(i),
                )
            })
            .collect()
    }

    /// The centre of each key is always its own. Outside it, the touch areas shift with
    /// what was learned: the one containing the tap wins; if several do, the one whose centre
    /// is closest; if none, the nearest. Without data it equals the original areas.
    fn resolve(&self, x: f32, y: f32) -> Option<usize> {
        let layer = self.current.as_deref()?;
        let layout = self.layouts.get(layer)?;
        let anchored = layout.keys.iter().position(|k| {
            let (cx, cy) = ((k.left + k.right) / 2.0, (k.top + k.bottom) / 2.0);
            (x - cx).abs() <= (k.right - k.left) * ANCHOR / 2.0
                && (y - cy).abs() <= (k.bottom - k.top) * ANCHOR / 2.0
        });
        if anchored.is_some() {
            return anchored;
        }
        let offsets = self.offsets(layer);
        let mut best: Option<(f32, f32, usize)> = None;
        for (i, k) in layout.keys.iter().enumerate() {
            let (ox, oy) = offsets[i];
            let gap_x = (k.left + ox - x).max(x - k.right - ox).max(0.0) / layout.unit;
            let gap_y = (k.top + oy - y).max(y - k.bottom - oy).max(0.0) / layout.height(i);
            let outside = gap_x * gap_x + gap_y * gap_y;
            let centre = layout.centre_distance(i, x, y, (ox, oy));
            if best.is_none_or(|(bo, bc, _)| (outside, centre) < (bo, bc)) {
                best = Some((outside, centre, i));
            }
        }
        best.map(|(_, _, i)| i)
    }

    /// Letters near the tap with their Gaussian cost relative to the nearest one.
    fn alternatives(&self, x: f32, y: f32) -> Vec<KeyAlternative> {
        let Some(layer) = self.current.as_deref() else { return vec![] };
        let Some(layout) = self.layouts.get(layer) else { return vec![] };
        let offsets = self.offsets(layer);
        let mut found: Vec<KeyAlternative> = layout
            .keys
            .iter()
            .enumerate()
            .filter(|(_, k)| {
                let mut chars = k.id.chars();
                chars.next().is_some_and(char::is_alphabetic) && chars.next().is_none()
            })
            .map(|(i, k)| {
                let (cx, cy) = layout.centre(i);
                let dx = (x - cx - offsets[i].0) / (layout.unit * TOUCH_SIGMA);
                let dy = (y - cy - offsets[i].1) / (layout.height(i) * TOUCH_SIGMA);
                KeyAlternative { text: k.id.clone(), cost: (dx * dx + dy * dy) / 2.0 }
            })
            .collect();
        let min = found.iter().map(|a| a.cost).fold(f32::INFINITY, f32::min);
        found.iter_mut().for_each(|a| a.cost -= min);
        found.retain(|a| a.cost <= MAX_ALTERNATIVE_COST);
        found.sort_by(|a, b| a.cost.total_cmp(&b.cost));
        found
    }

    fn learn(&mut self, tap: &Tap, index: usize) {
        let Some(layout) = self.layouts.get(&tap.layer) else { return };
        let Some(key) = layout.keys.get(index) else { return };
        let (cx, cy) = layout.centre(index);
        let dx = if layout.is_wide(index) { 0.0 } else { (tap.x - cx) / layout.unit };
        let dy = (tap.y - cy) / layout.height(index);
        if dx.abs() > MAX_SAMPLE_DISTANCE || dy.abs() > MAX_SAMPLE_DISTANCE {
            return;
        }
        let stat = self.stats.entry(tap.layer.clone()).or_default().entry(key.id.clone()).or_default();
        stat.n += 1.0;
        stat.sum_dx += dx;
        stat.sum_dy += dy;
        if stat.n > MAX_SAMPLES {
            let scale = MAX_SAMPLES / stat.n;
            stat.n *= scale;
            stat.sum_dx *= scale;
            stat.sum_dy *= scale;
        }
    }

    fn confirm_pending(&mut self) {
        while let Some(tap) = self.pending.pop_front() {
            self.learn(&tap, tap.index);
        }
    }
}

/// Learns where the user really presses each key and shifts the touch areas
/// accordingly. The drawing of the keyboard does not change.
#[derive(Debug, Default, uniffi::Object)]
pub struct TouchModel {
    state: Mutex<State>,
}

#[uniffi::export]
impl TouchModel {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    /// Call it whenever the layer or the geometry changes. The indices of `resolve` and
    /// `record_tap` refer to this list.
    pub fn set_layout(&self, layer: String, keys: Vec<KeyRect>) {
        let mut state = self.state();
        if state.current.as_deref() != Some(layer.as_str()) {
            state.erased.clear();
        }
        state.layouts.insert(layer.clone(), Layout::new(keys));
        state.current = Some(layer);
    }

    pub fn resolve(&self, x: f32, y: f32) -> Option<u32> {
        self.state().resolve(x, y).map(|i| i as u32)
    }

    /// Letters a tap at (x, y) may have meant, for autocorrection.
    pub fn alternatives(&self, x: f32, y: f32) -> Vec<KeyAlternative> {
        self.state().alternatives(x, y)
    }

    /// A key that types something (letter, sign, space, Enter), with the point where it was
    /// pressed. Not learned yet: it waits to see whether it is deleted.
    pub fn record_tap(&self, index: u32, x: f32, y: f32) {
        let mut state = self.state();
        let Some(layer) = state.current.clone() else { return };
        let index = index as usize;
        if state.layouts.get(&layer).is_none_or(|l| index >= l.keys.len()) {
            return;
        }
        // The key that replaces one just deleted is the one that was meant.
        if let Some(old) = state.erased.pop() {
            let fixable = old.layer == layer
                && state.layouts.get(&layer).is_some_and(|l| l.adjacent(old.index, index));
            if fixable {
                state.learn(&old, index);
            }
        }
        state.pending.push_back(Tap { layer, index, x, y });
        while state.pending.len() > PENDING_TAPS {
            let tap = state.pending.pop_front().expect("not empty");
            state.learn(&tap, tap.index);
        }
    }

    /// Forgets `count` pending taps older than the `skip_last` most recent: those of a
    /// word autocorrection fixed, whose keys were not the intended ones.
    pub fn discard_recent(&self, count: u32, skip_last: u32) {
        let mut state = self.state();
        let len = state.pending.len();
        let end = len.saturating_sub(skip_last as usize);
        let start = end.saturating_sub(count as usize);
        state.pending.drain(start..end);
    }

    pub fn record_backspace(&self) {
        let mut state = self.state();
        if let Some(tap) = state.pending.pop_back() {
            state.erased.push(tap);
            if state.erased.len() > MAX_ERASED {
                state.erased.remove(0);
            }
        }
    }

    /// The text changed another way (suggestion, cursor, another field): what is pending is
    /// taken as correct and a later delete no longer corrects anything.
    pub fn interrupt(&self) {
        let mut state = self.state();
        state.confirm_pending();
        state.erased.clear();
    }

    pub fn export_state(&self) -> String {
        let state = self.state();
        let mut out = String::from(EXPORT_HEADER);
        let mut layers: Vec<_> = state.stats.iter().collect();
        layers.sort_by(|a, b| a.0.cmp(b.0));
        for (layer, keys) in layers {
            let mut keys: Vec<_> = keys.iter().collect();
            keys.sort_by(|a, b| a.0.cmp(b.0));
            for (id, s) in keys {
                out.push_str(&format!("\n{layer}\t{id}\t{}\t{}\t{}", s.n, s.sum_dx, s.sum_dy));
            }
        }
        out
    }

    /// Ignores a state of another format or damaged lines instead of failing.
    pub fn import_state(&self, data: String) {
        let mut lines = data.lines();
        if lines.next() != Some(EXPORT_HEADER) {
            return;
        }
        let mut state = self.state();
        state.stats.clear();
        for line in lines {
            let f: Vec<&str> = line.split('\t').collect();
            let [layer, id, n, dx, dy] = f[..] else { continue };
            let (Ok(n), Ok(sum_dx), Ok(sum_dy)) = (n.parse(), dx.parse(), dy.parse()) else { continue };
            let stat = Stat { n, sum_dx, sum_dy };
            if [n, sum_dx, sum_dy].iter().all(|v: &f32| v.is_finite()) && n > 0.0 {
                state.stats.entry(layer.to_string()).or_default().insert(id.to_string(), stat);
            }
        }
    }

    pub fn reset(&self) {
        let mut state = self.state();
        state.stats.clear();
        state.pending.clear();
        state.erased.clear();
    }
}

impl TouchModel {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const UNIT: f32 = 100.0;
    const ROW: f32 = 150.0;

    /// Two rows of 10 keys of 100×150: "a".."j" on top and "k".."t" below.
    fn grid() -> Vec<KeyRect> {
        (0..20)
            .map(|i| {
                let (col, row) = ((i % 10) as f32, (i / 10) as f32);
                KeyRect {
                    id: char::from(b'a' + i as u8).to_string(),
                    left: col * UNIT,
                    top: row * ROW,
                    right: (col + 1.0) * UNIT,
                    bottom: (row + 1.0) * ROW,
                }
            })
            .collect()
    }

    fn model() -> Arc<TouchModel> {
        let m = TouchModel::new();
        m.set_layout("letters".into(), grid());
        m
    }

    fn id(m: &TouchModel, x: f32, y: f32) -> String {
        grid()[m.resolve(x, y).unwrap() as usize].id.clone()
    }

    #[test]
    fn without_data_matches_rects_away_from_the_edges() {
        let m = model();
        for (i, k) in grid().iter().enumerate().filter(|(i, _)| (2..8).contains(&(i % 10))) {
            for (x, y) in [(k.left + 1.0, k.top + 1.0), (k.right - 1.0, k.bottom - 1.0)] {
                assert_eq!(m.resolve(x, y), Some(i as u32), "{}", k.id);
            }
        }
    }

    #[test]
    fn edge_keys_lean_inward_from_the_start() {
        let m = model();
        // Just before the border between "i" and "j", the edge one.
        assert_eq!(id(&m, 895.0, 75.0), "j");
        assert_eq!(id(&m, 105.0, 75.0), "a");
        assert_eq!(id(&m, 850.0, 75.0), "i");
    }

    #[test]
    fn edge_keys_share_what_they_learn() {
        let m = model();
        // "a" (left edge) is learned pressed inwards; "j" inherits it mirrored.
        for _ in 0..60 {
            m.record_tap(0, 90.0, 75.0);
        }
        m.interrupt();
        assert_eq!(id(&m, 885.0, 75.0), "j");
    }

    #[test]
    fn learns_a_consistent_offset() {
        let m = model();
        // "j" (last of the row) is always pressed 60 px to its left, inside "i".
        for _ in 0..30 {
            m.record_tap(9, 890.0, 75.0);
        }
        m.interrupt();
        assert_eq!(id(&m, 890.0, 75.0), "j");
        // The centre of "i" is still "i".
        assert_eq!(id(&m, 840.0, 75.0), "i");
    }

    #[test]
    fn correction_teaches_the_intended_key() {
        let m = model();
        // "i" is pressed meaning "j": it is deleted and "j" is pressed in its centre.
        for _ in 0..20 {
            m.record_tap(8, 890.0, 75.0);
            m.record_backspace();
            m.record_tap(9, 950.0, 75.0);
            m.interrupt();
        }
        assert_eq!(id(&m, 890.0, 75.0), "j");
    }

    #[test]
    fn far_replacement_is_not_a_correction() {
        let m = model();
        for _ in 0..20 {
            m.record_tap(0, 80.0, 75.0);
            m.record_backspace();
            m.record_tap(9, 950.0, 75.0);
            m.interrupt();
        }
        assert_eq!(id(&m, 80.0, 75.0), "a");
    }

    #[test]
    fn one_stray_tap_does_not_capture_its_spot() {
        let m = model();
        m.record_tap(9, 860.0, 75.0);
        m.interrupt();
        assert_eq!(id(&m, 860.0, 75.0), "i");
    }

    #[test]
    fn key_centre_is_never_lost() {
        let m = model();
        // Even if "j" learns a huge offset towards "i", the centre of "i" is still "i".
        for _ in 0..60 {
            m.record_tap(9, 860.0, 75.0);
        }
        m.interrupt();
        assert_eq!(id(&m, 862.0, 75.0), "i");
        assert_eq!(id(&m, 885.0, 75.0), "j");
    }

    #[test]
    fn alternatives_rank_nearby_letters() {
        let m = model();
        // Between "i" (centre 850) and "j" (centre 950), closer to "i".
        let alts = m.alternatives(880.0, 75.0);
        assert_eq!(alts[0].text, "i");
        assert_eq!(alts[0].cost, 0.0);
        assert_eq!(alts[1].text, "j");
        assert!(alts[1].cost < 3.0);
        assert!(alts.iter().all(|a| a.text != "a"));
    }

    #[test]
    fn discarded_taps_are_not_learned() {
        let m = model();
        for _ in 0..30 {
            m.record_tap(9, 890.0, 75.0);
            m.record_tap(19, 950.0, 225.0);
            m.discard_recent(1, 1);
            m.interrupt();
        }
        assert_eq!(id(&m, 880.0, 75.0), "i");
    }

    #[test]
    fn export_import_round_trip() {
        let m = model();
        for _ in 0..30 {
            m.record_tap(9, 890.0, 75.0);
        }
        m.interrupt();
        let saved = m.export_state();
        let other = model();
        other.import_state(saved.clone());
        assert_eq!(other.export_state(), saved);
        assert_eq!(id(&other, 890.0, 75.0), "j");

        other.import_state("basura".into());
        assert_eq!(other.export_state(), saved);
    }

    #[test]
    fn reset_forgets() {
        let m = model();
        for _ in 0..30 {
            m.record_tap(9, 890.0, 75.0);
        }
        m.reset();
        assert_eq!(id(&m, 870.0, 75.0), "i");
    }
}
