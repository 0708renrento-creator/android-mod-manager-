package jp.androidmodmanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FusionCoreScanDocumentTest {
    @Test
    fun directoryIsIdentifiedByDocumentMimeType() {
        val directory = FusionCoreIntegration.FusionCoreScanDocument(
            documentId = "primary:FusionCore/com.innersloth.spacemafia/BepInEx/plugins",
            name = "plugins",
            mimeType = FusionCoreIntegration.FusionCoreScanDocument.DIRECTORY_MIME_TYPE,
            sizeBytes = -1L
        )

        assertTrue(directory.isDirectory)
        assertFalse(directory.isFile)
    }

    @Test
    fun childFileRetainsItsOwnDocumentIdAndName() {
        val child = FusionCoreIntegration.FusionCoreScanDocument(
            documentId = "primary:FusionCore/com.innersloth.spacemafia/BepInEx/plugins/Sample/Plugin.dll",
            name = "Plugin.dll",
            mimeType = "application/octet-stream",
            sizeBytes = 4096L
        )

        assertEquals("Plugin.dll", child.name)
        assertEquals(
            "primary:FusionCore/com.innersloth.spacemafia/BepInEx/plugins/Sample/Plugin.dll",
            child.documentId
        )
        assertTrue(child.isFile)
        assertFalse(child.isDirectory)
    }

    @Test
    fun unknownMimeTypeDoesNotTurnAFileIntoTheTreeRoot() {
        val child = FusionCoreIntegration.FusionCoreScanDocument(
            documentId = "provider-specific-child-id-42",
            name = "Unknown.dll",
            mimeType = null,
            sizeBytes = -1L
        )

        assertEquals("provider-specific-child-id-42", child.documentId)
        assertTrue(child.isFile)
    }
}
