package com.example.ui.screens

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
        Text("اكتب رقم PIN اللي عملته لقفل التطبيق، أو افتح بالبصمة.")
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

// ---------- Shared simple controls: no free typing unless truly necessary ----------

@Composable
private fun Section(title: String, description: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(description, style = MaterialTheme.typography.bodyMedium)
            content()
        }
    }
}

/** Only for truly necessary typing (new password, network name, message text...). */
@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: String, hint: String,
    password: Boolean = false, numeric: Boolean = false
) {
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Text(hint, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SwitchRow(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Switch(checked = checked, onCheckedChange = onChange)
        }
        Text(hint, style = MaterialTheme.typography.bodySmall)
    }
}

/** Pick from a ready list — tap, choose, done. */
@Composable
private fun ChoiceRow(
    label: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Text(label, fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(selected.ifBlank { "اختر…" })
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = { onSelect(option); open = false }
                    )
                }
            }
        }
    }
}

/** Time button that opens the phone time picker — no typing HH:mm. */
@Composable
private fun TimeButton(label: String, value: String, onPicked: (String) -> Unit) {
    val context = LocalContext.current
    Column {
        Text(label, fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = {
            val parts = value.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: 9
            val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
            TimePickerDialog(context, { _, hour, minute ->
                onPicked(String.format(Locale.US, "%02d:%02d", hour, minute))
            }, h, m, true).show()
        }) { Text("الساعة $value — دوس للتغيير") }
    }
}

private val dayNames = listOf("السبت", "الأحد", "الاثنين", "الثلاثاء", "الأربعاء", "الخميس", "الجمعة")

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
    var output by remember {
        mutableStateOf("كل زرار هنا بيشتغل على الراوتر على طول. لو ميزة فشلت هيظهر سبب الفشل هنا، ودوس «نسخ النتيجة» وابعتها.")
    }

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

    // ---- Parental state (auto-loaded from router) ----
    var parentalRules by remember { mutableStateOf<List<AdvancedRouterApi.ParentalRule>?>(null) }
    var parentalError by remember { mutableStateOf("") }
    var newRuleDevice by remember { mutableStateOf("") } // display name
    var newRuleStart by remember { mutableStateOf("09:00") }
    var newRuleEnd by remember { mutableStateOf("22:00") }
    var newRuleDays by remember { mutableStateOf(setOf(1, 2, 3, 4, 5, 6, 7)) }

    fun loadParental() {
        scope.launch {
            try {
                parentalRules = api.fetchParentalRules()
                parentalError = ""
            } catch (e: Exception) {
                parentalRules = emptyList()
                parentalError = "ما قدرناش نقرا قواعد التحكم الأسري من الراوتر: ${e.message}"
            }
        }
    }
    LaunchedEffect(Unit) { loadParental() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Text("إعدادات الراوتر", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("كل ميزة زرار أو سويتش بيشتغل على طول، والاختيارات من قوائم جاهزة. مفيش خانات تكتب فيها غير الضروري فعلًا وموضح تحتها.")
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
        }) { Text("نسخ النتيجة/الخطأ") }

        // ============ 1) التحكم الأسري — أول قسم ============
        Section(
            "التحكم الأسري",
            "بيحدد لكل جهاز ساعات مسموح فيها بالإنترنت من الراوتر نفسه. القواعد الحالية بتتقرا من الراوتر تلقائيًا تحت، وشغّل أو وقّف أي قاعدة بالسويتش."
        ) {
            when {
                parentalRules == null -> Text("جارٍ قراءة القواعد من الراوتر…")
                parentalError.isNotBlank() -> {
                    Text(parentalError, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("parental", parentalError))
                    }) { Text("نسخ الخطأ") }
                }
                parentalRules!!.isEmpty() -> Text("مفيش قواعد تحكم أسري على الراوتر دلوقتي. ضيف أول قاعدة من تحت.")
                else -> parentalRules!!.forEach { rule ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(rule.deviceName, fontWeight = FontWeight.Bold)
                            if (rule.start.isNotBlank() || rule.end.isNotBlank()) {
                                Text("مسموح بالإنترنت من ${rule.start} إلى ${rule.end}")
                            }
                            if (rule.days.isNotBlank()) Text("الأيام: ${rule.days}")
                            SwitchRow(
                                "القاعدة شغالة",
                                "شغّلها عشان الراوتر يطبق الساعات دي على الجهاز، ووقّفها عشان يبقى مفتوح على طول.",
                                rule.enabled
                            ) { on ->
                                run(if (on) "تفعيل قاعدة أسرية" else "إيقاف قاعدة أسرية") {
                                    val msg = api.toggleParentalRule(rule.index, on)
                                    parentalRules = api.fetchParentalRules()
                                    msg
                                }
                            }
                            OutlinedButton(onClick = {
                                run("حذف قاعدة أسرية") {
                                    val msg = api.deleteParentalRule(rule.index)
                                    parentalRules = api.fetchParentalRules()
                                    msg
                                }
                            }) { Text("حذف القاعدة دي") }
                        }
                    }
                }
            }
            OutlinedButton(onClick = { loadParental() }) { Text("تحديث القواعد من الراوتر") }

            Spacer(Modifier.height(8.dp))
            Text("إضافة قاعدة جديدة", fontWeight = FontWeight.Bold)
            Text("اختار الجهاز والأيام والساعات، ودوس إضافة. من غير كتابة أي حاجة.")
            if (devices.isEmpty()) {
                Text("مفيش أجهزة متصلة ظاهرة دلوقتي. اتأكد إنك على واي فاي الراوتر وارجع للشاشة دي.")
            } else {
                ChoiceRow(
                    "الجهاز",
                    devices.map { it.displayName },
                    newRuleDevice.ifBlank { devices.first().displayName }
                ) { newRuleDevice = it }
            }
            Text("الأيام اللي القاعدة تشتغل فيها:", fontWeight = FontWeight.Bold)
            dayNames.forEachIndexed { i, name ->
                val dayNumber = i + 1
                SwitchRow(name, "", dayNumber in newRuleDays) { on ->
                    newRuleDays = if (on) newRuleDays + dayNumber else newRuleDays - dayNumber
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TimeButton("الإنترنت يفتح", newRuleStart) { newRuleStart = it }
                TimeButton("الإنترنت يقفل", newRuleEnd) { newRuleEnd = it }
            }
            Button(
                enabled = devices.isNotEmpty() && newRuleDays.isNotEmpty(),
                onClick = {
                    val device = devices.firstOrNull { it.displayName == newRuleDevice }
                        ?: devices.firstOrNull()
                    if (device == null) {
                        output = "مفيش جهاز مختار. اتصل بواي فاي الراوتر الأول."
                    } else {
                        run("إضافة قاعدة أسرية") {
                            val msg = api.saveParentalRule(
                                null,
                                device.macAddress, device.displayName,
                                newRuleStart, newRuleEnd,
                                newRuleDays.sorted().joinToString(","),
                                true, ""
                            )
                            parentalRules = api.fetchParentalRules()
                            msg
                        }
                    }
                }
            ) { Text("إضافة القاعدة") }
            if (newRuleDays.isEmpty()) Text("اختار يوم واحد على الأقل عشان تقدر تضيف.")
        }

        // ============ 2) الإحصائيات ============
        var monthlyLimit by remember {
            mutableStateOf(prefs(context).getString("monthly_limit_gb", "200") ?: "200")
        }
        Section(
            "الاستهلاك والإحصائيات",
            "استهلاك الراوتر من عدّاداته هو: الجلسة الحالية والشهر والإجمالي. ده مش متبقي الباقة عند أورانج، ده اللي الراوتر عدّه."
        ) {
            Text(
                "الجلسة الحالية: " + if (traffic.hasSessionStats)
                    fmtBytes(traffic.currentDownloadBytes + traffic.currentUploadBytes) +
                        " — مدة " + fmtDuration(traffic.currentConnectSeconds)
                else "غير متاح"
            )
            Text(
                "الشهر: " + if (traffic.hasMonthlyStats)
                    fmtBytes(traffic.monthDownloadBytes + traffic.monthUploadBytes) +
                        " — مدة " + fmtDuration(traffic.monthDurationSeconds)
                else "غير متاح من الراوتر"
            )
            Text(
                "الإجمالي: " + if (traffic.hasCumulativeStats)
                    fmtBytes(traffic.totalDownloadBytes + traffic.totalUploadBytes) else "غير متاح"
            )
            val points = remember {
                val p = prefs(context)
                p.all.entries.filter { it.key.startsWith("usage_") }
                    .mapNotNull { (k, v) -> (v as? Long)?.let { k.removePrefix("usage_") to it } }
                    .sortedBy { it.first }.takeLast(14)
            }
            if (points.size >= 2) {
                Text("رسم الاستهلاك اليومي (من نقاط اتسجلت وانت فاتح التطبيق):")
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
                Text("الرسم البياني هيظهر بعد ما التطبيق يسجل الاستهلاك في يومين مختلفين.")
            }
            Text("نبهني لما استهلاك الشهر يقرب من:", fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("50", "100", "200", "300", "500").forEach { gb ->
                    if (monthlyLimit == gb) Button(onClick = {
                            monthlyLimit = gb
                            prefs(context).edit().putString("monthly_limit_gb", gb).apply()
                            output = "تمام، هنبهك لما استهلاك الشهر يقرب من $gb جيجا."
                        }) { Text("$gb جيجا") } else OutlinedButton(onClick = {
                            monthlyLimit = gb
                            prefs(context).edit().putString("monthly_limit_gb", gb).apply()
                            output = "تمام، هنبهك لما استهلاك الشهر يقرب من $gb جيجا."
                        }) { Text("$gb جيجا") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { run("الإحصائيات") { api.fetchStatistics() } }) {
                    Text("تحديث الأرقام من الراوتر")
                }
                OutlinedButton(onClick = { run("تصفير الإحصائيات") { api.clearStatistics() } }) {
                    Text("تصفير العدّادات")
                }
            }
            Text("التصفير بيصفّر عدّادات الراوتر بس، مش بيأثر على باقتك عند أورانج.")
        }

        // ============ 3) SMS ============
        var smsList by remember { mutableStateOf<List<AdvancedRouterApi.SmsItem>?>(null) }
        var smsPhone by remember { mutableStateOf("") }
        var smsText by remember { mutableStateOf("") }
        Section(
            "رسائل شريحة الراوتر",
            "الرسائل اللي بتوصل على شريحة الراوتر نفسها. دوس قراءة وهتظهر هنا، وكل رسالة جنبها زرار حذفها."
        ) {
            Button(onClick = {
                run("قراءة الرسائل") {
                    smsList = api.fetchSms()
                    if (smsList!!.isEmpty()) "مفيش رسائل في الشريحة."
                    else "عندك ${smsList!!.size} رسالة، ظاهرة تحت."
                }
            }) { Text("قراءة الرسائل") }
            smsList?.forEach { sms ->
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(sms.phone.ifBlank { "مرسل غير معروف" }, fontWeight = FontWeight.Bold)
                        if (sms.date.isNotBlank()) Text(sms.date)
                        Text(sms.content)
                        OutlinedButton(onClick = {
                            run("حذف رسالة") {
                                val msg = api.deleteSms(sms.index)
                                smsList = api.fetchSms()
                                msg
                            }
                        }) { Text("حذف الرسالة دي") }
                    }
                }
            }
            OutlinedButton(onClick = { run("إعدادات الرسائل") { api.smsSettingsSummary() } }) {
                Text("عدد الرسائل وإعداداتها")
            }
            Spacer(Modifier.height(4.dp))
            Text("إرسال رسالة من شريحة الراوتر", fontWeight = FontWeight.Bold)
            Field(smsPhone, { smsPhone = it }, "رقم الموبايل اللي هتبعتله", "اكتب الرقم بس، زي 01xxxxxxxxx.", numeric = true)
            Field(smsText, { smsText = it }, "نص الرسالة", "اكتب الرسالة اللي عاوز تبعتها.")
            Button(
                enabled = smsPhone.isNotBlank() && smsText.isNotBlank(),
                onClick = { run("إرسال رسالة") { api.sendSms(smsPhone.trim(), smsText.trim()) } }
            ) { Text("إرسال الرسالة") }
        }

        // ============ 4) الأجهزة ============
        var renameDeviceName by remember { mutableStateOf("") }
        var renameNewName by remember { mutableStateOf("") }
        Section(
            "الأجهزة المتصلة",
            "الأجهزة اللي على الشبكة دلوقتي، والمحظورة. الحظر وفك الحظر من تبويبي الأجهزة والمحظورة."
        ) {
            if (devices.isEmpty()) Text("مفيش أجهزة ظاهرة دلوقتي.")
            devices.forEach { d ->
                Text(
                    "• ${d.displayName} — ${d.band.labelAr}" +
                        (d.associatedTimeSeconds?.let { " — متصل من ${fmtDuration(it)}" } ?: "")
                )
            }
            Text("محظورة (${blockedDevices.size}): " +
                blockedDevices.joinToString("، ") { it.displayName }.ifBlank { "لا يوجد" })
            if (devices.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text("تغيير اسم جهاز", fontWeight = FontWeight.Bold)
                ChoiceRow(
                    "الجهاز",
                    devices.map { it.displayName },
                    renameDeviceName.ifBlank { devices.first().displayName }
                ) { renameDeviceName = it }
                Field(renameNewName, { renameNewName = it }, "الاسم الجديد", "اكتب الاسم اللي عاوز الجهاز يظهر بيه.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = renameNewName.isNotBlank(),
                        onClick = {
                            val device = devices.firstOrNull { it.displayName == renameDeviceName }
                                ?: devices.first()
                            run("تغيير اسم جهاز") { api.renameDevice(device.macAddress, renameNewName.trim()) }
                        }
                    ) { Text("تغيير الاسم") }
                    OutlinedButton(onClick = {
                        val device = devices.firstOrNull { it.displayName == renameDeviceName }
                            ?: devices.first()
                        run("حذف جهاز من القائمة") { api.deleteDevice(device.macAddress) }
                    }) { Text("حذف الجهاز من القائمة") }
                }
                Text("الحذف من القائمة مش حظر، الجهاز يقدر يتصل تاني. الحظر من تبويب الأجهزة.")
            }
        }

        // ============ 5) الواي فاي ============
        var ssidChoice by remember { mutableStateOf("الشبكة الرئيسية 2.4") }
        var newSsid by remember { mutableStateOf("") }
        var newWifiPass by remember { mutableStateOf("") }
        var channelChoice by remember { mutableStateOf("تلقائي (الراوتر يختار)") }
        var bandwidthChoice by remember { mutableStateOf("بدون تغيير") }
        var wifiModeChoice by remember { mutableStateOf("بدون تغيير") }
        var nightMode by remember { mutableStateOf(false) }
        var pmf by remember { mutableStateOf(false) }
        val ssidOptions = listOf("الشبكة الرئيسية 2.4", "الشبكة الرئيسية 5", "شبكة إضافية 1", "شبكة إضافية 2")
        Section(
            "الواي فاي",
            "اسم الشبكة وكلمة سرها، وتشغيل أو إيقاف الواي فاي كله. شبكة الضيوف من تبويب المزايا."
        ) {
            Button(onClick = { run("عرض الواي فاي") { api.wifiSummary() } }) {
                Text("عرض الشبكات الحالية")
            }
            ChoiceRow("الشبكة اللي هتعدلها", ssidOptions, ssidChoice) { ssidChoice = it }
            Field(newSsid, { newSsid = it }, "اسم شبكة جديد (اختياري)", "سيبه فاضي لو مش عاوز تغير الاسم.")
            Field(newWifiPass, { newWifiPass = it }, "كلمة سر جديدة (اختياري)", "سيبها فاضية لو مش عاوز تغير كلمة السر. بعد التغيير هتحتاج تدخلها على أجهزتك.", password = true)
            Button(
                enabled = newSsid.isNotBlank() || newWifiPass.isNotBlank(),
                onClick = {
                    run("تغيير الواي فاي") {
                        api.setWifiSsid(
                            ssidOptions.indexOf(ssidChoice).coerceAtLeast(0),
                            newSsid.trim().ifBlank { null },
                            newWifiPass.ifBlank { null }
                        )
                    }
                }
            ) { Text("تطبيق الاسم/كلمة السر") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل الواي فاي") { api.setWifiEnabled(true) } }) {
                    Text("تشغيل الواي فاي")
                }
                OutlinedButton(onClick = { run("إيقاف الواي فاي") { api.setWifiEnabled(false) } }) {
                    Text("إيقاف الواي فاي")
                }
            }
            Text("إيقاف الواي فاي هيفصل موبايلك عن الراوتر، فمش هتعرف تشغله من التطبيق غير لما ترجع تتصل بيه بكابل أو من صفحة الراوتر.")
            OutlinedButton(onClick = { run("WPS") { api.startWpsPbc() } }) {
                Text("توصيل جهاز بـWPS")
            }
            Text("دوس الزرار وبعدين دوس زرار WPS على الجهاز اللي عاوز توصله من غير كلمة سر.")
            Spacer(Modifier.height(4.dp))
            Text("إعدادات متقدمة (اختياري)", fontWeight = FontWeight.Bold)
            ChoiceRow(
                "قناة الواي فاي",
                listOf("تلقائي (الراوتر يختار)", "1", "6", "11", "36", "44", "149", "بدون تغيير"),
                channelChoice
            ) { channelChoice = it }
            ChoiceRow(
                "عرض النطاق",
                listOf("بدون تغيير", "20", "40", "80"),
                bandwidthChoice
            ) { bandwidthChoice = it }
            ChoiceRow(
                "وضع الواي فاي",
                listOf("بدون تغيير", "b/g/n", "n", "a/n/ac", "a/n/ac/ax"),
                wifiModeChoice
            ) { wifiModeChoice = it }
            SwitchRow("الإعدادات الليلية", "الراوتر بيقلل قوة الواي فاي بالليل حسب إعداده.", nightMode) { nightMode = it }
            SwitchRow("حماية PMF", "حماية إضافية لاتصال الأجهزة بالواي فاي. لو جهاز قديم فصل بعد تشغيلها، وقّفها.", pmf) { pmf = it }
            Button(onClick = {
                run("واي فاي متقدم") {
                    api.setWifiAdvanced(
                        when (channelChoice) {
                            "بدون تغيير" -> null
                            "تلقائي (الراوتر يختار)" -> "0"
                            else -> channelChoice
                        },
                        bandwidthChoice.takeIf { it != "بدون تغيير" },
                        wifiModeChoice.takeIf { it != "بدون تغيير" },
                        nightMode, pmf
                    )
                }
            }) { Text("تطبيق الإعدادات المتقدمة") }
        }

        // ============ جدولة الواي فاي ============
        var wifiOnTime by remember { mutableStateOf(prefs(context).getString("wifi_on_time", "07:00") ?: "07:00") }
        var wifiOffTime by remember { mutableStateOf(prefs(context).getString("wifi_off_time", "23:00") ?: "23:00") }
        Section(
            "جدولة الواي فاي من التطبيق",
            "التطبيق هيشغل الواي فاي ويوقفه في الساعات اللي تختارها. لازم الموبايل يكون على واي فاي الراوتر وقت التنفيذ."
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TimeButton("تشغيل الواي فاي", wifiOnTime) { wifiOnTime = it }
                TimeButton("إيقاف الواي فاي", wifiOffTime) { wifiOffTime = it }
            }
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
                val okOn = schedule(wifiOnTime, RouterAlarmReceiver.ACTION_WIFI_ON, 7101)
                val okOff = schedule(wifiOffTime, RouterAlarmReceiver.ACTION_WIFI_OFF, 7102)
                prefs(context).edit()
                    .putString("wifi_on_time", wifiOnTime)
                    .putString("wifi_off_time", wifiOffTime).apply()
                output = if (okOn && okOff)
                    "اتجدول الواي فاي: تشغيل $wifiOnTime وإيقاف $wifiOffTime كل يوم."
                else "حصلت مشكلة في حفظ الجدولة، جرب تاني."
                logEvent(context, "جدولة واي فاي $wifiOnTime/$wifiOffTime")
            }) { Text("حفظ الجدولة") }
        }

        // ============ 6) الشبكة ============
        var netModeChoice by remember { mutableStateOf("تلقائي (الأفضل)") }
        val netModeOptions = mapOf(
            "تلقائي (الأفضل)" to "00",
            "4G فقط" to "03",
            "3G فقط" to "02"
        )
        Section(
            "شبكة الموبايل",
            "بيانات الشريحة ونوع الشبكة اللي الراوتر يتصل بيها."
        ) {
            Button(onClick = { run("عرض الشبكة") { api.networkSummary() } }) {
                Text("عرض حالة الشبكة")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل البيانات") { api.setMobileData(true) } }) {
                    Text("تشغيل الإنترنت")
                }
                OutlinedButton(onClick = { run("إيقاف البيانات") { api.setMobileData(false) } }) {
                    Text("إيقاف الإنترنت")
                }
            }
            Text("إيقاف الإنترنت بيوقف النت عن كل الأجهزة بس الواي فاي نفسه يفضل شغال.")
            ChoiceRow("نوع الشبكة المفضل", netModeOptions.keys.toList(), netModeChoice) {
                netModeChoice = it
            }
            Button(onClick = {
                run("نوع الشبكة") { api.setNetworkMode(netModeOptions[netModeChoice] ?: "00") }
            }) { Text("تطبيق نوع الشبكة") }
        }

        // ============ 7) الحماية ============
        var dmzDeviceName by remember { mutableStateOf("") }
        var filterValue by remember { mutableStateOf("") }
        Section(
            "الحماية",
            "إعدادات أمان الراوتر. لو مش عارف ميزة بتعمل ايه سيبها زي ما هي، الشرح تحت كل واحدة."
        ) {
            Button(onClick = { run("عرض الحماية") { api.securitySummary() } }) {
                Text("عرض حالة الحماية الحالية")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل جدار الحماية") { api.setFirewall(true) } }) {
                    Text("جدار الحماية: تشغيل")
                }
                OutlinedButton(onClick = { run("إيقاف جدار الحماية") { api.setFirewall(false) } }) {
                    Text("جدار الحماية: إيقاف")
                }
            }
            Text("جدار الحماية بيصد الاتصالات المشبوهة من الإنترنت. الأفضل يفضل شغال.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل UPnP") { api.setUpnp(true) } }) {
                    Text("UPnP: تشغيل")
                }
                OutlinedButton(onClick = { run("إيقاف UPnP") { api.setUpnp(false) } }) {
                    Text("UPnP: إيقاف")
                }
            }
            Text("UPnP بيخلي الألعاب والتطبيقات تفتح منافذ لوحدها. شغّله لو لعبة أو تطبيق طلب كده بس.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("NAT مخروطي") { api.setNat(true) } }) {
                    Text("NAT: مخروطي")
                }
                OutlinedButton(onClick = { run("NAT متماثل") { api.setNat(false) } }) {
                    Text("NAT: متماثل")
                }
            }
            Text("وضع NAT بيأثر على الألعاب والمكالمات. المخروطي هو وضع راوترك الحالي والأفضل للألعاب غالبًا.")
            Spacer(Modifier.height(4.dp))
            Text("DMZ — فتح كل المنافذ لجهاز واحد", fontWeight = FontWeight.Bold)
            Text("بيخلي جهاز واحد مكشوف للإنترنت بالكامل. استخدمه بس لو عارف بتعمل ايه، زي سيرفر ألعاب.")
            if (devices.isNotEmpty()) {
                ChoiceRow(
                    "الجهاز",
                    devices.map { it.displayName },
                    dmzDeviceName.ifBlank { devices.first().displayName }
                ) { dmzDeviceName = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = devices.isNotEmpty(),
                    onClick = {
                        val device = devices.firstOrNull { it.displayName == dmzDeviceName }
                            ?: devices.firstOrNull()
                        run("تشغيل DMZ") { api.setDmz(true, device?.ipAddress) }
                    }
                ) { Text("DMZ: تشغيل للجهاز ده") }
                OutlinedButton(onClick = { run("إيقاف DMZ") { api.setDmz(false, null) } }) {
                    Text("DMZ: إيقاف")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل SIP ALG") { api.setSipAlg(true, "5060") } }) {
                    Text("مكالمات SIP: تشغيل")
                }
                OutlinedButton(onClick = { run("إيقاف SIP ALG") { api.setSipAlg(false, null) } }) {
                    Text("مكالمات SIP: إيقاف")
                }
            }
            Text("SIP ALG خاص بمكالمات الإنترنت الصوتية. سيبه شغال زي ما هو إلا لو عندك مشكلة مكالمات.")
            Spacer(Modifier.height(4.dp))
            Text("حظر موقع أو عنوان", fontWeight = FontWeight.Bold)
            Field(filterValue, { filterValue = it }, "الموقع أو العنوان اللي عاوز تحظره", "اكتب اسم الموقع زي example.com أو عنوان IP.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = filterValue.isNotBlank(),
                    onClick = { run("حظر موقع") { api.addFilterEntry("url", filterValue.trim()) } }
                ) { Text("حظر الموقع ده") }
                OutlinedButton(
                    enabled = filterValue.isNotBlank(),
                    onClick = { run("حظر عنوان IP") { api.addFilterEntry("ip", filterValue.trim()) } }
                ) { Text("حظر العنوان ده") }
            }
            Text("حظر الأجهزة نفسها من تبويب الأجهزة.")
        }

        // ============ 8) النظام ============
        var rebootChoice by remember { mutableStateOf("كل أسبوع الساعة 04:00") }
        var adminCurrent by remember { mutableStateOf("") }
        var adminNew by remember { mutableStateOf("") }
        var adminConfirm by remember { mutableStateOf(false) }
        var pinCurrent by remember { mutableStateOf("") }
        var pinNew by remember { mutableStateOf("") }
        Section(
            "النظام والتحديثات",
            "معلومات الراوتر، فحص التحديث، وإعادة التشغيل المجدولة من الراوتر نفسه."
        ) {
            Button(onClick = { run("معلومات النظام") { api.systemSummary() } }) {
                Text("عرض معلومات الراوتر والإشارة")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("فحص تحديث") { api.checkUpdate() } }) {
                    Text("فحص تحديث جديد")
                }
                OutlinedButton(onClick = { run("تشغيل التحديث التلقائي") { api.setAutoUpdate(true) } }) {
                    Text("تحديث تلقائي: تشغيل")
                }
                OutlinedButton(onClick = { run("إيقاف التحديث التلقائي") { api.setAutoUpdate(false) } }) {
                    Text("تحديث تلقائي: إيقاف")
                }
            }
            Text("التحديث التلقائي بيخلي الراوتر يحدث نفسه بالليل. الأفضل يفضل شغال.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run("تشغيل ضبط الوقت") { api.setSntp(true) } }) {
                    Text("ضبط وقت الراوتر تلقائيًا: تشغيل")
                }
                OutlinedButton(onClick = { run("إيقاف ضبط الوقت") { api.setSntp(false) } }) {
                    Text("إيقاف")
                }
            }
            OutlinedButton(onClick = { run("اختبار الاتصال") { api.pingDiagnosis("8.8.8.8") } }) {
                Text("اختبار الاتصال بالإنترنت")
            }
            Text("بيجرّب يوصل لخادم جوجل من الراوتر عشان نتأكد إن النت شغال فعلًا.")
            Spacer(Modifier.height(4.dp))
            Text("إعادة تشغيل مجدولة من الراوتر", fontWeight = FontWeight.Bold)
            Text("الراوتر يعيد تشغيل نفسه لوحده في الوقت ده حتى لو التطبيق مقفول.")
            ChoiceRow(
                "الموعد",
                listOf("كل يوم الساعة 04:00", "كل أسبوع الساعة 04:00", "كل يوم الساعة 03:00"),
                rebootChoice
            ) { rebootChoice = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    run("عرض إعادة التشغيل المجدولة") { api.scheduledRebootSummary() }
                }) { Text("عرض الموعد الحالي") }
                OutlinedButton(onClick = {
                    val time = rebootChoice.takeLast(5)
                    run("تفعيل إعادة التشغيل المجدولة") { api.setScheduledReboot(true, time) }
                }) { Text("تفعيل") }
                OutlinedButton(onClick = {
                    run("إيقاف إعادة التشغيل المجدولة") { api.setScheduledReboot(false, "") }
                }) { Text("إيقاف") }
            }
            Spacer(Modifier.height(4.dp))
            Text("تغيير كلمة سر صفحة الراوتر", fontWeight = FontWeight.Bold)
            Field(adminCurrent, { adminCurrent = it }, "كلمة السر الحالية", "كلمة سر دخول صفحة الراوتر الحالية.", password = true)
            Field(adminNew, { adminNew = it }, "كلمة السر الجديدة", "اختار كلمة سر قوية واحفظها، هتحتاجها كل مرة تدخل.", password = true)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = adminConfirm, onCheckedChange = { adminConfirm = it })
                Text("متأكد، وهسجل دخول بالجديدة بعدها")
            }
            Button(
                enabled = adminConfirm && adminCurrent.isNotBlank() && adminNew.isNotBlank(),
                onClick = {
                    run("تغيير كلمة سر الراوتر") {
                        api.changeAdminPassword("admin", adminCurrent, adminNew)
                    }
                }
            ) { Text("تغيير كلمة السر") }
            Spacer(Modifier.height(4.dp))
            Text("رقم PIN الشريحة", fontWeight = FontWeight.Bold)
            Text("لو الشريحة مقفولة بـPIN أو عاوز تغيره. سيبه لو مش بتستخدمه.")
            Field(pinCurrent, { pinCurrent = it }, "PIN الحالي", "الرقم الحالي للشريحة.", password = true, numeric = true)
            Field(pinNew, { pinNew = it }, "PIN الجديد", "الرقم الجديد اللي عاوزه.", password = true, numeric = true)
            Button(
                enabled = pinCurrent.isNotBlank() && pinNew.isNotBlank(),
                onClick = { run("تغيير PIN الشريحة") { api.pinOperate("2", pinCurrent.trim(), pinNew.trim()) } }
            ) { Text("تغيير PIN") }
        }

        // ============ 9) DHCP ============
        var dhcpRangeChoice by remember { mutableStateOf("192.168.1.100 إلى 192.168.1.200 (الحالي)") }
        var dhcpLeaseChoice by remember { mutableStateOf("يوم واحد (الحالي)") }
        var reserveDeviceName by remember { mutableStateOf("") }
        val dhcpRanges = mapOf(
            "192.168.1.100 إلى 192.168.1.200 (الحالي)" to ("192.168.1.100" to "192.168.1.200"),
            "192.168.1.2 إلى 192.168.1.254 (أجهزة أكتر)" to ("192.168.1.2" to "192.168.1.254"),
            "192.168.1.100 إلى 192.168.1.150 (أجهزة أقل)" to ("192.168.1.100" to "192.168.1.150")
        )
        val dhcpLeases = mapOf(
            "يوم واحد (الحالي)" to "86400",
            "12 ساعة" to "43200",
            "أسبوع" to "604800"
        )
        Section(
            "عناوين الأجهزة DHCP",
            "الراوتر بيوزع عنوان لكل جهاز. هنا تقدر تشوف الإعدادات أو تثبت عنوان لجهاز معين عشان ما يتغيرش."
        ) {
            Button(onClick = { run("عرض DHCP") { api.dhcpSummary() } }) {
                Text("عرض إعدادات العناوين")
            }
            ChoiceRow("نطاق العناوين", dhcpRanges.keys.toList(), dhcpRangeChoice) {
                dhcpRangeChoice = it
            }
            ChoiceRow("العنوان يفضل مع الجهاز لمدة", dhcpLeases.keys.toList(), dhcpLeaseChoice) {
                dhcpLeaseChoice = it
            }
            Button(onClick = {
                val range = dhcpRanges[dhcpRangeChoice] ?: ("192.168.1.100" to "192.168.1.200")
                run("تطبيق نطاق العناوين") {
                    api.setDhcpRange(range.first, range.second, dhcpLeases[dhcpLeaseChoice])
                }
            }) { Text("تطبيق النطاق والمدة") }
            Spacer(Modifier.height(4.dp))
            Text("تثبيت عنوان لجهاز", fontWeight = FontWeight.Bold)
            Text("الجهاز هياخد نفس العنوان كل مرة يتصل. مفيد للكاميرات والطابعات.")
            if (devices.isEmpty()) {
                Text("مفيش أجهزة متصلة ظاهرة دلوقتي.")
            } else {
                ChoiceRow(
                    "الجهاز",
                    devices.map { it.displayName },
                    reserveDeviceName.ifBlank { devices.first().displayName }
                ) { reserveDeviceName = it }
                Button(onClick = {
                    val device = devices.firstOrNull { it.displayName == reserveDeviceName }
                        ?: devices.first()
                    run("تثبيت عنوان جهاز") {
                        api.addDhcpReservation(device.macAddress, device.ipAddress, device.displayName)
                    }
                }) { Text("تثبيت عنوان الجهاز ده الحالي") }
            }
        }

        // ============ التنبيهات ============
        var alertNewDevice by remember { mutableStateOf(prefs(context).getBoolean("alert_new_device", true)) }
        var alertSms by remember { mutableStateOf(prefs(context).getBoolean("alert_sms", true)) }
        var alertSignal by remember { mutableStateOf(prefs(context).getBoolean("alert_signal", true)) }
        var alertUsage by remember { mutableStateOf(prefs(context).getBoolean("alert_usage", true)) }
        var alertOffline by remember { mutableStateOf(prefs(context).getBoolean("alert_offline", true)) }
        Section(
            "التنبيهات",
            "شغّل اللي يهمك بس. الفحص بيتم وانت فاتح التطبيق، وفحص الأجهزة الدوري شغال من تبويب المزايا."
        ) {
            SwitchRow("جهاز جديد اتصل", "تنبيه لما جهاز أول مرة يدخل الشبكة.", alertNewDevice) { alertNewDevice = it }
            SwitchRow("رسالة جديدة على الشريحة", "تنبيه لما توصل SMS على شريحة الراوتر.", alertSms) { alertSms = it }
            SwitchRow("الإشارة ضعفت", "تنبيه لما إشارة الشبكة تبقى ضعيفة.", alertSignal) { alertSignal = it }
            SwitchRow("الاستهلاك قرب الحد", "تنبيه لما استهلاك الشهر يقرب من الحد اللي اخترته فوق.", alertUsage) { alertUsage = it }
            SwitchRow("الراوتر فصل أو رجع", "تنبيه لما الاتصال يقطع أو يرجع.", alertOffline) { alertOffline = it }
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
            }) { Text("حفظ وفحص دلوقتي") }
        }

        // ============ سجل ونسخ احتياطي وقفل ============
        var newPin by remember { mutableStateOf("") }
        Section(
            "سجل الأحداث والنسخ الاحتياطي وقفل التطبيق",
            "سجل بكل اللي عملته من التطبيق، ونسخة من إعدادات التطبيق تقدر تحفظها وترجعها، وقفل للتطبيق نفسه."
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    output = prefs(context).getString("event_log", "")?.ifBlank { "السجل فاضي." }
                        ?: "السجل فاضي."
                }) { Text("عرض سجل الأحداث") }
                OutlinedButton(onClick = {
                    prefs(context).edit().remove("event_log").apply()
                    output = "اتمسح سجل الأحداث."
                }) { Text("مسح السجل") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val p = prefs(context)
                    val backup = p.all.entries
                        .filter { it.key != "app_lock_hash" && !it.key.startsWith("usage_") }
                        .joinToString("\n") { "${it.key}=${it.value}" }
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("flybox-backup", backup))
                    output = "اتنسخت نسخة إعدادات التطبيق (من غير كلمات سر). الصقها في ملاحظة واحفظها."
                }) { Text("نسخ نسخة احتياطية") }
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""
                    if (text.isBlank()) {
                        output = "مفيش حاجة منسوخة. انسخ النسخة الاحتياطية الأول وبعدين دوس استعادة."
                    } else {
                        val editor = prefs(context).edit()
                        var count = 0
                        text.lines().forEach { line ->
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
                    }
                }) { Text("استعادة من المنسوخ") }
            }
            Text("الاستعادة بتقرا النسخة اللي نسختها قبل كده من الحافظة على طول، من غير ما تلصق في خانة.")
            Spacer(Modifier.height(4.dp))
            Text("قفل التطبيق", fontWeight = FontWeight.Bold)
            Field(newPin, { newPin = it.filter { c -> c.isDigit() }.take(8) }, "رقم PIN من 4 لـ8 أرقام", "هيتطلب كل ما تفتح التطبيق، أو تفتح بالبصمة لو متاحة.", password = true, numeric = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (newPin.length < 4) {
                        output = "PIN لازم 4 أرقام على الأقل."
                    } else {
                        prefs(context).edit().putString("app_lock_hash", sha256(newPin)).apply()
                        output = "اتفعل قفل التطبيق. هيطلب PIN أو بصمة عند الفتح."
                        logEvent(context, "تفعيل قفل التطبيق")
                    }
                }) { Text("تفعيل القفل") }
                OutlinedButton(onClick = {
                    prefs(context).edit().remove("app_lock_hash").apply()
                    output = "اتلغى قفل التطبيق."
                }) { Text("إلغاء القفل") }
            }
            Text("ويدجت الشاشة الرئيسية والاختصارات (حظر سريع/إعادة تشغيل/ضيف) متاحين من لانشر الموبايل.")
        }

        // ============ صيانة — آخر الشاشة ============
        Section(
            "صيانة",
            "دي أدوات تشخيص بس، مش هتحتاجها في الاستخدام اليومي. لو ميزة قالت إنها مش متاحة، شغّل الفحص ودوس نسخ النتيجة وابعت التقرير."
        ) {
            Button(onClick = { run("الفحص التشخيصي") { api.probe() } }) {
                Text("تشغيل الفحص التشخيصي")
            }
            Text("الفحص بيقرا بس، مش بيغير أي إعداد، والتقرير من غير كلمات سر أو توكنات.")
        }
        Spacer(Modifier.height(24.dp))
    }
}
