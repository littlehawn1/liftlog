package io.github.littlehawn1.liftlog

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.UUID

/**
 * Weigh in on a Yunmai scale and hand the weight to Lift Log. Lift Log opens this with  liftlog://scale?u=lb|kg .
 *
 * Two Yunmai protocols (as documented by the open-source openScale project, which reverse-engineered them):
 *  - Connected models (Bluetooth names YUNMAI-ISSE…, YUNMAI-SIGNAL…, YUNMAI-ISM…, YUNMAI-ISC2P…, YUNMAI-Scale-3):
 *    service FFE0 / notify FFE4 carries measurements, service FFE5 / write FFE9 takes commands. Every packet is
 *    0D [ver] [len] [type] … [xor]. After a user + time setup and a "start" command, the final measurement arrives as
 *    type 02, with the time (u32, big-endian seconds) at byte 5 and the weight (u16 BE, 1/100 kg) at byte 13.
 *  - Broadcast-only "Yunmai X" models (e.g. YMBS-M268): no connection. The weight is in the advertisement's
 *    manufacturer data (14 bytes): signature 0B 74 17 (or 06 52 11) at 4–6, state at 8 (1 live, 2 stable, 3 final),
 *    weight u16 BE 1/100 kg at 9, impedance at 11, xor of bytes 7–12 at 13.
 * Only the weight is used. Nothing leaves the phone: the result goes straight back to Lift Log at …#scw=<kg>,<epoch ms>.
 */
@SuppressLint("MissingPermission") // permissions are checked in start() before any Bluetooth call
class ScaleActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var big: TextView
    private var adapter: BluetoothAdapter? = null
    private var scanning = false
    private var gatt: BluetoothGatt? = null
    private var finished = false
    private val ops = ArrayDeque<() -> Unit>() // GATT writes must go one at a time
    private var unitLb = true

    private val svcMeas = uuid16(0xFFE0); private val chrMeas = uuid16(0xFFE4)
    private val svcCmd = uuid16(0xFFE5); private val chrCmd = uuid16(0xFFE9)
    private val cccd = uuid16(0x2902)
    private val uid = 0x4C4C // Lift Log's own user slot on the scale ("LL"), so the Yunmai app's profile isn't touched

    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) start() else fail("Lift Log needs Bluetooth permission to read your scale.")
    }
    private val askEnable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (adapter?.isEnabled == true) start() else fail("Turn on Bluetooth to weigh in.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        unitLb = intent?.data?.getQueryParameter("u") != "kg"
        val pad = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 18f; gravity = Gravity.CENTER; text = "Getting ready…" }
        big = TextView(this).apply { textSize = 56f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; text = "" }
        val cancel = Button(this).apply { text = "Cancel"; setOnClickListener { stopAll(); finish() } }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(pad, pad, pad, pad)
            addView(TextView(this@ScaleActivity).apply { textSize = 24f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; text = "Weigh in" })
            addView(big); addView(status); addView(cancel)
        })
        adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
        if (adapter == null || !packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) { fail("This phone doesn’t support Bluetooth scales."); return }
        val need = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                   else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) start() else askPerms.launch(need)
    }

    private fun start() {
        val a = adapter ?: return
        if (!a.isEnabled) { askEnable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)); return }
        val scanner = a.bluetoothLeScanner ?: return fail("Bluetooth isn’t ready. Try again.")
        status.text = "Step on your scale."
        scanning = true
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCb)
        main.postDelayed({ if (!finished) fail("Didn’t hear from your scale. Step on it to wake it, then try again. (If the Yunmai app is open, close it first.)") }, 90_000)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (finished) return
            val rec = result.scanRecord ?: return
            // Broadcast models: the weight is in the advertisement itself.
            val msd = rec.manufacturerSpecificData
            for (i in 0 until msd.size()) {
                val f = parseAdv(msd.valueAt(i)) ?: continue
                if (f.second == 3) { done(f.first, System.currentTimeMillis()); return }
                main.post { big.text = show(f.first); status.text = "Hold still…" }
                return
            }
            // Connected models: connect by name.
            val name = rec.deviceName ?: return
            if (gatt == null && listOf("YUNMAI-ISSE", "YUNMAI-SIGNAL", "YUNMAI-ISM", "YUNMAI-ISC2P", "YUNMAI-Scale").any { name.startsWith(it) }) {
                stopScan()
                main.post { status.text = "Found your scale. Connecting…" }
                connect(result.device)
            }
        }
        override fun onScanFailed(errorCode: Int) { fail("Couldn’t search for your scale (error $errorCode). Try again.") }
    }

    /** (kg, state) from a Yunmai X advertisement, or null if it isn't one. */
    private fun parseAdv(p: ByteArray?): Pair<Double, Int>? {
        if (p == null || p.size != 14) return null
        val sig = (p[4].u() == 0x0B && p[5].u() == 0x74 && p[6].u() == 0x17) || (p[4].u() == 0x06 && p[5].u() == 0x52 && p[6].u() == 0x11)
        if (!sig) return null
        var x = 0; for (i in 7..12) x = x xor p[i].u()
        if (x != p[13].u()) return null
        val kg = ((p[9].u() shl 8) or p[10].u()) / 100.0
        return if (kg > 0) kg to p[8].u() else null
    }

    private fun connect(d: BluetoothDevice) {
        gatt = if (Build.VERSION.SDK_INT >= 23) d.connectGatt(this, false, gattCb, BluetoothDevice.TRANSPORT_LE) else d.connectGatt(this, false, gattCb)
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, st: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) { g.discoverServices(); return }
            if (newState == BluetoothProfile.STATE_DISCONNECTED && !finished) {
                g.close(); gatt = null; ops.clear()
                main.post { status.text = "Lost the scale. Step on it again…" }
                main.postDelayed({ if (!finished) { scanning = false; start() } }, 800)
            }
        }
        override fun onServicesDiscovered(g: BluetoothGatt, st: Int) {
            val cmd = g.getService(svcCmd)?.getCharacteristic(chrCmd)
            val meas = g.getService(svcMeas)?.getCharacteristic(chrMeas)
            if (cmd == null || meas == null) { fail("This Yunmai scale uses a format Lift Log doesn’t know yet."); return }
            ops.add { write(g, cmd, userPacket()) }
            ops.add { write(g, cmd, timePacket()) }
            ops.add {
                g.setCharacteristicNotification(meas, true)
                val desc = meas.getDescriptor(cccd)
                if (desc == null) next(g) else writeDesc(g, desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            }
            ops.add { write(g, cmd, byteArrayOf(0x0D, 0x05, 0x13, 0x00, 0x16)) } // "start measuring"
            main.post { status.text = "Connected. Stand still on the scale…" }
            next(g)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, st: Int) { next(g) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, st: Int) { next(g) }
        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) { @Suppress("DEPRECATION") frame(c.uuid, c.value) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { frame(c.uuid, value) }
    }

    private fun frame(ch: UUID, d: ByteArray?) {
        if (finished || ch != chrMeas || d == null || d.size < 4 || d[0].u() != 0x0D) return
        when (d[3].u()) {
            0x01 -> main.post { status.text = "Measuring… hold still." }
            0x02 -> if (d.size >= 15) {
                val kg = ((d[13].u() shl 8) or d[14].u()) / 100.0
                var ms = (((d[5].u().toLong() shl 24) or (d[6].u().toLong() shl 16) or (d[7].u().toLong() shl 8) or d[8].u().toLong())) * 1000
                if (ms < 315532800000L || ms > System.currentTimeMillis() + 86_400_000L) ms = System.currentTimeMillis()
                if (kg > 0) done(kg, ms)
            }
        }
    }

    private fun next(g: BluetoothGatt) { main.post { ops.removeFirstOrNull()?.invoke() } }

    @Suppress("DEPRECATION")
    private fun write(g: BluetoothGatt, c: BluetoothGattCharacteristic, v: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        else { c.value = v; c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; g.writeCharacteristic(c) }
    }

    @Suppress("DEPRECATION")
    private fun writeDesc(g: BluetoothGatt, d: BluetoothGattDescriptor, v: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) else { d.value = v; g.writeDescriptor(d) }
    }

    /** 0D 12 10 01 00 00 [uid BE] [height cm] [sex] [age] 55 5A 00 00 [unit 1 kg / 2 lb] [activity] [xor of bytes 1..] */
    private fun userPacket(): ByteArray {
        val p = byteArrayOf(0x0D, 0x12, 0x10, 0x01, 0x00, 0x00, (uid shr 8).toByte(), uid.toByte(), 175.toByte(), 0x01, 30, 0x55, 0x5A, 0x00, 0x00, (if (unitLb) 2 else 1).toByte(), 0x00, 0x00)
        p[p.lastIndex] = xor(p); return p
    }

    /** 0D 0D 11 [unix seconds BE] 00 00 00 00 00 [xor] */
    private fun timePacket(): ByteArray {
        val t = System.currentTimeMillis() / 1000
        val p = byteArrayOf(0x0D, 0x0D, 0x11, (t shr 24).toByte(), (t shr 16).toByte(), (t shr 8).toByte(), t.toByte(), 0, 0, 0, 0, 0, 0)
        p[p.lastIndex] = xor(p); return p
    }

    private fun xor(p: ByteArray): Byte { var x = 0; for (i in 1 until p.lastIndex) x = x xor p[i].u(); return x.toByte() }

    private fun show(kg: Double) = if (unitLb) "%.1f lb".format(kg / 0.45359237) else "%.1f kg".format(kg)

    private fun done(kg: Double, ms: Long) {
        if (finished) return
        finished = true
        main.post {
            stopAll()
            big.text = show(kg); status.text = "Got it."
            val k = Math.round(kg * 100) / 100.0
            try {
                val base = getString(R.string.launchUrl).substringBefore("#")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$base#scw=$k,$ms")).setClass(this, LauncherActivity::class.java))
            } catch (_: Exception) {}
            Toast.makeText(applicationContext, "Weighed in: ${show(kg)}", Toast.LENGTH_LONG).show()
            main.postDelayed({ finish() }, 400)
        }
    }

    private fun fail(msg: String) {
        if (finished) return
        finished = true
        main.post { stopAll(); status.text = msg; big.text = "" }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: Exception) {}
    }

    private fun stopAll() {
        stopScan(); ops.clear()
        try { gatt?.disconnect(); gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    override fun onDestroy() { finished = true; main.removeCallbacksAndMessages(null); stopAll(); super.onDestroy() }

    private fun Byte.u() = toInt() and 0xFF
    private fun uuid16(v: Int): UUID = UUID.fromString(String.format("0000%04x-0000-1000-8000-00805f9b34fb", v))
}
