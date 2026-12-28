package dev.dashcam.poc.data

import android.content.Context
import dev.dashcam.poc.domain.ImpactLogSharing

class AndroidImpactLogSharing(context: Context) : ImpactLogSharing {
    private val copies = SharedCopies(context, ending = "_impact_test.csv", type = "text/csv")

    override suspend fun share(tripId: Long, log: String) =
        // A trip is named after the time it started.
        copies.share(tripId, log)

    override suspend fun clear() = copies.clear()
}
