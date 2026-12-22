package cz.hnizdil.callrecorder.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.backup.BackupProcessor
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.backup.DriveAuth
import cz.hnizdil.callrecorder.backup.DriveClient
import cz.hnizdil.callrecorder.backup.FakeDrive
import cz.hnizdil.callrecorder.backup.GoogleDriveAuth
import cz.hnizdil.callrecorder.backup.RestoreProcessor
import cz.hnizdil.callrecorder.backup.RestoreStep
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.processing.ServiceHttp
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupViewModelTest {
    @get:Rule val tmp = TemporaryFolder()

    private class GatedBackupStore(initial: BackupSettings) : BackupSettingsStore {
        private val state = MutableStateFlow(initial)
        var beforeUpdate: (suspend () -> Unit)? = null
        val wifiUpdates = mutableListOf<Boolean>()

        override val settings: Flow<BackupSettings> = state
        override suspend fun current(): BackupSettings = state.value
        override suspend fun update(transform: (BackupSettings) -> BackupSettings) {
            beforeUpdate?.invoke()
            val prev = state.value
            val next = transform(prev)
            if (next.wifiOnly != prev.wifiOnly) wifiUpdates += next.wifiOnly
            state.value = next
        }
    }

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val server = MockWebServer()
    private val drive = FakeDrive(server)
    private lateinit var store: GatedBackupStore
    private lateinit var vm: BackupViewModel
    private var tokenGate: CompletableDeferred<String?>? = null
    private var tokenCalls = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server.dispatcher = drive
        server.start()
        store = GatedBackupStore(BackupSettings(enabled = true, account = "jan@example.com", restore = RestoreStep.CALLS))
        val client = DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/'))
        val fakeAuth = object : DriveAuth {
            override suspend fun token(account: String): String? {
                tokenCalls++
                return tokenGate?.await() ?: "token"
            }
            override suspend fun clear(token: String) = Unit
        }
        val processor = BackupProcessor(
            db.callDao(), db.transcriptDao(), db.summaryDao(), db.backupDao(), store, fakeAuth, client,
            scheduler = { _, _ -> }, notifier = { }, zone = { ZoneId.of("UTC") },
        )
        val restore = RestoreProcessor(
            db.backupDao(), CallStorage(File(tmp.root, "recordings")), store, fakeAuth, client,
            scheduler = { _, _ -> }, notifier = { }, ruleFor = { _, _ -> null }, keepAudioDays = { null }, seconds = { null },
        )
        vm = BackupViewModel(store, db.backupDao(), processor, restore, GoogleDriveAuth(context))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        server.close()
        db.close()
    }

    @Test
    fun secondActionIsIgnoredWhileOneRuns() = runBlocking {
        val gate = CompletableDeferred<String?>()
        tokenGate = gate
        vm.checkMissing()
        assertTrue(vm.busy.value)
        assertEquals(1, tokenCalls)

        vm.checkMissing()
        vm.disconnect()
        assertTrue(vm.busy.value)
        assertEquals(1, tokenCalls)
        assertEquals("jan@example.com", store.current().account)

        // Zastavit obnovu a vypnout zálohu jde hned, kontrola se kvůli tomu nepřeruší.
        vm.stopRestoring()
        assertEquals(null, store.current().restore)
        vm.setEnabled(false)
        withTimeout(20_000) { store.settings.first { !it.enabled } }
        assertTrue(vm.busy.value)

        gate.complete("token")
        withTimeout(20_000) { vm.busy.first { !it } }
        assertEquals("jan@example.com", store.current().account)
    }

    @Test
    fun quickTogglesKeepTheirOrder() = runBlocking {
        val firstUpdate = CompletableDeferred<Unit>()
        var blockFirst = true
        store.beforeUpdate = {
            if (blockFirst) {
                blockFirst = false
                firstUpdate.await()
            }
        }
        vm.setWifiOnly(false)
        vm.setWifiOnly(true)
        assertEquals(emptyList<Boolean>(), store.wifiUpdates)
        firstUpdate.complete(Unit)
        withTimeout(20_000) { while (store.wifiUpdates.size < 2) kotlinx.coroutines.delay(10) }
        assertEquals(listOf(false, true), store.wifiUpdates)
        assertTrue(store.current().wifiOnly)
    }
}
