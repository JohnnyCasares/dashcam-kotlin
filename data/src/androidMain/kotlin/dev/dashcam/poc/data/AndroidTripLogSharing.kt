package dev.dashcam.poc.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.dashcam.poc.domain.Gpx
import dev.dashcam.poc.domain.TripLogSharing
import dev.dashcam.poc.domain.TripTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The chosen app can read the copy, and nothing else. */
class AndroidTripLogSharing(private val context: Context) : TripLogSharing {
    /** The only folder that the file provider in the manifest gives access to. */
    private val copies = File(context.cacheDir, "shared-trip-logs")

    override suspend fun share(track: TripTrack) {
        val copy = withContext(Dispatchers.IO) {
            deleteCopies()
            if (!copies.mkdirs()) throw IOException("Cannot create the folder for the copy")
            File(copies, nameOf(track)).apply { writeText(Gpx.write(track)) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.trip-logs", copy)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/gpx+xml")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Without it the flag above would not reach the chosen app.
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override suspend fun clear(): Unit = withContext(Dispatchers.IO) { deleteCopies() }

    private fun deleteCopies() {
        if (!copies.deleteRecursively()) throw IOException("Cannot delete the copies")
    }

    private fun nameOf(track: TripTrack): String {
        val start = Date(track.segments.first().first().timeMs)
        return "Colmena_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(start)}.gpx"
    }
}
