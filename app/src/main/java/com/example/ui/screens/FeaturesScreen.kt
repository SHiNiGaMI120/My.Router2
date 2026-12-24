package com.example.ui.screens

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.model.AppScheduleSettings
import com.example.data.model.WifiQrConfig
import com.example.ui.components.LtrMonoText
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.DangerCoralContainer
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.theme.SignalTeal
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.SuccessGreenContainer
import com.example.ui.viewmodel.ExtendedUiState
import com.example.ui.viewmodel.RouterUiState
import com.example.util.QrCodeGenerator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class PickableDevice(
    val mac: String,
    val name: String,
    val sourceLabel: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeaturesScreen(
    routerState: RouterUiState,
    extState: ExtendedUiState,
    onRefreshRouter: () -> Unit,
    onSaveOrangePlan: (Double?, Long?) -> Unit,
    onSaveWifiQr: (WifiQrConfig) -> Unit,
    onSaveSchedules: (AppScheduleSettings) -> Unit,
    onSetMonthlyAlertGb: (Int) -> Unit,
    onSetSessionAlertGb: (Int) -> Unit,
    onSetPin: (String) -> Boolean,
    onClearPin: () -> Unit,
    onSetBiometric: (Boolean) -> Unit,
    onClearEventLog: () -> Unit,
    onExportBackup: () -> String,
    onImportBackup: (String) -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var notifGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }
    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notifGranted = granted
    }

    // Orange plan local inputs
    var orangeExactText by remember(extState.manualOrangePlan.remainingGb) {
        mutableStateOf(extState.manualOrangePlan.remainingGb?.let { String.format(Locale.US, "%.1f", it) }.orEmpty())
    }
    var orangeRenewalMs by remember(extState.manualOrangePlan.renewalDateEpochMs) {
        mutableStateOf(extState.manualOrangePlan.renewalDateEpochMs)
    }

    // Wi-Fi QR local inputs
    var qrSsid by remember(extState.wifiQr.ssid) { mutableStateOf(extState.wifiQr.ssid) }
    var qrPass by remember(extState.wifiQr.password) { mutableStateOf(extState.wifiQr.password) }
    var qrSec by remember(extState.wifiQr.security) { mutableStateOf(extState.wifiQr.security) }
    val qrBitmap = remember(extState.wifiQr) {
        if (extState.wifiQr.ssid.isBlank()) null
        else QrCodeGenerator.generateBitmap(
            QrCodeGenerator.buildWifiPayload(extState.wifiQr.ssid, extState.wifiQr.password, extState.wifiQr.security),
            sizePx = 420
        )
    }

    // App schedules local draft
    var draftSched by remember(extState.schedules) { mutableStateOf(extState.schedules) }
    var showBlockDevicePicker by remember { mutableStateOf(false) }

    // Full pickable device list: connected + blocked + saved offline from schedule
    val pickableDevices = remember(routerState.snapshot.connectedDevices, routerState.snapshot.blockedDevices, draftSched.blockDeviceMac) {
        val map = linkedMapOf<String, PickableDevice>()
        routerState.snapshot.connectedDevices.forEach { d ->
            val mac = d.macAddress.uppercase(Locale.US)
            if (mac.isNotBlank()) {
                map[mac] = PickableDevice(mac, d.displayName, if (d.isBlocked) "متصل/محظور" else "متصل")
            }
        }
        routerState.snapshot.blockedDevices.forEach { b ->
            val mac = b.macAddress.uppercase(Locale.US)
            if (mac.isNotBlank() && !map.containsKey(mac)) {
                map[mac] = PickableDevice(mac, b.displayName, "محظور")
            }
        }
        val savedMac = draftSched.blockDeviceMac.uppercase(Locale.US)
        if (savedMac.isNotBlank() && !map.containsKey(savedMac)) {
            map[savedMac] = PickableDevice(savedMac, draftSched.blockDeviceName.ifBlank { savedMac }, "محفوظ (غير متصل)")
        }
        map.values.toList()
    }

    // PIN input dialog
    var showSetPinDialog by remember { mutableStateOf(false) }
    var pinDraft by remember { mutableStateOf("") }

    fun pickTime(hour: Int, minute: Int, onPicked: (Int, Int) -> Unit) {
        TimePickerDialog(context, { _, h, m -> onPicked(h, m) }, hour, minute, true).show()
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Column {
                Text(
                    text = "المزايا الإضافية",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "أدوات محلية آمنة: باقة أورنج اليدوية، QR، الجدولة، التنبيهات، القفل والنسخ الاحتياطي",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Notice banner
        if (!extState.lastError.isNullOrBlank() || !extState.lastMessage.isNullOrBlank()) {
            item {
                val isErr = !extState.lastError.isNullOrBlank()
                val text = extState.lastError ?: extState.lastMessage.orEmpty()
                Surface(
                    color = if (isErr) DangerCoralContainer else SuccessGreenContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, (if (isErr) DangerCoral else SuccessGreen).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(12.dp)
                    ) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = text,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(text)) }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "نسخ الرسالة", tint = OrangeBright)
                        }
                        IconButton(onClick = onDismissNotice) {
                            Icon(Icons.Rounded.Close, contentDescription = "إغلاق")
                        }
                    }
                }
            }
        }

        // 1. Manual Orange Quota Card
        item {
            FeatureCard(title = "رصيد باقة أورنج (يدوي)", icon = Icons.Rounded.CalendarMonth) {
                Text(
                    text = "أدخل الرصيد المتبقي من تطبيق أورنج أو موقعهم. لا يتصل التطبيق بأي خادم خارجي تلقائيًا.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(10, 25, 50, 100, 150, 200, 300, 500).forEach { gb ->
                        FilterChip(
                            selected = orangeExactText.toDoubleOrNull() == gb.toDouble(),
                            onClick = { orangeExactText = gb.toString() },
                            label = { Text("$gb GB") },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = OrangePrimary.copy(alpha = 0.25f),
                                selectedLabelColor = OrangeBright
                            )
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = orangeExactText,
                    onValueChange = { orangeExactText = it },
                    label = { Text("الرصيد المتبقي بالضبط (GB - اختياري)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US) }
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "تاريخ التجديد: " + (orangeRenewalMs?.let { dateFmt.format(Date(it)) } ?: "غير محدد"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(onClick = {
                        val cal = Calendar.getInstance().apply {
                            orangeRenewalMs?.let { timeInMillis = it }
                        }
                        DatePickerDialog(
                            context,
                            { _, y, m, d ->
                                val picked = Calendar.getInstance().apply { set(y, m, d, 0, 0, 0) }
                                orangeRenewalMs = picked.timeInMillis
                            },
                            cal.get(Calendar.YEAR),
                            cal.get(Calendar.MONTH),
                            cal.get(Calendar.DAY_OF_MONTH)
                        ).show()
                    }) {
                        Text("اختيار التاريخ", color = OrangeBright)
                    }
                }
                extState.manualOrangePlan.lastUpdatedEpochMs?.let { ts ->
                    Text(
                        text = "آخر تحديث يدوي: " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ts)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            onSaveOrangePlan(orangeExactText.trim().replace(',', '.').toDoubleOrNull(), orangeRenewalMs)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("save_orange_plan_button")
                    ) {
                        Text("حفظ")
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.orange.eg")))
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("موقع أورنج")
                    }
                }
            }
        }

        // 2. Wi-Fi QR Generator Card
        item {
            FeatureCard(title = "مشاركة الواي فاي بـ QR", icon = Icons.Rounded.QrCode2) {
                Text(
                    text = "تُحفظ كلمة مرور الواي فاي مشفرة على الجهاز فقط لتوليد رمز QR محليًا بدون إنترنت.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = qrSsid,
                    onValueChange = { qrSsid = it },
                    label = { Text("اسم الشبكة (SSID)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = qrPass,
                    onValueChange = { qrPass = it },
                    label = { Text("كلمة المرور") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("WPA" to "WPA2/3", "WEP" to "WEP", "nopass" to "مفتوحة").forEach { (code, label) ->
                        FilterChip(
                            selected = qrSec == code,
                            onClick = { qrSec = code },
                            label = { Text(label) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { onSaveWifiQr(WifiQrConfig(qrSsid.trim(), qrPass, qrSec)) },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save_wifi_qr_button")
                ) {
                    Text("حفظ وتوليد رمز QR")
                }
                if (qrBitmap != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(Color.White)
                                .padding(12.dp)
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "رمز QR لشبكة الواي فاي ${extState.wifiQr.ssid}",
                                modifier = Modifier.size(190.dp)
                            )
                        }
                    }
                }
            }
        }

        // 3. App-side AlarmManager Schedules Card
        item {
            FeatureCard(title = "الجدولة المحلية (AlarmManager)", icon = Icons.Rounded.Schedule) {
                Surface(
                    color = OrangePrimary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(10.dp)
                    ) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = OrangeBright, modifier = Modifier.size(20.dp))
                        Text(
                            text = "تنبيه: يجب أن يكون الهاتف متصلًا بواي فاي الراوتر وقت التنفيذ، والتوقيت تقريبي حسب قيود توفير الطاقة في أندرويد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = OrangeBright
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                // Daily reboot
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("إعادة تشغيل يومية", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = String.format(Locale.US, "الساعة %02d:%02d", draftSched.dailyRebootHour, draftSched.dailyRebootMinute),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = {
                        pickTime(draftSched.dailyRebootHour, draftSched.dailyRebootMinute) { h, m ->
                            draftSched = draftSched.copy(dailyRebootHour = h, dailyRebootMinute = m)
                        }
                    }) { Text("الوقت", color = OrangeBright) }
                    Switch(
                        checked = draftSched.dailyRebootEnabled,
                        onCheckedChange = { draftSched = draftSched.copy(dailyRebootEnabled = it) }
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

                // App-side scheduled block
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("حظر مجدول من التطبيق", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (draftSched.blockDeviceMac.isNotBlank()) {
                                "${draftSched.blockDeviceName.ifBlank { draftSched.blockDeviceMac }} (${draftSched.blockDeviceMac})"
                            } else {
                                "لم يتم اختيار جهاز"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = draftSched.blockScheduleEnabled,
                        onCheckedChange = { draftSched = draftSched.copy(blockScheduleEnabled = it) }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { showBlockDevicePicker = true },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("pick_scheduled_block_device")
                    ) {
                        Icon(Icons.Rounded.Devices, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("اختيار جهاز (${pickableDevices.size})")
                    }
                    if (draftSched.blockDeviceMac.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                draftSched = draftSched.copy(
                                    blockScheduleEnabled = false,
                                    blockDeviceMac = "",
                                    blockDeviceName = ""
                                )
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerCoral),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("إلغاء")
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            pickTime(draftSched.blockStartHour, draftSched.blockStartMinute) { h, m ->
                                draftSched = draftSched.copy(blockStartHour = h, blockStartMinute = m)
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(String.format(Locale.US, "بدء الحظر %02d:%02d", draftSched.blockStartHour, draftSched.blockStartMinute))
                    }
                    OutlinedButton(
                        onClick = {
                            pickTime(draftSched.blockEndHour, draftSched.blockEndMinute) { h, m ->
                                draftSched = draftSched.copy(blockEndHour = h, blockEndMinute = m)
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(String.format(Locale.US, "فك الحظر %02d:%02d", draftSched.blockEndHour, draftSched.blockEndMinute))
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

                // Wi-Fi off/on schedule
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("جدولة الواي فاي (إيقاف/تشغيل)", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = String.format(
                                Locale.US,
                                "إيقاف %02d:%02d • تشغيل %02d:%02d",
                                draftSched.wifiOffHour, draftSched.wifiOffMinute,
                                draftSched.wifiOnHour, draftSched.wifiOnMinute
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = draftSched.wifiScheduleEnabled,
                        onCheckedChange = { draftSched = draftSched.copy(wifiScheduleEnabled = it) }
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            pickTime(draftSched.wifiOffHour, draftSched.wifiOffMinute) { h, m ->
                                draftSched = draftSched.copy(wifiOffHour = h, wifiOffMinute = m)
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text(String.format(Locale.US, "إيقاف %02d:%02d", draftSched.wifiOffHour, draftSched.wifiOffMinute)) }
                    OutlinedButton(
                        onClick = {
                            pickTime(draftSched.wifiOnHour, draftSched.wifiOnMinute) { h, m ->
                                draftSched = draftSched.copy(wifiOnHour = h, wifiOnMinute = m)
                            }
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text(String.format(Locale.US, "تشغيل %02d:%02d", draftSched.wifiOnHour, draftSched.wifiOnMinute)) }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = { onSaveSchedules(draftSched) },
                    colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("save_schedules_button")
                ) {
                    Text("حفظ الجداول المحلية")
                }
            }
        }

        // 4. Notifications & Quota Thresholds
        item {
            FeatureCard(title = "التنبيهات وحدود الاستهلاك", icon = Icons.Rounded.Notifications) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
                    Button(
                        onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        colors = ButtonDefaults.buttonColors(containerColor = SignalTeal),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Text("السماح بالإشعارات (لتنبيهات الأجهزة وSMS والباقة)")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                } else {
                    Text(
                        text = "إذن الإشعارات مفعّل. يتم الفحص دوريًا للأجهزة الجديدة، الرسائل، الإشارة الضعيفة، واستهلاك البيانات.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SuccessGreen
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }

                Text("تنبيه الاستهلاك الشهري (عند 90% من الحد)", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "إيقاف", 50 to "50 GB", 100 to "100 GB", 150 to "150 GB", 200 to "200 GB", 300 to "300 GB", 500 to "500 GB").forEach { (gb, label) ->
                        FilterChip(
                            selected = extState.monthlyAlertGb == gb,
                            onClick = { onSetMonthlyAlertGb(gb) },
                            label = { Text(label) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text("تنبيه استهلاك الجلسة الحالية", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "إيقاف", 1 to "1 GB", 5 to "5 GB", 10 to "10 GB", 20 to "20 GB", 50 to "50 GB").forEach { (gb, label) ->
                        FilterChip(
                            selected = extState.sessionAlertGb == gb,
                            onClick = { onSetSessionAlertGb(gb) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

        // 5. App Lock (PIN + Biometric)
        item {
            FeatureCard(title = "قفل التطبيق (PIN والبصمة)", icon = Icons.Rounded.Lock) {
                Text(
                    text = "يُخزَّن رمز PIN كـ SHA-256 hash فقط داخل تخزين مشفر ولا يُحفظ كنص صريح.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { pinDraft = ""; showSetPinDialog = true },
                        colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Text(if (extState.pinEnabled) "تغيير PIN" else "تعيين PIN")
                    }
                    if (extState.pinEnabled) {
                        OutlinedButton(
                            onClick = onClearPin,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerCoral),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("إلغاء القفل")
                        }
                    }
                }
                if (extState.pinEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("الفتح بالبصمة", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = extState.biometricEnabled,
                            onCheckedChange = onSetBiometric
                        )
                    }
                }
            }
        }

        // 6. Safe Backup & Restore
        item {
            FeatureCard(title = "نسخ احتياطي واستعادة آمنة", icon = Icons.Rounded.Backup) {
                Text(
                    text = "يتم نسخ الجداول، حدود التنبيهات، وباقة أورنج اليدوية فقط. لا تُدرج كلمات المرور أو رمز PIN أو التوكنات أبدًا.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            val json = onExportBackup()
                            clipboard.setText(AnnotatedString(json))
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ للحافظة")
                    }
                    OutlinedButton(
                        onClick = {
                            val raw = clipboard.getText()?.text.orEmpty()
                            onImportBackup(raw)
                        },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("استعادة")
                    }
                }
            }
        }

        // 7. Local Event Log
        item {
            FeatureCard(title = "سجل الأحداث المحلي (آخر ${extState.eventLog.size}/100)", icon = Icons.Rounded.History) {
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(onClick = onClearEventLog, enabled = extState.eventLog.isNotEmpty()) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = DangerCoral, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("مسح السجل", color = DangerCoral)
                    }
                }
                if (extState.eventLog.isEmpty()) {
                    Text(
                        text = "لا توجد أحداث مسجلة بعد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        extState.eventLog.take(30).forEach { entry ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(entry.category, style = MaterialTheme.typography.labelSmall, color = OrangeBright)
                                        Text(
                                            fmt.format(Date(entry.timestampEpochMs)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(entry.message, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showBlockDevicePicker) {
        AlertDialog(
            onDismissRequest = { showBlockDevicePicker = false },
            title = {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("اختيار جهاز (${pickableDevices.size})")
                    IconButton(onClick = onRefreshRouter) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "تحديث الأجهزة", tint = OrangeBright)
                    }
                }
            },
            text = {
                if (pickableDevices.isEmpty()) {
                    Text("لا توجد أجهزة متاحة بعد. اضغط تحديث لجلب الأجهزة المتصلة والمحظورة من الراوتر.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        pickableDevices.forEach { d ->
                            Surface(
                                color = if (d.mac.equals(draftSched.blockDeviceMac, true)) OrangePrimary.copy(alpha = 0.2f)
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        draftSched = draftSched.copy(
                                            blockDeviceMac = d.mac,
                                            blockDeviceName = d.name
                                        )
                                        showBlockDevicePicker = false
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(d.name, style = MaterialTheme.typography.titleSmall)
                                        Text(d.sourceLabel, style = MaterialTheme.typography.labelSmall, color = OrangeBright)
                                    }
                                    LtrMonoText(d.mac, fontSize = 11, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBlockDevicePicker = false }) { Text("إغلاق") }
            }
        )
    }

    if (showSetPinDialog) {
        AlertDialog(
            onDismissRequest = { showSetPinDialog = false },
            title = { Text("تعيين رمز PIN") },
            text = {
                OutlinedTextField(
                    value = pinDraft,
                    onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinDraft = it },
                    label = { Text("أدخل 4 إلى 6 أرقام") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (onSetPin(pinDraft)) showSetPinDialog = false
                    },
                    enabled = pinDraft.length in 4..6
                ) { Text("حفظ", color = OrangeBright) }
            },
            dismissButton = {
                TextButton(onClick = { showSetPinDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun FeatureCard(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, contentDescription = null, tint = OrangeBright, modifier = Modifier.size(22.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}
