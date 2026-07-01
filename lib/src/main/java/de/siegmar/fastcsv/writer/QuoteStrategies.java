package de.siegmar.fastcsv.writer;

/// Provides some common [QuoteStrategy] implementations.
public enum QuoteStrategies implements QuoteStrategy {

    /// Enclose fields only if quoting is required (contains field separator, quote, CR, or LF).
    ///
    /// **Security note — CSV injection (formula injection):**
    /// When the generated CSV is opened in spreadsheet software (Microsoft Excel, LibreOffice Calc,
    /// Google Sheets, etc.), fields that begin with `=`, `+`, `-`, `@`, TAB (`\t`), or CR (`\r`)
    /// may be interpreted as formulas. This strategy does **not** quote or escape such fields.
    /// If the CSV contains data from untrusted sources that may be opened in a spreadsheet,
    /// use [#FORMULA_SAFE] instead.
    REQUIRED,

    /// Enclose any field with quotes regardless of its content (even empty and `null` fields).
    ALWAYS {
        @Override
        public boolean quoteNull(final int lineNo, final int fieldIdx) {
            return true;
        }

        @Override
        public boolean quoteEmpty(final int lineNo, final int fieldIdx) {
            return true;
        }

        @Override
        public boolean quoteValue(final int lineNo, final int fieldIdx, final String value) {
            return true;
        }
    },

    /// Enclose any field with quotes if it has content (is not empty or `null`).
    NON_EMPTY {
        @Override
        public boolean quoteValue(final int lineNo, final int fieldIdx, final String value) {
            return true;
        }
    },

    /// Enclose empty but not `null` fields to differentiate them.
    /// This is required for PostgreSQL CSV imports, for example.
    EMPTY {
        @Override
        public boolean quoteEmpty(final int lineNo, final int fieldIdx) {
            return true;
        }
    },

    /// Defend against CSV injection (also known as formula injection).
    ///
    /// When the generated CSV is opened in spreadsheet software (Microsoft Excel, LibreOffice Calc,
    /// Google Sheets, etc.), fields that begin with `=`, `+`, `-`, `@`, TAB (`\t`), or CR (`\r`)
    /// may be interpreted as formulas, allowing code execution or data exfiltration.
    ///
    /// This strategy forces quoting for any field whose first character is one of those formula-trigger
    /// prefixes, causing the spreadsheet application to treat the cell contents as plain text.
    /// All other fields are quoted only when structurally required (same as [#REQUIRED]).
    ///
    /// Use this strategy whenever the CSV output contains data from untrusted sources and the file
    /// may be opened in spreadsheet software.
    FORMULA_SAFE {
        // Characters recognised as formula triggers by common spreadsheet applications.
        private static final String FORMULA_TRIGGERS = "=+-@\t\r";

        @Override
        public boolean quoteValue(final int lineNo, final int fieldIdx, final String value) {
            // Force quoting when the field starts with a formula-trigger character.
            // When quoted, spreadsheet software treats the cell as a text value.
            return !value.isEmpty() && FORMULA_TRIGGERS.indexOf(value.charAt(0)) >= 0;
        }
    }

}
