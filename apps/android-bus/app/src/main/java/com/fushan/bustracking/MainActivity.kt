package com.fushan.bustracking

import android.Manifest
import android.database.sqlite.SQLiteFullException
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.location.LocationManager
import java.text.SimpleDateFormat
import java.util.Date
import android.media.AudioManager
import android.media.ToneGenerator
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.fushan.bustracking.data.BusDatabase
import com.fushan.bustracking.data.LocalStore
import com.fushan.bustracking.databinding.ActivityMainBinding
import com.fushan.bustracking.device.DedicatedDeviceController
import com.fushan.bustracking.device.DeviceIdentity
import com.fushan.bustracking.device.HardwareIdentity
import com.fushan.bustracking.nfc.CardLanReader
import com.fushan.bustracking.nfc.NfcPm5Reader
import com.fushan.bustracking.sync.SyncScheduler
import com.fushan.bustracking.tracking.LocationTrackingService
import com.fushan.bustracking.tracking.ScanLocationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class MainActivity : ComponentActivity(), NfcAdapter.ReaderCallback {
    companion object {
        private const val TAG = "BusTrackingNfc"
        private const val CARD_INPUT_TIMEOUT_MS = 1_000L
        private const val SCAN_RESULT_DISPLAY_MS = 5_000L
        private const val SUCCESS_TONE_DURATION_MS = 250
        private const val FAILURE_TONE_DURATION_MS = 500
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var database: BusDatabase
    private lateinit var localStore: LocalStore
    private lateinit var scanLocationProvider: ScanLocationProvider
    private var nfcAdapter: NfcAdapter? = null
    private lateinit var cardLanReader: CardLanReader
    private lateinit var nfcPm5Reader: NfcPm5Reader
    private val useCardLanReader = HardwareIdentity.value()?.startsWith("QCM2290-") == true
    @Volatile
    private var usbReaderState: NfcPm5Reader.State = NfcPm5Reader.State.Disconnected
    @Volatile
    private var cardLanState: CardLanReader.State = CardLanReader.State.Starting
    private val cardInputBuffer = StringBuilder()
    private var lastCardInputAt = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val toneGenerator = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 100)
    private val latestScanId = AtomicLong()
    private var resetScanResult: Runnable? = null
    private var manualSyncIds: List<UUID> = emptyList()
    private var deviceDetails = ""
    private var statusRequest = 0L
    private val statusTicker = object : Runnable {
        override fun run() {
            refreshStatus()
            mainHandler.postDelayed(this, 10_000L)
        }
    }

    private val foregroundPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            startTrackingIfAllowed()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        binding.root.keepScreenOn = true
        setContentView(binding.root)
        database = BusDatabase.get(this)
        localStore = LocalStore(database)
        scanLocationProvider = ScanLocationProvider(this)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        cardLanReader = CardLanReader(
            onCardDetected = ::processCard,
            onStateChanged = { state ->
                cardLanState = state
                runOnUiThread(::refreshStatus)
            },
        )
        nfcPm5Reader = NfcPm5Reader(
            this,
            onCardDetected = ::processCard,
            onStateChanged = { state ->
                usbReaderState = state
                runOnUiThread {
                    if (!isDestroyed) refreshStatus()
                }
            },
        )

        binding.deviceStatus.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("裝置詳情")
                .setMessage(deviceDetails)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        binding.syncNow.setOnClickListener {
            startManualSync()
        }
        binding.root.setOnKeyListener { _, _, event ->
            handleCardReaderKey(event)
        }

        handleNfcIntent(intent)
        requestRequiredPermissions()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        mainHandler.removeCallbacks(statusTicker)
        mainHandler.post(statusTicker)
        DedicatedDeviceController.exitLockTask(this)
        binding.root.requestFocus()
        if (useCardLanReader) cardLanReader.start()
        nfcPm5Reader.start()
        nfcAdapter?.enableReaderMode(
            this,
            this,
            NfcAdapter.FLAG_READER_NFC_A or
                NfcAdapter.FLAG_READER_NFC_B or
                NfcAdapter.FLAG_READER_NFC_F or
                NfcAdapter.FLAG_READER_NFC_V or
                NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
            null,
        )
        refreshStatus()
    }

    override fun onPause() {
        mainHandler.removeCallbacks(statusTicker)
        nfcPm5Reader.stop()
        cardLanReader.stop()
        nfcAdapter?.disableReaderMode(this)
        super.onPause()
    }

    override fun onDestroy() {
        nfcPm5Reader.close()
        resetScanResult?.let(mainHandler::removeCallbacks)
        toneGenerator.release()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNfcIntent(intent)
    }

    override fun onTagDiscovered(tag: Tag) {
        val cardSn = tag.id.joinToString("") { byte ->
            String.format(Locale.ROOT, "%02X", byte.toInt() and 0xFF)
        }
        processCard(cardSn)
    }

    private fun handleCardReaderKey(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) {
            return false
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastCardInputAt > CARD_INPUT_TIMEOUT_MS) {
            cardInputBuffer.clear()
        }
        lastCardInputAt = now

        if (event.keyCode == KeyEvent.KEYCODE_ENTER ||
            event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            val cardSn = cardInputBuffer.toString()
            cardInputBuffer.clear()
            if (cardSn.isNotBlank()) {
                processCard(cardSn)
                return true
            }
        }

        val character = event.unicodeChar.takeIf { it != 0 }?.toChar()
        if (character != null && character.isLetterOrDigit()) {
            cardInputBuffer.append(character.uppercaseChar())
            return true
        }

        return false
    }

    private fun handleNfcIntent(intent: Intent?) {
        if (intent?.action != NfcAdapter.ACTION_TAG_DISCOVERED &&
            intent?.action != NfcAdapter.ACTION_TECH_DISCOVERED &&
            intent?.action != NfcAdapter.ACTION_NDEF_DISCOVERED
        ) {
            return
        }

        val tag = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        if (tag == null) {
            Log.w(TAG, "NFC intent did not contain a tag")
            return
        }
        onTagDiscovered(tag)
    }

    private fun processCard(rawCardSn: String) {
        val cardSn = rawCardSn.trim().uppercase(Locale.ROOT)
        if (cardSn.isEmpty()) {
            return
        }
        val scanId = latestScanId.incrementAndGet()
        resetScanResult?.let(mainHandler::removeCallbacks)
        Log.i(TAG, "Card detected")
        val scannedAt = System.currentTimeMillis()
        lifecycleScope.launch {
            val decision = localStore.checkCard(cardSn, scannedAt)
            val capture = try {
                scanLocationProvider.capture()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (exception: Exception) {
                Log.w(TAG, "Location unavailable during card scan", exception)
                ScanLocationProvider.Capture(null, "UNAVAILABLE")
            }
            try {
                localStore.recordBoarding(cardSn, decision, scannedAt, capture)
            } catch (full: SQLiteFullException) {
                if (scanId == latestScanId.get()) {
                    renderScan("無法儲存刷卡", "裝置儲存空間不足，請通知管理員", "刷卡未記錄",
                        R.drawable.panel_warning, "#7A5700", "!")
                    playFailureTone()
                    scheduleScanResultReset(scanId)
                }
                return@launch
            }
            if (scanId == latestScanId.get()) showDecision(cardSn, decision, scanId)
            SyncScheduler.enqueueNow(this@MainActivity)
            refreshStatus()
        }
    }

    private fun showDecision(
        cardSn: String,
        decision: LocalStore.CardDecision,
        scanId: Long,
    ) {
        when (decision.result) {
            "ALLOWED" -> {
                // Boarding may still be recorded, but only MATCH earns the success tone.
                if (decision.rosterResult != null && decision.rosterResult != "MATCH") {
                    val reason = when (decision.rosterResult) {
                        "PENDING" -> "乘車登記待確認"
                        "UNREGISTERED" -> "今日尚未登記"
                        "MISMATCH" -> "與登記班次不同"
                        else -> "不在此班次名單"
                    }
                    renderScan("允許搭乘 · 請確認", decision.employee?.employeeName.orEmpty(),
                        listOf(reason, decision.shiftDescription.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                        R.drawable.panel_warning, "#7A5700", "!")
                    playFailureTone()
                } else {
                    renderScan("驗證成功", decision.employee?.employeeName ?: cardSn,
                        listOf("允許搭乘", decision.shiftDescription.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                        R.drawable.panel_success, "#176B2C", "✓")
                    toneGenerator.startTone(ToneGenerator.TONE_PROP_ACK, SUCCESS_TONE_DURATION_MS)
                }
            }
            "AUTH_DATA_NOT_READY" -> {
                val detail = when (decision.rosterResult) {
                    "DAILY_NOT_SYNCED" -> "今日登記未同步，請人工確認"
                    "AMBIGUOUS_SHIFT" -> "同時符合多個班次，請人工確認"
                    "NO_SHIFT" -> "目前時段沒有適用班次"
                    "CLOCK_BEFORE_SYNC" -> "裝置時間異常，請檢查日期與時間"
                    "STALE" -> "單日名單已過期，請同步"
                    else -> "請聯絡管理人員或同步資料"
                }
                renderScan("授權資料未就緒", detail,
                    listOf(cardSn, decision.rosterResult.orEmpty()).filter { it.isNotBlank() }.joinToString(" · "),
                    R.drawable.panel_warning, "#7A5700", "!")
                playFailureTone()
            }
            else -> {
                renderScan("無法搭乘", "此卡片未獲授權",
                    listOf("請聯絡管理人員", cardSn, decision.shiftDescription.orEmpty())
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    R.drawable.panel_denied, "#9A1B1B", "×")
                playFailureTone()
            }
        }
        scheduleScanResultReset(scanId)
    }

    private fun renderScan(title: String, detail: String, badge: String,
        background: Int, color: String, symbol: String? = null) {
        binding.scanPanel.setBackgroundResource(background)
        binding.scanResult.text = title
        binding.scanResult.setTextColor(Color.parseColor(color))
        binding.scanDetail.text = detail
        binding.scanBadge.text = badge
        binding.scanIcon.visibility = if (symbol == null) View.VISIBLE else View.GONE
        binding.resultSymbol.visibility = if (symbol == null) View.GONE else View.VISIBLE
        binding.resultSymbol.text = symbol
        binding.resultSymbol.setTextColor(Color.parseColor(color))
    }

    private fun playFailureTone() {
        toneGenerator.startTone(
            ToneGenerator.TONE_PROP_NACK,
            FAILURE_TONE_DURATION_MS,
        )
    }

    private fun startManualSync() {
        val workIds = SyncScheduler.enqueueManualNow(this)
        manualSyncIds = workIds
        binding.syncNow.isEnabled = false
        binding.syncNow.text = "同步中…"
        val outcomes = mutableMapOf<UUID, WorkInfo.State>()
        val manager = WorkManager.getInstance(this)
        workIds.forEach { id ->
            val workInfo = manager.getWorkInfoByIdLiveData(id)
            workInfo.observe(this, object : Observer<WorkInfo?> {
                override fun onChanged(value: WorkInfo?) {
                    val state = value?.state ?: return
                    if (!state.isFinished) return
                    workInfo.removeObserver(this)
                    if (manualSyncIds != workIds) return
                    outcomes[id] = state
                    if (outcomes.size != workIds.size) return

                    manualSyncIds = emptyList()
                    binding.syncNow.isEnabled = true
                    binding.syncNow.text = "立即同步"
                    refreshStatus()
                    val failures = listOfNotNull(
                        "乘客名單".takeIf { outcomes[workIds[0]] != WorkInfo.State.SUCCEEDED },
                        "刷卡／GPS 上傳".takeIf { outcomes[workIds[1]] != WorkInfo.State.SUCCEEDED },
                    )
                    if (failures.isNotEmpty() && !isFinishing) {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("部分資料未完成同步")
                            .setMessage(failures.joinToString("、") + "，請檢查連線後重試。")
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
                }
            })
        }
    }

    private fun scheduleScanResultReset(scanId: Long) {
        resetScanResult?.let(mainHandler::removeCallbacks)
        resetScanResult = Runnable {
            if (scanId == latestScanId.get()) {
                renderScan("請感應員工卡", "將卡片靠近讀卡機，完成乘車驗證",
                    "等待感應", R.drawable.panel_waiting, "#112D50")
            }
        }.also {
            mainHandler.postDelayed(it, SCAN_RESULT_DISPLAY_MS)
        }
    }

    private fun refreshStatus() {
        val request = ++statusRequest
        lifecycleScope.launch {
            val state = database.deviceState().get()
            val gpsPending = database.gps().pendingCount()
            val eventPending = database.boardingEvents().pendingCount()
            val uploadRejected = database.boardingEvents().rejectedCount() + database.gps().rejectedCount()
            val readerState = when (val usbState = usbReaderState) {
                NfcPm5Reader.State.Connecting -> "NFC-PM5 connecting"
                NfcPm5Reader.State.PermissionRequired -> "Allow USB access to use NFC-PM5"
                NfcPm5Reader.State.PermissionDenied -> "NFC-PM5 access denied; reconnect reader to allow"
                NfcPm5Reader.State.Ready -> "NFC-PM5 ready (13.56 MHz IC / 125 kHz ID)"
                is NfcPm5Reader.State.Error -> "NFC-PM5: ${usbState.message}"
                NfcPm5Reader.State.Disconnected -> if (useCardLanReader) {
                    when (val legacyState = cardLanState) {
                        CardLanReader.State.Starting -> "CardLan reader starting"
                        CardLanReader.State.Ready -> "CardLan reader ready"
                        is CardLanReader.State.Error -> "CardLan error: ${legacyState.message}"
                    }
                } else {
                    "NFC-PM5 not connected"
                }
            }
            val nfcState = when {
                nfcAdapter == null -> readerState
                nfcAdapter?.isEnabled != true -> "NFC disabled / $readerState"
                else -> "Android NFC ready / $readerState"
            }
            if (request != statusRequest || isDestroyed) return@launch
            binding.busTitle.text = listOfNotNull(state?.busCode, state?.routeNames?.takeIf { it.isNotBlank() })
                .joinToString(" · ").ifBlank { "等待車輛同步" }
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            binding.networkStatus.text = if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
                "● 網路已連線" else "○ 網路未確認"
            val location = getSystemService(LocationManager::class.java)
            val hasLocationPermission = ContextCompat.checkSelfPermission(this@MainActivity,
                Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            binding.gpsStatus.text = when {
                !hasLocationPermission -> "！定位權限未開啟"
                !location.isProviderEnabled(LocationManager.GPS_PROVIDER) -> "！GPS 未開啟"
                else -> "● GPS 已開啟"
            }
            val externalReady = usbReaderState == NfcPm5Reader.State.Ready ||
                (useCardLanReader && cardLanState == CardLanReader.State.Ready)
            binding.readerStatus.text = when {
                externalReady || nfcAdapter?.isEnabled == true -> "● 讀卡機已就緒"
                usbReaderState == NfcPm5Reader.State.PermissionRequired -> "！請允許 USB 存取"
                usbReaderState == NfcPm5Reader.State.PermissionDenied -> "！USB 存取被拒絕"
                usbReaderState == NfcPm5Reader.State.Connecting -> "○ 讀卡機連接中"
                else -> "！讀卡機未就緒"
            }
            binding.lastSync.text = state?.permissionSyncedAt?.let {
                SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(it))
            } ?: "尚未同步"
            val storageWarning = filesDir.usableSpace < 2 * LocationTrackingService.GPS_STORAGE_RESERVE_BYTES
            binding.pendingCount.text = "${gpsPending + eventPending} 筆" +
                when {
                    storageWarning -> " · 空間不足"
                    uploadRejected > 0 -> " · 需查核"
                    else -> ""
                }
            deviceDetails = buildString {
                append(state?.busCode ?: "Bus not synchronized")
                if (!state?.routeNames.isNullOrBlank()) {
                    append(" / ")
                    append(state?.routeNames)
                }
                append(" / ")
                append(nfcState)
                append("\nPermission version: ")
                append(state?.permissionVersion ?: "none")
                append("\nDevice: ")
                append(
                    DeviceIdentity.value(this@MainActivity)
                        ?: "Dedicated Device enrollment required",
                )
                append("\nPending GPS: ")
                append(gpsPending)
                append(" / Pending events: ")
                append(eventPending)
                append("\nUpload requires review: ")
                append(uploadRejected)
                append("\nDropped GPS: ")
                append(state?.droppedGpsCount ?: 0)
            }
        }
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissions += Manifest.permission.ACCESS_FINE_LOCATION
            permissions += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissions += Manifest.permission.POST_NOTIFICATIONS
        }
        if (permissions.isEmpty()) {
            startTrackingIfAllowed()
        } else {
            foregroundPermissionRequest.launch(permissions.toTypedArray())
        }
    }

    private fun startTrackingIfAllowed() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            == PackageManager.PERMISSION_GRANTED
        ) {
            ContextCompat.startForegroundService(
                this,
                Intent(this, LocationTrackingService::class.java),
            )
        } else {
            binding.gpsStatus.text = "！定位權限未開啟"
        }
    }
}
