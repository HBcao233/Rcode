//! Shared helpers for the `rcode-syntax` integration tests.

use rcode_syntax::Span;

/// Render spans as one reviewable line per span: offsets, category, and the
/// exact source text the span covers (escaped), so a snapshot diff is readable.
pub fn render(text: &str, spans: &[Span]) -> String {
    let mut out = String::new();
    for span in spans {
        let start = span.start_byte as usize;
        let end = span.end_byte as usize;
        let slice = text.get(start..end).unwrap_or("<invalid range>");
        let category = format!("{:?}", span.category);
        out.push_str(&format!(
            "{:>4}..{:<4} {:<14} {:?}\n",
            span.start_byte, span.end_byte, category, slice
        ));
    }
    out
}
