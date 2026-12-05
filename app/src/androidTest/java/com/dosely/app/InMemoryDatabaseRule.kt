package com.dosely.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.dosely.app.data.DoselyDatabase
import org.junit.rules.ExternalResource
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A fresh in-memory [DoselyDatabase] per test with deterministic teardown.
 *
 * Order this rule OUTSIDE the Compose rule (lower `order`). JUnit then finishes the Compose rule first: its
 * activity is destroyed, the composition is disposed and every ViewModel (with its `stateIn` collectors) is
 * cleared. Only then does [after] wait for the main thread to go idle, drain Room's query and transaction
 * executor and close the database, so no invalidation refresh or Flow query can run on a closed connection.
 */
class InMemoryDatabaseRule : ExternalResource() {

    private lateinit var executor: ExecutorService
    lateinit var db: DoselyDatabase
        private set

    override fun before() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // Cached pool: unbounded, so queries waiting on a transaction thread can never starve each other.
        executor = Executors.newCachedThreadPool()
        db = Room.inMemoryDatabaseBuilder(context, DoselyDatabase::class.java)
            .setQueryExecutor(executor)
            .setTransactionExecutor(executor)
            .build()
    }

    override fun after() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        executor.shutdown()
        check(executor.awaitTermination(10, TimeUnit.SECONDS)) { "Room work still running at teardown" }
        db.close()
    }
}
