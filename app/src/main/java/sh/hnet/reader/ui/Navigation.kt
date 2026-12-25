package sh.hnet.reader.ui

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** One back stack: the start screen at the root, a document or Settings with their pages over it. */
@Serializable
sealed interface Screen : NavKey {
    @Serializable data object Home : Screen

    /** A document opened from the start screen; one from another app has [sh.hnet.reader.ui.reading.ReaderActivity]. */
    @Serializable data class Reading(val address: String) : Screen

    /** The document of a [sh.hnet.reader.ui.reading.ReaderActivity], at the root there. */
    @Serializable data object Document : Screen
    @Serializable data object Settings : Screen
    @Serializable data object SettingsReading : Screen
    @Serializable data object SettingsHistory : Screen
    @Serializable data object SettingsBackup : Screen
    @Serializable data object SettingsAbout : Screen
    @Serializable data object SettingsLicenses : Screen
    @Serializable data object SettingsLanguage : Screen
    @Serializable data object SettingsReset : Screen
    @Serializable data object SettingsWhatsNew : Screen
    @Serializable data object SettingsLicense : Screen
}
