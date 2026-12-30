package niaromi.domain.base

import io.mockk.mockk
import niaromi.core.common.preference.InMemoryPreferenceStore
import niaromi.domain.base.BasePreferences.ExtensionInstaller
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ExtensionInstallerPreferenceTest {
    @Test
    fun defaultsToPrivateWithoutAndroidInstallPermission() {
        val installer = ExtensionInstallerPreference(mockk(), InMemoryPreferenceStore())
        assertEquals(ExtensionInstaller.PRIVATE, installer.get())
        assertFalse(installer.get().requiresSystemPermission)
    }

    @Test
    fun keepsAnExplicitInstallerUntilReset() {
        val installer = ExtensionInstallerPreference(mockk(), InMemoryPreferenceStore())
        installer.set(ExtensionInstaller.LEGACY)
        assertEquals(ExtensionInstaller.LEGACY, installer.get())
        installer.delete()
        assertEquals(ExtensionInstaller.PRIVATE, installer.get())
    }
}
