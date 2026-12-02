//! Criterion benchmarks for full-document highlighting.
//!
//! Data shapes are generated in memory from a fixed seed so no large fixture is
//! committed:
//!
//! - 10 MB JSON and 10 MB Markdown, the size used by A1–A3 (Q10);
//! - 4 KiB and 1 MiB of JSON, Markdown, Kotlin, Python and Rust (Q-T18-7):
//!   4 KiB is the "editor cold path" size, 1 MiB the "large file" proxy.
//!   The 10 MB runs stay JSON/Markdown only, because five languages × 10 MB
//!   would be dominated by the Markdown inline pass (T-0018 F).
//!
//! The numbers feed T-0025 (A1/A2/A3 calibration) and the T-0020 decision about
//! viewport-only or chunked highlighting (ADR-0004 §4). There is no pass/fail
//! threshold here. See `.agents/skills/perf-benchmark/SKILL.md` for the report
//! template.

use std::hint::black_box;
use std::sync::Arc;
use std::time::Duration;

use criterion::{Criterion, Throughput, criterion_group, criterion_main};
use rcode_syntax::{Language, Point, SyntaxEngine, SyntaxSession, TextEdit};

const TEN_MB: usize = 10 * 1024 * 1024;
const ONE_MB: usize = 1024 * 1024;
const FOUR_KB: usize = 4 * 1024;

/// One Markdown section, repeated to reach the target size. It covers the
/// constructs the fixture snapshots cover: ATX heading, emphasis, inline code,
/// link, list, quote and a fenced code block.
const MARKDOWN_SECTION: &str = concat!(
    "## Heading 标题 🙂\n\n",
    "Paragraph with *emphasis*, **strong**, `code`, ",
    "[link](https://example.com/路径) and 中文.\n\n",
    "- item one\n- item *two*\n\n",
    "> a quote\n\n",
    "```rust\nfn main() { let _ = \"*not emphasis*\"; }\n```\n\n",
);

/// One Kotlin unit: class, properties, `when`, string template, comment.
const KOTLIN_SECTION: &str = concat!(
    "// item section 中文 🙂\n",
    "data class Item(val id: Int, val name: String = \"条目\") {\n",
    "    fun label(other: String?): String {\n",
    "        val total = id + 1_000 - 0x1F\n",
    "        return \"${name}-$other\" + total.toString()\n",
    "    }\n",
    "}\n\n",
);

/// One Python unit: decorator, class, f-string, comment.
const PYTHON_SECTION: &str = concat!(
    "# item section 中文 🙂\n",
    "@dataclass\n",
    "class Item:\n",
    "    name: str = \"条目\"\n",
    "\n",
    "    def label(self, other: str | None) -> str:\n",
    "        total = 1_000 - 0x1F\n",
    "        return f\"{self.name}-{other}\" + str(total)\n",
    "\n",
);

/// One Rust unit: struct with lifetime, `impl for`, macro, match, comment.
const RUST_SECTION: &str = concat!(
    "// item section 中文 🙂\n",
    "#[derive(Debug)]\n",
    "struct Item<'a> { id: i32, name: &'a str }\n",
    "\n",
    "impl<'a> fmt::Display for Item<'a> {\n",
    "    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {\n",
    "        let total = self.id + 1_000 - 0x1F;\n",
    "        match self.id {\n",
    "            0 => write!(f, \"{} {}\", self.name, total),\n",
    "            _ => write!(f, \"{}-{}\", self.name, total),\n",
    "        }\n",
    "    }\n",
    "}\n\n",
);

/// Deterministic xorshift64 generator; keeps the benchmark data stable.
fn xorshift(state: &mut u64) -> u64 {
    let mut value = *state;
    value ^= value << 13;
    value ^= value >> 7;
    value ^= value << 17;
    *state = value;
    value
}

/// Repeat `unit` until at least `target_bytes` are reached.
fn repeat_to_size(unit: &str, target_bytes: usize) -> String {
    let mut text = String::with_capacity(target_bytes + unit.len());
    while text.len() < target_bytes {
        text.push_str(unit);
    }
    text
}

/// Build the repeated-record JSON document. The id comes from the PRNG, so
/// every record differs while the shape stays constant.
fn generate_json(target_bytes: usize) -> String {
    let mut state = 0x2545_F491_4F6C_DD1Du64;
    let mut text = String::with_capacity(target_bytes + 256);
    while text.len() < target_bytes {
        let id = xorshift(&mut state) % 1_000_000;
        text.push_str("{\"id\": ");
        text.push_str(&id.to_string());
        text.push_str(
            ", \"name\": \"条目 name 🙂\", \"ratio\": -1.5e3, \"ok\": true, \
             \"note\": \"line\\nbreak \\\"quoted\\\" 中文\", \"tags\": [\"a\", \"b\"]}\n",
        );
    }
    text
}

fn benchmark(c: &mut Criterion) {
    let Ok(engine) = SyntaxEngine::new() else {
        eprintln!("cannot build the syntax engine; skipping highlight benchmarks");
        return;
    };

    let json_10mb = generate_json(TEN_MB);
    let markdown_10mb = repeat_to_size(MARKDOWN_SECTION, TEN_MB);
    let json_4kb = generate_json(FOUR_KB);
    let markdown_4kb = repeat_to_size(MARKDOWN_SECTION, FOUR_KB);
    let kotlin_4kb = repeat_to_size(KOTLIN_SECTION, FOUR_KB);
    let kotlin_1mb = repeat_to_size(KOTLIN_SECTION, ONE_MB);
    let python_4kb = repeat_to_size(PYTHON_SECTION, FOUR_KB);
    let python_1mb = repeat_to_size(PYTHON_SECTION, ONE_MB);
    let rust_4kb = repeat_to_size(RUST_SECTION, FOUR_KB);
    let rust_1mb = repeat_to_size(RUST_SECTION, ONE_MB);
    let json_1mb = generate_json(ONE_MB);
    let markdown_1mb = repeat_to_size(MARKDOWN_SECTION, ONE_MB);

    let mut group = c.benchmark_group("rcode-syntax/highlight");
    group.sample_size(10);
    group.measurement_time(Duration::from_secs(10));

    group.throughput(Throughput::Bytes(json_10mb.len() as u64));
    group.bench_function("json_10mb", |bencher| {
        bencher.iter(|| engine.highlight(Language::Json, black_box(&json_10mb)))
    });

    group.throughput(Throughput::Bytes(markdown_10mb.len() as u64));
    group.bench_function("markdown_10mb", |bencher| {
        bencher.iter(|| engine.highlight(Language::Markdown, black_box(&markdown_10mb)))
    });

    group.throughput(Throughput::Bytes(json_4kb.len() as u64));
    group.bench_function("json_4kb", |bencher| {
        bencher.iter(|| engine.highlight(Language::Json, black_box(&json_4kb)))
    });

    group.throughput(Throughput::Bytes(markdown_4kb.len() as u64));
    group.bench_function("markdown_4kb", |bencher| {
        bencher.iter(|| engine.highlight(Language::Markdown, black_box(&markdown_4kb)))
    });

    for (name, language, text) in [
        ("json_1mb", Language::Json, &json_1mb),
        ("markdown_1mb", Language::Markdown, &markdown_1mb),
        ("kotlin_1mb", Language::Kotlin, &kotlin_1mb),
        ("python_1mb", Language::Python, &python_1mb),
        ("rust_1mb", Language::Rust, &rust_1mb),
    ] {
        group.throughput(Throughput::Bytes(text.len() as u64));
        group.bench_function(name, |bencher| {
            bencher.iter(|| engine.highlight(language, black_box(text)))
        });
    }

    for (name, language, text) in [
        ("kotlin_4kb", Language::Kotlin, &kotlin_4kb),
        ("python_4kb", Language::Python, &python_4kb),
        ("rust_4kb", Language::Rust, &rust_4kb),
    ] {
        group.throughput(Throughput::Bytes(text.len() as u64));
        group.bench_function(name, |bencher| {
            bencher.iter(|| engine.highlight(language, black_box(text)))
        });
    }

    group.finish();
}

/// `Point` of `offset`, which must be a character boundary.
fn point_at(text: &str, offset: usize) -> Point {
    let prefix = &text[..offset];
    let row = prefix.matches('\n').count();
    let column = prefix.len() - prefix.rfind('\n').map_or(0, |index| index + 1);
    Point::new(row, column)
}

/// One-character replacement edit plus incremental highlight (T-0019 G).
///
/// The edit lands inside an ASCII word that sits in a comment, string or
/// Markdown text, so it never changes the tree shape in a way that forces the
/// full-parse fallback. Every iteration toggles the byte between two letters, so
/// the benchmark measures steady-state `edit + highlight`.
fn incremental_benchmark(c: &mut Criterion) {
    let Ok(engine) = SyntaxEngine::new() else {
        eprintln!("cannot build the syntax engine; skipping the incremental benchmarks");
        return;
    };
    let engine = Arc::new(engine);

    let cases = [
        ("json_4kb", Language::Json, generate_json(FOUR_KB)),
        (
            "markdown_4kb",
            Language::Markdown,
            repeat_to_size(MARKDOWN_SECTION, FOUR_KB),
        ),
        (
            "kotlin_4kb",
            Language::Kotlin,
            repeat_to_size(KOTLIN_SECTION, FOUR_KB),
        ),
        (
            "python_4kb",
            Language::Python,
            repeat_to_size(PYTHON_SECTION, FOUR_KB),
        ),
        (
            "rust_4kb",
            Language::Rust,
            repeat_to_size(RUST_SECTION, FOUR_KB),
        ),
        ("json_1mb", Language::Json, generate_json(ONE_MB)),
        (
            "markdown_1mb",
            Language::Markdown,
            repeat_to_size(MARKDOWN_SECTION, ONE_MB),
        ),
        (
            "kotlin_1mb",
            Language::Kotlin,
            repeat_to_size(KOTLIN_SECTION, ONE_MB),
        ),
        (
            "python_1mb",
            Language::Python,
            repeat_to_size(PYTHON_SECTION, ONE_MB),
        ),
        (
            "rust_1mb",
            Language::Rust,
            repeat_to_size(RUST_SECTION, ONE_MB),
        ),
    ];

    let mut group = c.benchmark_group("rcode-syntax/incremental_edit");
    group.sample_size(10);
    group.measurement_time(Duration::from_secs(5));

    for (name, language, mut text) in cases {
        // A safe ASCII target: the first `item` (comments/strings/lists) or
        // `name` (JSON string) in the generated text.
        let Some(marker) = text.find("item").or_else(|| text.find("name")) else {
            eprintln!("no benchmark marker in {name}; skipping");
            continue;
        };
        let offset = marker + 1;
        if !text.is_char_boundary(offset) || !text.as_bytes()[offset].is_ascii() {
            continue;
        }

        let mut session = SyntaxSession::with_engine(engine.clone(), language);
        if session.highlight(&text).is_err() {
            eprintln!("cannot highlight {name}; skipping the incremental benchmark");
            continue;
        }
        let start_position = point_at(&text, offset);
        let end_position = point_at(&text, offset + 1);
        let edit = TextEdit {
            start_byte: offset as u32,
            old_end_byte: offset as u32 + 1,
            new_end_byte: offset as u32 + 1,
            start_position,
            old_end_position: end_position,
            new_end_position: end_position,
        };

        group.throughput(Throughput::Bytes(text.len() as u64));
        group.bench_function(name, |bencher| {
            bencher.iter(|| {
                let next = if text.as_bytes()[offset] == b'a' {
                    "b"
                } else {
                    "a"
                };
                text.replace_range(offset..offset + 1, next);
                session.edit(edit).ok();
                session.highlight(black_box(&text)).ok();
            });
        });
    }

    group.finish();
}

criterion_group!(benches, benchmark, incremental_benchmark);
criterion_main!(benches);
