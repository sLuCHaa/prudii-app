package com.prudii.mail.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.prudii.mail.data.MailSort
import com.prudii.mail.data.SwipeAction
import com.prudii.mail.data.db.FolderRole
import com.prudii.mail.data.backup.BackupException
import com.prudii.mail.data.backup.ImportPreview
import com.prudii.mail.data.backup.ImportProgress
import com.prudii.mail.data.backup.ImportResult
import com.prudii.mail.data.backup.ImportSelection
import com.prudii.mail.data.backup.SignaturePlan
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Arrays
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import com.prudii.mail.ui.DarkMode
import com.prudii.mail.ui.Accent
import com.prudii.mail.ui.ClockMode
import com.prudii.mail.ui.Density
import com.prudii.mail.ui.MailTextSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where the screen "Take over from PC" stands. */
sealed interface ImportUi {
    data object Start : ImportUi
    data object Reading : ImportUi
    data class Password(val wrong: Boolean) : ImportUi
    data class Preview(val preview: ImportPreview) : ImportUi
    data object Applying : ImportUi
    data class Done(val result: ImportResult) : ImportUi

    /** "Signatures only": which accounts would get one, to confirm. */
    data class Signatures(val plan: SignaturePlan) : ImportUi

    /** [count] accounts got a signature. */
    data class SignaturesDone(val count: Int) : ImportUi

    /** [kind] is null if the file could not be copied or read at all. */
    data class Failed(val kind: BackupException.Kind?) : ImportUi
}

/** Where the screen "Create backup" stands. */
sealed interface ExportUi {
    /** [plan] is null while it is worked out. */
    data class Start(val plan: ExportPlan?) : ExportUi
    data object Writing : ExportUi
    data class Done(val count: Int) : ExportUi
    data object Failed : ExportUi
}

data class SettingsState(
    val accounts: List<SettingsAccount>,
    val notificationsAllowed: Boolean,
    val lockScreenDetails: Boolean,
)

class SettingsViewModel(private val host: SettingsHost) : ViewModel() {
    private val now = host.now()

    /** Null until the accounts are known. */
    val state: StateFlow<SettingsState?> =
        combine(host.accounts, host.notificationsAllowed, host.lockScreenDetails, ::SettingsState)
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000),
                now?.let { SettingsState(it.accounts, it.notificationsAllowed, it.lockScreenDetails) },
            )

    val sync: StateFlow<List<SyncAccount>?> = host.syncAccounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), now?.sync)

    val preferences: StateFlow<Preferences> = host.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), now?.preferences ?: Preferences())

    val battery: StateFlow<BatteryChoices> = host.battery
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), now?.battery ?: BatteryChoices())

    fun setBattery(choices: BatteryChoices) = host.setBattery(choices)

    /** Null until it is known. */
    val sidebar: StateFlow<SidebarUi?> = host.sidebar
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setFolderOrder(order: List<FolderRole>) = host.setFolderOrder(order)
    fun setAccountOrder(ids: List<String>) = host.setAccountOrder(ids)
    fun setOwnFolders(accountId: String, paths: List<String>) = host.setOwnFolders(accountId, paths)
    fun resetSidebar() = host.resetSidebar()

    val signatures: StateFlow<Map<String, SignatureHint>> = host.signatures
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun refreshSignatures() = host.refreshSignatures()

    private val use = MutableStateFlow<StorageUse?>(null)
    val storage: StateFlow<StorageUse?> = use

    fun measureStorage() {
        viewModelScope.launch { use.value = host.storageUse() }
    }

    fun clearAttachments() {
        viewModelScope.launch {
            host.clearAttachments()
            use.value = host.storageUse()
        }
    }

    fun setDarkMode(mode: DarkMode) = host.setDarkMode(mode)
    fun setAccent(accent: Accent) = host.setAccent(accent)
    fun setDensity(density: Density) = host.setDensity(density)
    fun setClock(clock: ClockMode) = host.setClock(clock)
    fun setMailTextSize(size: MailTextSize) = host.setMailTextSize(size)
    fun openLanguageSettings() = host.openLanguageSettings()
    fun setUndoSendSeconds(seconds: Int) = host.setUndoSendSeconds(seconds)
    fun setComposeFont(font: com.prudii.mail.ui.ComposeFont) = host.setComposeFont(font)
    fun setComposeSizePt(sizePt: Int) = host.setComposeSizePt(sizePt)
    fun setAllNotificationsOff(off: Boolean) = host.setAllNotificationsOff(off)
    fun setSwipe(right: Boolean, action: SwipeAction) = host.setSwipe(right, action)
    fun setStripTracking(on: Boolean) = host.setStripTracking(on)

    fun setHideStarred(on: Boolean) = host.setHideStarred(on)
    fun setCountAllFolders(on: Boolean) = host.setCountAllFolders(on)
    fun setCountCleanup(on: Boolean) = host.setCountCleanup(on)
    fun setCountStarred(on: Boolean) = host.setCountStarred(on)
    fun setMailSort(sort: MailSort) = host.setMailSort(sort)
    fun setRemoteImages(accountId: String, on: Boolean) = host.setRemoteImages(accountId, on)

    fun fetchAll() = host.fetchAll()
    fun setNotify(accountId: String, on: Boolean) = host.setNotify(accountId, on)
    fun setLockScreenDetails(on: Boolean) = host.setLockScreenDetails(on)
    fun openChannel(accountId: String) = host.openChannel(accountId)
    fun askForNotifications() = host.askForNotifications()

    // --- Create a backup. The passphrase lives only as long as the writing; the file is written encrypted, straight to the target. ---

    val exportAvailable: Boolean get() = host.exporter != null

    private val exportUi = MutableStateFlow<ExportUi>(ExportUi.Start(null))
    val export: StateFlow<ExportUi> = exportUi
    private var exportJob: Job? = null

    /** Works out which accounts a backup would hold and which not. */
    fun loadExport() {
        val exporter = host.exporter ?: return
        if (exportUi.value is ExportUi.Writing) return
        exportJob = viewModelScope.launch {
            exportUi.value = ExportUi.Start(null)
            exportUi.value = ExportUi.Start(exporter.plan())
        }
    }

    /** Writes the backup into the stream [open] gives; [passphrase] is overwritten here. */
    fun createBackup(passphrase: CharArray, open: () -> java.io.OutputStream?) {
        val exporter = host.exporter
        if (exporter == null) {
            Arrays.fill(passphrase, '\u0000')
            return
        }
        exportJob = viewModelScope.launch {
            exportUi.value = ExportUi.Writing
            try {
                val count = withContext(Dispatchers.IO) {
                    val out = open() ?: throw IOException("no file")
                    out.use { exporter.write(it, passphrase) }
                }
                exportUi.value = ExportUi.Done(count)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                exportUi.value = ExportUi.Failed
            } finally {
                Arrays.fill(passphrase, '\u0000')
            }
        }
    }

    /** Back to the start; a writing that runs is stopped. */
    fun closeExport() {
        exportJob?.cancel()
        exportUi.value = ExportUi.Start(null)
    }

    // --- Updates of the app. ---

    val updatesAvailable: Boolean get() = host.updater != null
    val updater: UpdateHost? get() = host.updater

    // --- Take over from PC. The copy of the backup lives in the cache only as long as the import runs. ---

    /** Whether this build offers the import. */
    val importAvailable: Boolean get() = host.importer != null

    private val importUi = MutableStateFlow<ImportUi>(ImportUi.Start)
    val import: StateFlow<ImportUi> = importUi

    val importProgress: StateFlow<ImportProgress?> = host.importer?.progress ?: MutableStateFlow(null)

    private var copy: File? = null
    private var importJob: Job? = null

    /** The password of the backup: only here, never in a saved state, overwritten as soon as it was used. */
    private var passphrase: CharArray? = null

    /** Copies the chosen file to [cache], then reads it. [open] gives the stream of the file the user chose. */
    fun chooseBackup(cache: File, open: () -> InputStream?) {
        val before = importJob
        before?.cancel()
        importJob = viewModelScope.launch {
            importUi.value = ImportUi.Reading
            // An import that was backed out of cleans up the same file first.
            before?.join()
            try {
                withContext(Dispatchers.IO) {
                    copy = cache
                    val input = open() ?: throw IOException("no file")
                    input.use { source -> cache.outputStream().use { source.copyTo(it) } }
                }
                read(null)
            } catch (e: CancellationException) {
                cache.delete() // written after cancelImport() had looked for it
                throw e
            } catch (_: IOException) {
                fail(null)
            }
        }
    }

    /** The passphrase was typed; [chars] is overwritten here. */
    fun submitPassphrase(chars: CharArray) {
        passphrase = chars
        importJob = viewModelScope.launch {
            read(chars)
        }
    }

    private suspend fun read(chars: CharArray?) {
        val importer = host.importer
        val file = copy
        if (importer == null || file == null) return fail(null)
        try {
            importUi.value = ImportUi.Reading
            importUi.value = ImportUi.Preview(importer.read(file, chars))
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackupException) {
            if (e.kind == BackupException.Kind.WRONG_PASSPHRASE) {
                importUi.value = ImportUi.Password(wrong = chars != null && chars.isNotEmpty())
            } else {
                fail(e.kind)
            }
        } catch (_: IOException) {
            fail(null)
        } finally {
            wipePassphrase()
        }
    }

    fun applyImport(selection: ImportSelection) {
        val importer = host.importer ?: return
        importJob = viewModelScope.launch {
            importUi.value = ImportUi.Applying
            try {
                importUi.value = ImportUi.Done(importer.apply(selection))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                importUi.value = ImportUi.Failed(null)
            } finally {
                deleteCopy()
            }
        }
    }

    /** From the preview: look which accounts on the phone would get a signature of the backup. Nothing changes yet. */
    fun chooseSignatures() {
        val importer = host.importer ?: return
        importJob = viewModelScope.launch {
            importUi.value = ImportUi.Reading
            try {
                importUi.value = ImportUi.Signatures(importer.signaturePlan())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                importer.cancel()
                deleteCopy()
                importUi.value = ImportUi.Failed(null)
            }
        }
    }

    fun applySignatures(accountIds: Set<String>) {
        val importer = host.importer ?: return
        importJob = viewModelScope.launch {
            importUi.value = ImportUi.Applying
            try {
                importUi.value = ImportUi.SignaturesDone(importer.applySignatures(accountIds))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                importUi.value = ImportUi.Failed(null)
            } finally {
                deleteCopy()
            }
        }
    }

    fun signInImported(accountId: String) {
        host.importer?.signIn(accountId)
    }

    /** The user backs out or leaves: nothing stays, neither the copy nor the passwords. */
    fun cancelImport() {
        importJob?.cancel()
        host.importer?.cancel()
        wipePassphrase()
        deleteCopy()
        importUi.value = ImportUi.Start
    }

    /** Another page takes the place of the import: what was read is forgotten. A take-over that runs goes on. */
    fun leaveImport() {
        if (importUi.value !is ImportUi.Applying) cancelImport()
    }

    private fun fail(kind: BackupException.Kind?) {
        host.importer?.cancel()
        deleteCopy()
        importUi.value = ImportUi.Failed(kind)
    }

    private fun wipePassphrase() {
        passphrase?.let { Arrays.fill(it, '\u0000') }
        passphrase = null
    }

    private fun deleteCopy() {
        copy?.delete()
        copy = null
    }

    override fun onCleared() {
        host.importer?.cancel()
        wipePassphrase()
        deleteCopy()
    }
}
