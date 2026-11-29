package dev.kira.ui.designsystem.i18n

import dev.kira.ui.designsystem.resources.Res
import dev.kira.ui.designsystem.resources.app_name
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The English and Arabic string resources stay complete and consistent: the same keys, no blank values and the
 * same format placeholders, and every [KiraStrings] field has its resource.
 */
class KiraStringResourcesTest {
    private val resources = File("src/commonMain/composeResources")

    private fun load(folder: String): Map<String, String> {
        val file = File(resources, "$folder/strings.xml")
        assertTrue(file.isFile, "missing ${file.path}")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate { i ->
            val element = nodes.item(i) as Element
            element.getAttribute("name") to element.textContent
        }
    }

    private fun placeholders(text: String): List<String> =
        Regex("""%(\d+\$)?[sd]""").findAll(text).map { it.value }.sorted().toList()

    @Test fun englishAndArabicHaveTheSameNonBlankKeysAndPlaceholders() {
        val en = load("values")
        val ar = load("values-ar")
        assertEquals(en.keys - ar.keys, emptySet(), "keys missing in Arabic")
        assertEquals(ar.keys - en.keys, emptySet(), "keys missing in English")
        for ((key, value) in en) {
            assertTrue(value.isNotBlank(), "EN $key is blank")
            assertTrue(ar.getValue(key).isNotBlank(), "AR $key is blank")
            assertEquals(placeholders(value), placeholders(ar.getValue(key)), "placeholders differ for $key")
        }
    }

    @Test fun everyCatalogFieldHasAResource() {
        val en = load("values")
        for (field in KiraStrings.KeysOnly.allValues().keys) {
            val key = field.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()
            assertTrue(key in en, "no resource $key for KiraStrings.$field")
        }
    }

    @Test fun resourcesResolvePerLanguage() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ENGLISH)
            val english = runBlocking { getString(Res.string.app_name) }
            Locale.setDefault(Locale.forLanguageTag("ar"))
            val arabic = runBlocking { getString(Res.string.app_name) }
            assertEquals(load("values").getValue("app_name"), english)
            assertEquals(load("values-ar").getValue("app_name"), arabic)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
