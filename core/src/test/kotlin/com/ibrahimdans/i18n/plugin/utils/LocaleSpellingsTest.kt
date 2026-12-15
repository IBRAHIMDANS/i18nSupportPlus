package com.ibrahimdans.i18n.plugin.utils

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LocaleSpellingsTest {

    @Test
    fun `an underscore and a dash spelling of one locale are grouped`() {
        assertEquals(listOf(listOf("zh-CN", "zh_CN")), LocaleSpellings.variants(listOf("en", "zh_CN", "zh-CN")))
    }

    @Test
    fun `a spelling differing by case only is grouped`() {
        assertEquals(listOf(listOf("pt-BR", "pt-br")), LocaleSpellings.variants(listOf("pt-br", "pt-BR", "fr")))
    }

    @Test
    fun `a language and one of its regions are two locales`() {
        assertEquals(emptyList<List<String>>(), LocaleSpellings.variants(listOf("zh", "zh-CN", "en", "en-GB")))
    }

    @Test
    fun `one label repeated by several files is a single spelling`() {
        assertEquals(emptyList<List<String>>(), LocaleSpellings.variants(listOf("en", "en", "fr")))
    }

    @Test
    fun `several groups come sorted by their first spelling`() {
        assertEquals(
            listOf(listOf("pt-BR", "pt_BR"), listOf("zh-CN", "zh_CN", "zh_cn")),
            LocaleSpellings.variants(listOf("zh_cn", "pt_BR", "zh-CN", "pt-BR", "zh_CN"))
        )
    }

    @Test
    fun `two spellings of one locale share the column most files use`() {
        assertEquals(
            mapOf("zh_CN" to "zh_CN", "zh-CN" to "zh_CN", "en" to "en"),
            LocaleSpellings.columns(listOf("zh_CN", "zh_CN", "zh-CN", "en")),
        )
    }

    @Test
    fun `a tie between two spellings goes to the first in sorted order`() {
        assertEquals(mapOf("zh_CN" to "zh-CN", "zh-CN" to "zh-CN"), LocaleSpellings.columns(listOf("zh_CN", "zh-CN")))
    }

    @Test
    fun `a language and one of its regions keep two columns`() {
        assertEquals(mapOf("zh" to "zh", "zh-CN" to "zh-CN"), LocaleSpellings.columns(listOf("zh", "zh-CN")))
    }

    @Test
    fun `same ignores case and the separator only`() {
        assertEquals(true, LocaleSpellings.same("zh_CN", "zh-cn"))
        assertEquals(false, LocaleSpellings.same("zh", "zh-CN"))
    }
}
