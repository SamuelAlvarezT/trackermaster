package com.trackermaster.core.database

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) @Config(sdk=[28])
class PlanningMigrationTest {
    @get:Rule val helper=MigrationTestHelper(InstrumentationRegistry.getInstrumentation(),TrackermasterDatabase::class.java,emptyList(),FrameworkSQLiteOpenHelperFactory())
    @Test fun focusPlanningMigrationPreservesHistoricalSessions() {
        helper.createDatabase("focus-planning-23", 22).apply {
            execSQL("""INSERT INTO focus_sessions(id,category,plannedMinutes,actualSeconds,actualDurationMs,
                completed,completedAtEpoch,habitId,habitName) VALUES(1,'STUDY',25,600,600000,0,123,7,'Lectura')""")
            close()
        }
        helper.runMigrationsAndValidate("focus-planning-23", 23, true, FocusPlanningMigration.MIGRATION_22_23).use { db ->
            db.query("SELECT actualDurationMs,habitId,habitName,activityKey,agendaDay FROM focus_sessions WHERE id=1").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals(600000L, row.getLong(0))
                assertEquals(7L, row.getLong(1))
                assertEquals("Lectura", row.getString(2))
                assertTrue(row.isNull(3) && row.isNull(4))
            }
        }
    }
    @Test fun taskPlanningMigrationPreservesExistingTaskAndStepIdentifiers() {
        val legacy = "Guion\u001ftrue\u001eEnsayo\u001ffalse\u001fai\u001fexisting-id"
        helper.createDatabase("task-planning-22", 21).apply {
            execSQL("""INSERT INTO tasks(id,title,completed,createdAtEpoch,subtasksJson,plannedDate,estimatedMinutes)
                VALUES (17,'Presentación',0,123,?,'2026-12-31',45)""", arrayOf(legacy))
            execSQL("INSERT INTO habit_task_links(habitId,taskId,subId) VALUES (5,17,'legacy-0')")
            close()
        }
        helper.runMigrationsAndValidate("task-planning-22", 22, true, TaskPlanningMigration.MIGRATION_21_22).use { db ->
            db.query("""SELECT title,createdAtEpoch,plannedDate,estimatedMinutes,subtasksJson,impact,importance,prerequisiteIds
                FROM tasks WHERE id=17""").use { row ->
                assertTrue(row.moveToFirst())
                assertEquals("Presentación", row.getString(0))
                assertEquals(123L, row.getLong(1))
                assertEquals("2026-12-31", row.getString(2))
                assertEquals(45, row.getInt(3))
                assertEquals("Guion\u001ftrue\u001f\u001flegacy-0\u001eEnsayo\u001ffalse\u001fai\u001fexisting-id", row.getString(4))
                assertTrue(row.isNull(5) && row.isNull(6) && row.isNull(7))
            }
            db.query("SELECT subId FROM habit_task_links WHERE habitId=5 AND taskId=17").use { links ->
                assertTrue(links.moveToFirst())
                assertEquals("legacy-0", links.getString(0))
            }
        }
    }
    @Test fun populatedSevenKeepsBudgetsReceiptsAndAllFinancialRows() {
        helper.createDatabase("planning-seven",7).apply {
            execSQL("INSERT INTO accounts (id,name,type,currencyCode,initialBalance,initialBalanceMinor,spaceId,archived) VALUES (1,'Nequi','CHECKING','COP',100.25,10025,2,0)")
            execSQL("INSERT INTO budgets (id,categoryId,limitAmount,period,alertThresholdPercent) VALUES (1,7,500.25,'MONTHLY',80)")
            execSQL("INSERT INTO money_receipts VALUES ('r','money/receipts/a.pdf','application/pdf','hash','a.pdf','text',NULL,'REVIEW','{}',1)")
            close()
        }
        val db=helper.runMigrationsAndValidate("planning-seven",8,true,PlanningMigration.MIGRATION_7_8)
        db.query("SELECT limitAmount,currencyCode,startDateEpochDay,endDateEpochDay FROM budgets WHERE id=1").use{
            assertTrue(it.moveToFirst());assertEquals(500.25,it.getDouble(0),0.0);assertTrue(it.isNull(1));assertTrue(it.isNull(2));assertTrue(it.isNull(3))
        }
        db.query("SELECT draftJson,path FROM money_receipts WHERE id='r'").use{assertTrue(it.moveToFirst());assertEquals("{}",it.getString(0));assertEquals("money/receipts/a.pdf",it.getString(1))}
        db.query("SELECT initialBalanceMinor FROM accounts WHERE id=1").use{it.moveToFirst();assertEquals(10025L,it.getLong(0))}
        db.query("SELECT COUNT(*) FROM money_plans").use{it.moveToFirst();assertEquals(0,it.getInt(0))};db.close()
    }
    @Test fun completeFourToEightChainPreservesLegacyMoneyAndNewSchema() {
        helper.createDatabase("planning-four",4).apply {
            execSQL("INSERT INTO accounts VALUES (1,'Savings','SAVINGS','USD',100.25)")
            execSQL("INSERT INTO expense_categories VALUES (1,'Custom',0,123)")
            execSQL("INSERT INTO transactions VALUES (1,1,10.105,'EXPENSE',1,1780000000000,'Original','old.jpg')")
            execSQL("INSERT INTO budgets VALUES (1,1,50.25,'MONTHLY',80)");close()
        }
        val db=helper.runMigrationsAndValidate("planning-four",8,true,MoneyMigrations.MIGRATION_4_5,MoneyMigrations.MIGRATION_5_6,ReceiptMigration.MIGRATION_6_7,PlanningMigration.MIGRATION_7_8)
        db.query("SELECT amount,amountMinor,note,imageUri FROM transactions WHERE id=1").use{
            it.moveToFirst();assertEquals(10.105,it.getDouble(0),0.0);assertEquals(1010L,it.getLong(1));assertEquals("Original",it.getString(2));assertEquals("old.jpg",it.getString(3))
        };db.close()
    }
}
