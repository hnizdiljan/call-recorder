package cz.hnizdil.callrecorder.backup

import java.io.File

class BackupInventory(val data: List<DriveFile>, val audio: List<DriveFile>)

interface RestoreSource {
    suspend fun inventory(token: String): BackupInventory
    suspend fun readText(token: String, id: String): String
    suspend fun download(token: String, id: String, file: File)
}
