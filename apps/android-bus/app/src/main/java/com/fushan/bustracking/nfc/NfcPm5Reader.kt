package com.fushan.bustracking.nfc

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class NfcPm5Reader(
    context: Context,
    private val onCardDetected: (String) -> Unit,
    private val onStateChanged: (State) -> Unit,
) {
    sealed interface State {
        data object Disconnected : State
        data object Connecting : State
        data object PermissionRequired : State
        data object PermissionDenied : State
        data object Ready : State
        data class Error(val message: String) : State
    }

    private val context = context.applicationContext
    private val usb = this.context.getSystemService(UsbManager::class.java)
    private val permissionAction = "${this.context.packageName}.PM5_USB_PERMISSION"
    private val generation = AtomicInteger()
    private val connection = AtomicReference<UsbDeviceConnection?>()
    private var executor: ExecutorService? = null
    private var registered = false
    @Volatile private var deniedDevice: String? = null
    @Volatile private var requestedDevice: String? = null
    @Volatile private var lastState: State? = null
    private var hfLatch = Pm5CardLatch()
    private var lfLatch = Pm5CardLatch()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == permissionAction) {
                // Check actual permission, rather than trusting broadcast extras.
                val device = supportedDevice()
                if (device != null && !usb.hasPermission(device)) {
                    deniedDevice = device.deviceName
                }
            } else if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                // Do not close this reader when an unrelated USB peripheral detaches.
                if (supportedDevice() == null) {
                    connection.getAndSet(null)?.close()
                    requestedDevice = null
                    deniedDevice = null
                }
            }
        }
    }

    fun start() {
        if (executor != null) return
        val session = generation.incrementAndGet()
        lastState = null
        if (!registered) {
            val filter = IntentFilter(permissionAction).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        executor = Executors.newSingleThreadExecutor().also { it.execute { run(session) } }
    }

    fun stop() {
        generation.incrementAndGet()
        connection.getAndSet(null)?.close()
        executor?.shutdownNow()
        executor = null
    }

    fun close() {
        stop()
        // Keep the permission receiver through onPause: Android's USB permission
        // dialog can pause the Activity before delivering its decision.
        if (registered) {
            context.unregisterReceiver(receiver)
            registered = false
        }
    }

    private fun current(session: Int): Boolean =
        generation.get() == session && !Thread.currentThread().isInterrupted

    private fun report(state: State, session: Int) {
        if (current(session) && state != lastState) {
            lastState = state
            onStateChanged(state)
        }
    }

    private fun supportedDevice(): UsbDevice? = usb.deviceList.values.firstOrNull {
        it.vendorId == Pm5Protocol.VENDOR_ID && it.productId == Pm5Protocol.PRODUCT_ID
    }

    private fun run(session: Int) {
        try {
            while (current(session)) {
                val device = supportedDevice()
                if (device == null) {
                    requestedDevice = null
                    deniedDevice = null
                    hfLatch = Pm5CardLatch()
                    lfLatch = Pm5CardLatch()
                    report(State.Disconnected, session)
                    Thread.sleep(750)
                    continue
                }
                if (!usb.hasPermission(device)) {
                    if (deniedDevice == device.deviceName) {
                        report(State.PermissionDenied, session)
                    } else {
                        report(State.PermissionRequired, session)
                        if (requestedDevice != device.deviceName) {
                            requestedDevice = device.deviceName
                            usb.requestPermission(device, PendingIntent.getBroadcast(
                                context, 0, Intent(permissionAction).setPackage(context.packageName),
                                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                            ))
                        }
                    }
                    Thread.sleep(500)
                    continue
                }
                try {
                    readConnectedDevice(device, session)
                } catch (exception: Exception) {
                    if (!current(session)) return
                    Log.w(TAG, "USB reader communication failed", exception)
                    report(State.Error(exception.message ?: "USB communication failed"), session)
                    Thread.sleep(1500)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (exception: Exception) {
            Log.w(TAG, "USB reader unavailable", exception)
            report(State.Error("USB reader unavailable"), session)
        }
    }

    private fun readConnectedDevice(device: UsbDevice, session: Int) {
        report(State.Connecting, session)
        val endpoints = findEndpoints(device) ?: throw IOException("Unsupported USB HID interface")
        val deviceConnection = usb.openDevice(device) ?: throw IOException("Unable to open USB reader")
        if (!current(session)) {
            deviceConnection.close()
            return
        }
        connection.set(deviceConnection)
        try {
            if (!deviceConnection.claimInterface(endpoints.usbInterface, true)) {
                throw IOException("USB reader is in use by another app")
            }
            while (current(session) && supportedDevice()?.deviceName == device.deviceName) {
                val cycleStartedAt = SystemClock.elapsedRealtime()
                val hf = query(deviceConnection, endpoints, Pm5Protocol.HF_CARD_INFO, session)
                if (!current(session)) return
                hfLatch.observe(hf, SystemClock.elapsedRealtime())?.let(onCardDetected)
                val lf = query(deviceConnection, endpoints, Pm5Protocol.LF_READ, session)
                if (!current(session)) return
                lfLatch.observe(lf, SystemClock.elapsedRealtime())?.let(onCardDetected)
                report(State.Ready, session)
                // USB response time counts toward the 200 ms target; slow firmware may exceed it.
                val remaining = POLL_INTERVAL_MS - (SystemClock.elapsedRealtime() - cycleStartedAt)
                if (remaining > 0) Thread.sleep(remaining)
            }
        } finally {
            runCatching { deviceConnection.releaseInterface(endpoints.usbInterface) }
            if (connection.compareAndSet(deviceConnection, null)) deviceConnection.close()
        }
    }

    private fun query(
        deviceConnection: UsbDeviceConnection,
        endpoints: Endpoints,
        command: Int,
        session: Int,
    ): Pm5Protocol.Card {
        val outgoing = if (command == Pm5Protocol.HF_CARD_INFO) {
            Pm5Protocol.highFrequencyRequest()
        } else {
            Pm5Protocol.lowFrequencyRequest()
        }
        val writeBuffer = ByteBuffer.wrap(outgoing)
        transfer(deviceConnection, endpoints.output, writeBuffer, 1000)
        if (writeBuffer.position() != outgoing.size) throw IOException("Incomplete USB command")
        val decoder = Pm5Protocol.Decoder()
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (current(session) && SystemClock.elapsedRealtime() < deadline) {
            val incoming = ByteBuffer.allocate(endpoints.input.maxPacketSize)
            // Keep one request outstanding until it completes or the overall
            // deadline expires. A timed-out request forces connection cleanup;
            // its cancelled completion must not be mistaken for the next read.
            transfer(deviceConnection, endpoints.input, incoming,
                (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1))
            val frames = decoder.accept(incoming.array().copyOf(incoming.position()))
            for (frame in frames) {
                if (frame.command != command) continue
                val card = if (command == Pm5Protocol.HF_CARD_INFO) {
                    Pm5Protocol.highFrequencyCard(frame.payload)
                } else {
                    Pm5Protocol.lowFrequencyCard(frame.payload)
                }
                if (card != Pm5Protocol.Card.Pending) return card
            }
        }
        throw IOException("Reader did not answer; reconnect the reader if this continues")
    }

    private fun transfer(
        deviceConnection: UsbDeviceConnection,
        endpoint: UsbEndpoint,
        buffer: ByteBuffer,
        timeoutMillis: Long,
    ) {
        val request = UsbRequest()
        try {
            if (!request.initialize(deviceConnection, endpoint) || !request.queue(buffer)) {
                throw IOException("Unable to queue USB transfer")
            }
            if (deviceConnection.requestWait(timeoutMillis) !== request) {
                throw IOException("USB reader disconnected")
            }
        } finally {
            request.cancel()
            request.close()
        }
    }

    private fun findEndpoints(device: UsbDevice): Endpoints? {
        for (index in 0 until device.interfaceCount) {
            val usbInterface = device.getInterface(index)
            if (usbInterface.interfaceClass != UsbConstants.USB_CLASS_HID) continue
            val endpoints = (0 until usbInterface.endpointCount).map(usbInterface::getEndpoint)
                .filter { it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
            val input = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_IN }
            val output = endpoints.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT }
            if (input != null && output != null && input.maxPacketSize in 1..4096) {
                return Endpoints(usbInterface, input, output)
            }
        }
        return null
    }

    private data class Endpoints(
        val usbInterface: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint,
    )

    private companion object {
        const val TAG = "NfcPm5Reader"
        const val POLL_INTERVAL_MS = 200L
    }
}
