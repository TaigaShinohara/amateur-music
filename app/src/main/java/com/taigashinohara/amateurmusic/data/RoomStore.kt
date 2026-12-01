package com.taigashinohara.amateurmusic.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update

@Entity(tableName = "songs")
data class SongEntity(
    @PrimaryKey val id: String,
    val title: String,
    val baseKey: String,
    val createdAtMs: Long,
    val starred: Boolean,
    val heard: Boolean,
    val lyrics: String,
    val prompt: String,
    val service: String,
    val model: String,
)

@Entity(tableName = "versions")
data class VersionEntity(
    @PrimaryKey val id: String,
    val songId: String,
    val label: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val format: String,
)

@Entity(tableName = "pending")
data class PendingEntity(
    @PrimaryKey val id: String,
    val uri: String,
    val fileName: String,
    val durationMs: Long,
    val dateMs: Long,
    val suggestedSongId: String?,
    val lyrics: String,
    val prompt: String,
)

@Entity(tableName = "resume")
data class ResumeEntity(
    @PrimaryKey val id: Int = 1,
    val songId: String,
    val versionId: String,
    val positionMs: Long,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM songs ORDER BY createdAtMs DESC")
    fun songs(): List<SongEntity>

    @Query("SELECT * FROM versions ORDER BY label")
    fun versions(): List<VersionEntity>

    @Query("SELECT * FROM pending ORDER BY dateMs DESC")
    fun pending(): List<PendingEntity>

    @Query("SELECT * FROM resume WHERE id = 1")
    fun resume(): ResumeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertSong(song: SongEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertVersion(version: VersionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertPending(item: PendingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsertResume(resume: ResumeEntity)

    @Update
    fun updateSong(song: SongEntity)

    @Update
    fun updatePending(item: PendingEntity)

    @Query("DELETE FROM pending WHERE id = :id")
    fun deletePending(id: String)

    @Query("SELECT COUNT(*) FROM songs")
    fun songCount(): Int
}

@Database(
    entities = [SongEntity::class, VersionEntity::class, PendingEntity::class, ResumeEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class LibraryDb : RoomDatabase() {
    abstract fun dao(): LibraryDao

    companion object {
        fun create(context: Context): LibraryDb =
            Room.databaseBuilder(context.applicationContext, LibraryDb::class.java, "amateur-library.db")
                .fallbackToDestructiveMigration()
                .build()

        fun inMemory(context: Context): LibraryDb =
            Room.inMemoryDatabaseBuilder(context.applicationContext, LibraryDb::class.java)
                .allowMainThreadQueries()
                .build()
    }
}

fun SongEntity.toModel() = Song(id, title, baseKey, createdAtMs, starred, heard, lyrics, prompt, service, model)
fun Song.toEntity() = SongEntity(id, title, baseKey, createdAtMs, starred, heard, lyrics, prompt, service, model)
fun VersionEntity.toModel() = SongVersion(id, songId, label, uri, fileName, durationMs, format)
fun SongVersion.toEntity() = VersionEntity(id, songId, label, uri, fileName, durationMs, format)
fun PendingEntity.toModel() = PendingItem(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt)
fun PendingItem.toEntity() = PendingEntity(id, uri, fileName, durationMs, dateMs, suggestedSongId, lyrics, prompt)
