package com.trackermaster.core.database

import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "reading_books")
data class ReadingBook(
    @PrimaryKey val id: String,
    val title: String,
    val format: String,
    val section: Int,
    val offset: Int,
    val sectionCount: Int,
    val openedAt: Long,
)

@Entity(tableName = "reading_notes")
data class ReadingNote(
    @PrimaryKey val id: String,
    val bookId: String,
    val section: Int,
    val offset: Int,
    val quotation: String,
    val note: String,
    val includeInContext: Boolean,
    val createdAt: Long,
    val textOffset: Int? = null,
    val anchorViewportY: Float? = null,
    val pdfCenterX: Float? = null,
    val pdfCenterY: Float? = null,
)

@Entity(tableName = "reading_sessions")
data class ReadingSession(
    @PrimaryKey val id: String,
    val bookId: String,
    val day: Long,
    val durationMs: Long,
)

@Entity(tableName = "reading_habit")
data class ReadingHabit(@PrimaryKey val slot: Int = 1, val habitId: Long)

@Entity(
    tableName = "reading_book_state",
    foreignKeys = [ForeignKey(entity = ReadingBook::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class ReadingBookState(
    @PrimaryKey val bookId: String,
    @ColumnInfo(defaultValue = "0") val sectionIndex: Int = 0,
    val lastPage: Int? = null,
    val textOffset: Int? = null,
    val anchorViewportY: Float? = null,
    @ColumnInfo(defaultValue = "0") val scrollXpx: Int = 0,
    @ColumnInfo(defaultValue = "0") val scrollYpx: Int = 0,
    val pdfCenterX: Float? = null,
    val pdfCenterY: Float? = null,
    @ColumnInfo(defaultValue = "1") val zoomLevel: Float = 1f,
    val layoutSignature: String? = null,
    @ColumnInfo(defaultValue = "'system-default'") val fontName: String = "system-default",
    @ColumnInfo(defaultValue = "16") val fontSizeSp: Float = 16f,
    @ColumnInfo(defaultValue = "24") val lineHeightSp: Float = 24f,
    @ColumnInfo(defaultValue = "16") val marginDp: Float = 16f,
    @ColumnInfo(defaultValue = "'APP_DEFAULT'") val themeId: String = "APP_DEFAULT",
    @ColumnInfo(defaultValue = "0") val lastReadTimestampMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val writerEpoch: Long = 0,
    @ColumnInfo(defaultValue = "0") val snapshotSequence: Long = 0,
)

@Entity(
    tableName = "reading_bookmarks",
    foreignKeys = [ForeignKey(entity = ReadingBook::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["bookId", "createdAtMs"])],
)
data class ReadingBookmark(
    @PrimaryKey val id: String,
    val bookId: String,
    val label: String,
    val sectionIndex: Int,
    val scrollXpx: Int,
    val scrollYpx: Int,
    val textOffset: Int? = null,
    val anchorViewportY: Float? = null,
    val pdfCenterX: Float? = null,
    val pdfCenterY: Float? = null,
    val layoutSignature: String? = null,
    val createdAtMs: Long,
)

@Dao
interface ReadingDao {
    @Query("SELECT * FROM reading_book_state WHERE bookId=:id")
    suspend fun state(id: String): ReadingBookState?

    @Upsert
    suspend fun putState(state: ReadingBookState)

    @Query("SELECT * FROM reading_bookmarks WHERE bookId=:id ORDER BY createdAtMs DESC")
    fun bookmarks(id: String): Flow<List<ReadingBookmark>>

    @Insert
    suspend fun insertBookmark(bookmark: ReadingBookmark)

    @Query("DELETE FROM reading_bookmarks WHERE id=:id")
    suspend fun deleteBookmark(id: String)

    @Query("SELECT * FROM reading_books ORDER BY openedAt DESC")
    fun books(): Flow<List<ReadingBook>>
    @Query("SELECT * FROM reading_books WHERE id=:id")
    suspend fun book(id: String): ReadingBook?
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(book: ReadingBook)
    @Query("UPDATE reading_books SET section=:part, offset=:offset, openedAt=:time WHERE id=:id")
    suspend fun position(id: String, part: Int, offset: Int, time: Long)
    @Query("SELECT * FROM reading_notes WHERE bookId=:bookId ORDER BY createdAt DESC")
    fun notes(bookId: String): Flow<List<ReadingNote>>
    @Query("SELECT * FROM reading_notes WHERE includeInContext=1 ORDER BY createdAt DESC LIMIT 8")
    suspend fun contextNotes(): List<ReadingNote>
    @Upsert
    suspend fun save(note: ReadingNote)
    @Query("DELETE FROM reading_notes WHERE id=:id")
    suspend fun deleteNote(id: String)
    @Query("SELECT * FROM reading_sessions")
    fun sessions(): Flow<List<ReadingSession>>
    @Query("SELECT * FROM reading_sessions WHERE id=:id")
    suspend fun session(id: String): ReadingSession?
    @Upsert
    suspend fun save(session: ReadingSession)
    @Query("SELECT habitId FROM reading_habit WHERE slot=1")
    fun habit(): Flow<Long?>
    @Upsert
    suspend fun link(habit: ReadingHabit)
    @Query("DELETE FROM reading_habit")
    suspend fun unlink()
}

val READING_MIGRATION = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE reading_books (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, format TEXT NOT NULL, section INTEGER NOT NULL, offset INTEGER NOT NULL, sectionCount INTEGER NOT NULL, openedAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE reading_notes (id TEXT NOT NULL PRIMARY KEY, bookId TEXT NOT NULL, section INTEGER NOT NULL, offset INTEGER NOT NULL, quotation TEXT NOT NULL, note TEXT NOT NULL, includeInContext INTEGER NOT NULL, createdAt INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE reading_sessions (id TEXT NOT NULL PRIMARY KEY, bookId TEXT NOT NULL, day INTEGER NOT NULL, durationMs INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE reading_habit (slot INTEGER NOT NULL PRIMARY KEY, habitId INTEGER NOT NULL)")
    }
}

val READING_STATE_MIGRATION = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE reading_book_state (bookId TEXT NOT NULL PRIMARY KEY, sectionIndex INTEGER NOT NULL DEFAULT 0, lastPage INTEGER, textOffset INTEGER, anchorViewportY REAL, scrollXpx INTEGER NOT NULL DEFAULT 0, scrollYpx INTEGER NOT NULL DEFAULT 0, pdfCenterX REAL, pdfCenterY REAL, zoomLevel REAL NOT NULL DEFAULT 1, layoutSignature TEXT, fontName TEXT NOT NULL DEFAULT 'system-default', fontSizeSp REAL NOT NULL DEFAULT 16, lineHeightSp REAL NOT NULL DEFAULT 24, marginDp REAL NOT NULL DEFAULT 16, themeId TEXT NOT NULL DEFAULT 'APP_DEFAULT', lastReadTimestampMs INTEGER NOT NULL DEFAULT 0, writerEpoch INTEGER NOT NULL DEFAULT 0, snapshotSequence INTEGER NOT NULL DEFAULT 0, FOREIGN KEY(bookId) REFERENCES reading_books(id) ON DELETE CASCADE)")
        db.execSQL("CREATE TABLE reading_bookmarks (id TEXT NOT NULL PRIMARY KEY, bookId TEXT NOT NULL, label TEXT NOT NULL, sectionIndex INTEGER NOT NULL, scrollXpx INTEGER NOT NULL, scrollYpx INTEGER NOT NULL, textOffset INTEGER, anchorViewportY REAL, pdfCenterX REAL, pdfCenterY REAL, layoutSignature TEXT, createdAtMs INTEGER NOT NULL, FOREIGN KEY(bookId) REFERENCES reading_books(id) ON DELETE CASCADE)")
        db.execSQL("CREATE INDEX index_reading_bookmarks_bookId_createdAtMs ON reading_bookmarks(bookId, createdAtMs)")
        db.execSQL("ALTER TABLE reading_notes ADD COLUMN textOffset INTEGER")
        db.execSQL("ALTER TABLE reading_notes ADD COLUMN anchorViewportY REAL")
        db.execSQL("ALTER TABLE reading_notes ADD COLUMN pdfCenterX REAL")
        db.execSQL("ALTER TABLE reading_notes ADD COLUMN pdfCenterY REAL")
        db.execSQL("INSERT INTO reading_book_state (bookId, sectionIndex, lastPage, scrollYpx, lastReadTimestampMs) SELECT id, section, CASE WHEN format = 'pdf' THEN section ELSE NULL END, offset, openedAt FROM reading_books")
    }
}
