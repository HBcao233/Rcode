//! T-0020 benchmarks: the cost of the FFI-side highlight work.
//!
//! - `refresh_4kib_full`: first (full) pass of a 4 KiB Rust document, the size the
//!   editor opens most often.
//! - `refresh_1mib_edit`: one-character edit plus incremental refresh of a 1 MiB
//!   Rust document (the typing path).
//! - `viewport_window_1mib`: one `viewport` call carrying the spans of a three-screen
//!   window, the only highlighted call the UI thread makes (Q-T20-11).
//!
//! Run with `cargo bench -p rcode-ffi --bench highlight`. The results are recorded in
//! the T-0020 handoff record; the formal A1–A3 thresholds belong to T-0025.

use std::hint::black_box;
use std::sync::Arc;
use std::time::Duration;

use criterion::{BatchSize, Criterion, criterion_group, criterion_main};
use rcode_ffi::EditorSession;

const RUST_LINE: &str = "fn handler(value: usize) -> usize { value + 1 }\n";

fn text_of_at_least(bytes: usize) -> String {
    let mut text = String::with_capacity(bytes + RUST_LINE.len());
    while text.len() < bytes {
        text.push_str(RUST_LINE);
    }
    text
}

/// A session whose document is `text`, with Rust selected and no highlight yet.
fn session_with(text: &str) -> Arc<EditorSession> {
    let session = EditorSession::new();
    session.insert_text(text.to_string());
    session.set_language_hint(Some("bench.rs".to_string()));
    session
}

/// A session with the engine already compiled and no cached spans, so the measured
/// `refresh_highlight` is a full pass instead of a cache hit.
fn prepared_session(text: &str) -> Arc<EditorSession> {
    let session = session_with(text);
    let _ = session.refresh_highlight();
    let _ = session.set_language_hint(None);
    let _ = session.set_language_hint(Some("bench.rs".to_string()));
    session
}

fn bench_refresh_full(c: &mut Criterion) {
    let text = text_of_at_least(4 * 1024);
    let mut group = c.benchmark_group("refresh");
    group.sample_size(20);
    group.bench_function("4kib_full", |b| {
        b.iter_batched(
            || prepared_session(&text),
            |session| black_box(session.refresh_highlight()),
            BatchSize::SmallInput,
        );
    });
    group.finish();
}

fn bench_refresh_incremental(c: &mut Criterion) {
    let text = text_of_at_least(1024 * 1024);
    let session = session_with(&text);
    // Establish the tree before measuring.
    let _ = session.refresh_highlight();
    let mut group = c.benchmark_group("refresh");
    group.sample_size(10);
    group.measurement_time(Duration::from_secs(3));
    group.bench_function("1mib_one_char_edit", |b| {
        b.iter(|| {
            // A comment line keeps the document valid Rust; arbitrary text at the end
            // would produce an error tree and force the deliberate full fallback.
            let _ = session.insert_text("// note\n".to_string());
            black_box(session.refresh_highlight())
        });
    });
    group.finish();
}

fn bench_viewport_window(c: &mut Criterion) {
    let text = text_of_at_least(1024 * 1024);
    let session = session_with(&text);
    let _ = session.refresh_highlight();
    let mut group = c.benchmark_group("viewport");
    group.sample_size(50);
    group.bench_function("window_3_screens_1mib", |b| {
        // 120 lines ≈ three screens at a typical phone size; the window carries spans.
        b.iter(|| black_box(session.viewport(black_box(0), black_box(120))));
    });
    group.finish();
}

criterion_group!(
    benches,
    bench_refresh_full,
    bench_refresh_incremental,
    bench_viewport_window
);
criterion_main!(benches);
