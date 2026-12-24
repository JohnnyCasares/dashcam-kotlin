package dev.dashcam.poc.data

import android.content.Context
import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.TripLogSharing
import dev.dashcam.poc.domain.TripTrack

class AndroidTripLogSharing(context: Context) : TripLogSharing {
    private val copies = SharedCopies(context, ending = ".gpx", type = "application/gpx+xml")

    override suspend fun share(track: TripTrack) =
        copies.share(track.segments.first().first().timeMs, Gpx.write(track))

    override suspend fun clear() = copies.clear()
}
