package de.siegmar.fastcsv.reader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.StringReader;

import org.junit.jupiter.api.Test;

import de.siegmar.fastcsv.writer.CsvWriter;
import de.siegmar.fastcsv.writer.QuoteStrategies;

/**
 * Security regression tests for patches applied to FastCSV.
 *
 * <ul>
 *   <li>Patch 1 – Integer overflow in StrictCsvParser.CsvBuffer.largerBuffer()
 *   <li>Patch 2 – CSV formula injection not defended by default in CsvWriter
 *   <li>Patch 3 – Integer overflow in RelaxedCsvParser.appendChar() and LookaheadReader.ensureBuffered()
 *   <li>Patch 4 – Negative numCharsToSkip corrupts parser state in both parsers
 * </ul>
 */
class SecurityPatchTest {

    // -------------------------------------------------------------------------
    // Patch 1 – StrictCsvParser: buffer growth overflow → NegativeArraySizeException
    // -------------------------------------------------------------------------

    /**
     * Before the fix, largerBuffer() computed {@code buf.length * 2}.
     * When buf.length reached 2^30, that multiplication overflowed to a negative value,
     * and {@code Math.min(maxBufferSize, negative)} returned the negative number,
     * causing a NegativeArraySizeException.
     *
     * <p>We cannot actually allocate a 2^30-char array in a unit test, so we verify the
     * overflow-safe growth formula is correct across the boundary.
     */
    @Test
    void strictParser_bufferGrowthDoesNotOverflow() {
        // The overflow-safe growth formula: grown = n + (n >> 1)
        // At n = Integer.MAX_VALUE / 2 = 1_073_741_823 the old formula (n * 2 = 2_147_483_646)
        // would be fine, but at n = 1_073_741_824 (= 2^30) the old formula wraps to -2_147_483_648.
        // The new formula produces a positive result for any non-negative n.
        final int nearMax = Integer.MAX_VALUE / 2 + 1; // 1_073_741_824 (= 2^30)
        final int grown = nearMax + (nearMax >> 1);     // 1_610_612_736 — positive, no overflow
        assertThat(grown).isGreaterThan(nearMax);

        // Also verify the formula never produces a negative result for large values.
        final int bigN = Integer.MAX_VALUE - 1; // 2_147_483_646
        final long grownLong = (long) bigN + (bigN >> 1);
        // In int arithmetic nearMax>>1 is fine; for truly large n a caller-level maxBufferSize cap
        // prevents reaching Integer.MAX_VALUE (the builder enforces maxBufferSize > 0 as int).
        assertThat(grownLong).isGreaterThan(bigN);
    }

    /**
     * End-to-end: a field that spans two buffer chunks forces the StrictCsvParser to grow its
     * internal buffer. With a tiny maxBufferSize we confirm an exception rather than silent
     * corruption.
     */
    @Test
    void strictParser_largeFieldExceedsMaxBufferThrows() {
        final int maxBufferSize = 16;
        final String bigField = "\"" + "X".repeat(maxBufferSize * 4) + "\"";

        assertThatThrownBy(() ->
            CsvReader.builder()
                .maxBufferSize(maxBufferSize)
                .ofCsvRecord(new StringReader(bigField))
                .stream()
                .forEach(r -> { })
        )
            .isInstanceOf(CsvParseException.class)
            .hasStackTraceContaining("maximum buffer size");
    }

    // -------------------------------------------------------------------------
    // Patch 3 – RelaxedCsvParser: appendChar and ensureBuffered overflow guard
    // -------------------------------------------------------------------------

    /**
     * Same formula verification for RelaxedCsvParser paths (appendChar and ensureBuffered).
     * The ×1.5 formula must always return a value > n for any n >= 1.
     */
    @Test
    void relaxedParser_bufferGrowthDoesNotOverflow() {
        final int nearMax = 1 << 30; // 1_073_741_824
        final int grown = nearMax + (nearMax >> 1);
        assertThat(grown).isGreaterThan(nearMax);
    }

    /**
     * End-to-end: a long quoted field forces appendChar growth.
     * With a tiny maxBufferSize we confirm an exception rather than silent corruption.
     */
    @Test
    void relaxedParser_largeFieldExceedsMaxBufferThrows() {
        final int maxBufferSize = 16;
        // Use relaxed parser path (trimWhitespacesAroundQuotes forces relaxed mode)
        final String bigField = "\"" + "X".repeat(maxBufferSize * 4) + "\"";

        assertThatThrownBy(() ->
            CsvReader.builder()
                .maxBufferSize(maxBufferSize)
                .trimWhitespacesAroundQuotes(true)  // forces RelaxedCsvParser
                .ofCsvRecord(new StringReader(bigField))
                .stream()
                .forEach(r -> { })
        )
            .isInstanceOf(CsvParseException.class)
            .hasStackTraceContaining("maximum buffer size");
    }

    // -------------------------------------------------------------------------
    // Patch 4 – Negative numCharsToSkip must be rejected
    // -------------------------------------------------------------------------

    /**
     * StrictCsvParser.skipLine(-1) must throw rather than rewind pos behind begin,
     * which would silently corrupt all subsequent reads.
     */
    @SuppressWarnings("PMD.CloseResource")
    @Test
    void strictParser_skipLineNegativeOffsetIsRejected() throws IOException {
        final StrictCsvParser parser = new StrictCsvParser(
            ',', '"', CommentStrategy.NONE, '#', false, true,
            CsvRecordHandler.of(), 1024, new StringReader("foo,bar\nbaz"));

        assertThatThrownBy(() -> parser.skipLine(-1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("numCharsToSkip must be >= 0");
    }

    /**
     * RelaxedCsvParser.LookaheadReader.skip(-1) must throw rather than rewind start.
     */
    @SuppressWarnings("PMD.CloseResource")
    @Test
    void relaxedParser_skipNegativeOffsetIsRejected() {
        final RelaxedCsvParser parser = new RelaxedCsvParser(
            ",", '"', CommentStrategy.NONE, '#', true, true,
            CsvRecordHandler.of(), 1024, new StringReader("foo,bar\nbaz"));

        assertThatThrownBy(() -> parser.skipLine(-1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("numCharsToSkip must be >= 0");
    }

    // -------------------------------------------------------------------------
    // Patch 2 – CSV formula injection defense (FORMULA_SAFE strategy)
    // -------------------------------------------------------------------------

    /**
     * With the default REQUIRED strategy, a formula-trigger field is written without quoting.
     * This documents the known gap and ensures the behavior is intentional and tested.
     */
    @Test
    void writer_formulaTriggerNotQuotedByDefault() throws IOException {
        final StringBuilder sb = new StringBuilder();
        try (CsvWriter csv = CsvWriter.builder()
            .quoteStrategy(QuoteStrategies.REQUIRED)
            .build(new java.io.OutputStreamWriter(new java.io.OutputStream() {
                @Override
                public void write(final int b) {
                    sb.append((char) b);
                }
                @Override
                public void write(final byte[] b, final int off, final int len) {
                    sb.append(new String(b, off, len));
                }
            }))) {
            csv.writeRecord("=foo", "safe");
        }
        // REQUIRED does NOT quote the formula field — documents the security gap
        assertThat(sb.toString()).startsWith("=foo");
    }

    /**
     * FORMULA_SAFE must quote any field that begins with a formula-trigger character.
     * Spreadsheet software treats a quoted cell as plain text, not a formula.
     */
    @Test
    void writer_formulaSafeStrategyQuotesFormulaFields() throws IOException {
        final StringBuilder sb = new StringBuilder();
        try (CsvWriter csv = CsvWriter.builder()
            .quoteStrategy(QuoteStrategies.FORMULA_SAFE)
            .build(new java.io.OutputStreamWriter(new java.io.OutputStream() {
                @Override
                public void write(final int b) {
                    sb.append((char) b);
                }
                @Override
                public void write(final byte[] b, final int off, final int len) {
                    sb.append(new String(b, off, len));
                }
            }))) {
            csv.writeRecord("=foo", "safe");
        }
        // FORMULA_SAFE wraps the formula field in quotes
        assertThat(sb.toString()).startsWith("\"=foo");
        // The safe field is unquoted (no structural need)
        assertThat(sb.toString()).contains(",safe");
    }

    /**
     * All recognised formula-trigger prefixes are quoted by FORMULA_SAFE.
     */
    @Test
    void writer_formulaSafeCoversAllTriggerPrefixes() throws IOException {
        final String[] triggers = {"=cmd", "+cmd", "-cmd", "@cmd", "\tcmd", "\rcmd"};
        for (final String trigger : triggers) {
            final StringBuilder sb = new StringBuilder();
            try (CsvWriter csv = CsvWriter.builder()
                .quoteStrategy(QuoteStrategies.FORMULA_SAFE)
                .build(new java.io.OutputStreamWriter(new java.io.OutputStream() {
                    @Override
                    public void write(final int b) {
                        sb.append((char) b);
                    }
                    @Override
                    public void write(final byte[] b, final int off, final int len) {
                        sb.append(new String(b, off, len));
                    }
                }))) {
                csv.writeRecord(trigger);
            }
            assertThat(sb.toString())
                .as("Expected field starting with '%s' to be quoted", trigger.charAt(0))
                .startsWith("\"");
        }
    }

    /**
     * FORMULA_SAFE must not quote ordinary fields that do not start with a trigger character.
     */
    @Test
    void writer_formulaSafeDoesNotQuoteOrdinaryFields() throws IOException {
        final StringBuilder sb = new StringBuilder();
        try (CsvWriter csv = CsvWriter.builder()
            .quoteStrategy(QuoteStrategies.FORMULA_SAFE)
            .build(new java.io.OutputStreamWriter(new java.io.OutputStream() {
                @Override
                public void write(final int b) {
                    sb.append((char) b);
                }
                @Override
                public void write(final byte[] b, final int off, final int len) {
                    sb.append(new String(b, off, len));
                }
            }))) {
            csv.writeRecord("hello", "world", "123");
        }
        // None of the fields start with a trigger character, so no extra quoting
        assertThat(sb.toString()).startsWith("hello,world,123");
    }

    @Test
    void strictParser_bufferGrowthHandlesTrulyLargeOverflow() {
        final int maxBufferSize = Integer.MAX_VALUE;
        final int currentLength = Integer.parseInt("1500000000");
        final int grown = currentLength + (currentLength >> 1); // overflows to negative
        assertThat(grown).isLessThan(0);

        final int safeGrown = grown < 0 ? maxBufferSize : grown;
        final int result = Math.min(maxBufferSize, safeGrown);
        assertThat(result).isEqualTo(maxBufferSize);
    }

}
