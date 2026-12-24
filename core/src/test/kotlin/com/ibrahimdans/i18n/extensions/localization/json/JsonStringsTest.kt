package com.ibrahimdans.i18n.extensions.localization.json

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JsonStringsTest {

    @Test
    fun `quotes, backslashes and line breaks are escaped, the rest is kept`() {
        assertEquals("\"line\\nbreak \\\\ \\\"q\\\" é\"", JsonStrings.quote("line\nbreak \\ \"q\" é"))
    }
}
