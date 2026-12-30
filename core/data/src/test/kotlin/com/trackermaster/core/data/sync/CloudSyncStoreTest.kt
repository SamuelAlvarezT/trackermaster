package com.trackermaster.core.data.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.trackermaster.core.database.CloudSyncSchema
import com.trackermaster.core.database.TrackermasterDatabase
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class) @Config(sdk = [28])
class CloudSyncStoreTest {
    private lateinit var room: TrackermasterDatabase
    private lateinit var store: CloudSyncStore
    @Before fun setup() {
        room = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TrackermasterDatabase::class.java)
            .addCallback(CloudSyncSchema.callback).allowMainThreadQueries().build()
        store = CloudSyncStore(room)
    }
    @After fun close() { room.close() }
    @Test fun timerTicksShareOnePageAndTasksAndFinalizationBypassDelay() {
        val db = room.openHelper.writableDatabase
        db.execSQL("INSERT INTO focus_sessions(id,category,plannedMinutes,actualSeconds,completed) VALUES(1,'WORK',25,0,0)")
        repeat(30) { db.execSQL("UPDATE focus_sessions SET actualSeconds=actualSeconds+1") }
        assertTrue(store.onlyTimerUpdates())
        val ticks = store.uploadPage()
        assertEquals(31, ticks.size)
        insertTask()
        assertFalse(store.onlyTimerUpdates())
        store.acknowledge(ticks)
        assertEquals("tasks", store.pending().single().kind)
        store.acknowledge(store.pending())
        db.execSQL("UPDATE focus_sessions SET completed=1")
        assertFalse(store.onlyTimerUpdates())
        db.execSQL("DELETE FROM focus_sessions")
        assertFalse(store.onlyTimerUpdates())
    }
    @Test fun plannerRequestsAreIdempotentAndRespectNewerLocalEdits() = runBlocking {
        repeat(2) { assertEquals("applied", store.applyTaskRequest("create", "create", "", "Proyecto", 0)) }
        val created = store.pending().single()
        val id = store.payload(created)!!["id"].toString()
        store.acknowledge(listOf(created))
        assertEquals("applied", store.applyTaskRequest("step", "step", id, "Esquema", created.sequence))
        assertEquals("conflict", store.applyTaskRequest("stale", "complete", id, "", created.sequence))
        val added = store.pending().single()
        store.acknowledge(listOf(added))
        assertEquals("applied", store.applyTaskRequest("done", "complete", "${id}_0", "", added.sequence))
        val result = store.payload(store.pending().single())!!
        val step = result["subtasksJson"].toString().split('\u001f')
        assertEquals(listOf("Esquema","true"), step.take(2))
        assertTrue(step[3].isNotBlank())
        assertTrue(step[4].toLong() > 0)
        assertEquals("0", result["completed"])
        val completed = store.pending().single()
        store.acknowledge(listOf(completed))
        assertEquals("applied", store.applyTaskRequest("reopen-step", "edit", id,
            """{"stepId":"${step[3]}","completed":false}""", completed.sequence))
        val reopened = store.payload(store.pending().single())!!["subtasksJson"].toString().split('\u001f')
        assertEquals("false", reopened[1])
        assertEquals(step[3], reopened[3])
        assertEquals("", reopened[4])
    }
    @Test fun plannerEditPreservesStepsAndUpdatesMetadata() = runBlocking {
        insertTask()
        val row = store.pending().single()
        store.acknowledge(listOf(row))
        val id = "9007199254740993"
        val db = room.openHelper.writableDatabase
        db.execSQL("UPDATE tasks SET subtasksJson='Manual' || char(31) || 'false' WHERE id=$id")
        val updated = store.pending().single()
        store.acknowledge(listOf(updated))
        val details = """{"title":"Presentación","priority":"Alta","project":"Clase","area":"Estudio","due":"2026-12-22","estimate":40}"""
        assertEquals("conflict",store.applyTaskRequest("stale","edit",id,details,row.sequence))
        assertEquals("applied",store.applyTaskRequest("edit","edit",id,details,updated.sequence))
        val result = store.payload(store.pending().single())!!
        assertEquals("40",result["estimatedMinutes"])
        assertEquals("2026-12-22",result["plannedDate"])
        assertEquals("Manual\u001ffalse",result["subtasksJson"])
        val beforeStep = store.pending().single()
        store.acknowledge(listOf(beforeStep))
        assertEquals("applied", store.applyTaskRequest("estimate", "edit", id,
            """{"stepId":"legacy-0","estimate":15}""", beforeStep.sequence))
        val afterStep = store.payload(store.pending().single())!!
        assertEquals("2026-12-22", afterStep["plannedDate"])
        assertEquals("40", afterStep["estimatedMinutes"])
        assertEquals("15", afterStep["subtasksJson"].toString().split('\u001f')[5])
    }
    @Test fun plannerRejectsDependencyCyclesWithoutChangingDatesOrTasks() = runBlocking {
        val db = room.openHelper.writableDatabase
        db.execSQL("""INSERT INTO tasks(id,title,completed,createdAtEpoch,subtasksJson,plannedDate) VALUES
            (1,'Primera',0,10,'','2026-12-31'),(2,'Segunda',0,20,'',NULL),(3,'Tercera',0,30,'',NULL)""")
        val initial = store.pending().associateBy { store.payload(it)!!["id"].toString() }
        store.acknowledge(initial.values.toList())
        assertEquals("applied", store.applyTaskRequest("dep-a", "edit", "1",
            """{"prerequisites":["2"]}""", initial.getValue("1").sequence))
        assertEquals("applied", store.applyTaskRequest("dep-b", "edit", "2",
            """{"prerequisites":["3"]}""", initial.getValue("2").sequence))
        assertEquals("conflict", store.applyTaskRequest("dep-cycle", "edit", "3",
            """{"prerequisites":["1"]}""", initial.getValue("3").sequence))
        assertEquals(listOf(1L, 2L), store.pending().map { store.payload(it)!!["id"].toString().toLong() })
        assertEquals("2026-12-31", store.payload(store.pending().first())!!["plannedDate"])
    }
    private fun insertTask() { room.openHelper.writableDatabase.execSQL("INSERT INTO tasks (id,title,completed,createdAtEpoch,subtasksJson) VALUES (9007199254740993,'Original',0,1780000000000,'')") }
    @Test fun acknowledgementNeverDropsEditsArrivingDuringUpload() {
        insertTask(); val upload = store.pending()
        room.openHelper.writableDatabase.execSQL("UPDATE tasks SET title='Changed' WHERE id=9007199254740993")
        store.acknowledge(upload)
        assertEquals(1, store.pendingCount())
        val data = store.payload(store.pending().single())!!
        assertEquals("Changed", data["title"]); assertEquals("9007199254740993", data["id"])
    }
    @Test fun deletionSurvivesUntilServerAcknowledgement() {
        insertTask(); store.acknowledge(store.pending())
        room.openHelper.writableDatabase.execSQL("DELETE FROM tasks")
        assertEquals(1, store.pendingCount()); assertNull(store.payload(store.pending().single()))
        store.acknowledge(store.pending()); assertEquals(0, store.pendingCount())
    }
    @Test fun ownerBindingCannotChange() {
        store.bindOwner("owner")
        assertThrows(IllegalStateException::class.java) { store.bindOwner("other") }
    }
    @Test fun pendingChangesAndIdentitySurviveDatabaseReopening() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val name = "cloud-sync-${java.util.UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, TrackermasterDatabase::class.java, name)
            .addCallback(CloudSyncSchema.callback).allowMainThreadQueries().build()
        room.close()
        room = open(); store = CloudSyncStore(room)
        try {
            insertTask(); store.bindOwner("owner")
            val datasetId = store.identity().datasetId
            room.close(); room = open(); store = CloudSyncStore(room)
            assertEquals(datasetId, store.identity().datasetId)
            assertEquals("owner", store.identity().ownerUid)
            assertEquals(1, store.pendingCount())
            assertEquals("Original", store.payload(store.pending().single())!!["title"])
        } finally { room.close(); context.deleteDatabase(name) }
    }
    @Test fun projectionStripsLocalFilesAndRetainsExactMoney() {
        val data = SyncProjection.sanitize("transactions", mapOf("amountMinor" to "9007199254740993", "imageUri" to "file:///private/receipt.jpg"))
        assertFalse(data.containsKey("imageUri")); assertEquals(true, data["imageUriLocalOnly"])
        assertEquals("9007199254740993", data["amountMinor"])
        assertEquals(20000L, SyncProjection.eventDay("transactions", mapOf("dateEpochDay" to "20000")))
    }
}
