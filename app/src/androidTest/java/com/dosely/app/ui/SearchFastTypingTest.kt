package com.dosely.app.ui

import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dosely.app.AppContainer
import com.dosely.app.FakeTimeProvider
import com.dosely.app.InMemoryDatabaseRule
import com.dosely.app.data.ItemSaveResult
import com.dosely.app.domain.ItemCategory
import com.dosely.app.domain.ItemForm
import com.dosely.app.ui.items.MyItemsRoute
import com.dosely.app.ui.items.MyItemsViewModel
import com.dosely.app.ui.theme.DoselyTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Fast typing into My Items search on a real activity, without the Compose test rule, so recomposition runs on
 * real frames exactly as in the app. Text arrives through `input text`, the same shell command used for the
 * manual check, and the field's text is read back through accessibility. Every round must keep the exact text
 * (no dropped or reordered characters) and show exactly the matching rows.
 */
@RunWith(AndroidJUnit4::class)
class SearchFastTypingTest {

    @get:Rule
    val databaseRule = InMemoryDatabaseRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val input = "abcdefghijklmnopqrstuvwxyz0123456789"

    private lateinit var scenario: ActivityScenario<ComponentActivity>
    private lateinit var viewModel: MyItemsViewModel

    private var exact = 0L
    private var longer = 0L
    private var allIds = emptySet<Long>()

    @Before
    fun setUp() {
        val container = AppContainer(databaseRule.db, FakeTimeProvider(Instant.parse("2026-12-04T09:00:00Z")))
        fun seed(name: String, category: ItemCategory) = runBlocking {
            (container.itemRepository.createItem(ItemForm(name = name, category = category)) as ItemSaveResult.Saved).id
        }
        exact = seed("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789", ItemCategory.SUPPLEMENT)
        longer = seed("Box abcdefghijklmnopqrstuvwxyz0123456789 refill", ItemCategory.OTHER)
        val prefix = seed("abcdefghij", ItemCategory.SUPPLEMENT)
        val almost = seed("abcdefghijklmnopqrstuvwxyz012345678", ItemCategory.MEDICATION)
        val other = seed("Ibuprofen", ItemCategory.MEDICATION)
        allIds = setOf(exact, longer, prefix, almost, other)

        scenario = ActivityScenario.launch(ComponentActivity::class.java)
        scenario.onActivity { activity ->
            viewModel = ViewModelProvider(activity, MyItemsViewModel.factory(container))[MyItemsViewModel::class.java]
            activity.setContent { DoselyTheme { MyItemsRoute(viewModel = viewModel, onOpenItem = {}, onAddItem = {}) } }
        }
    }

    // Destroys the activity (and its ViewModel) before the database rule closes the database.
    @After
    fun tearDown() = scenario.close()

    @Test
    fun inputTextRepeatedlyKeepsTheExactSearchTextAndMatchingRows() {
        awaitRows(allIds)
        val field = awaitNotNull("search field") { searchField() }
        field.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        awaitNotNull("focused search field") { searchField()?.takeIf { it.isFocused } }

        repeat(9) { round ->
            shell("input text $input")
            // Wait until the text has settled on the expected value; a corrupted text never does.
            poll { fieldText() == input && rowIds() == setOf(exact, longer) }
            assertEquals("Search text after round ${round + 1}", input, fieldText())
            assertEquals("Rows after round ${round + 1}", setOf(exact, longer), rowIds())

            instrumentation.runOnMainSync { viewModel.onClearQuery() }
            awaitRows(allIds)
        }
    }

    private fun rowIds(): Set<Long> = viewModel.uiState.value.rows.map { it.id }.toSet()

    private fun awaitRows(expected: Set<Long>) {
        poll { rowIds() == expected }
        assertEquals(expected, rowIds())
    }

    private fun fieldText(): String? = searchField()?.text?.toString()

    private fun searchField(): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
        }
        return null
    }

    private fun shell(command: String) {
        val output: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun poll(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(50)
    }

    private fun <T : Any> awaitNotNull(what: String, block: () -> T?): T {
        var value: T? = null
        poll { block().also { value = it } != null }
        assertNotNull("Timed out waiting for $what", value)
        return value!!
    }
}
