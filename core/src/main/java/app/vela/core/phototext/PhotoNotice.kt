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
        // The pack into English: a reader of another language is asked for the one from English on the next press.
        return countryLangs.filter { it != OfflinePhotoPolicy.targetOf(target) }
            .mapNotNull { lang -> manifest.translators.firstOrNull { it.from == lang && it.to == "en" && it.readerFile != null } }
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
        val covers = manifest.translators.filter { it.to == "en" }.map { it.label }.distinct()
        val reader = manifest.reader ?: return PhotoNotice(covers = covers)
        if (reader.id !in installedIds) return PhotoNotice(reader.id)
        if (script == null) return null
        val installed = manifest.translators.filter { it.id in installedIds }
        if (OfflinePhotoPolicy.route(script, target, installed, hint, manifest.translators) != null) return null
        val needed = OfflinePhotoPolicy.route(script, target, manifest.translators, hint).orEmpty()
        return needed.firstOrNull { it.id !in installedIds }?.let { PhotoNotice(it.id) } ?: PhotoNotice(covers = covers)
    }
}
