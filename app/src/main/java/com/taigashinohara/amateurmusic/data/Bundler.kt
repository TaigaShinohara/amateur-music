package com.taigashinohara.amateurmusic.data

/**
 * File-name / metadata based bundling (SPEC_v1). This is classification, not
 * evaluation: when the bundler cannot decide, the file goes to 入れる instead
 * of being bundled on a guess.
 */
object Bundler {

    sealed interface Decision {
        data class ToSong(val songId: String, val label: String) : Decision
        data class NewSong(val title: String, val baseKey: String, val label: String) : Decision
        data object Uncertain : Decision
    }

    private val versionToken = Regex(
        """(?i)(?:[ _\-(\[]+|^)v(?:er)?\.?\s*(\d+)[)\]]?|[ _\-]+\((\d+)\)|[ _\-]+(\d+)$"""
    )
    private val meaningless = Regex(
        """(?i)^(audio|untitled|track|recording|record|voice|memo|song|music)?[ _\-]?\d*$"""
    )

    /** Strip extension and any version token, then normalize for comparison. */
    fun baseKey(rawName: String): String {
        var s = rawName.substringBeforeLast('.', rawName)
        s = versionToken.replace(s, "")
        return s.trim().trimEnd('_', '-', ' ').lowercase().replace(Regex("""\s+"""), " ")
    }

    /** Clean a human-readable title (e.g. from MediaStore TITLE) by stripping
     *  version suffixes like `_v1`, `-v2`, ` v1`, `(1)` without clobbering
     *  dots that belong to the title itself. */
    fun cleanTitle(rawTitle: String): String {
        val cleaned = versionToken.replace(rawTitle.trim(), "")
            .trim()
            .trimEnd('_', '-', ' ')
        return cleaned.ifEmpty { rawTitle.trim() }
    }

    /** Human title from a file name: base key with its original casing kept. */
    fun displayTitle(rawName: String): String {
        val withoutExt = rawName.substringBeforeLast('.', rawName)
        return cleanTitle(withoutExt).ifEmpty { rawName }
    }

    /** Explicit version number written in the file name, if any (v2, (3), _2). */
    fun explicitVersion(rawName: String): Int? {
        val s = rawName.substringBeforeLast('.', rawName)
        val m = versionToken.find(s) ?: return null
        return m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
    }

    private fun nextLabel(existing: List<SongVersion>, fileName: String): String {
        val used = existing.mapNotNull { v ->
            Regex("""\d+""").find(v.label)?.value?.toIntOrNull()
        }
        val explicit = explicitVersion(fileName)
        val n = when {
            explicit != null && explicit !in used -> explicit
            used.isEmpty() -> 1
            else -> (used.maxOrNull() ?: 0) + 1
        }
        return "v$n"
    }

    /** MediaStore reports a missing artist as "<unknown>"; blank and that
     *  placeholder both mean "no artist". */
    fun normalizeArtist(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty() || t.equals("<unknown>", ignoreCase = true)) return null
        return t.lowercase()
    }

    /**
     * True when [file] names an artist and the song's existing versions
     * name only other artists. Commercial music in the Music folder often
     * shares titles across artists ("Intro", "Home"); an exact title match
     * alone must not glue two artists' tracks into one song. A song whose
     * versions carry no artist at all (self-made files, versions imported
     * before artists were recorded) gives nothing to contradict, so the
     * existing title/name rules still apply there.
     */
    fun artistConflicts(file: ScannedFile, versions: List<SongVersion>): Boolean {
        val fileArtist = normalizeArtist(file.artist) ?: return false
        val known = versions.mapNotNull { normalizeArtist(it.artist) }
        if (known.isEmpty()) return false
        return fileArtist !in known
    }

    fun decide(file: ScannedFile, library: List<SongWithVersions>): Decision {
        val key = baseKey(file.fileName)
        // 1) Metadata title matches an existing song exactly.
        val metaTitle = file.titleMeta?.trim()?.takeIf { it.isNotEmpty() }
        if (metaTitle != null) {
            val byMeta = library.firstOrNull {
                it.song.title.equals(metaTitle, ignoreCase = true) || it.song.baseKey == baseKey(metaTitle)
            }
            if (byMeta != null) {
                // Same title, different artist: do not guess — 入れる.
                if (artistConflicts(file, byMeta.versions)) return Decision.Uncertain
                return Decision.ToSong(byMeta.song.id, nextLabel(byMeta.versions, file.fileName))
            }
        }
        // 2) File-name base matches an existing song's base key.
        if (key.isNotEmpty()) {
            val byName = library.firstOrNull { it.song.baseKey == key }
            if (byName != null) {
                if (artistConflicts(file, byName.versions)) return Decision.Uncertain
                return Decision.ToSong(byName.song.id, nextLabel(byName.versions, file.fileName))
            }
        }
        // 3) No usable name at all -> do not guess; send to 入れる.
        if (key.isEmpty() || meaningless.matches(key.replace(" ", "")) || key.all { it.isDigit() }) {
            return Decision.Uncertain
        }
        // 4) A real, new name -> a new song on the shelf.
        // MediaStore TITLE often mirrors the filename without extension (e.g.
        // "Midnight_Neon_v1"), so strip version suffixes from candidate titles too.
        val cleanMeta = metaTitle?.let { cleanTitle(it) }?.takeIf { it.isNotEmpty() }
        val title = cleanMeta ?: displayTitle(file.fileName)
        return Decision.NewSong(title, key, nextLabel(emptyList(), file.fileName))
    }
}
