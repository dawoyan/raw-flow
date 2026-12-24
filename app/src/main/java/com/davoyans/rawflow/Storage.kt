package com.davoyans.rawflow

import android.app.Application
import androidx.room.*
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

@Entity(indices = [Index(value = ["sha256"], unique = true)])
data class Photo(@PrimaryKey(autoGenerate = true) val id: Long = 0, val sha256: String, val path: String, val importedAt: Long, val state: String = "Waiting", val outputUri: String? = null, val error: String? = null)
@Dao interface PhotoDao {
    @Query("SELECT * FROM Photo ORDER BY importedAt DESC") fun observe(): Flow<List<Photo>>
    @Query("SELECT * FROM Photo WHERE state IN ('Waiting', 'Optimizing') ORDER BY id LIMIT 1") suspend fun next(): Photo?
    @Query("SELECT * FROM Photo WHERE sha256 = :hash LIMIT 1") suspend fun byHash(hash: String): Photo?
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(photo: Photo): Long
    @Update suspend fun update(photo: Photo)
}
@Database(entities = [Photo::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() { abstract fun photos(): PhotoDao }
class RawFlowApp : Application() {
    val db by lazy { Room.databaseBuilder(this, AppDatabase::class.java, "rawflow.db").build() }
}

/** Streams without loading a full camera image into memory. */
fun copyAndHash(input: InputStream, destination: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    input.use { source -> destination.outputStream().use { target ->
        val buffer = ByteArray(64 * 1024)
        while (true) { val n = source.read(buffer); if (n < 0) break; digest.update(buffer, 0, n); target.write(buffer, 0, n) }
    } }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
