package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.FeatureSettings
import com.example.ui.viewmodel.RouterUiState
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OrangeAccountScreen(
    uiState: RouterUiState,
    onSaveFeatureSettings: (FeatureSettings) -> Unit,
    onFetchSms: () -> Unit,
    onRefreshDevices: () -> Unit,
    onFetchGuestWifi: () -> Unit,
    onSetGuestWifiEnabled: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val saved = uiState.featureSettings
    var draft by remember { mutableStateOf(saved) }
    var usageGbText by remember {
        mutableStateOf(saved.usageAlertThresholdGb.toString())
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "المزايا والباقة",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(onClick = onBack) { Text("رجوع") }
        }

        // 2) Signal strength
        FeatureCard(title = "قوة إشارة الشبكة") {
            val status = uiState.snapshot.status
            if (status.signalBars > 0 || status.rsrp != null) {
                Text("الإشارة: ${status.signalBars} من ${status.maxSignalBars} شرط")
                status.rsrp?.let { Text("RSRP: $it") }
                status.sinr?.let { Text("SINR: $it") }
                status.rsrq?.let { Text("RSRQ: $it") }
                status.band?.let { Text("النطاق: $it") }
                Text("الشبكة: ${status.networkTypeLabel} • ${status.operatorName}")
            } else {
                Text("غير متاح من الراوتر حاليًا.")
            }
        }

        // 10) Package card (manual + official page in browser)
        FeatureCard(title = "باقة My Orange") {
            Text(
                "أورانج بترفض فتح صفحتها جوه التطبيق ومفيش API رسمي، " +
                    "فالمتبقي بيتكتب يدويًا هنا أو يتشاف من الصفحة الرسمية في المتصفح."
            )
            OutlinedTextField(
                value = draft.packageRemainingGb,
                onValueChange = { draft = draft.copy(packageRemainingGb = it) },
                label = { Text("المتبقي بالجيجا (إدخال يدوي)") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = draft.packageRenewalDate,
                onValueChange = { draft = draft.copy(packageRenewalDate = it) },
                label = { Text("تاريخ التجديد") },
                modifier = Modifier.fillMaxWidth()
            )
            if (saved.packageUpdatedAtMs > 0L) {
                val label = remember(saved.packageUpdatedAtMs) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                        .format(Date(saved.packageUpdatedAtMs))
                }
                Text("آخر تحديث يدوي: $label")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    onSaveFeatureSettings(
                        draft.copy(packageUpdatedAtMs = System.currentTimeMillis())
                    )
                }) { Text("حفظ الباقة") }
                OutlinedButton(onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                Uri.parse("https://www.orange.eg/myinternet")
                            )
                        )
                    }
                }) { Text("فتح صفحة أورانج") }
            }
        }

        // 1) New device alert + 6) usage alert
        FeatureCard(title = "التنبيهات") {
            SwitchRow(
                label = "تنبيه لما جهاز جديد يدخل الشبكة",
                checked = draft.newDeviceAlertEnabled,
                onCheckedChange = {
                    draft = draft.copy(newDeviceAlertEnabled = it)
                    if (it) requestNotificationPermissionIfNeeded()
                }
            )
            SwitchRow(
                label = "تنبيه لما استهلاك الجلسة يعدي حد",
                checked = draft.usageAlertEnabled,
                onCheckedChange = {
                    draft = draft.copy(usageAlertEnabled = it)
                    if (it) requestNotificationPermissionIfNeeded()
                }
            )
            OutlinedTextField(
                value = usageGbText,
                onValueChange = { usageGbText = it },
                label = { Text("حد استهلاك الجلسة بالجيجا") },
                modifier = Modifier.fillMaxWidth()
            )
            Text("الفحص بيحصل مع تحديث التطبيق وكل 15 دقيقة في الخلفية طول ما الموبايل على واي فاي الراوتر.")
        }

        // 4) Scheduled reboot
        FeatureCard(title = "إعادة تشغيل مجدولة") {
            SwitchRow(
                label = "إعادة تشغيل الراوتر يوميًا",
                checked = draft.scheduledRebootEnabled,
                onCheckedChange = { draft = draft.copy(scheduledRebootEnabled = it) }
            )
            OutlinedTextField(
                value = draft.scheduledRebootTime,
                onValueChange = { draft = draft.copy(scheduledRebootTime = it) },
                label = { Text("الوقت (ساعة:دقيقة)") },
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 5) Scheduled block (app-side schedule, not router parental control)
        FeatureCard(title = "حظر مجدول من التطبيق") {
            Text(
                "دي جدولة من التطبيق نفسه مش تحكم أبوي من الراوتر: التطبيق بيحظر الجهاز " +
                    "في وقت البداية ويفك الحظر في وقت الفك، ولازم الموبايل يبقى على واي فاي الراوتر وقتها."
            )
            SwitchRow(
                label = "حظر جهاز في أوقات محددة",
                checked = draft.scheduledBlockEnabled,
                onCheckedChange = { draft = draft.copy(scheduledBlockEnabled = it) }
            )
            // Every device the router reports: connected now + already blocked
            // (known to the router) + the saved selection if it is offline now.
            val deviceOptions = run {
                val byMac = linkedMapOf<String, String>()
                uiState.snapshot.connectedDevices.forEach { device ->
                    if (device.macAddress.isNotBlank()) {
                        byMac[device.macAddress.uppercase()] = device.displayName
                    }
                }
                uiState.snapshot.blockedDevices.forEach { device ->
                    if (device.macAddress.isNotBlank()) {
                        byMac.putIfAbsent(
                            device.macAddress.uppercase(),
                            device.hostName.ifBlank { device.macAddress }
                        )
                    }
                }
                if (draft.scheduledBlockMac.isNotBlank()) {
                    byMac.putIfAbsent(
                        draft.scheduledBlockMac.uppercase(),
                        draft.scheduledBlockHostName.ifBlank { draft.scheduledBlockMac }
                    )
                }
                byMac.entries.map { it.key to it.value }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("الأجهزة المتاحة: ${deviceOptions.size}")
                OutlinedButton(
                    onClick = onRefreshDevices,
                    enabled = !uiState.isRefreshing
                ) {
                    Text(if (uiState.isRefreshing) "جارٍ التحديث..." else "تحديث الأجهزة")
                }
            }
            if (deviceOptions.isEmpty()) {
                Text("مفيش أجهزة ظاهرة دلوقتي. اضغط تحديث الأجهزة وانت على واي فاي الراوتر.")
            } else {
                deviceOptions.forEach { (mac, name) ->
                    val selected = draft.scheduledBlockMac.equals(mac, ignoreCase = true)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(name)
                            Text(mac, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selected) {
                            Text("مختار", fontWeight = FontWeight.Bold)
                            OutlinedButton(onClick = {
                                draft = draft.copy(
                                    scheduledBlockMac = "",
                                    scheduledBlockHostName = ""
                                )
                            }) { Text("إلغاء") }
                        } else {
                            OutlinedButton(onClick = {
                                draft = draft.copy(
                                    scheduledBlockMac = mac,
                                    scheduledBlockHostName = name
                                )
                            }) { Text("اختيار") }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft.scheduledBlockStart,
                    onValueChange = { draft = draft.copy(scheduledBlockStart = it) },
                    label = { Text("بداية الحظر") },
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = draft.scheduledBlockEnd,
                    onValueChange = { draft = draft.copy(scheduledBlockEnd = it) },
                    label = { Text("فك الحظر") },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Button(
            onClick = {
                val gb = usageGbText.trim().replace(',', '.').toDoubleOrNull()
                onSaveFeatureSettings(
                    draft.copy(
                        usageAlertThresholdGb = gb?.takeIf { it > 0.0 }
                            ?: draft.usageAlertThresholdGb
                    )
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("حفظ التنبيهات والجدولة") }

        // 3) SMS inbox
        FeatureCard(title = "رسائل شريحة الراوتر") {
            OutlinedButton(onClick = onFetchSms, enabled = !uiState.isLoadingSms) {
                Text(if (uiState.isLoadingSms) "جارٍ القراءة..." else "قراءة الرسائل")
            }
            uiState.smsMessage?.let { Text(it) }
            uiState.smsInbox.forEach { sms ->
                Column {
                    Text(
                        text = sms.phone.ifBlank { "مرسل غير معروف" },
                        fontWeight = FontWeight.Bold
                    )
                    if (sms.date.isNotBlank()) Text(sms.date)
                    Text(sms.content)
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        // 8) Guest Wi-Fi
        FeatureCard(title = "شبكة الضيوف") {
            val guest = uiState.guestWifi
            when {
                guest == null -> Text("اضغط فحص عشان نشوف الراوتر بيطلع شبكة ضيوف ولا لأ.")
                !guest.supported -> Text(guest.message)
                else -> {
                    Text("الشبكة: ${guest.ssidName}")
                    SwitchRow(
                        label = "تشغيل شبكة الضيوف",
                        checked = guest.enabled,
                        onCheckedChange = onSetGuestWifiEnabled
                    )
                }
            }
            OutlinedButton(
                onClick = onFetchGuestWifi,
                enabled = !uiState.isLoadingGuestWifi
            ) {
                Text(if (uiState.isLoadingGuestWifi) "جارٍ الفحص..." else "فحص شبكة الضيوف")
            }
        }

        // 7) Wi-Fi QR share
        FeatureCard(title = "مشاركة الواي فاي بـQR") {
            OutlinedTextField(
                value = draft.wifiSsid,
                onValueChange = { draft = draft.copy(wifiSsid = it) },
                label = { Text("اسم الشبكة") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = draft.wifiPassword,
                onValueChange = { draft = draft.copy(wifiPassword = it) },
                label = { Text("كلمة سر الواي فاي") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(onClick = { onSaveFeatureSettings(draft) }) {
                Text("حفظ بيانات الواي فاي محليًا")
            }
            val qrBitmap = remember(draft.wifiSsid, draft.wifiPassword) {
                if (draft.wifiSsid.isBlank()) null
                else runCatching { wifiQrBitmap(draft.wifiSsid, draft.wifiPassword) }.getOrNull()
            }
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = "رمز QR للاتصال بالواي فاي",
                    modifier = Modifier
                        .size(220.dp)
                        .align(Alignment.CenterHorizontally)
                )
                Text("امسح الرمز بكاميرا الموبايل للاتصال بالشبكة.")
            } else {
                Text("اكتب اسم الشبكة وكلمة السر عشان يظهر رمز QR.")
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun FeatureCard(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun wifiQrBitmap(ssid: String, password: String): Bitmap {
    fun escape(value: String): String = value
        .replace("\\", "\\\\")
        .replace(";", "\\;")
        .replace(",", "\\,")
        .replace(":", "\\:")
        .replace("\"", "\\\"")
    val payload = if (password.isEmpty()) {
        "WIFI:T:nopass;S:${escape(ssid)};;"
    } else {
        "WIFI:T:WPA;S:${escape(ssid)};P:${escape(password)};;"
    }
    val size = 640
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
    for (x in 0 until size) {
        for (y in 0 until size) {
            bitmap.setPixel(
                x, y,
                if (matrix.get(x, y)) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            )
        }
    }
    return bitmap
}
