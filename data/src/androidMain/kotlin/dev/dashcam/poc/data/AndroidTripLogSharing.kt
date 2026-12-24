package dev.dashcam.poc.data

import android.content.Context
import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.TripLogSharing
import dev.dashcam.poc.domain.TripTrack

class AndroidTripLogSharing(context: Context) : TripLogSharing {
    private val copies = SharedCopies(context)

    override suspend fun share(track: TripTrack) =
        copies.share(track.segments.first().first().timeMs, ".gpx", "application/gpx+xml", Gpx.write(track))

    override suspend fun clear() = copies.clear()
}
