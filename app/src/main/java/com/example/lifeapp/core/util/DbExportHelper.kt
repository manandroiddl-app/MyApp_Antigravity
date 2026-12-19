package com.example.lifeapp.core.util

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import com.example.lifeapp.data.local.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

object DbExportHelper {

    suspend fun exportDatabaseToExternalStorage(
        context: Context,
        database: AppDatabase
    ): String = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        try {
            // 1. 強制把 Room 的 WAL 數據 checkpoint 寫回主 .db 檔
            var busy = 0
            database.openHelper.writableDatabase.query(
                SimpleSQLiteQuery("PRAGMA wal_checkpoint(FULL);")
            ).use { cursor ->
                if (cursor.moveToFirst()) {
                    busy = cursor.getInt(0)
                    val logPages = cursor.getInt(1)
                    val checkpointed = cursor.getInt(2)
                    Log.d(
                        "DbExport",
                        "WAL Checkpoint result: busy=$busy, log=$logPages, checkpointed=$checkpointed"
                    )
                }
            }

            // 2. 取得原 Room 數據庫檔案路徑
            val dbName = database.openHelper.databaseName
                ?: return@withContext "失敗：找不到數據庫名稱"
            val dbFile = appContext.getDatabasePath(dbName)

            if (!dbFile.exists()) {
                return@withContext "失敗：找不到數據庫檔案 $dbName"
            }

            // 3. 定義外置儲存路徑：Android/data/com.example.lifeapp/files/
            val exportDir = appContext.getExternalFilesDir(null)
                ?: return@withContext "失敗：無法存取外部儲存空間"
            if (!exportDir.exists() && !exportDir.mkdirs()) {
                return@withContext "失敗：無法建立匯出資料夾"
            }

            val exportFile = File(exportDir, "${dbName}_export.db")
            val tempFile = File(exportDir, "${dbName}_export.tmp")

            // 4. 先寫入暫存檔再替換，避免中途失敗留下損壞的檔案
            try {
                FileInputStream(dbFile).use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                }
                if (exportFile.exists() && !exportFile.delete()) {
                    return@withContext "失敗：無法覆蓋舊的匯出檔案"
                }
                if (!tempFile.renameTo(exportFile)) {
                    return@withContext "失敗：無法完成匯出檔案寫入"
                }
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }

            Log.d("DbExport", "DB 成功導出至: ${exportFile.absolutePath}")
            val warning = if (busy != 0) "\n⚠️ 注意：WAL checkpoint 忙碌中，資料可能不是最新" else ""
            "成功導出至:\n${exportFile.absolutePath}$warning"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("DbExport", "Export DB error", e)
            "導出失敗: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
    }
}
