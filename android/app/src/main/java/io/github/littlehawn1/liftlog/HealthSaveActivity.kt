package io.github.littlehawn1.liftlog

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Saves finished Lift Log workouts to Health Connect, so apps that read it (Lose It, Google Fit…) see each workout and its
 * calories. Lift Log opens this with  liftlog://health?d={"id","title","start","end","kcal"}  (times in epoch ms) after a
 * workout is finished, or with  d={"items":[…same…]}  to send past workouts in one go. It asks for Health Connect permission the first time, saves, shows a short message and closes,
 * leaving the user back in Lift Log. Saving the same workout again replaces it (same clientRecordId), never duplicates it.
 */
class HealthSaveActivity : ComponentActivity() {
    private val perms = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class),
    )
    private val contract: ActivityResultContract<Set<String>, Set<String>> = PermissionController.createRequestPermissionResultContract()
    private val ask = registerForActivityResult(contract) { granted ->
        if (granted.containsAll(perms)) save() else done("Health Connect permission wasn’t given, so the workout wasn’t sent.")
    }
    private var payload: JSONObject? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        payload = try { intent?.data?.getQueryParameter("d")?.let { JSONObject(it) } } catch (e: Exception) { null }
        if (payload == null) { done("Nothing to send."); return }
        when (HealthConnectClient.getSdkStatus(this)) {
            HealthConnectClient.SDK_AVAILABLE -> Unit
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> { openStore(); done("Update Health Connect, then send the workout again."); return }
            else -> { done("Health Connect isn’t available on this phone."); return }
        }
        lifecycleScope.launch {
            try {
                val granted = HealthConnectClient.getOrCreate(this@HealthSaveActivity).permissionController.getGrantedPermissions()
                if (granted.containsAll(perms)) save() else ask.launch(perms)
            } catch (e: Exception) { done("Couldn’t reach Health Connect: ${e.message}") }
        }
    }

    private fun records(p: JSONObject): List<androidx.health.connect.client.records.Record> {
        val id = p.optString("id").ifEmpty { "w" + p.optLong("start") }
        val start = Instant.ofEpochMilli(p.getLong("start"))
        var end = Instant.ofEpochMilli(p.getLong("end"))
        if (!end.isAfter(start)) end = start.plusSeconds(60)
        val zone = ZoneId.systemDefault().rules
        val title = p.optString("title").ifEmpty { "Lift Log workout" }
        val out = mutableListOf<androidx.health.connect.client.records.Record>(
            ExerciseSessionRecord(
                startTime = start, startZoneOffset = zone.getOffset(start),
                endTime = end, endZoneOffset = zone.getOffset(end),
                exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
                title = title,
                metadata = Metadata.manualEntry(clientRecordId = "liftlog-session-$id", clientRecordVersion = 1),
            )
        )
        val kcal = p.optDouble("kcal", 0.0)
        if (kcal > 0) out.add(
            ActiveCaloriesBurnedRecord(
                startTime = start, startZoneOffset = zone.getOffset(start),
                endTime = end, endZoneOffset = zone.getOffset(end),
                energy = Energy.kilocalories(kcal),
                metadata = Metadata.manualEntry(clientRecordId = "liftlog-kcal-$id", clientRecordVersion = 1),
            )
        )
        return out
    }

    private fun save() {
        val p = payload ?: return done("Nothing to send.")
        lifecycleScope.launch {
            try {
                val items = p.optJSONArray("items")
                val list = if (items != null) (0 until items.length()).map { items.getJSONObject(it) } else listOf(p)
                val client = HealthConnectClient.getOrCreate(this@HealthSaveActivity)
                var sent = 0
                for (chunk in list.chunked(100)) { // keeps each request well under Health Connect's limits
                    client.insertRecords(chunk.flatMap { records(it) })
                    sent += chunk.size
                }
                done(when {
                    items != null -> "Sent $sent workout${if (sent == 1) "" else "s"} to Health Connect."
                    p.optDouble("kcal", 0.0) > 0 -> "Sent to Health Connect: ${p.optString("title")}, ${p.optDouble("kcal").toInt()} kcal."
                    else -> "Sent to Health Connect: ${p.optString("title")}."
                })
            } catch (e: Exception) { done("Couldn’t save to Health Connect: ${e.message}") }
        }
    }

    private fun openStore() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding"))) } catch (_: Exception) {}
    }

    private fun done(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
        finish()
    }
}
