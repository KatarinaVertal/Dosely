package com.dosely.app.data

import com.dosely.app.ui.items.duplicateNameMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AC 1.1.4: the Add Item duplicate check ignores letter case and leading and trailing whitespace. */
class ItemNameMatchTest {

    @Test
    fun namesMatchIgnoringCaseAndSurroundingWhitespace() {
        assertTrue(sameItemName("Aspirin", "Aspirin"))
        assertTrue(sameItemName("Aspirin", "aspirin"))
        assertTrue(sameItemName("Aspirin", "ASPIRIN"))
        assertTrue(sameItemName("  Aspirin", "aspirin  "))
        assertTrue(sameItemName("\tVitamin D3\n", "vitamin d3"))
        assertTrue(sameItemName("Šalvia", "šALVIA"))
    }

    @Test
    fun differentOrPartialNamesDoNotMatch() {
        assertFalse(sameItemName("Aspirin", "Aspirin Plus"))
        assertFalse(sameItemName("Aspirin", "Aspiri"))
        assertFalse(sameItemName("Vitamin D3", "Vitamin  D3"))
        assertFalse(sameItemName("Vitamin D3", "VitaminD3"))
    }

    @Test
    fun dialogMessageUsesTheEnteredName() {
        assertEquals(
            "You already have an item named ‘Aspirin’. Add another one?",
            duplicateNameMessage("Aspirin"),
        )
    }
}
