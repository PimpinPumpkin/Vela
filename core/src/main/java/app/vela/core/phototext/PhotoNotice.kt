package app.vela.core.phototext

/**
 * Why a press of Translate cannot run yet: the pack that is missing ([packId], the text reader or a language), or no
 * pack for the photo's language at all, and then the languages there are ([covers]).
 */
data class PhotoNotice(val packId: String? = null, val covers: List<String> = emptyList())

object PhotoNotices {
    /**
     * The pack to offer for a photo most of which could not be read: the place's country writes in a script whose reader
     * comes with a language pack, and no installed pack brings that reader. Null when there is none.
     */
    fun unreadScript(manifest: OfflineAddonManifest, installedIds: Set<String>, countryLangs: List<String>, target: String): PhotoNotice? {
        val have = manifest.translators.filter { it.id in installedIds && it.readerFile != null }.flatMap { it.scripts }.toSet()
        val t = target.trim().lowercase().substringBefore('-').substringBefore('_')
        return countryLangs.mapNotNull { lang -> manifest.translators.firstOrNull { it.from == lang && it.to == t && it.readerFile != null } }
            .firstOrNull { pack -> pack.scripts.none { it in have } }
            ?.let { PhotoNotice(it.id) }
    }

    /**
     * What is missing for a photo in [script], or null when nothing is. [script] is null before the photo was read: then only
     * the text reader is asked for, since the language is known after reading.
     */
    fun missing(
        manifest: OfflineAddonManifest, installedIds: Set<String>, script: OfflineScript?, target: String, hint: LanguageHint = LanguageHint.NONE,
    ): PhotoNotice? {
        val covers = manifest.translators.map { it.label }.distinct()
        val reader = manifest.reader ?: return PhotoNotice(covers = covers)
        if (reader.id !in installedIds) return PhotoNotice(reader.id)
        if (script == null) return null
        if (OfflinePhotoPolicy.packFor(script, target, manifest.translators.filter { it.id in installedIds }, hint) != null) return null
        return OfflinePhotoPolicy.packFor(script, target, manifest.translators, hint)?.let { PhotoNotice(it.id) } ?: PhotoNotice(covers = covers)
    }
}
