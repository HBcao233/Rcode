use super::*;

const UTF8_BOM: &[u8] = &[0xEF, 0xBB, 0xBF];

fn format(bom: bool, line_ending: LineEnding) -> DocumentFormat {
    DocumentFormat { bom, line_ending }
}

// Test helper: fails the test if decoding unexpectedly errors.
#[allow(clippy::panic)]
fn decode_ok(bytes: &[u8]) -> DecodedText {
    match decode(bytes) {
        Ok(decoded) => decoded,
        Err(error) => panic!("decode failed: {error}"),
    }
}

#[test]
fn empty_file_round_trips() {
    let decoded = decode_ok(b"");
    assert_eq!(decoded.text, "");
    assert_eq!(decoded.format, DocumentFormat::new_file());
    assert_eq!(encode(&decoded.text, &decoded.format), b"");
}

#[test]
fn only_lf_newlines() {
    let decoded = decode_ok(b"\n\n\n");
    assert_eq!(decoded.text, "\n\n\n");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"\n\n\n");
}

#[test]
fn only_crlf_newlines() {
    let decoded = decode_ok(b"\r\n\r\n");
    assert_eq!(decoded.text, "\n\n");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"\r\n\r\n");
}

#[test]
fn crlf_is_normalized_and_restored() {
    let decoded = decode_ok(b"one\r\ntwo\r\n");
    assert_eq!(decoded.text, "one\ntwo\n");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"one\r\ntwo\r\n");
}

#[test]
fn no_trailing_newline_is_preserved() {
    let decoded = decode_ok(b"one\r\ntwo");
    assert_eq!(decoded.text, "one\ntwo");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"one\r\ntwo");
}

#[test]
fn bom_alone_is_kept() {
    let decoded = decode_ok(UTF8_BOM);
    assert_eq!(decoded.text, "");
    assert_eq!(decoded.format, format(true, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), UTF8_BOM);
}

#[test]
fn bom_with_lf_and_crlf() {
    let mut lf = UTF8_BOM.to_vec();
    lf.extend_from_slice(b"a\nb\n");
    let decoded = decode_ok(&lf);
    assert_eq!(decoded.text, "a\nb\n");
    assert_eq!(decoded.format, format(true, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), lf);

    let mut crlf = UTF8_BOM.to_vec();
    crlf.extend_from_slice(b"a\r\nb\r\n");
    let decoded = decode_ok(&crlf);
    assert_eq!(decoded.text, "a\nb\n");
    assert_eq!(decoded.format, format(true, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), crlf);
}

#[test]
fn only_the_first_bom_is_stripped() {
    let mut bytes = UTF8_BOM.to_vec();
    bytes.extend_from_slice(UTF8_BOM);
    bytes.extend_from_slice(b"x");
    let decoded = decode_ok(&bytes);
    assert_eq!(decoded.text, "\u{FEFF}x");
    assert_eq!(decoded.format, format(true, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), bytes);
}

#[test]
fn interior_u_feff_is_text() {
    let decoded = decode_ok("a\u{FEFF}b".as_bytes());
    assert_eq!(decoded.text, "a\u{FEFF}b");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(
        encode(&decoded.text, &decoded.format),
        "a\u{FEFF}b".as_bytes()
    );
}

#[test]
fn lone_cr_is_content() {
    let decoded = decode_ok(b"a\rb");
    assert_eq!(decoded.text, "a\rb");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"a\rb");

    let decoded = decode_ok(b"\r");
    assert_eq!(decoded.text, "\r");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"\r");
}

#[test]
fn cr_before_crlf_stays_content() {
    let decoded = decode_ok(b"a\r\r\nb");
    assert_eq!(decoded.text, "a\r\nb");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"a\r\r\nb");
}

#[test]
fn lf_cr_is_not_a_line_break() {
    let decoded = decode_ok(b"a\n\rb");
    assert_eq!(decoded.text, "a\n\rb");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"a\n\rb");
}

#[test]
fn unicode_line_separators_are_content() {
    let text = "a\u{2028}b\u{2029}c";
    let decoded = decode_ok(text.as_bytes());
    assert_eq!(decoded.text, text);
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), text.as_bytes());
}

#[test]
fn multibyte_characters_survive() {
    let text = "中文🙂\r\n日本語🚀\r\n";
    let decoded = decode_ok(text.as_bytes());
    assert_eq!(decoded.text, "中文🙂\n日本語🚀\n");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), text.as_bytes());
}

#[test]
fn mixed_newlines_use_the_dominant_form_when_saving() {
    // Two CRLF and one LF: CRLF wins, so saving changes the LF line.
    let decoded = decode_ok(b"a\r\nb\nc\r\n");
    assert_eq!(decoded.text, "a\nb\nc\n");
    assert_eq!(decoded.format, format(false, LineEnding::CrLf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"a\r\nb\r\nc\r\n");

    // Two LF and one CRLF: LF wins.
    let decoded = decode_ok(b"a\nb\r\nc\n");
    assert_eq!(decoded.text, "a\nb\nc\n");
    assert_eq!(decoded.format, format(false, LineEnding::Lf));
    assert_eq!(encode(&decoded.text, &decoded.format), b"a\nb\nc\n");
}

#[test]
fn dominant_ties_use_the_first_line_break() {
    let decoded = decode_ok(b"a\r\nb\n");
    assert_eq!(decoded.format.line_ending, LineEnding::CrLf);

    let decoded = decode_ok(b"a\nb\r\n");
    assert_eq!(decoded.format.line_ending, LineEnding::Lf);
}

#[test]
fn new_lines_use_the_document_line_ending() {
    let decoded = decode_ok(b"one\r\ntwo\r\n");
    // The user deleted the trailing newline and added a new line.
    assert_eq!(
        encode("one\ntwo\nthree", &decoded.format),
        b"one\r\ntwo\r\nthree"
    );

    // and an untitled document always uses `\n`.
    assert_eq!(encode("a\nb", &DocumentFormat::new_file()), b"a\nb");
}

#[test]
fn invalid_utf8_reports_the_original_byte_offset() {
    // Truncated CJK character at the very start.
    assert_eq!(
        decode(&[0xE4, 0xB8]),
        Err(CodecError::NotUtf8 { offset: 0 })
    );
    // Valid prefix, then an isolated continuation byte.
    assert_eq!(decode(b"ab\x80"), Err(CodecError::NotUtf8 { offset: 2 }));
    // The offset counts the BOM, which is part of the original input.
    let mut bytes = UTF8_BOM.to_vec();
    bytes.extend_from_slice(b"ab\xFF");
    assert_eq!(decode(&bytes), Err(CodecError::NotUtf8 { offset: 5 }));
}

#[test]
fn utf16_and_utf32_boms_are_reported() {
    assert_eq!(
        decode(&[0xFF, 0xFE, 0x41, 0x00]),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Utf16Le
        })
    );
    assert_eq!(
        decode(&[0xFE, 0xFF, 0x00, 0x41]),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Utf16Be
        })
    );
    assert_eq!(
        decode(&[0xFF, 0xFE, 0x00, 0x00, 0x41, 0x00, 0x00, 0x00]),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Utf32Le
        })
    );
    assert_eq!(
        decode(&[0x00, 0x00, 0xFE, 0xFF, 0x00, 0x00, 0x00, 0x41]),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Utf32Be
        })
    );
}

#[test]
fn nul_bytes_are_reported_as_binary() {
    assert_eq!(
        decode(b"a\0b"),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Binary { nul_offset: 1 }
        })
    );
    // The offset counts the BOM.
    let mut bytes = UTF8_BOM.to_vec();
    bytes.push(0);
    assert_eq!(
        decode(&bytes),
        Err(CodecError::UnsupportedEncoding {
            kind: UnsupportedKind::Binary { nul_offset: 3 }
        })
    );
}

#[test]
fn encode_into_appends_without_clearing() {
    let mut out = b"prefix".to_vec();
    encode_into("a\nb", &format(false, LineEnding::CrLf), &mut out);
    assert_eq!(out, b"prefixa\r\nb");

    let mut out = Vec::new();
    encode_into("", &format(true, LineEnding::CrLf), &mut out);
    assert_eq!(out, UTF8_BOM);
}

#[test]
fn encode_matches_encode_into() {
    let text = "a\nb\n\n中🙂";
    for line_ending in [LineEnding::Lf, LineEnding::CrLf] {
        for bom in [false, true] {
            let format = format(bom, line_ending);
            let mut out = Vec::new();
            encode_into(text, &format, &mut out);
            assert_eq!(encode(text, &format), out);
        }
    }
}

/// A6 fixtures (V4): a file whose line endings are uniform round-trips
/// byte for byte. Written as byte literals so Git's newline conversion
/// cannot touch them.
#[test]
fn a6_fixtures_round_trip() {
    let mut bom_lf = UTF8_BOM.to_vec();
    bom_lf.extend_from_slice(b"line one\nline two\n");
    let mut bom_crlf = UTF8_BOM.to_vec();
    bom_crlf.extend_from_slice(b"line one\r\nline two\r\n");
    let mut bom_emoji = UTF8_BOM.to_vec();
    bom_emoji.extend_from_slice("中文🙂\r\n日本語🚀\r\n".as_bytes());

    let fixtures: [(&str, &[u8]); 12] = [
        ("utf8_lf", b"line one\nline two\n"),
        ("utf8_crlf", b"line one\r\nline two\r\n"),
        ("bom_lf", &bom_lf),
        ("bom_crlf", &bom_crlf),
        ("bom_cjk_and_emoji", &bom_emoji),
        ("no_trailing_newline", b"line one\r\nline two"),
        ("empty", b""),
        ("only_lf", b"\n\n\n"),
        ("only_crlf", b"\r\n\r\n\r\n"),
        ("lone_cr", b"a\rb\r"),
        ("cjk_and_emoji", "中文🙂\r\n🙂🙂\r\n".as_bytes()),
        ("cr_before_crlf", b"a\r\r\nb\r\n"),
    ];
    for (name, bytes) in fixtures {
        let decoded = decode_ok(bytes);
        assert_eq!(
            encode(&decoded.text, &decoded.format),
            bytes,
            "fixture {name} did not round-trip"
        );
    }
}
