package com.davoyans.rawflow

import android.app.Application
import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

@Entity(indices = [Index(value = ["sha256"], unique = true)])
data class Photo(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sha256: String,
    val path: String,
    val importedAt: Long,
    val state: String = "Waiting",
    val outputUri: String? = null,
    val error: String? = null,
    @ColumnInfo(defaultValue = "''") val name: String = "",
    @ColumnInfo(defaultValue = "'image/jpeg'") val mime: String = "image/jpeg",
    @ColumnInfo(defaultValue = "0") val width: Int = 0,
    @ColumnInfo(defaultValue = "0") val height: Int = 0,
    @ColumnInfo(defaultValue = "0") val capturedAt: Long = 0,
    @ColumnInfo(defaultValue = "'Natural'") val style: String = "Natural",
    @ColumnInfo(defaultValue = "4096") val maxEdge: Int = 4096,
    @ColumnInfo(defaultValue = "0") val progress: Int = 0,
    @ColumnInfo(defaultValue = "''") val analysis: String = "",
    @ColumnInfo(defaultValue = "0") val revision: Int = 0,
    @ColumnInfo(defaultValue = "100") val strength: Int = 100,
    /** Slider positions set by hand; "" lets the style decide, NO_EDITS means all zero. */
    @ColumnInfo(defaultValue = "''") val edits: String = "",
    /** AppliedEdits of the current output. */
    @ColumnInfo(defaultValue = "''") val applied: String = "",
    /** Gallery file to replace with the result, or "" to save a copy. */
    @ColumnInfo(defaultValue = "''") val replaces: String = "",
    @ColumnInfo(defaultValue = "''") val tags: String = "",
    /** 0 = needs tagging, -1 = edited by the user, positive = automatic version. */
    @ColumnInfo(defaultValue = "0") val tagsVersion: Int = 0
) {
    val displayName: String get() = name.ifBlank { "Photo $id" }
    val active: Boolean get() = state == "Waiting" || state == "Optimizing"
}

@Dao
interface PhotoDao {
    @Query("SELECT * FROM Photo ORDER BY CASE WHEN capturedAt > 0 THEN capturedAt ELSE importedAt END DESC, id DESC") fun observe(): Flow<List<Photo>>
    @Query("SELECT * FROM Photo WHERE state IN ('Waiting', 'Optimizing') ORDER BY id LIMIT 1") suspend fun next(): Photo?
    @Query("SELECT * FROM Photo WHERE id = :id") suspend fun byId(id: Long): Photo?
    @Query("SELECT * FROM Photo WHERE sha256 = :hash LIMIT 1") suspend fun byHash(hash: String): Photo?
    @Query("SELECT path FROM Photo") suspend fun paths(): List<String>
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun insert(photo: Photo): Long
    @Update suspend fun update(photo: Photo)
    @Query("UPDATE Photo SET state = 'Optimizing', progress = :progress, error = NULL WHERE id = :id AND revision = :revision AND state IN ('Waiting', 'Optimizing')")
    suspend fun markActive(id: Long, revision: Int, progress: Int): Int
    @Query("UPDATE Photo SET outputUri = :uri WHERE id = :id AND revision = :revision AND state = 'Optimizing'")
    suspend fun reserveOutput(id: Long, revision: Int, uri: String): Int
    @Query("UPDATE Photo SET state = 'Ready', progress = 100, outputUri = :uri, analysis = :analysis, applied = :applied, error = NULL WHERE id = :id AND revision = :revision AND state = 'Optimizing'")
    suspend fun complete(id: Long, revision: Int, uri: String, analysis: String, applied: String = ""): Int
    @Query("UPDATE Photo SET state = 'Failed', progress = 0, outputUri = NULL, error = :error WHERE id = :id AND revision = :revision AND state IN ('Waiting', 'Optimizing')")
    suspend fun fail(id: Long, revision: Int, error: String): Int
    @Query("UPDATE Photo SET state = 'Waiting', progress = 0, outputUri = NULL WHERE id = :id AND revision = :revision AND state = 'Optimizing'")
    suspend fun defer(id: Long, revision: Int): Int
    @Query("UPDATE Photo SET state = 'Cancelled', progress = 0, error = NULL WHERE id = :id AND state IN ('Waiting', 'Optimizing')")
    suspend fun cancel(id: Long): Int
    @Query("UPDATE Photo SET state = 'Cancelled', progress = 0, error = NULL WHERE state IN ('Waiting', 'Optimizing')")
    suspend fun cancelAll(): Int
    @Query("UPDATE Photo SET outputUri = NULL WHERE id = :id AND revision = :revision AND state = 'Cancelled'")
    suspend fun clearCancelledOutput(id: Long, revision: Int): Int
    @Query("UPDATE Photo SET state = 'Waiting', revision = revision + 1, progress = 0, error = NULL, outputUri = NULL, analysis = '', applied = '', edits = :edits, replaces = :replaces, style = :style, maxEdge = :maxEdge, strength = :strength WHERE id = :id AND state IN ('Failed', 'Cancelled', 'Ready') AND (state != 'Cancelled' OR outputUri IS NULL)")
    suspend fun requeue(id: Long, style: String, maxEdge: Int, strength: Int = 100, edits: String = "", replaces: String = ""): Int
    /** Changes the look of a photo that is still in the queue; sliders set by hand stay. */
    @Query("UPDATE Photo SET style = :style, strength = :strength WHERE id = :id AND state = 'Waiting' AND edits = ''")
    suspend fun restyle(id: Long, style: String, strength: Int): Int
    @Query("UPDATE Photo SET state = 'Removing' WHERE id = :id AND state IN ('Ready', 'Failed', 'Cancelled') AND (state != 'Cancelled' OR outputUri IS NULL)")
    suspend fun beginRemove(id: Long): Int
    @Query("DELETE FROM Photo WHERE id = :id AND state = 'Removing'")
    suspend fun finishRemove(id: Long): Int
    @Query("SELECT * FROM Photo WHERE state = 'Removing'")
    suspend fun pendingRemovals(): List<Photo>
    @Query("UPDATE Photo SET state = 'Failed', error = :error WHERE id = :id AND state = 'Removing'")
    suspend fun removalFailed(id: Long, error: String): Int
    @Query("UPDATE Photo SET name = :name WHERE id = :id") suspend fun rename(id: Long, name: String)
    @Query("SELECT * FROM Photo WHERE tagsVersion = 0 AND state != 'Removing' ORDER BY id") suspend fun untagged(): List<Photo>
    @Query("UPDATE Photo SET tags = :tags, tagsVersion = 1 WHERE id = :id AND tagsVersion = 0") suspend fun setAutomaticTags(id: Long, tags: String): Int
    @Query("UPDATE Photo SET tags = :tags, tagsVersion = -1 WHERE id = :id") suspend fun setManualTags(id: Long, tags: String): Int
    @Query("SELECT * FROM Photo WHERE state = 'Cancelled' AND outputUri IS NOT NULL")
    suspend fun cancelledWithOutput(): List<Photo>
}

@Entity
data class StackJob(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val referenceId: Long,
    val otherIds: String,
    val createdAt: Long,
    val strength: Int,
    val protectLeft: Float? = null,
    val protectTop: Float? = null,
    val protectRight: Float? = null,
    val protectBottom: Float? = null,
    val state: String = "Waiting",
    val progress: Int = 0,
    val outputUri: String? = null,
    val error: String? = null
) {
    val active get() = state == "Waiting" || state == "Processing"
    fun protectedRegion(): ProtectedRegion? = if (protectLeft != null && protectTop != null && protectRight != null && protectBottom != null)
        ProtectedRegion(protectLeft, protectTop, protectRight, protectBottom) else null
}

@Dao
interface StackDao {
    @Query("SELECT * FROM StackJob ORDER BY createdAt DESC, id DESC") fun observe(): Flow<List<StackJob>>
    @Query("SELECT * FROM StackJob WHERE id = :id") suspend fun byId(id: Long): StackJob?
    @Query("SELECT * FROM StackJob WHERE state IN ('Waiting', 'Processing') ORDER BY id LIMIT 1") suspend fun next(): StackJob?
    @Query("SELECT * FROM StackJob WHERE state = 'Cancelled' AND outputUri IS NOT NULL") suspend fun cancelledWithOutput(): List<StackJob>
    @Insert suspend fun insert(job: StackJob): Long
    @Query("UPDATE StackJob SET state = 'Processing', progress = :progress, error = NULL WHERE id = :id AND state IN ('Waiting', 'Processing')")
    suspend fun markActive(id: Long, progress: Int): Int
    @Query("UPDATE StackJob SET outputUri = :uri WHERE id = :id AND state = 'Processing'") suspend fun reserve(id: Long, uri: String): Int
    @Query("UPDATE StackJob SET state = 'Ready', progress = 100, outputUri = :uri, error = NULL WHERE id = :id AND state = 'Processing'")
    suspend fun complete(id: Long, uri: String): Int
    @Query("UPDATE StackJob SET state = 'Failed', progress = 0, outputUri = NULL, error = :error WHERE id = :id AND state = 'Processing'")
    suspend fun fail(id: Long, error: String): Int
    @Query("UPDATE StackJob SET state = 'Waiting', progress = 0, outputUri = NULL WHERE id = :id AND state = 'Processing'") suspend fun defer(id: Long): Int
    @Query("UPDATE StackJob SET state = 'Cancelled', progress = 0 WHERE id = :id AND state IN ('Waiting', 'Processing')") suspend fun cancel(id: Long): Int
    @Query("UPDATE StackJob SET outputUri = NULL WHERE id = :id AND state = 'Cancelled'") suspend fun clearCancelledOutput(id: Long): Int
    @Query("UPDATE StackJob SET state = 'Waiting', error = NULL, progress = 0 WHERE id = :id AND state IN ('Failed', 'Cancelled') AND outputUri IS NULL")
    suspend fun retry(id: Long): Int
    @Query("UPDATE StackJob SET state = 'Undone' WHERE id = :id AND state = 'Ready'") suspend fun undo(id: Long): Int
    @Query("UPDATE StackJob SET state = 'Ready' WHERE id = :id AND state = 'Undone' AND outputUri IS NOT NULL") suspend fun redo(id: Long): Int
    @Query("DELETE FROM StackJob WHERE id = :id AND state IN ('Ready', 'Undone', 'Failed', 'Cancelled') AND (state != 'Cancelled' OR outputUri IS NULL)")
    suspend fun remove(id: Long): Int
}

@Database(entities = [Photo::class, StackJob::class], version = 7, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photos(): PhotoDao
    abstract fun stacks(): StackDao
}

val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Photo ADD COLUMN name TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Photo ADD COLUMN mime TEXT NOT NULL DEFAULT 'image/jpeg'")
        db.execSQL("ALTER TABLE Photo ADD COLUMN width INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Photo ADD COLUMN height INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Photo ADD COLUMN capturedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Photo ADD COLUMN style TEXT NOT NULL DEFAULT 'Natural'")
        db.execSQL("ALTER TABLE Photo ADD COLUMN maxEdge INTEGER NOT NULL DEFAULT 4096")
        db.execSQL("ALTER TABLE Photo ADD COLUMN progress INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE Photo ADD COLUMN analysis TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Photo ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
    }
}

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Photo ADD COLUMN strength INTEGER NOT NULL DEFAULT 100")
    }
}

val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS StackJob (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, referenceId INTEGER NOT NULL, otherIds TEXT NOT NULL, createdAt INTEGER NOT NULL, strength INTEGER NOT NULL, protectLeft REAL, protectTop REAL, protectRight REAL, protectBottom REAL, state TEXT NOT NULL, progress INTEGER NOT NULL, outputUri TEXT, error TEXT)")
    }
}

val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Photo ADD COLUMN edits TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Photo ADD COLUMN applied TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Photo ADD COLUMN replaces TEXT NOT NULL DEFAULT ''")
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Photo ADD COLUMN tags TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Photo ADD COLUMN tagsVersion INTEGER NOT NULL DEFAULT 0")
    }
}

class RawFlowApp : Application() {
    override fun onCreate() { super.onCreate(); DebugLog.start(this) }
    val db by lazy {
        Room.databaseBuilder(this, AppDatabase::class.java, "rawflow.db")
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7).build()
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings by lazy { FlowSettings(this) }
    val importer by lazy { PhotoImporter(this) }
    val thumbnails by lazy { ThumbnailCache(this) }
    val originals by lazy { Originals(this) }
    val learning by lazy { LocalLearning(this) }
    val heavyWork = kotlinx.coroutines.sync.Mutex()
    val gemma by lazy { GemmaAdvisor(this) }

    fun scheduleTags() {
        WorkManager.getInstance(this).enqueueUniqueWork("rawflow-tags", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<TagWorker>().build())
    }

    fun scheduleStacks() {
        WorkManager.getInstance(this).enqueueUniqueWork(
            "rawflow-stacks", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<StackWorker>()
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
        )
    }

    fun schedule() {
        WorkManager.getInstance(this).enqueueUniqueWork(
            "rawflow-queue", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<QueueWorker>()
                .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
                .build()
        )
    }
}

data class Preferences(val style: String = "Auto", val maxEdge: Int = 4096, val paused: Boolean = false, val keepGps: Boolean = true, val strength: Int = 100)

class FlowSettings(context: Context) {
    private val prefs = context.getSharedPreferences("rawflow_settings", Context.MODE_PRIVATE)
    init {
        // Natural used to be the default and barely changed anything. Move that default to Auto once; other choices stay.
        if (!prefs.getBoolean("autoStyle", false)) prefs.edit().putBoolean("autoStyle", true).apply {
            if (prefs.getString("style", "Natural") == "Natural") putString("style", "Auto")
        }.commit()
        // Exports now keep all metadata. The location used to be dropped by default, so switch it on once.
        if (!prefs.getBoolean("allMetadata", false)) prefs.edit().putBoolean("allMetadata", true).putBoolean("keepGps", true).commit()
    }
    private val _values = MutableStateFlow(Preferences(
        prefs.getString("style", "Auto") ?: "Auto",
        prefs.getInt("maxEdge", 4096),
        prefs.getBoolean("paused", false),
        prefs.getBoolean("keepGps", true),
        prefs.getInt("strength", 100).coerceIn(0, 100)
    ))
    val values = _values.asStateFlow()
    fun change(style: String = values.value.style, maxEdge: Int = values.value.maxEdge, paused: Boolean = values.value.paused, keepGps: Boolean = values.value.keepGps, strength: Int = values.value.strength) {
        _values.value = Preferences(style, maxEdge, paused, keepGps, strength.coerceIn(0, 100))
        prefs.edit().putString("style", style).putInt("maxEdge", maxEdge).putBoolean("paused", paused).putBoolean("keepGps", keepGps).putInt("strength", strength.coerceIn(0, 100)).commit()
    }
}

class StorageFull : java.io.IOException("Not enough free storage")
const val STORAGE_RESERVE = 64L * 1024 * 1024

/** Streams without loading a full camera image into memory. */
fun copyAndHash(input: InputStream, destination: File, checkpoint: () -> Unit = {}): String {
    val digest = MessageDigest.getInstance("SHA-256")
    input.use { source ->
        destination.outputStream().use { target ->
            val buffer = ByteArray(64 * 1024)
            var sinceCheck = 0
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                target.write(buffer, 0, n)
                sinceCheck += n
                if (sinceCheck >= 1024 * 1024) {
                    checkpoint()
                    sinceCheck = 0
                }
            }
            checkpoint()
            target.fd.sync()
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
