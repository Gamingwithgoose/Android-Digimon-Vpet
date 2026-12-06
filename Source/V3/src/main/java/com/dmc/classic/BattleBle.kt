package com.dmc.classic

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors

@Suppress("MissingPermission", "DEPRECATION")
internal class BattleBle(
    private val context: Context,
    private val rom: ByteArray,
    private val onCommit: (BattleAttempt, NativeBattle.Plan, Boolean) -> Unit,
) : AutoCloseable {
    companion object {
        const val TAG = "DigimonBattle"
        private const val SEARCH_MS = 14_000L
        private const val LINK_MS = 6_000L
        private const val SERVICE = "d2a05c55-3cb0-4917-956e-2b7cda2b086f"
        private val UUID_SERVICE = UUID.fromString(SERVICE)
        private val UUID_IN = UUID.fromString("d2a05c56-3cb0-4917-956e-2b7cda2b086f")
        private val UUID_OUT = UUID.fromString("d2a05c57-3cb0-4917-956e-2b7cda2b086f")
        private val SERVICE_DATA = ParcelUuid(UUID_SERVICE)
        val permissions = arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT,
        )

        fun permitted(context: Context) = Build.VERSION.SDK_INT >= 31 &&
            permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val simulation = Executors.newSingleThreadExecutor()
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val rssi = runCatching {
        context.getSharedPreferences("battle_radio", Context.MODE_PRIVATE).getInt("rssi_threshold", -68)
    }.getOrDefault(-68).coerceIn(-90, -20)
    private var session: Session? = null
    private var closed = false

    fun start(attempt: BattleAttempt) {
        handler.post {
            if (closed || !attempt.open) return@post
            session?.close("replaced")
            if (!permitted(context)) return@post
            val next = Session(attempt)
            session = next
            next.guard { next.start() }
        }
    }

    fun stop(attempt: BattleAttempt) {
        handler.post {
            session?.takeIf { it.attempt === attempt && !attempt.committed }?.close("left native wait")
        }
    }

    override fun close() {
        handler.post {
            closed = true
            session?.close("service stopped")
            simulation.shutdownNow()
        }
    }

    private data class Seen(val nonce: Long, val signal: BattleProtocol.Proximity)

    private inner class Session(val attempt: BattleAttempt) {
        private val active get() = session === this && attempt.negotiating
        private var server: BluetoothGattServer? = null
        private var client: BluetoothGatt? = null
        private var centralPeer: BluetoothDevice? = null
        private var peripheralPeer: BluetoothDevice? = null
        private var scanner: BluetoothLeScanner? = null
        private var advertiser: BluetoothLeAdvertiser? = null
        private val sightings = LinkedHashMap<BluetoothDevice, Seen>()
        private var peerNonce = 0L
        private var mtu = 23
        private var input: BluetoothGattCharacteristic? = null
        private var output: BluetoothGattCharacteristic? = null
        private var outbound = byteArrayOf()
        private val inbound = BattleProtocol.Assembly()
        private var transferred = 0
        private var requestedPage = byteArrayOf()
        private var requestedCount = 0
        private var suspendedCommit: Int? = null
        private var expectedCommit: ByteArray? = null
        private var verified: NativeBattle.Plan? = null
        private var validatedLocal: Map<String, Any>? = null
        private var linkDeadlineSet = false
        private var radioClosed = false
        private var clientPhase = ClientPhase.CONNECT
        private var linkStarted = 0L
        private var scans = 0
        private var decoded = 0
        private var lastScanLog = 0L

        private val timeout = Runnable { if (active && !linkDeadlineSet) close("search timed out") }
        private val linkTimeout = Runnable { if (active) close("GATT negotiation timed out phase=$clientPhase") }

        fun guard(action: () -> Unit) {
            if (!active) return
            try {
                action()
            } catch (ex: Exception) {
                Log.w(TAG, "Session error: " + (ex.message ?: ex.javaClass.simpleName), ex)
                close("invalid or unavailable link")
            }
        }

        private fun limitLinkTime() {
            if (linkDeadlineSet) return
            linkDeadlineSet = true
            linkStarted = SystemClock.elapsedRealtime()
            handler.postDelayed(linkTimeout, LINK_MS)
        }

        fun start() {
            val adapter = manager?.adapter?.takeIf { it.isEnabled } ?: run {
                close("Bluetooth is unavailable")
                return
            }
            scanner = adapter.bluetoothLeScanner
            advertiser = adapter.bluetoothLeAdvertiser
            check(scanner != null && advertiser != null) { "BLE central and peripheral support required" }
            server = manager.openGattServer(context, serverCallback)
            val service = BluetoothGattService(UUID_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(BluetoothGattCharacteristic(
                UUID_IN, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE,
            ))
            service.addCharacteristic(BluetoothGattCharacteristic(
                UUID_OUT, BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ,
            ))
            check(server?.addService(service) == true) { "Unable to register GATT service" }
            handler.postDelayed(timeout, SEARCH_MS)
        }

        private val advertising = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                handler.post { if (active) close("advertising error $errorCode") }
            }
        }

        private val scanning = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { guard { see(result) } }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post { if (active) close("scan error $errorCode") }
            }
        }

        private fun startRadio() {
            val settings = AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).build()
            val beacon = AdvertiseData.Builder().addServiceUuid(SERVICE_DATA).build()
            val response = AdvertiseData.Builder().addServiceData(SERVICE_DATA, BattleProtocol.encodeNonce(attempt.nonce)).build()
            advertiser?.startAdvertising(settings, beacon, response, advertising)
            scanner?.startScan(listOf(ScanFilter.Builder().setServiceUuid(SERVICE_DATA).build()),
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanning)
            Log.i(TAG, "Native battle wait. Scanning and advertising at RSSI threshold $rssi dBm")
        }

        private fun see(result: ScanResult) {
            if (!result.isConnectable || centralPeer != null || peripheralPeer != null) return
            scans++
            val record = result.scanRecord ?: return
            if (record.serviceUuids?.contains(SERVICE_DATA) != true && record.getServiceData(SERVICE_DATA) == null) return
            val nonce = BattleProtocol.decodeNonce(record.getServiceData(SERVICE_DATA)) ?: return
            if (nonce == attempt.nonce) return
            decoded++
            var seen = sightings[result.device]
            if (seen?.nonce != nonce) {
                if (sightings.size == 64) sightings.remove(sightings.keys.first())
                seen = Seen(nonce, BattleProtocol.Proximity(rssi))
                sightings[result.device] = seen
            }
            val now = SystemClock.elapsedRealtime()
            seen.signal.add(now, result.rssi)
            if (now - lastScanLog >= 500) {
                lastScanLog = now
                Log.i(TAG, "Peer scan RSSI=${result.rssi} ready=${seen.signal.close(now)} checkpoint=${attempt.checkpoint != null} central=${BattleProtocol.sendFirst(attempt.nonce, nonce)}")
            }
            if (attempt.checkpoint == null || !seen.signal.close(now) || !BattleProtocol.sendFirst(attempt.nonce, nonce)) return
            centralPeer = result.device
            peerNonce = nonce
            limitLinkTime()
            client = result.device.connectGatt(context, false, clientCallback, BluetoothDevice.TRANSPORT_LE)
            check(client != null) { "Unable to open central GATT connection" }
            Log.i(TAG, "Central connecting at " + result.rssi + " dBm")
        }

        private val serverCallback = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) {
                handler.post { guard {
                    check(status == BluetoothGatt.GATT_SUCCESS && service.uuid == UUID_SERVICE)
                    startRadio()
                } }
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                if (newState != BluetoothProfile.STATE_DISCONNECTED) return
                handler.post {
                    if (active && peripheralPeer == device) close("peripheral peer disconnected")
                }
            }

            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
            ) {
                val message = value.copyOf()
                handler.post { guard {
                    if (characteristic.uuid != UUID_IN || preparedWrite || !responseNeeded || offset != 0 || message.isEmpty()) {
                        if (responseNeeded) respond(device, requestId, false)
                    } else if (!accept(device, message)) {
                        respond(device, requestId, false)
                    } else {
                        handleRequest(device, requestId, message)
                    }
                } }
            }

            override fun onCharacteristicReadRequest(
                device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic,
            ) {
                handler.post { guard {
                    if (device != peripheralPeer || characteristic.uuid != UUID_OUT || offset != 0 || requestedPage.isEmpty()) {
                        respond(device, requestId, false)
                    } else {
                        val page = requestedPage
                        requestedPage = byteArrayOf()
                        respond(device, requestId, true, page)
                    }
                } }
            }
        }

        private fun accept(device: BluetoothDevice, message: ByteArray): Boolean {
            fun reject(reason: String): Boolean {
                Log.w(TAG, "Peripheral rejected first packet: $reason")
                return false
            }
            if (centralPeer != null) return reject("already central")
            if (peripheralPeer != null) return peripheralPeer == device
            if (message[0] != BattleProtocol.PART || message.size < 20) return reject("not initial offer")
            if (attempt.checkpoint == null) return reject("native checkpoint not ready")
            val header = ByteBuffer.wrap(message)
            header.get()
            if (header.short.toInt() != 0 || header.get() != BattleProtocol.VERSION) return reject("bad offer header")
            val from = header.long
            val to = header.long
            if (to != attempt.nonce || !BattleProtocol.sendFirst(from, to)) return reject("nonce or role mismatch")
            // A peer may use a different address for advertising and its GATT connection.
            // Match its fresh advertised nonce, not the BluetoothDevice object.
            val seen = sightings.values.firstOrNull { it.nonce == from }
                ?: return reject("peer advertisement not yet observed")
            if (!seen.signal.recentNearby(SystemClock.elapsedRealtime())) return reject("peer not recently nearby")
            peripheralPeer = device
            peerNonce = from
            limitLinkTime()
            Log.i(TAG, "Peripheral accepted nearby peer by nonce")
            return true
        }

        private fun respond(device: BluetoothDevice, id: Int, success: Boolean, value: ByteArray? = null): Boolean =
            server?.sendResponse(device, id, if (success) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, value) == true

        private fun handleRequest(device: BluetoothDevice, id: Int, message: ByteArray) {
            when (message[0]) {
                BattleProtocol.PART -> {
                    require(message.size > 3)
                    val offset = ByteBuffer.wrap(message, 1, 2).short.toInt()
                    val part = message.copyOfRange(3, message.size)
                    // A repeated identical fragment is acknowledged, never assembled twice.
                    if (offset >= 0 && offset + part.size <= inbound.bytes.size &&
                        inbound.bytes.copyOfRange(offset, offset + part.size).contentEquals(part)) {
                        Log.i(TAG, "Acknowledged duplicate offer fragment")
                        check(respond(device, id, true))
                        return
                    }
                    require(outbound.isEmpty()) { "Unexpected new offer after assembly" }
                    if (inbound.append(offset, message.copyOfRange(3, message.size))) {
                        val remote = BattleProtocol.snapshot(inbound.bytes, peerNonce, attempt.nonce)
                        val local = requireNotNull(attempt.checkpoint)
                        outbound = BattleProtocol.offer(attempt.nonce, peerNonce, NativeBattle.encode(local))
                        validate(remote, local, inbound.bytes, outbound, false)
                    }
                    check(respond(device, id, true))
                }
                BattleProtocol.PAGE -> {
                    require(message.size == 5 && outbound.isNotEmpty() && requestedPage.isEmpty())
                    val buffer = ByteBuffer.wrap(message, 1, 4)
                    val offset = buffer.short.toInt()
                    val count = buffer.short.toInt()
                    require(offset == transferred && count in 1..BattleProtocol.MAX_PAGE &&
                        offset + count <= outbound.size)
                    requestedPage = outbound.copyOfRange(offset, offset + count)
                    transferred += count
                    check(respond(device, id, true))
                }
                BattleProtocol.COMMIT -> {
                    require(message.size == 17 && transferred == outbound.size && outbound.isNotEmpty() &&
                        requestedPage.isEmpty() && suspendedCommit == null)
                    require(expectedCommit?.contentEquals(message.copyOfRange(1, 17)) == true)
                    suspendedCommit = id
                    finishPeripheral()
                }
                else -> respond(device, id, false)
            }
        }

        private fun finishPeripheral() {
            val plan = verified ?: return
            val id = suspendedCommit ?: return
            val device = requireNotNull(peripheralPeer)
            check(currentPetMatches()) { "Pet state changed outside native wait timers" }
            if (!attempt.commit()) {
                respond(device, id, false)
                close("peripheral cancelled before commitment")
                return
            }
            if (!respond(device, id, true)) {
                close("peripheral could not queue the commitment response")
                return
            }
            finish(plan, false)
        }

        private val clientCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                handler.post { guard {
                    if (gatt !== client) return@guard
                    check(status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED)
                    gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    check(gatt.discoverServices())
                } }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                handler.post { guard {
                    if (gatt !== client || clientPhase != ClientPhase.CONNECT) return@guard
                    check(status == BluetoothGatt.GATT_SUCCESS)
                    val service = requireNotNull(gatt.getService(UUID_SERVICE))
                    input = requireNotNull(service.getCharacteristic(UUID_IN))
                    output = requireNotNull(service.getCharacteristic(UUID_OUT))
                    clientPhase = ClientPhase.MTU
                    if (!gatt.requestMtu(517)) firstOffer()
                    handler.postDelayed({ guard { if (clientPhase == ClientPhase.MTU) close("MTU negotiation timed out") } }, 1500)
                } }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, size: Int, status: Int) {
                handler.post { guard {
                    if (gatt !== client || clientPhase != ClientPhase.MTU) return@guard
                    mtu = if (status == BluetoothGatt.GATT_SUCCESS) size.coerceIn(23, 517) else 23
                    firstOffer()
                } }
            }

            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                handler.post { guard {
                    if (gatt !== client || characteristic.uuid != UUID_IN) return@guard
                    check(status == BluetoothGatt.GATT_SUCCESS) { "Peer rejected " + clientPhase.name + " status=" + status }
                    when (clientPhase) {
                        ClientPhase.SEND -> if (transferred == outbound.size) requestPage() else sendFragment()
                        ClientPhase.SELECT_PAGE -> {
                            clientPhase = ClientPhase.READ_PAGE
                            check(gatt.readCharacteristic(requireNotNull(output)))
                        }
                        ClientPhase.COMMIT -> {
                            if (attempt.completeLink()) finish(requireNotNull(verified), true)
                            else close("central cancelled before commitment")
                        }
                        else -> error("Unexpected GATT write acknowledgement")
                    }
                } }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int,
            ) {
                val copy = value.copyOf()
                handler.post { guard {
                    if (gatt !== client || characteristic.uuid != UUID_OUT || clientPhase != ClientPhase.READ_PAGE) return@guard
                    check(status == BluetoothGatt.GATT_SUCCESS && copy.size == requestedCount)
                    if (inbound.append(inbound.bytes.size, copy)) {
                        clientPhase = ClientPhase.VALIDATE
                        Log.i(TAG, "Received complete peer offer after ${SystemClock.elapsedRealtime()-linkStarted}ms")
                        val remote = BattleProtocol.snapshot(inbound.bytes, peerNonce, attempt.nonce)
                        validate(remote, requireNotNull(validatedLocal), outbound, inbound.bytes, true)
                    } else requestPage()
                } }
            }

            override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                onCharacteristicRead(gatt, characteristic, characteristic.value ?: byteArrayOf(), status)
            }
        }

        private fun firstOffer() {
            val local = requireNotNull(attempt.checkpoint)
            Log.i(TAG, "Sending native offer after ${SystemClock.elapsedRealtime()-linkStarted}ms")
            validatedLocal = local
            outbound = BattleProtocol.offer(attempt.nonce, peerNonce, NativeBattle.encode(local))
            sendFragment()
        }

        private fun sendFragment() {
            val count = minOf(mtu - 6, outbound.size - transferred)
            val message = ByteBuffer.allocate(3 + count).put(BattleProtocol.PART)
                .putShort(transferred.toShort()).put(outbound, transferred, count).array()
            transferred += count
            clientPhase = ClientPhase.SEND
            write(message)
        }

        private fun requestPage() {
            val offset = inbound.bytes.size
            val expected = BattleProtocol.expectedSize(inbound.bytes)
            // Fetch the length field in two small pages if the ATT MTU stayed at 23.
            val remaining = (expected ?: BattleProtocol.HEADER_SIZE) - offset
            requestedCount = minOf(BattleProtocol.MAX_PAGE, mtu - 2, remaining)
            val message = ByteBuffer.allocate(5).put(BattleProtocol.PAGE)
                .putShort(offset.toShort()).putShort(requestedCount.toShort()).array()
            clientPhase = ClientPhase.SELECT_PAGE
            write(message)
        }

        private fun write(value: ByteArray) {
            val gatt = requireNotNull(client)
            val destination = requireNotNull(input)
            val type = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            if (Build.VERSION.SDK_INT >= 33) {
                check(gatt.writeCharacteristic(destination, value, type) == 0)
            } else {
                destination.writeType = type
                destination.value = value
                check(gatt.writeCharacteristic(destination))
            }
        }

        private fun validate(
            remote: ByteArray, local: Map<String, Any>, first: ByteArray, second: ByteArray, sender: Boolean,
        ) {
            Log.i(TAG, "Starting native validation sender=$sender")
            expectedCommit = BattleProtocol.commitment(first, second)
            validatedLocal = local
            simulation.execute {
                val result = runCatching {
                    val peerHash = BattleProtocol.peerFirmware(if (sender) second else first)
                    val peerRom = context.assets.open("battle/$peerHash.bin").use { it.readBytes() }
                    require(com.digimon.glyph.emulator.RomCatalog.hash(peerRom) == peerHash)
                    val peer = NativeBattle.snapshot(peerRom, remote)
                    if (sender) NativeBattle.validateMixed(rom, peerRom, local, peer) else NativeBattle.validateMixed(peerRom, rom, peer, local)
                }
                handler.post { guard {
                    val plan = result.getOrThrow()
                    verified = plan
                    Log.i(TAG, "Validated native P2 dialogue with 74 edges per peer after ${SystemClock.elapsedRealtime()-linkStarted}ms")
                    if (sender) {
                        check(currentPetMatches()) { "Pet state changed outside native wait timers" }
                        if (!attempt.finalizeLink()) {
                            close("central cancelled before finalization")
                            return@guard
                        }
                        clientPhase = ClientPhase.COMMIT
                        write(byteArrayOf(BattleProtocol.COMMIT) + requireNotNull(expectedCommit))
                    } else finishPeripheral()
                } }
            }
        }

        private fun currentPetMatches(): Boolean {
            val recent = attempt.checkpoint ?: return false
            val before = validatedLocal ?: return false
            val diff = NativeBattle.petDifferences(recent, before)
            if (diff.isNotEmpty()) Log.w(TAG, "Pet state differences: $diff")
            return NativeBattle.samePetState(recent, before)
        }

        private fun finish(plan: NativeBattle.Plan, sender: Boolean) {
            stopRadio()
            handler.removeCallbacks(timeout)
            handler.removeCallbacks(linkTimeout)
            onCommit(attempt, plan, sender)
            Log.i(TAG, "Native battle committed")
            // Leave the server up for the final write response to reach the central.
            if (sender) close("central finished") else handler.postDelayed({ close("peripheral finished") }, 750)
        }

        private fun stopRadio() {
            if (radioClosed) return
            radioClosed = true
            runCatching { scanner?.stopScan(scanning) }
            runCatching { advertiser?.stopAdvertising(advertising) }
        }

        fun close(reason: String) {
            if (session !== this) return
            session = null
            attempt.cancel()
            attempt.abandonLink()
            handler.removeCallbacks(timeout)
            handler.removeCallbacks(linkTimeout)
            stopRadio()
            runCatching { client?.disconnect() }
            runCatching { client?.close() }
            runCatching { peripheralPeer?.let { server?.cancelConnection(it) } }
            runCatching { server?.close() }
            client = null
            server = null
            Log.i(TAG, "Closed battle radio ($reason) scans=$scans decoded=$decoded")
        }
    }

    private enum class ClientPhase { CONNECT, MTU, SEND, SELECT_PAGE, READ_PAGE, VALIDATE, COMMIT }
}
