package com.dosely.app.ui

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.items.ItemFormViewModel
import com.dosely.app.ui.navigation.FormSection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** The Edit form's ViewModel against a real in-memory Room database: a stale draft must not roll back stock. */
@RunWith(AndroidJUnit4::class)
class ItemFormViewModelTest {

    @get:Rule
    val databaseRule = InMemoryDatabaseRule()

    private lateinit var repository: ItemRepository
    private val store = ViewModelStore()

    @Before
    fun setUp() {
        repository = ItemRepository(databaseRule.db, FakeTimeProvider(Instant.parse("2026-12-04T09:00:00Z")))
    }

    // Clears the ViewModels before the database rule closes the database.
    @After
    fun tearDown() = store.clear()

    private fun editViewModel(id: Long): ItemFormViewModel {
        val factory = viewModelFactory { initializer { ItemFormViewModel(id, FormSection.BASIC, repository) } }
        return ViewModelProvider.create(store, factory)[ItemFormViewModel::class.java]
    }

    private fun exec(sql: String) = databaseRule.db.openHelper.writableDatabase.execSQL(sql)

    private fun saveAndAwait(viewModel: ItemFormViewModel) = runBlocking {
        viewModel.onSave()
        withTimeout(5_000) { viewModel.uiState.first { it.savedItemId != null } }
    }

    @Test
    fun staleEditFormSavingOnlyANewNameKeepsTheNewerCount() = runBlocking {
        val id = (
            repository.createItem(
                ItemForm(name = "Zinc", category = ItemCategory.SUPPLEMENT, supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "2"),
            ) as ItemSaveResult.Saved
            ).id
        val viewModel = editViewModel(id)
        val loaded = withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
        assertEquals("10", loaded.form.remainingCount)
        assertEquals("2", loaded.form.lowStockThreshold)

        // The stored row changes while the form is open.
        exec("UPDATE items SET remaining_count = 9, low_stock_threshold = 4 WHERE id = $id")
        val revisionBefore = repository.observeItem(id).first()!!.manualCountRevision

        viewModel.onNameChange("Zinc 25 mg")
        saveAndAwait(viewModel)

        val saved = repository.observeItem(id).first()!!
        assertEquals("Zinc 25 mg", saved.name)
        assertEquals(9, saved.remainingCount)
        assertEquals(4, saved.lowStockThreshold)
        assertEquals(revisionBefore, saved.manualCountRevision)
    }

    @Test
    fun explicitCountAndThresholdEditsInTheFormAreSaved() = runBlocking {
        val id = (
            repository.createItem(
                ItemForm(name = "Zinc", category = ItemCategory.SUPPLEMENT, supplyTrackingEnabled = true, remainingCount = "10", lowStockThreshold = "2"),
            ) as ItemSaveResult.Saved
            ).id
        val viewModel = editViewModel(id)
        withTimeout(5_000) { viewModel.uiState.first { !it.loading } }
        exec("UPDATE items SET remaining_count = 9 WHERE id = $id")

        viewModel.onRemainingCountChange("10") // explicitly re-enters the value the form opened with
        viewModel.onThresholdChange("3")
        saveAndAwait(viewModel)

        val saved = repository.observeItem(id).first()!!
        assertEquals(10, saved.remainingCount)
        assertEquals(3, saved.lowStockThreshold)
        assertEquals(1L, saved.manualCountRevision)
    }
}
