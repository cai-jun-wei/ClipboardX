package com.clipboardx.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Mirrors the tests in `crates/clipboardx-core/src/inspector.rs`, plus extra edge cases. */
class InspectorTest {
    private fun sub(s: String) = Inspector.inspectText(s).subtype

    @Test
    fun detectsAllSmartSubtypesAndModernCssColors() {
        assertEquals(SmartSubtype.Color, sub("#3b82f6"))
        assertEquals("#3B82F6", Inspector.inspectText("#3b82f6").colorHex)
        assertEquals("#3B82F6", Inspector.inspectText("rgb(59, 130, 246)").colorHex)
        assertEquals(SmartSubtype.Color, sub("hsl(217, 91%, 60%)"))
        assertEquals(SmartSubtype.Color, sub("oklch(0.623 0.188 259.8)"))
        assertEquals(SmartSubtype.Url, sub("https://clipboardx.dev/docs?a=1"))
        assertEquals(SmartSubtype.Json, sub("{\"ok\":true}"))
        assertEquals(SmartSubtype.Timestamp, sub("1763831400000"))
        assertEquals(SmartSubtype.Jwt, sub("eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.sig_abc"))
        assertEquals(SmartSubtype.Code, sub("fn main() { let x = 1; }"))
        assertEquals("sql", Inspector.inspectText("select id, name from users where active = 1").detectedLang)
        assertEquals("toml", Inspector.inspectText("[package]\nname = \"clipboardx\"").detectedLang)
    }

    @Test
    fun rejectsHexHashesAndIdentifiersWhileAcceptingRealBase64() {
        assertEquals(SmartSubtype.Plain, sub("d41d8cd98f00b204e9800998ecf8427e"))
        assertEquals(SmartSubtype.Plain, sub("da39a3ee5e6b4b0d3255bfef95601890afd80709"))
        assertEquals(SmartSubtype.Plain, sub("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"))
        assertEquals(SmartSubtype.Plain, sub("ClipboardManagerConfigurationController"))
        assertEquals(SmartSubtype.Base64, sub("Q2xpcGJvYXJkWCBvZmZsaW5lIGVuY3J5cHRlZCBoaXN0b3J5"))
    }

    @Test
    fun colorVariants() {
        assertEquals("#AABBCC", Inspector.parseHexColorNormalized("#abc"))
        assertEquals("#AABBCC", Inspector.parseHexColorNormalized("#abcd"))
        assertEquals("#112233", Inspector.parseHexColorNormalized("#11223344"))
        assertEquals("#3B82F6", Inspector.parseHexColorNormalized("  #3b82f6; "))
        assertEquals("#FF0000", Inspector.parseHexColorNormalized("rgba(255 0 0 / 50%)"))
        assertEquals("#FF8000", Inspector.parseHexColorNormalized("rgb(100%, 50.2%, 0%)"))
        assertEquals("#00FF00", Inspector.parseHexColorNormalized("hsl(120deg 100% 50%)"))
        assertEquals("#00FF00", Inspector.parseHexColorNormalized("hsl(0.3333333333turn, 100%, 50%)"))
        assertNull(Inspector.parseHexColorNormalized("rgb(256, 0, 0)"))
        assertNull(Inspector.parseHexColorNormalized("hsl(10, 120%, 50%)"))
        assertNull(Inspector.parseHexColorNormalized("#ggg"))
        assertNull(Inspector.parseHexColorNormalized("#3b82f6\n#fff"))
        assertNull(Inspector.parseHexColorNormalized("oklch(1.5 0.1 20)"))
        assertEquals("#FFFFFF", Inspector.parseHexColorNormalized("oklch(100% 0 0)"))
        assertEquals("#000000", Inspector.parseHexColorNormalized("oklch(0 0 0)"))
    }

    @Test
    fun timestampBoundsAndUrls() {
        assertEquals(SmartSubtype.Timestamp, sub("1700000000"))
        assertEquals(SmartSubtype.Plain, sub("0999999999"))
        assertEquals(SmartSubtype.Plain, sub("12345"))
        assertEquals(SmartSubtype.Url, sub("HTTP://EXAMPLE.COM/x"))
        assertEquals(SmartSubtype.Plain, sub("http://a"))
        assertEquals(SmartSubtype.Plain, sub("https://example.com/a b"))
    }

    @Test
    fun jsonIsStrict() {
        assertEquals(SmartSubtype.Json, sub("[1, 2, {\"a\": null}]"))
        assertEquals(SmartSubtype.Plain, sub("{a: 1}"))
        assertEquals(SmartSubtype.Plain, sub("[1, 2,]"))
        assertEquals(SmartSubtype.Plain, sub("{\"a\":1} {\"b\":2}"))
        assertEquals(SmartSubtype.Plain, sub("['x']"))
    }

    @Test
    fun codeLanguages() {
        fun lang(s: String) = Inspector.inspectText(s).detectedLang
        assertEquals("shell", lang("git status"))
        assertEquals("shell", lang("#!/bin/sh\necho hi"))
        assertEquals("html", lang("<div>hi</div>"))
        assertEquals("rust", lang("impl Foo for Bar {}"))
        assertEquals("go", lang("package main"))
        assertEquals("cpp", lang("#include <stdio.h>"))
        assertEquals("java", lang("public class Foo {}"))
        assertEquals("python", lang("def f(x):\n    return x"))
        assertEquals("typescript", lang("const x = 1"))
        assertEquals("css", lang(".a {\n  color: red;\n}"))
        assertEquals("toml", lang("[server]\nport = 8080"))
        // A trailing newline is not an extra line (Rust `str::lines`).
        assertEquals(1, Inspector.rustLines("a\n").size)
        assertEquals(2, Inspector.rustLines("a\r\nb").size)
    }

    @Test
    fun base64AndDataUris() {
        assertEquals(SmartSubtype.Base64, sub("data:image/png;base64,iVBORw0KGgo="))
        assertEquals(SmartSubtype.Plain, sub("data:image/bmp;base64,AAAA"))
        // PNG magic bytes decode as binary.
        assertEquals(SmartSubtype.Base64, sub("iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"))
    }

    @Test
    fun emptyAndOversizedInputIsPlain() {
        assertEquals(SmartSubtype.Plain, sub("   \n "))
        assertEquals(SmartSubtype.Plain, sub("#" + "a".repeat(600_000)))
    }

    @Test
    fun stripsTrackingParams() {
        assertEquals(
            "https://x.com/p?id=7#top",
            Inspector.stripTrackingParams("https://x.com/p?utm_source=a&id=7&fbclid=z#top"),
        )
        assertEquals("https://x.com/p", Inspector.stripTrackingParams("https://x.com/p?utm_medium=b&spm=1"))
        assertEquals("https://x.com/p", Inspector.stripTrackingParams("https://x.com/p"))
    }

    @Test
    fun badgesMatchDesktop() {
        assertEquals("{}", SmartSubtype.Json.badge(ClipKind.Text))
        assertEquals("IMG", SmartSubtype.Plain.badge(ClipKind.Image))
        assertEquals("RTF", SmartSubtype.Url.badge(ClipKind.RichText))
    }
}
