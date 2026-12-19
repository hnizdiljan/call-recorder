package cz.hnizdil.callrecorder.recording

import android.content.Context
import android.net.Uri

/** Připojení k Android Auto; aplikace Android Auto ho hlásí veřejným poskytovatelem, bez oprávnění. */
class CarConnection(private val context: Context) {
    fun isConnected(): Boolean = runCatching {
        context.contentResolver.query(STATE, arrayOf(COLUMN), null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(COLUMN)
            column >= 0 && cursor.moveToFirst() && cursor.getInt(column) != NOT_CONNECTED
        }
    }.getOrNull() ?: false

    private companion object {
        val STATE: Uri = Uri.parse("content://androidx.car.app.connection")
        const val COLUMN = "CarConnectionState"
        const val NOT_CONNECTED = 0
    }
}
