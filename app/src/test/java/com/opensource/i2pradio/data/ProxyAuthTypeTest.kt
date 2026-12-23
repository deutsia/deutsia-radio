package com.opensource.i2pradio.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ProxyAuthTypeTest {

    /** What the dropdowns of 1.8.1 showed, and so stored: none, Basic and Digest. */
    private val oldTexts = mapOf(
        "ar" to listOf("لا شيء", "أساسي", "ملخص"),
        "de" to listOf("Keine", "Basic", "Digest"),
        "en" to listOf("None", "Basic", "Digest"),
        "es" to listOf("Ninguno", "Basic", "Digest"),
        "fa" to listOf("هیچ", "پایه", "خلاصه"),
        "fr" to listOf("Aucun", "Basic", "Digest"),
        "hi" to listOf("कोई नहीं", "Basic", "Digest"),
        "it" to listOf("Nessuna", "Basic", "Digest"),
        "ja" to listOf("なし", "Basic", "Digest"),
        "ko" to listOf("없음", "기본", "다이제스트"),
        "my" to listOf("မရှိပါ", "အခြေခံ", "Digest"),
        "pt" to listOf("Nenhum", "Basic", "Digest"),
        "ru" to listOf("Нет", "Basic", "Digest"),
        "tr" to listOf("Yok", "Temel", "Özet"),
        "uk" to listOf("Немає", "Basic", "Digest"),
        "vi" to listOf("Không", "Cơ bản", "Tóm tắt"),
        "zh" to listOf("无", "基本", "摘要"),
    )

    @Test
    fun `old values of all languages are understood`() {
        assertEquals(17, oldTexts.size)
        for ((language, texts) in oldTexts) {
            // Settings stored the text as it was, the station editor in capitals.
            assertEquals(language, ProxyAuthType.entries, texts.map(ProxyAuthType::fromString))
            assertEquals(language, ProxyAuthType.entries, texts.map { ProxyAuthType.fromString(it.uppercase()) })
        }
    }

    @Test
    fun `stored names are read back`() {
        for (type in ProxyAuthType.entries) assertEquals(type, ProxyAuthType.fromString(type.name))
    }

    @Test
    fun `anything else is no login type`() {
        for (text in listOf(null, "", "NTLM")) assertEquals(ProxyAuthType.NONE, ProxyAuthType.fromString(text))
    }
}
