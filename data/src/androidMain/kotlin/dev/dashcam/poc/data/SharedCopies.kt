package dev.dashcam.poc.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** At most one copy of a log at a time. The app that the user chooses can read it, and nothing else. */
internal class SharedCopies(private val context: Context) {
    /** The only folder that the file provider in the manifest gives access to. */
    private val copies = File(context.cacheDir, "shared-trip-logs")

    /** [ending] of the name, which begins with the time of the trip. */
    suspend fun share(startMs: Long, ending: String, type: String, text: String) {
        val copy = withContext(Dispatchers.IO) {
            deleteAll()
            if (!copies.mkdirs()) throw IOException("Cannot create the folder for the copy")
            val start = SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(Date(startMs))
            File(copies, "Colmena_$start$ending").apply { writeText(text) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.trip-logs", copy)
        val send = Intent(Intent.ACTION_SEND)
            .setType(type)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Without it the flag above would not reach the chosen app.
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) { deleteAll() }

    private fun deleteAll() {
        if (!copies.deleteRecursively()) throw IOException("Cannot delete the copies")
    }
}
