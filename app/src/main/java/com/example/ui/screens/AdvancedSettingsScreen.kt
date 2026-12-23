package com.example.ui.screens

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import com.example.data.model.BlockedDevice
import com.example.data.model.ConnectedDevice
import com.example.data.model.NetworkStatus
import com.example.data.model.TrafficStats
import com.example.data.network.AdvancedRouterApi
import com.example.data.network.HiLinkClient
import com.example.data.schedule.RouterAlarmReceiver
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun prefs(context: Context) =
    context.getSharedPreferences("advanced_local", Context.MODE_PRIVATE)

private fun logEvent(context: Context, text: String) {
    val p = prefs(context)
    val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
    val old = p.getString("event_log", "") ?: ""
    val lines = (listOf("$stamp — $text") + old.lines()).take(100)
    p.edit().putString("event_log", lines.joinToString("\n")).apply()
}

private fun notifyUser(context: Context, title: String, body: String) {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        manager.createNotificationChannel(
            NotificationChannel("router_alerts", "تنبيهات الراوتر", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }
    val notification = NotificationCompat.Builder(context, "router_alerts")
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle(title)
        .setContentText(body)
        .setAutoCancel(true)
        .build()
    runCatching { manager.notify((System.currentTimeMillis() % 100000).toInt(), notification) }
}

private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .joinToString("") { "%02x".format(it) }

private fun fmtBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", bytes / 1e9)
    bytes >= 1_000_000 -> String.format(Locale.US, "%.1f MB", bytes / 1e6)
    bytes >= 1_000 -> String.format(Locale.US, "%.1f KB", bytes / 1e3)
    else -> "$bytes B"
}

private fun fmtDuration(seconds: Long): String {
    if (seconds <= 0) return "غير متاح"
    val d = seconds / 86400
    val h = (seconds % 86400) / 3600
    val m = (seconds % 3600) / 60
    return listOfNotNull(
        if (d > 0) "$d يوم" else null,
        if (h > 0) "$h ساعة" else null,
        if (m > 0) "$m دقيقة" else null
    ).joinToString(" ").ifBlank { "أقل من دقيقة" }
}

/** App lock gate: PIN (hashed) + biometric when available. */
@Composable
fun AppLockGate(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val storedHash = remember { prefs(context).getString("app_lock_hash", "") ?: "" }
    var unlocked by remember { mutableStateOf(storedHash.isBlank()) }
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    if (unlocked) {
        content()
        return
    }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("التطبيق مقفول", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter { c -> c.isDigit() }.take(8) },
            label = { Text("رقم PIN") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true
        )
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            if (sha256(pin) == storedHash) unlocked = true else error = "PIN غلط."
        }) { Text("فتح") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            val activity = context as? Activity
            if (activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val prompt = BiometricPrompt.Builder(context)
                    .setTitle("فتح راوتري Flybox")
                    .setNegativeButton("إلغاء", context.mainExecutor) { _, _ -> }
                    .build()
                prompt.authenticate(
                    CancellationSignal(), context.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            unlocked = true
                        }
                    }
                )
            } else {
                error = "البصمة غير متاحة على الجهاز ده، استخدم PIN."
            }
        }) { Text("فتح بالبصمة") }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: String,
    password: Boolean = false, numeric: Boolean = false, singleLine: Boolean = true
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        visualTransformation = if (password) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text
        ),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun AdvancedSettingsScreen(
    client: HiLinkClient,
    devices: List<ConnectedDevice>,
    blockedDevices: List<BlockedDevice>,
    traffic: TrafficStats,
    status: NetworkStatus
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val api = remember(client) { AdvancedRouterApi(client) }
    var busy by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf("كل ميزة هنا بتتنفذ على الراوتر فعليًا، ولو مسارها مش متاح على جهازك هتظهر رسالة صريحة بالسبب.") }

    fun run(label: String, block: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            output = try {
                val result = block()
                logEvent(context, "$label: نجح")
                result
            } catch (e: Exception) {
                logEvent(context, "$label: فشل — ${e.message}")
                "فشل $label: ${e.message}"
            }
            busy = false
        }
    }

    // Save widget snapshot + daily usage point (honest: last known values).
    LaunchedEffect(devices.size, traffic.monthDownloadBytes, status.signalBars) {
        val p = prefs(context)
        val monthBytes = traffic.monthDownloadBytes + traffic.monthUploadBytes
        p.edit()
            .putString("widget_signal", "${status.signalBars}/${status.maxSignalBars}")
            .putString("widget_usage", if (traffic.hasMonthlyStats) fmtBytes(monthBytes) else "غير متاح")
            .putString("widget_devices", devices.size.toString())
            .putString(
                "widget_updated",
                "آخر تحديث " + SimpleDateFormat("HH:mm", Locale.US).format(Date())
            )
            .apply()
        if (traffic.hasMonthlyStats) {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            p.edit().putLong("usage_$today", monthBytes).apply()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Text("كل إعدادات الراوتر", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (busy) Text("جارٍ التنفيذ على الراوتر…", color = MaterialTheme.colorScheme.primary)
        Card(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            shape = RoundedCornerShape(12.dp)
        ) {
            Text(output, Modifier.padding(12.dp))
        }
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("router", output))
        }) { Text("نسخ النتيجة/التقرير") }

        // ---- 1 Parental ----
        var parentalIndex by remember { mutableStateOf("") }
        var parentalMac by remember { mutableStateOf(devices.firstOrNull()?.macAddress ?: "") }
        var parentalName by remember { mutableStateOf(devices.firstOrNull()?.displayName ?: "") }
        var parentalStart by remember { mutableStateOf("09:00") }
        var parentalEnd by remember { mutableStateOf("22:00") }
        var parentalDays by remember { mutableStateOf("1,2,3,4,5,6,7") }
        var parentalSites by remember { mutableStateOf("") }
        var parentalOn by remember { mutableStateOf(true) }
        Section("التحكم الأسري (من الراوتر)") {
            Text("الأجهزة المتصلة: " + devices.joinToString("، ") { it.displayName }.ifBlank { "لا يوجد" })
            Field(parentalMac, { parentalMac = it }, "MAC الجهاز")
            Field(parentalName, { parentalName = it }, "اسم الجهاز")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field(parentalStart, { parentalStart = it }, "من ساعة") }
                Box(Modifier.weight(1f)) { Field(parentalEnd, { parentalEnd = it }, "إلى ساعة") }
            }
            Field(parentalDays, { parentalDays = it }, "الأيام (أرقام مفصولة بفاصلة)")
            Field(parentalSites, { parentalSites = it }, "مواقع محظورة (اختياري)")
            Field(parentalIndex, { parentalIndex = it }, "رقم قاعدة للتعديل/الحذف (فاضي = إضافة)", numeric = true)
            SwitchRow("القاعدة مفعلة", parentalOn) { parentalOn = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { run("عرض التحكم الأسري") { api.fetchParental() } }) { Text("عرض القواعد") }
                Button(onClick = {
                    run("حفظ قاعدة أسرية") {
                        api.saveParentalRule(
                            parentalIndex.toIntOrNull()?.minus(1),
                            parentalMac.trim(), parentalName.trim(),
                            parentalStart.trim(), parentalEnd.trim(),
                            parentalDays.trim(), parentalOn, parentalSites.trim()
                        )
                    }
                }) { Text("حفظ") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("تفعيل/إيقاف قاعدة") {
                        val i = (parentalIndex.toIntOrNull() ?: 1) - 1
                        api.toggleParentalRule(i, parentalOn)
                    }
                }) { Text("تفعيل/إيقاف") }
                OutlinedButton(onClick = {
                    run("حذف قاعدة أسرية") {
                        api.deleteParentalRule((parentalIndex.toIntOrNull() ?: 1) - 1)
                    }
                }) { Text("حذف القاعدة") }
            }
        }

        // ---- 2 Statistics + chart + monthly alert ----
        var monthlyLimitGb by remember {
            mutableStateOf(prefs(context).getString("monthly_limit_gb", "") ?: "")
        }
        Section("الإحصائيات والاستهلاك") {
            Text(
                "حالي (جلسة): " + if (traffic.hasSessionStats)
                    fmtBytes(traffic.currentDownloadBytes + traffic.currentUploadBytes) +
                        " — مدة " + fmtDuration(traffic.currentConnectSeconds)
                else "غير متاح"
            )
            Text(
                "شهري: " + if (traffic.hasMonthlyStats)
                    fmtBytes(traffic.monthDownloadBytes + traffic.monthUploadBytes) +
                        " — مدة " + fmtDuration(traffic.monthDurationSeconds)
                else "غير متاح من الراوتر"
            )
            Text(
                "إجمالي: " + if (traffic.hasCumulativeStats)
                    fmtBytes(traffic.totalDownloadBytes + traffic.totalUploadBytes) else "غير متاح"
            )
            // Daily chart from locally recorded monthly-counter points.
            val points = remember {
                val p = prefs(context)
                p.all.entries.filter { it.key.startsWith("usage_") }
                    .mapNotNull { (k, v) -> (v as? Long)?.let { k.removePrefix("usage_") to it } }
                    .sortedBy { it.first }.takeLast(14)
            }
            if (points.size >= 2) {
                Text("رسم الاستهلاك (نقاط مسجلة محليًا من عداد الراوتر الشهري):")
                val max = points.maxOf { it.second }.coerceAtLeast(1)
                Row(
                    Modifier.fillMaxWidth().height(90.dp),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    points.forEach { (day, bytes) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .height((70f * bytes / max).dp.coerceAtLeast(4.dp))
                                    .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                            )
                            Text(day.takeLast(2), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            } else {
                Text("الرسم البياني هيظهر بعد تسجيل نقطتين على الأقل في أيام مختلفة.")
            }
            Field(monthlyLimitGb, { monthlyLimitGb = it }, "تنبيه عند استهلاك شهري (GB)", numeric = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { run("الإحصائيات") { api.fetchStatistics() } }) { Text("تحديث من الراوتر") }
                OutlinedButton(onClick = {
                    prefs(context).edit().putString("monthly_limit_gb", monthlyLimitGb).apply()
                    output = "اتحفظ حد التنبيه الشهري محليًا."
                }) { Text("حفظ الحد") }
                OutlinedButton(onClick = { run("تصفير الإحصائيات") { api.clearStatistics() } }) {
                    Text("تصفير")
                }
            }
        }

        // ---- 3 SMS ----
        var smsPhone by remember { mutableStateOf("") }
        var smsText by remember { mutableStateOf("") }
        var smsIndex by remember { mutableStateOf("") }
        Section("رسائل شريحة الراوتر SMS") {
            Button(onClick = {
                run("قراءة الرسائل") {
                    val list = api.fetchSms()
                    if (list.isEmpty()) "مفيش رسائل في الشريحة."
                    else list.joinToString("\n\n") {
                        "[${it.index}] ${it.phone} — ${it.date}\n${it.content}"
                    }
                }
            }) { Text("قراءة الرسائل") }
            Field(smsPhone, { smsPhone = it }, "رقم للإرسال", numeric = true)
            Field(smsText, { smsText = it }, "نص الرسالة")
            Button(onClick = {
                run("إرسال SMS") { api.sendSms(smsPhone.trim(), smsText.trim()) }
            }) { Text("إرسال") }
            Field(smsIndex, { smsIndex = it }, "رقم رسالة للحذف [بين قوسين]", numeric = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("حذف SMS") { api.deleteSms(smsIndex.trim()) }
                }) { Text("حذف الرسالة") }
                OutlinedButton(onClick = {
                    run("إعدادات SMS") { api.smsSettingsSummary() }
                }) { Text("الإعدادات والعدد") }
            }
        }

        // ---- 4 Devices ----
        var deviceMac by remember { mutableStateOf(devices.firstOrNull()?.macAddress ?: "") }
        var deviceNewName by remember { mutableStateOf("") }
        Section("الأجهزة") {
            Text("متصلة الآن (${devices.size}):")
            devices.forEach { d ->
                Text(
                    "• ${d.displayName} — ${d.ipAddress} — ${d.band.labelAr}" +
                        (d.associatedTimeSeconds?.let { " — متصل من ${fmtDuration(it)}" } ?: "")
                )
            }
            Text("محظورة (${blockedDevices.size}): " +
                blockedDevices.joinToString("، ") { it.displayName }.ifBlank { "لا يوجد" })
            Field(deviceMac, { deviceMac = it }, "MAC جهاز")
            Field(deviceNewName, { deviceNewName = it }, "اسم جديد")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    run("إعادة تسمية جهاز") { api.renameDevice(deviceMac.trim(), deviceNewName.trim()) }
                }) { Text("إعادة تسمية") }
                OutlinedButton(onClick = {
                    run("حذف جهاز من القائمة") { api.deleteDevice(deviceMac.trim()) }
                }) { Text("حذف من القائمة") }
            }
        }

        // ---- 5 Wi-Fi ----
        var ssidIndex by remember { mutableStateOf("0") }
        var newSsid by remember { mutableStateOf("") }
        var newWifiPass by remember { mutableStateOf("") }
        var channel by remember { mutableStateOf("") }
        var bandwidth by remember { mutableStateOf("") }
        var wifiMode by remember { mutableStateOf("") }
        var nightMode by remember { mutableStateOf(false) }
        var pmf by remember { mutableStateOf(false) }
        Section("الواي فاي") {
            Button(onClick = { run("عرض الواي فاي") { api.wifiSummary() } }) { Text("عرض الشبكات والإعدادات") }
            Field(ssidIndex, { ssidIndex = it }, "رقم الشبكة (0 = الرئيسية)", numeric = true)
            Field(newSsid, { newSsid = it }, "اسم شبكة جديد")
            Field(newWifiPass, { newWifiPass = it }, "باسورد واي فاي جديد", password = true)
            Button(onClick = {
                run("تغيير الواي فاي") {
                    api.setWifiSsid(ssidIndex.toIntOrNull() ?: 0, newSsid.trim(), newWifiPass)
                }
            }) { Text("تطبيق الاسم/الباسورد") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل الواي فاي") { api.setWifiEnabled(true) } }) {
                    Text("تشغيل الواي فاي")
                }
                OutlinedButton(onClick = { run("إيقاف الواي فاي") { api.setWifiEnabled(false) } }) {
                    Text("إيقاف الواي فاي")
                }
                OutlinedButton(onClick = { run("WPS") { api.startWpsPbc() } }) { Text("WPS PBC") }
            }
            Field(channel, { channel = it }, "القناة (فاضي = بدون تغيير)", numeric = true)
            Field(bandwidth, { bandwidth = it }, "عرض النطاق MHz (فاضي = بدون تغيير)", numeric = true)
            Field(wifiMode, { wifiMode = it }, "وضع 802.11 (فاضي = بدون تغيير)")
            SwitchRow("الإعدادات الليلية", nightMode) { nightMode = it }
            SwitchRow("PMF (802.11w)", pmf) { pmf = it }
            Button(onClick = {
                run("واي فاي متقدم") {
                    api.setWifiAdvanced(
                        channel.trim().ifBlank { null },
                        bandwidth.trim().ifBlank { null },
                        wifiMode.trim().ifBlank { null },
                        nightMode, pmf
                    )
                }
            }) { Text("تطبيق المتقدم") }
            Text("شبكة الضيوف: من تبويب «المزايا» (متحقق منها هناك).")
        }

        // ---- Wi-Fi schedule from app ----
        var wifiOnTime by remember { mutableStateOf(prefs(context).getString("wifi_on_time", "07:00") ?: "07:00") }
        var wifiOffTime by remember { mutableStateOf(prefs(context).getString("wifi_off_time", "23:00") ?: "23:00") }
        Section("جدولة الواي فاي من التطبيق") {
            Field(wifiOnTime, { wifiOnTime = it }, "تشغيل الساعة (HH:mm)")
            Field(wifiOffTime, { wifiOffTime = it }, "إيقاف الساعة (HH:mm)")
            Button(onClick = {
                fun schedule(time: String, action: String, code: Int): Boolean {
                    val parts = time.split(":")
                    val h = parts.getOrNull(0)?.toIntOrNull() ?: return false
                    val m = parts.getOrNull(1)?.toIntOrNull() ?: return false
                    val cal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m)
                        set(Calendar.SECOND, 0)
                        if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
                    }
                    val intent = Intent(context, RouterAlarmReceiver::class.java).setAction(action)
                    val pending = PendingIntent.getBroadcast(
                        context, code, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending)
                    return true
                }
                val okOn = schedule(wifiOnTime.trim(), RouterAlarmReceiver.ACTION_WIFI_ON, 7101)
                val okOff = schedule(wifiOffTime.trim(), RouterAlarmReceiver.ACTION_WIFI_OFF, 7102)
                prefs(context).edit()
                    .putString("wifi_on_time", wifiOnTime.trim())
                    .putString("wifi_off_time", wifiOffTime.trim()).apply()
                output = if (okOn && okOff)
                    "اتجدول الواي فاي: تشغيل $wifiOnTime وإيقاف $wifiOffTime. لازم الموبايل يكون على واي فاي الراوتر وقت التنفيذ."
                else "صيغة الوقت غلط، اكتبها HH:mm."
                logEvent(context, "جدولة واي فاي $wifiOnTime/$wifiOffTime")
            }) { Text("حفظ الجدولة") }
        }

        // ---- 6 Network ----
        var netMode by remember { mutableStateOf("00") }
        Section("الشبكة") {
            Button(onClick = { run("عرض الشبكة") { api.networkSummary() } }) { Text("عرض الحالة وAPN والإيثرنت") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل البيانات") { api.setMobileData(true) } }) {
                    Text("تشغيل بيانات الجوال")
                }
                OutlinedButton(onClick = { run("إيقاف البيانات") { api.setMobileData(false) } }) {
                    Text("إيقاف بيانات الجوال")
                }
            }
            Field(netMode, { netMode = it }, "وضع مفضل: 00 تلقائي، 03 ‏4G، 02 ‏3G")
            Button(onClick = {
                run("وضع الشبكة") { api.setNetworkMode(netMode.trim()) }
            }) { Text("تطبيق وضع الشبكة") }
        }

        // ---- 7 Security ----
        var dmzIp by remember { mutableStateOf("") }
        var sipPort by remember { mutableStateOf("5060") }
        var filterValue by remember { mutableStateOf("") }
        Section("الحماية والتصفية") {
            Button(onClick = { run("عرض الحماية") { api.securitySummary() } }) { Text("عرض كل الحماية") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("جدار الحماية") { api.setFirewall(true) } }) { Text("جدار: تشغيل") }
                OutlinedButton(onClick = { run("جدار الحماية") { api.setFirewall(false) } }) { Text("جدار: إيقاف") }
                OutlinedButton(onClick = { run("UPnP") { api.setUpnp(true) } }) { Text("UPnP: تشغيل") }
                OutlinedButton(onClick = { run("UPnP") { api.setUpnp(false) } }) { Text("UPnP: إيقاف") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("NAT") { api.setNat(true) } }) { Text("NAT: 1") }
                OutlinedButton(onClick = { run("NAT") { api.setNat(false) } }) { Text("NAT: 0") }
            }
            Field(dmzIp, { dmzIp = it }, "IP جهاز DMZ")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("DMZ") { api.setDmz(true, dmzIp.trim()) } }) { Text("DMZ: تشغيل") }
                OutlinedButton(onClick = { run("DMZ") { api.setDmz(false, null) } }) { Text("DMZ: إيقاف") }
            }
            Field(sipPort, { sipPort = it }, "منفذ SIP ALG", numeric = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("SIP ALG") { api.setSipAlg(true, sipPort.trim()) } }) {
                    Text("SIP: تشغيل")
                }
                OutlinedButton(onClick = { run("SIP ALG") { api.setSipAlg(false, null) } }) { Text("SIP: إيقاف") }
            }
            Field(filterValue, { filterValue = it }, "قيمة تصفية (IP أو نطاق)")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("إضافة تصفية IP") { api.addFilterEntry("ip", filterValue.trim()) }
                }) { Text("إضافة IP") }
                OutlinedButton(onClick = {
                    run("إضافة نطاق") { api.addFilterEntry("url", filterValue.trim()) }
                }) { Text("إضافة نطاق") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("وضع تصفية IP") { api.setFilterMode("ip", true) }
                }) { Text("IP: قائمة حظر") }
                OutlinedButton(onClick = {
                    run("وضع تصفية نطاقات") { api.setFilterMode("url", true) }
                }) { Text("نطاقات: قائمة حظر") }
            }
            Text("تصفية MAC والحظر: من تبويبي الأجهزة والمحظورة (صيغة E المتحقق منها).")
        }

        // ---- 8 System ----
        var pingTarget by remember { mutableStateOf("8.8.8.8") }
        var rebootTime by remember { mutableStateOf("04:00") }
        var adminUser by remember { mutableStateOf("admin") }
        var adminCurrent by remember { mutableStateOf("") }
        var adminNew by remember { mutableStateOf("") }
        var adminConfirm by remember { mutableStateOf(false) }
        var pinCurrent by remember { mutableStateOf("") }
        var pinNew by remember { mutableStateOf("") }
        Section("النظام") {
            Button(onClick = { run("معلومات النظام") { api.systemSummary() } }) {
                Text("معلومات الجهاز والإشارة والوقت وPIN")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("SNTP") { api.setSntp(true) } }) { Text("SNTP: تشغيل") }
                OutlinedButton(onClick = { run("SNTP") { api.setSntp(false) } }) { Text("SNTP: إيقاف") }
                OutlinedButton(onClick = { run("فحص تحديث") { api.checkUpdate() } }) { Text("فحص تحديث") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تحديث تلقائي") { api.setAutoUpdate(true) } }) {
                    Text("تحديث تلقائي: تشغيل")
                }
                OutlinedButton(onClick = { run("تحديث تلقائي") { api.setAutoUpdate(false) } }) {
                    Text("تحديث تلقائي: إيقاف")
                }
            }
            Field(pingTarget, { pingTarget = it }, "هدف التشخيص ping")
            Button(onClick = { run("تشخيص ping") { api.pingDiagnosis(pingTarget.trim()) } }) {
                Text("تشخيص")
            }
            Field(rebootTime, { rebootTime = it }, "وقت إعادة التشغيل المجدولة من الراوتر")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("عرض إعادة مجدولة") { api.scheduledRebootSummary() }
                }) { Text("عرض المجدولة") }
                OutlinedButton(onClick = {
                    run("تفعيل إعادة مجدولة") { api.setScheduledReboot(true, rebootTime.trim()) }
                }) { Text("تفعيل") }
                OutlinedButton(onClick = {
                    run("إيقاف إعادة مجدولة") { api.setScheduledReboot(false, "") }
                }) { Text("إيقاف") }
            }
            Field(adminUser, { adminUser = it }, "اسم مستخدم الأدمن")
            Field(adminCurrent, { adminCurrent = it }, "باسورد الأدمن الحالي", password = true)
            Field(adminNew, { adminNew = it }, "باسورد أدمن جديد", password = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = adminConfirm, onCheckedChange = { adminConfirm = it })
                Text("متأكد، وهسجل دخول بالباسورد الجديد بعدها")
            }
            Button(
                enabled = adminConfirm,
                onClick = {
                    run("تغيير باسورد الأدمن") {
                        api.changeAdminPassword(adminUser.trim(), adminCurrent, adminNew)
                    }
                }
            ) { Text("تغيير باسورد الأدمن") }
            Field(pinCurrent, { pinCurrent = it }, "PIN الشريحة الحالي", password = true, numeric = true)
            Field(pinNew, { pinNew = it }, "PIN جديد (لتغيير PIN)", password = true, numeric = true)
            Button(onClick = {
                run("عملية PIN") { api.pinOperate("2", pinCurrent.trim(), pinNew.trim()) }
            }) { Text("تغيير PIN الشريحة") }
        }

        // ---- 9 DHCP ----
        var dhcpStart by remember { mutableStateOf("192.168.1.100") }
        var dhcpEnd by remember { mutableStateOf("192.168.1.200") }
        var dhcpLease by remember { mutableStateOf("") }
        var reserveMac by remember { mutableStateOf(devices.firstOrNull()?.macAddress ?: "") }
        var reserveIp by remember { mutableStateOf("") }
        var reserveName by remember { mutableStateOf("") }
        Section("DHCP وحجز IP") {
            Button(onClick = { run("عرض DHCP") { api.dhcpSummary() } }) { Text("عرض إعدادات DHCP") }
            Field(dhcpStart, { dhcpStart = it }, "بداية النطاق")
            Field(dhcpEnd, { dhcpEnd = it }, "نهاية النطاق")
            Field(dhcpLease, { dhcpLease = it }, "مدة الإيجار بالثواني (اختياري)", numeric = true)
            Button(onClick = {
                run("نطاق DHCP") {
                    api.setDhcpRange(dhcpStart.trim(), dhcpEnd.trim(), dhcpLease.trim().ifBlank { null })
                }
            }) { Text("تطبيق النطاق") }
            Field(reserveMac, { reserveMac = it }, "MAC للحجز")
            Field(reserveIp, { reserveIp = it }, "IP ثابت")
            Field(reserveName, { reserveName = it }, "اسم الجهاز")
            Button(onClick = {
                run("حجز IP") {
                    api.addDhcpReservation(reserveMac.trim(), reserveIp.trim(), reserveName.trim())
                }
            }) { Text("إضافة حجز IP ثابت") }
        }

        // ---- Alerts ----
        var alertNewDevice by remember { mutableStateOf(prefs(context).getBoolean("alert_new_device", true)) }
        var alertSms by remember { mutableStateOf(prefs(context).getBoolean("alert_sms", true)) }
        var alertSignal by remember { mutableStateOf(prefs(context).getBoolean("alert_signal", true)) }
        var alertUsage by remember { mutableStateOf(prefs(context).getBoolean("alert_usage", true)) }
        var alertOffline by remember { mutableStateOf(prefs(context).getBoolean("alert_offline", true)) }
        Section("التنبيهات") {
            SwitchRow("جهاز جديد اتصل", alertNewDevice) { alertNewDevice = it }
            SwitchRow("رسالة SMS جديدة", alertSms) { alertSms = it }
            SwitchRow("الإشارة ضعفت", alertSignal) { alertSignal = it }
            SwitchRow("الاستهلاك قرب الحد الشهري", alertUsage) { alertUsage = it }
            SwitchRow("الراوتر فصل/رجع", alertOffline) { alertOffline = it }
            Button(onClick = {
                val p = prefs(context)
                p.edit()
                    .putBoolean("alert_new_device", alertNewDevice)
                    .putBoolean("alert_sms", alertSms)
                    .putBoolean("alert_signal", alertSignal)
                    .putBoolean("alert_usage", alertUsage)
                    .putBoolean("alert_offline", alertOffline)
                    .apply()
                run("فحص التنبيهات") {
                    val notes = mutableListOf<String>()
                    val known = (p.getString("known_macs", "") ?: "").split(",").filter { it.isNotBlank() }.toSet()
                    val current = devices.map { it.macAddress.uppercase() }.toSet()
                    if (alertNewDevice && known.isNotEmpty()) {
                        val fresh = current - known
                        if (fresh.isNotEmpty()) {
                            val msg = "جهاز جديد اتصل (${fresh.size})"
                            notifyUser(context, "راوتري Flybox", msg); notes.add(msg)
                        }
                    }
                    p.edit().putString("known_macs", current.joinToString(",")).apply()
                    if (alertSignal && status.signalBars in 1..1) {
                        val msg = "إشارة الراوتر ضعيفة (${status.signalBars}/${status.maxSignalBars})"
                        notifyUser(context, "راوتري Flybox", msg); notes.add(msg)
                    }
                    val wasOnline = p.getBoolean("was_online", true)
                    if (alertOffline && wasOnline != status.isConnected) {
                        val msg = if (status.isConnected) "الراوتر رجع متصل" else "الراوتر فصل عن الشبكة"
                        notifyUser(context, "راوتري Flybox", msg); notes.add(msg)
                    }
                    p.edit().putBoolean("was_online", status.isConnected).apply()
                    val limitGb = (p.getString("monthly_limit_gb", "") ?: "").toDoubleOrNull()
                    if (alertUsage && limitGb != null && traffic.hasMonthlyStats) {
                        val usedGb = (traffic.monthDownloadBytes + traffic.monthUploadBytes) / 1e9
                        if (usedGb >= limitGb * 0.9) {
                            val msg = String.format(
                                Locale.US, "الاستهلاك الشهري %.1f من %.1f GB", usedGb, limitGb
                            )
                            notifyUser(context, "راوتري Flybox", msg); notes.add(msg)
                        }
                    }
                    if (alertSms) {
                        val sms = runCatching { api.fetchSms() }.getOrNull()
                        if (sms != null) {
                            val lastCount = p.getInt("sms_count", -1)
                            if (lastCount >= 0 && sms.size > lastCount) {
                                val msg = "رسالة SMS جديدة على شريحة الراوتر"
                                notifyUser(context, "راوتري Flybox", msg); notes.add(msg)
                            }
                            p.edit().putInt("sms_count", sms.size).apply()
                        }
                    }
                    if (notes.isEmpty()) "اتحفظت التنبيهات واتفحصت: مفيش حاجة تستاهل تنبيه دلوقتي."
                    else "تنبيهات:\n" + notes.joinToString("\n")
                }
            }) { Text("حفظ وفحص التنبيهات دلوقتي") }
            Text("الفحص بيتم وانت فاتح التطبيق، وفحص الأجهزة الدوري شغال من تبويب المزايا.")
        }

        // ---- Event log + backup/restore + app lock ----
        var backupText by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        Section("سجل الأحداث والنسخ الاحتياطي وقفل التطبيق") {
            Button(onClick = {
                output = prefs(context).getString("event_log", "")?.ifBlank { "السجل فاضي." }
                    ?: "السجل فاضي."
            }) { Text("عرض سجل الأحداث") }
            OutlinedButton(onClick = {
                prefs(context).edit().remove("event_log").apply()
                output = "اتمسح سجل الأحداث."
            }) { Text("مسح السجل") }
            Button(onClick = {
                val p = prefs(context)
                backupText = p.all.entries
                    .filter { it.key != "app_lock_hash" && !it.key.startsWith("usage_") }
                    .joinToString("\n") { "${it.key}=${it.value}" }
                output = "اتجهزت نسخة إعدادات التطبيق في الخانة تحت (من غير باسوردات). انسخها واحفظها."
            }) { Text("تصدير نسخة احتياطية") }
            Field(backupText, { backupText = it }, "النسخة الاحتياطية (للصق عند الاستعادة)", singleLine = false)
            OutlinedButton(onClick = {
                val editor = prefs(context).edit()
                var count = 0
                backupText.lines().forEach { line ->
                    val idx = line.indexOf('=')
                    if (idx > 0) {
                        val key = line.substring(0, idx).trim()
                        val value = line.substring(idx + 1)
                        if (key != "app_lock_hash") {
                            when {
                                value == "true" || value == "false" ->
                                    editor.putBoolean(key, value == "true")
                                value.toLongOrNull() != null && key == "sms_count" ->
                                    editor.putInt(key, value.toInt())
                                else -> editor.putString(key, value)
                            }
                            count++
                        }
                    }
                }
                editor.apply()
                output = "استُعيدت $count قيمة من النسخة الاحتياطية."
                logEvent(context, "استعادة نسخة احتياطية ($count)")
            }) { Text("استعادة النسخة") }
            Field(newPin, { newPin = it.filter { c -> c.isDigit() }.take(8) }, "PIN قفل التطبيق (4-8 أرقام)", password = true, numeric = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (newPin.length < 4) {
                        output = "PIN لازم 4 أرقام على الأقل."
                    } else {
                        prefs(context).edit().putString("app_lock_hash", sha256(newPin)).apply()
                        output = "اتفعل قفل التطبيق بـPIN (والبصمة لو متاحة). هيطلب الفتح عند تشغيل التطبيق."
                        logEvent(context, "تفعيل قفل التطبيق")
                    }
                }) { Text("تفعيل القفل") }
                OutlinedButton(onClick = {
                    prefs(context).edit().remove("app_lock_hash").apply()
                    output = "اتلغى قفل التطبيق."
                }) { Text("إلغاء القفل") }
            }
            Text("ويدجت الشاشة الرئيسية والاختصارات (حظر سريع/إعادة تشغيل/ضيف) متاحين من لانشر الموبايل بعد التثبيت.")
        }

        // ---- Probe ----
        Section("الفحص التشخيصي للمسارات") {
            Text("بيجرّب قراءة فقط على كل المسارات المرشحة ويعرض HTTP والكود وأسماء الوسوم، من غير قيم أو باسورد أو توكن. ابعت التقرير لو ميزة قالت غير متاحة.")
            Button(onClick = { run("الفحص التشخيصي") { api.probe() } }) {
                Text("تشغيل الفحص التشخيصي")
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
