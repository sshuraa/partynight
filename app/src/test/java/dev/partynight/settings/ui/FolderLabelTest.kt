package dev.partynight.settings.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderLabelTest {
    private fun label(uri: String) = SettingsViewModel.folderLabel(uri)

    @Test
    fun `internal storage folder`() {
        assertEquals(
            "Internal storage/Games/ROMs",
            label("content://com.android.externalstorage.documents/tree/primary%3AGames%2FROMs"),
        )
    }

    @Test
    fun `sd card folder`() {
        assertEquals("SD card/ROMs", label("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AROMs"))
    }

    @Test
    fun `root of a volume`() {
        assertEquals("Internal storage", label("content://com.android.externalstorage.documents/tree/primary%3A"))
    }

    @Test
    fun `other providers keep their id`() {
        assertEquals("downloads", label("content://some.provider/tree/downloads"))
    }
}
