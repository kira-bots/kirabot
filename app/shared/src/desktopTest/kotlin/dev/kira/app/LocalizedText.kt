package dev.kira.app

import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import java.util.Locale

/** Resolves [resource] from the compose string resources for [languageTag] ("en" or "ar"). */
internal fun localizedText(resource: StringResource, languageTag: String = "en"): String = synchronized(Locale::class.java) {
    val previous = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag(languageTag))
    try {
        runBlocking { getString(resource) }
    } finally {
        Locale.setDefault(previous)
    }
}
