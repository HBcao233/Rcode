//! Text codec: UTF-8 validation, BOM detection and newline detection.
//!
//! [`decode`] turns the bytes of a text file into the text the buffer stores
//! plus a [`DocumentFormat`]; [`encode`] turns them back into bytes.
//!
//! # BOM
//!
//! A leading UTF-8 BOM (`EF BB BF`) is stripped from the text and recorded in
//! [`DocumentFormat::bom`] so that saving restores it. Only the first three
//! bytes are checked: a `U+FEFF` anywhere else, including a second BOM right
//! after the first, is ordinary text.
//!
//! # Newlines
//!
//! The buffer stores only `\n` as a line break (see `rcode-buffer` and
//! `architecture.md` §3.2). `decode` therefore rewrites every `\r\n` pair as a
//! single `\n` and records the document's dominant line ending in
//! [`DocumentFormat::line_ending`]; `encode` writes that form for every `\n`.
//!
//! A lone `\r`, `\n\r`, U+2028 and U+2029 are not line breaks and stay in the
//! text unchanged.
//!
//! ## Fidelity
//!
//! A file whose line endings are all `\n` or all `\r\n` round-trips byte for
//! byte. A file with **mixed** line endings does not: the text keeps one `\n`
//! per line break, exactly one form is recorded, and saving writes every line
//! with the dominant form (the one that occurs most often; ties go to the form
//! of the first line break; a file without line breaks reports [`LineEnding::Lf`]).
//!
//! The normalization itself is reversible: it only removes the `\r` of a
//! `\r\n` pair, so every remaining `\r` is content and is written back as is.
//!
//! # Encoding
//!
//! Only UTF-8 is supported (Q1: M1 rejects other encodings). [`decode`] never
//! performs a lossy replacement, never guesses an encoding and never panics.
//! Input with a UTF-16/UTF-32 byte order mark, or with a `NUL` byte, is
//! reported as [`CodecError::UnsupportedEncoding`] so the caller can show a
//! more accurate message than "not UTF-8".
//!
//! # Complexity
//!
//! [`decode`] and [`encode`] are `O(n)` in the input length and allocate the
//! output exactly once. `decode` validates UTF-8 (the dominant cost), looks for
//! a `NUL` byte, and copies the text once; the byte searches use `memchr` and
//! the BOM literals are ASCII, so they never split a multi-byte UTF-8 sequence.

#[cfg(test)]
mod tests;

/// UTF-8 byte order mark.
const BOM: [u8; 3] = [0xEF, 0xBB, 0xBF];

/// The line ending used by a document.
///
/// Only the two forms in M1's scope: `\n` and `\r\n`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum LineEnding {
    /// `\n` (U+000A).
    Lf,
    /// `\r\n` (U+000D U+000A).
    CrLf,
}

impl LineEnding {
    /// The bytes this line ending occupies in a file.
    pub fn as_bytes(self) -> &'static [u8] {
        match self {
            Self::Lf => b"\n",
            Self::CrLf => b"\r\n",
        }
    }
}

/// Everything [`encode`] needs to reproduce a file's original formatting.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct DocumentFormat {
    /// `true` when the file starts with a UTF-8 BOM that must be written back.
    pub bom: bool,
    /// Form written for every `\n` of the text.
    pub line_ending: LineEnding,
}

impl DocumentFormat {
    /// Format for a document without a file behind it (untitled, new file).
    ///
    /// No BOM and `\n` line endings, matching `.editorconfig`'s
    /// `end_of_line = lf`.
    pub fn new_file() -> Self {
        Self {
            bom: false,
            line_ending: LineEnding::Lf,
        }
    }
}

/// Result of [`decode`]: the buffer text and the format to save it with.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedText {
    /// Text for the buffer: no BOM, only `\n` line breaks.
    pub text: String,
    /// Format to pass back to [`encode`] when saving.
    pub format: DocumentFormat,
}

/// Why input that is not UTF-8 text was rejected.
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
pub enum UnsupportedKind {
    /// Input starts with a UTF-16 little-endian BOM (`FF FE`).
    #[error("UTF-16 little-endian text")]
    Utf16Le,
    /// Input starts with a UTF-16 big-endian BOM (`FE FF`).
    #[error("UTF-16 big-endian text")]
    Utf16Be,
    /// Input starts with a UTF-32 little-endian BOM (`FF FE 00 00`).
    #[error("UTF-32 little-endian text")]
    Utf32Le,
    /// Input starts with a UTF-32 big-endian BOM (`00 00 FE FF`).
    #[error("UTF-32 big-endian text")]
    Utf32Be,
    /// Input contains a `NUL` byte (`U+0000`), typical of binary files.
    #[error("binary data (NUL byte at offset {nul_offset})")]
    Binary {
        /// Byte offset of the first `NUL` in the original input.
        nul_offset: usize,
    },
}

/// Errors returned by [`decode`].
#[derive(Debug, Clone, Copy, PartialEq, Eq, thiserror::Error)]
pub enum CodecError {
    /// The input is not valid UTF-8.
    #[error("input is not valid UTF-8 at byte offset {offset}")]
    NotUtf8 {
        /// Byte offset in the **original** input (BOM included) of the first
        /// byte that does not start a valid sequence. The prefix
        /// `bytes[..offset]` is always valid UTF-8.
        offset: usize,
    },
    /// The input looks like text in a supported-by-nothing-else encoding, or
    /// like binary data.
    #[error("unsupported encoding: {kind}")]
    UnsupportedEncoding {
        /// What was detected.
        kind: UnsupportedKind,
    },
}

/// Decodes the bytes of a text file.
///
/// Strips one leading UTF-8 BOM, normalizes every `\r\n` to `\n` and records
/// the document's dominant [`LineEnding`]. Only `\n` remains as a line break
/// in [`DecodedText::text`]; every other `\r` is content.
///
/// # Errors
///
/// - [`CodecError::UnsupportedEncoding`] for a UTF-16/UTF-32 BOM or a `NUL`
///   byte (detected before UTF-8 validation);
/// - [`CodecError::NotUtf8`] for any other invalid UTF-8.
///
/// Never replaces invalid sequences and never guesses an encoding. Runs in
/// `O(n)` time and allocates one `String` (`O(n)`, minus the removed `\r`s).
pub fn decode(bytes: &[u8]) -> Result<DecodedText, CodecError> {
    if let Some(kind) = detect_unsupported(bytes) {
        return Err(CodecError::UnsupportedEncoding { kind });
    }

    let (body, bom) = match bytes.strip_prefix(&BOM[..]) {
        Some(body) => (body, true),
        None => (bytes, false),
    };
    // Offsets reported to the caller count the BOM, i.e. index the original
    // input, because that is what the caller has on hand when logging.
    let bom_offset = bytes.len() - body.len();

    let body = match std::str::from_utf8(body) {
        Ok(body) => body,
        Err(error) => {
            // Input that contains a `NUL` byte is reported as binary even when
            // it is also invalid UTF-8: that is the more useful message, and
            // it keeps `Binary` independent of the validation order.
            if let Some(nul_offset) = find_nul(body) {
                return Err(binary(bom_offset + nul_offset));
            }
            return Err(CodecError::NotUtf8 {
                offset: bom_offset + error.valid_up_to(),
            });
        }
    };
    if let Some(nul_offset) = find_nul(body.as_bytes()) {
        return Err(binary(bom_offset + nul_offset));
    }

    let (text, line_ending) = normalize(body);
    Ok(DecodedText {
        text,
        format: DocumentFormat { bom, line_ending },
    })
}

/// Encodes `text` for saving, allocating a new buffer.
///
/// Writes a BOM when [`DocumentFormat::bom`] is set and writes
/// [`DocumentFormat::line_ending`] for every `\n` of `text`; a lone `\r` is
/// written as is. Runs in `O(n)` time.
///
/// A file that was saved with mixed line endings is written with one form, see
/// the [module documentation](self#fidelity).
pub fn encode(text: &str, format: &DocumentFormat) -> Vec<u8> {
    let mut out = Vec::with_capacity(encoded_len(text, format));
    encode_into(text, format, &mut out);
    out
}

/// Appends the encoding of `text` to `out` without clearing it.
///
/// Use this to reuse a buffer (for example the `Vec<u8>` a save routine keeps
/// between calls) and avoid a second 10 MB allocation. `out` always grows by
/// exactly the length [`encode`] would return.
pub fn encode_into(text: &str, format: &DocumentFormat, out: &mut Vec<u8>) {
    if format.bom {
        out.extend_from_slice(&BOM);
    }
    match format.line_ending {
        LineEnding::Lf => out.extend_from_slice(text.as_bytes()),
        LineEnding::CrLf => {
            let mut pieces = text.split('\n');
            if let Some(first) = pieces.next() {
                out.extend_from_slice(first.as_bytes());
            }
            for piece in pieces {
                out.extend_from_slice(b"\r\n");
                out.extend_from_slice(piece.as_bytes());
            }
        }
    }
}

/// Length of the output of [`encode`], used to size its allocation.
fn encoded_len(text: &str, format: &DocumentFormat) -> usize {
    let bom = if format.bom { BOM.len() } else { 0 };
    match format.line_ending {
        LineEnding::Lf => bom + text.len(),
        LineEnding::CrLf => bom + text.len() + text.bytes().filter(|&byte| byte == b'\n').count(),
    }
}

/// Detects a UTF-16/UTF-32 BOM. UTF-32 comes first: `FF FE 00 00` also starts
/// with the UTF-16LE BOM.
fn detect_unsupported(bytes: &[u8]) -> Option<UnsupportedKind> {
    if bytes.starts_with(&[0xFF, 0xFE, 0x00, 0x00]) {
        Some(UnsupportedKind::Utf32Le)
    } else if bytes.starts_with(&[0x00, 0x00, 0xFE, 0xFF]) {
        Some(UnsupportedKind::Utf32Be)
    } else if bytes.starts_with(&[0xFF, 0xFE]) {
        Some(UnsupportedKind::Utf16Le)
    } else if bytes.starts_with(&[0xFE, 0xFF]) {
        Some(UnsupportedKind::Utf16Be)
    } else {
        None
    }
}

/// Offset of the first `NUL` byte, if any.
///
/// `contains` scans 16 bytes at a time, so the common "no NUL" case stays
/// cheap; the byte-by-byte `position` only runs when a NUL exists.
fn find_nul(bytes: &[u8]) -> Option<usize> {
    if !bytes.contains(&0) {
        return None;
    }
    bytes.iter().position(|&byte| byte == 0)
}

/// The "binary data" error for a `NUL` at original offset `nul_offset`.
fn binary(nul_offset: usize) -> CodecError {
    CodecError::UnsupportedEncoding {
        kind: UnsupportedKind::Binary { nul_offset },
    }
}

/// Rewrites `\r\n` as `\n` and returns the text with its dominant line ending.
///
/// `body` must be valid UTF-8. `str::split` finds the line breaks with a
/// vectorised byte search, so a line-by-line copy costs about one memcpy.
fn normalize(body: &str) -> (String, LineEnding) {
    if !body.as_bytes().contains(&b'\r') {
        // Fast path: nothing to rewrite and at most one possible form, so a
        // single copy is enough (also the answer for a file without breaks).
        return (body.to_owned(), LineEnding::Lf);
    }

    let mut text = String::with_capacity(body.len());
    let mut lf = 0usize;
    let mut crlf = 0usize;
    let mut first = LineEnding::Lf;
    let mut seen = false;

    let mut pieces = body.split('\n').peekable();
    while let Some(piece) = pieces.next() {
        if pieces.peek().is_none() {
            // Last piece: no line break follows it.
            text.push_str(piece);
            break;
        }
        // A `\n` follows this piece, so a `\r` at its end was the first half
        // of a `\r\n`; any other `\r` stays in the content.
        let (content, crlf_here) = match piece.strip_suffix('\r') {
            Some(content) => (content, true),
            None => (piece, false),
        };
        text.push_str(content);
        text.push('\n');
        if crlf_here {
            crlf += 1;
        } else {
            lf += 1;
        }
        if !seen {
            first = if crlf_here {
                LineEnding::CrLf
            } else {
                LineEnding::Lf
            };
            seen = true;
        }
    }

    let dominant = if crlf > lf {
        LineEnding::CrLf
    } else if lf > crlf {
        LineEnding::Lf
    } else {
        // Tie (or no line break at all): the first form wins.
        first
    };
    (text, dominant)
}
