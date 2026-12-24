package dev.dashcam.poc.data

import android.content.Context
import dev.dashcam.poc.domain.PhoneLogSharing

class AndroidPhoneLogSharing(context: Context) : PhoneLogSharing {
    private val copies = SharedCopies(context, ending = "_battery_and_heat.csv", type = "text/csv")

    override suspend fun share(tripId: Long, csv: String) =
        // A trip is named after the time it started.
        copies.share(tripId, csv)

    override suspend fun clear() = copies.clear()
}
