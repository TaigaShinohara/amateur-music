package com.taigashinohara.amateurmusic.data

/** Whether a stored URI still leads to a readable file right now. */
enum class UriState {
    EXISTS,

    /** Positively gone (file deleted / MediaStore row removed). */
    MISSING,

    /** Could not tell (permission lost, provider unavailable): never a
     *  reason to delete anything. */
    UNKNOWN,
}

/**
 * Housekeeping after a MediaStore scan: versions / inbox items whose file
 * has disappeared are dropped, and — so a restore onto a new device (where
 * MediaStore ids all differ) keeps lyrics, stars and bundling — a missing
 * file is re-pointed at a scanned file of the same name when there is one.
 *
 * The rules are deliberately conservative. Only a URI that is (a) absent
 * from this scan AND (b) positively reported [UriState.MISSING] by the
 * probe is touched. A file that merely moved to another folder (still
 * readable), a SAF grant that cannot be checked right now, a sample file —
 * all stay. The caller must also skip the whole cleanup when the scan
 * itself failed (an empty result from an error is not "everything is gone").
 */
object ScanCleanup {

    data class Plan(
        /** versionId -> the scanned URI it now lives at. */
        val relinkVersions: Map<String, String> = emptyMap(),
        /** pendingId -> the scanned URI it now lives at. */
        val relinkPending: Map<String, String> = emptyMap(),
        val removeVersionIds: Set<String> = emptySet(),
        val removePendingIds: Set<String> = emptySet(),
    ) {
        val isEmpty: Boolean
            get() = relinkVersions.isEmpty() && relinkPending.isEmpty() &&
                removeVersionIds.isEmpty() && removePendingIds.isEmpty()
    }

    fun plan(
        versions: List<SongVersion>,
        pending: List<PendingItem>,
        scanned: List<ScannedFile>,
        knownUris: Set<String>,
        probe: (String) -> UriState,
    ): Plan {
        val scannedUris = scanned.mapTo(HashSet()) { it.uri }
        // Scanned files nobody references yet are the relink candidates.
        val free = scanned.filter { it.uri !in knownUris }.toMutableList()

        fun relinkTarget(fileName: String, durationMs: Long): ScannedFile? {
            val hit = free.firstOrNull {
                it.fileName.equals(fileName, ignoreCase = true) &&
                    durationClose(it.durationMs, durationMs)
            }
            if (hit != null) free.remove(hit)
            return hit
        }

        val relinkV = linkedMapOf<String, String>()
        val relinkP = linkedMapOf<String, String>()
        val removeV = linkedSetOf<String>()
        val removeP = linkedSetOf<String>()

        for (v in versions) {
            if (v.id.startsWith(SampleData.SAMPLE_VERSION_PREFIX)) continue
            if (v.uri in scannedUris) continue
            if (probe(v.uri) != UriState.MISSING) continue
            val target = relinkTarget(v.fileName, v.durationMs)
            if (target != null) relinkV[v.id] = target.uri else removeV += v.id
        }
        for (p in pending) {
            if (p.id.startsWith(SampleData.SAMPLE_PENDING_PREFIX)) continue
            if (p.uri in scannedUris) continue
            if (probe(p.uri) != UriState.MISSING) continue
            val target = relinkTarget(p.fileName, p.durationMs)
            if (target != null) relinkP[p.id] = target.uri else removeP += p.id
        }
        return Plan(relinkV, relinkP, removeV, removeP)
    }

    private fun durationClose(a: Long, b: Long): Boolean =
        a <= 0L || b <= 0L || kotlin.math.abs(a - b) <= 1_500L
}
