//! Document-level visual row index.
//!
//! One logical line occupies one or more visual rows after soft wrap. Rendering,
//! scrolling, the scrollbar and "can I reach the last row" need the **total** number of
//! visual rows in the document, but a 10 MB file must never be measured on the UI
//! thread. [`VisualIndex`] keeps one small entry per logical line, grouped in blocks of
//! [`BLOCK_LINES`], and updates only the lines an edit touched.
//!
//! Units: rows and lines are counts; `display_columns` is the display width of the line
//! in monospace cells. With `columns_per_row == 0`
//! soft wrap is off: every line reports one row with zero columns and the text is not
//! scanned at all.
//!
//! Complexity per edit is `O(B + n/B + edited text)`: the affected line
//! range is re-measured, blocks are split/merged by reference, and the per-block row
//! prefix sums are recomputed. A full rebuild is `O(document)` and runs off the UI
//! thread when the wrap width or the document changes.
//!
//! The index is view state: it never changes the text, the version, the undo history or
//! `dirty`.

#[cfg(test)]
mod tests;

use std::collections::BTreeMap;

use crate::wrap::{DEFAULT_TAB_WIDTH, WrapCheckpoint, clamp_tab_width, wrap_line_metrics};
use crate::{Edit, TextBuffer};

/// Target number of lines per block.
pub const BLOCK_LINES: usize = 512;

/// A block this small is merged with its successor (bounds the block count).
pub const MIN_BLOCK_LINES: usize = 256;

/// A block this large is split in two (bounds the per-block scan).
pub const MAX_BLOCK_LINES: usize = 1024;

/// A line with more visual rows than this gets checkpoints.
pub const CHECKPOINT_ROWS: u32 = 64;

/// Per-line index entry: display width and visual row count.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct LineMetrics {
    /// Display columns of the whole line (0 when soft wrap is off).
    pub display_columns: u32,
    /// Visual rows the line occupies; always at least 1.
    pub rows: u32,
}

impl LineMetrics {
    /// Metrics of a line that is not wrapped (soft wrap off).
    fn unwrapped() -> Self {
        Self {
            display_columns: 0,
            rows: 1,
        }
    }
}

/// Logical line and segment of one visual row.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct VisualRowLocation {
    /// Zero-based logical line.
    pub line: usize,
    /// Zero-based wrapped segment inside that line.
    pub segment: u32,
}

/// Consecutive lines plus the prefix sums used by the lookups.
#[derive(Debug, Clone)]
struct Block {
    /// Number of lines before this block.
    lines_before: u64,
    /// Number of visual rows before this block.
    rows_before: u64,
    /// Rows of this block's lines.
    rows_total: u64,
    /// Per-line metrics.
    lines: Vec<LineMetrics>,
}

impl Block {
    fn new(lines: Vec<LineMetrics>) -> Self {
        let rows_total = lines.iter().map(|metrics| metrics.rows as u64).sum();
        Self {
            lines_before: 0,
            rows_before: 0,
            rows_total,
            lines,
        }
    }
}

/// Document-wide visual row index, owned next to the text by the editing session.
///
/// Invariants (checked by `tests/prop_visual.rs`): `sum(rows) == rows()`, every block
/// except the last holds `MIN_BLOCK_LINES..=MAX_BLOCK_LINES` lines, and a lookup by row
/// followed by a lookup by line returns the starting row.
#[derive(Debug, Clone)]
pub struct VisualIndex {
    /// Wrapped columns per row; `0` disables wrapping.
    columns_per_row: u32,
    /// Display columns a `\t` expands to, clamped to 1..=8.
    tab_width: u32,
    /// Number of logical lines (at least 1).
    lines: usize,
    /// Total number of visual rows (at least 1).
    rows: u64,
    /// Line blocks, in document order.
    blocks: Vec<Block>,
    /// Resume points for lines with more than [`CHECKPOINT_ROWS`] rows.
    long_lines: BTreeMap<usize, Box<[WrapCheckpoint]>>,
}

impl VisualIndex {
    /// Creates an index for an empty document (one empty line) at `columns_per_row`.
    ///
    /// The tab width defaults to [`DEFAULT_TAB_WIDTH`]; use
    /// [`Self::new_with_tab_width`] to build with a configured width.
    pub fn new(columns_per_row: u32) -> Self {
        Self::new_with_tab_width(columns_per_row, DEFAULT_TAB_WIDTH)
    }

    /// Creates an index for an empty document with an explicit tab width.
    ///
    /// `tab_width` is clamped to 1..=8. The width only affects `\t` characters; a
    /// space always counts one column.
    pub fn new_with_tab_width(columns_per_row: u32, tab_width: u32) -> Self {
        Self {
            columns_per_row,
            tab_width: clamp_tab_width(tab_width),
            lines: 1,
            rows: 1,
            blocks: vec![Block::new(vec![LineMetrics::unwrapped()])],
            long_lines: BTreeMap::new(),
        }
    }

    /// Columns per row in use; `0` means soft wrap is off.
    pub fn columns_per_row(&self) -> u32 {
        self.columns_per_row
    }

    /// Display columns a `\t` currently expands to.
    pub fn tab_width(&self) -> u32 {
        self.tab_width
    }

    /// Changes the tab width and rebuilds the index from `buffer` when wrapping is on.
    ///
    /// Returns `true` when the width changed; out-of-range values are clamped to
    /// 1..=8, so a request of `0` or `9` may still be a no-op. With soft wrap off the
    /// index produces no column counts, so this only records the value and is `O(1)`;
    /// the width is applied when [`Self::set_columns_per_row`] turns wrapping on.
    pub fn set_tab_width(&mut self, tab_width: u32, buffer: &TextBuffer) -> bool {
        let tab_width = clamp_tab_width(tab_width);
        if self.tab_width == tab_width {
            return false;
        }
        self.tab_width = tab_width;
        if self.columns_per_row != 0 {
            self.rebuild(buffer);
        }
        true
    }

    /// Number of logical lines in the index.
    pub fn line_count(&self) -> usize {
        self.lines
    }

    /// Total visual rows, at least 1.
    pub fn rows(&self) -> u64 {
        self.rows
    }

    /// Changes the wrap width and rebuilds the index from `buffer`.
    ///
    /// Returns `true` when the width changed. The caller owns the "not on the UI
    /// thread" rule: this is an `O(document)` pass.
    pub fn set_columns_per_row(&mut self, columns_per_row: u32, buffer: &TextBuffer) -> bool {
        if self.columns_per_row == columns_per_row {
            return false;
        }
        self.columns_per_row = columns_per_row;
        self.rebuild(buffer);
        true
    }

    /// Rebuilds every line from `buffer` (`O(document)`).
    pub fn rebuild(&mut self, buffer: &TextBuffer) {
        let line_count = buffer.line_count();
        let mut metrics = Vec::with_capacity(line_count);
        self.long_lines.clear();
        if self.columns_per_row == 0 {
            // Soft wrap off: no Unicode scanning at all.
            metrics.resize(line_count, LineMetrics::unwrapped());
        } else {
            let text = buffer.to_string();
            for (index, piece) in text.split('\n').enumerate() {
                // Every piece but the last ends at a `\n`; `line_text` drops a `\r`
                // that precedes the terminator (see `TextBuffer` docs).
                let terminated = index + 1 < line_count;
                let line = if terminated {
                    piece.strip_suffix('\r').unwrap_or(piece)
                } else {
                    piece
                };
                let wrap = wrap_line_metrics(line, self.columns_per_row, self.tab_width);
                if !wrap.checkpoints.is_empty() {
                    self.long_lines
                        .insert(index, wrap.checkpoints.to_vec().into_boxed_slice());
                }
                metrics.push(LineMetrics {
                    display_columns: wrap.display_columns,
                    rows: wrap.rows.max(1),
                });
            }
            // `str::split` yields exactly `line_count` pieces for normalized text; a
            // mismatch can only come from a stale index, so fall back to padding.
            while metrics.len() < line_count {
                metrics.push(LineMetrics::unwrapped());
            }
        }
        self.lines = line_count;
        self.blocks = metrics
            .chunks(BLOCK_LINES)
            .map(|chunk| Block::new(chunk.to_vec()))
            .collect();
        if self.blocks.is_empty() {
            self.blocks.push(Block::new(Vec::new()));
        }
        self.recompute_totals();
    }

    /// Updates the index after `edit` was applied to `buffer`.
    ///
    /// Only the logical lines the edit touched (plus the lines a newline merge or
    /// split created) are re-measured; the rest keeps its metrics.
    pub fn apply_edit(&mut self, buffer: &TextBuffer, edit: &Edit) {
        if !edit.changed {
            return;
        }
        let new_line_count = buffer.line_count();
        let delta = new_line_count as isize - self.lines as isize;
        let first = buffer.byte_to_line(edit.start_byte).unwrap_or(0);
        if first >= self.lines {
            // The index is stale (should not happen); fall back to a full rebuild.
            self.rebuild(buffer);
            return;
        }
        // The line containing the last inserted byte; `new_end_byte` may point at the
        // start of the line after the edit, which is the right boundary to recompute.
        let last = buffer
            .byte_to_line(edit.new_end_byte)
            .unwrap_or(new_line_count.saturating_sub(1))
            .max(first)
            .min(new_line_count.saturating_sub(1));
        let new_count = last - first + 1;
        let remove = (new_count as isize - delta).max(0) as usize;
        let remove = remove.min(self.lines - first);

        self.measure_shifted_lines(first, remove, delta);
        let metrics = self.measure_lines(buffer, first, new_count);
        self.splice(first, remove, metrics);
    }

    /// Metrics of `count` lines starting at `first`, recording their checkpoints.
    fn measure_lines(
        &mut self,
        buffer: &TextBuffer,
        first: usize,
        count: usize,
    ) -> Vec<LineMetrics> {
        let mut metrics = Vec::with_capacity(count);
        for line in first..first + count {
            if self.columns_per_row == 0 {
                metrics.push(LineMetrics::unwrapped());
                continue;
            }
            let text = buffer.line_text(line).unwrap_or_default();
            let wrap = wrap_line_metrics(&text, self.columns_per_row, self.tab_width);
            if wrap.checkpoints.is_empty() {
                self.long_lines.remove(&line);
            } else {
                self.long_lines.insert(line, wrap.checkpoints);
            }
            metrics.push(LineMetrics {
                display_columns: wrap.display_columns,
                rows: wrap.rows.max(1),
            });
        }
        metrics
    }

    /// Drops the checkpoints of the replaced lines and shifts the ones after them.
    fn measure_shifted_lines(&mut self, first: usize, remove: usize, delta: isize) {
        let tail = self.long_lines.split_off(&(first + remove));
        self.long_lines.split_off(&first);
        for (line, checkpoints) in tail {
            let shifted = (line as isize + delta).max(0) as usize;
            self.long_lines.insert(shifted, checkpoints);
        }
    }

    /// Replaces `remove` lines at `first` with `metrics`.
    fn splice(&mut self, first: usize, remove: usize, metrics: Vec<LineMetrics>) {
        let new_len = metrics.len();
        self.split_at(first);
        self.split_at(first + remove);
        let start_block = self
            .block_index_for_line(first)
            .map(|(block, _)| block)
            .unwrap_or(0);
        let end_block = self
            .block_index_for_line(first + remove)
            .map(|(block, _)| block)
            .unwrap_or(self.blocks.len())
            .max(start_block);
        self.blocks.drain(start_block..end_block);
        for (offset, chunk) in metrics.chunks(BLOCK_LINES).enumerate() {
            self.blocks
                .insert(start_block + offset, Block::new(chunk.to_vec()));
        }
        self.lines = self.lines - remove + new_len;
        if self.blocks.is_empty() {
            self.blocks.push(Block::new(Vec::new()));
        }
        self.normalize_blocks();
        self.recompute_totals();
    }

    /// Ensures a block boundary at `line`, splitting the block that contains it.
    fn split_at(&mut self, line: usize) {
        if line == 0 || line >= self.lines {
            return;
        }
        let Some((block_index, offset)) = self.block_index_for_line(line) else {
            return;
        };
        if offset == 0 {
            return;
        }
        let tail = self.blocks[block_index].lines.split_off(offset);
        let tail_rows: u64 = tail.iter().map(|metrics| metrics.rows as u64).sum();
        self.blocks[block_index].rows_total -= tail_rows;
        self.blocks.insert(block_index + 1, Block::new(tail));
        self.recompute_totals();
    }

    /// Splits oversized blocks and merges undersized ones.
    fn normalize_blocks(&mut self) {
        let mut index = 0;
        while index < self.blocks.len() {
            if self.blocks[index].lines.len() > MAX_BLOCK_LINES {
                let tail = self.blocks[index].lines.split_off(BLOCK_LINES);
                let tail_rows: u64 = tail.iter().map(|metrics| metrics.rows as u64).sum();
                self.blocks[index].rows_total -= tail_rows;
                self.blocks.insert(index + 1, Block::new(tail));
                index += 1;
            }
            index += 1;
        }
        let mut index = 0;
        while index + 1 < self.blocks.len() {
            if self.blocks[index].lines.len() < MIN_BLOCK_LINES {
                let next = self.blocks.remove(index + 1);
                self.blocks[index].rows_total += next.rows_total;
                self.blocks[index].lines.extend(next.lines);
                if self.blocks[index].lines.len() > MAX_BLOCK_LINES {
                    let tail = self.blocks[index].lines.split_off(BLOCK_LINES);
                    let tail_rows: u64 = tail.iter().map(|metrics| metrics.rows as u64).sum();
                    self.blocks[index].rows_total -= tail_rows;
                    self.blocks.insert(index + 1, Block::new(tail));
                    index += 1;
                }
            } else {
                index += 1;
            }
        }
    }

    /// Recomputes `lines_before` / `rows_before` for every block (`O(n/B)`).
    fn recompute_totals(&mut self) {
        let mut lines_before = 0u64;
        let mut rows_before = 0u64;
        let mut rows = 0u64;
        for block in &mut self.blocks {
            block.lines_before = lines_before;
            block.rows_before = rows_before;
            lines_before += block.lines.len() as u64;
            rows_before += block.rows_total;
            rows += block.rows_total;
        }
        self.rows = rows.max(1);
    }

    /// Block index and line offset of `line`, if it exists.
    fn block_index_for_line(&self, line: usize) -> Option<(usize, usize)> {
        let line = line as u64;
        if line >= self.lines as u64 {
            return None;
        }
        let index = self
            .blocks
            .partition_point(|block| block.lines_before <= line)
            .saturating_sub(1);
        let offset = (line - self.blocks[index].lines_before) as usize;
        if offset < self.blocks[index].lines.len() {
            Some((index, offset))
        } else {
            None
        }
    }

    /// Visual row of the first segment of `line`; clamped to the document.
    pub fn visual_row_of_line(&self, line: usize) -> u64 {
        let line = line.min(self.lines.saturating_sub(1));
        match self.block_index_for_line(line) {
            Some((index, offset)) => {
                let block = &self.blocks[index];
                let rows: u64 = block.lines[..offset]
                    .iter()
                    .map(|metrics| metrics.rows as u64)
                    .sum();
                block.rows_before + rows
            }
            None => 0,
        }
    }

    /// Line and segment at `row`; clamped to the document.
    pub fn line_at_visual_row(&self, row: u64) -> VisualRowLocation {
        let row = row.min(self.rows.saturating_sub(1));
        let index = self
            .blocks
            .partition_point(|block| block.rows_before <= row)
            .saturating_sub(1);
        let block = &self.blocks[index];
        let mut remaining = row - block.rows_before;
        for (offset, metrics) in block.lines.iter().enumerate() {
            if remaining < metrics.rows as u64 {
                return VisualRowLocation {
                    line: (block.lines_before as usize) + offset,
                    segment: remaining as u32,
                };
            }
            remaining -= metrics.rows as u64;
        }
        // Only reachable with an empty final block; report the last line.
        VisualRowLocation {
            line: self.lines.saturating_sub(1),
            segment: 0,
        }
    }

    /// Metrics of `line`; clamped to the document.
    pub fn line_metrics(&self, line: usize) -> LineMetrics {
        let line = line.min(self.lines.saturating_sub(1));
        self.block_index_for_line(line)
            .map(|(index, offset)| self.blocks[index].lines[offset])
            .unwrap_or(LineMetrics::unwrapped())
    }

    /// Checkpoints of `line`, empty unless it has more than [`CHECKPOINT_ROWS`] rows.
    pub fn checkpoints(&self, line: usize) -> &[WrapCheckpoint] {
        self.long_lines
            .get(&line)
            .map(|checkpoints| checkpoints.as_ref())
            .unwrap_or(&[])
    }

    /// Number of lines that carry checkpoints (for tests and diagnostics).
    pub fn long_line_count(&self) -> usize {
        self.long_lines.len()
    }
}
