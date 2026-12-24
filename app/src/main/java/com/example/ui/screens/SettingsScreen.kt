package com.example.ui.screens

import android.app.TimePickerDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FamilyRestroom
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NetworkCell
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.ParentalControlRule
import com.example.data.network.LocalNetworkHelper
import com.example.ui.components.LtrMonoText
import com.example.ui.components.UsageHistoryChart
import com.example.ui.theme.DangerCoral
import com.example.ui.theme.DangerCoralContainer
import com.example.ui.theme.OrangeBright
import com.example.ui.theme.OrangePrimary
import com.example.ui.theme.SignalTeal
import com.example.ui.theme.SuccessGreen
import com.example.ui.theme.SuccessGreenContainer
import com.example.ui.viewmodel.ExtendedUiState
import com.example.ui.viewmodel.ExtendedViewModel
import com.example.ui.viewmodel.RouterUiState
import java.util.Locale

private val ArabicWeekDays = listOf("ن", "ث", "ر", "خ", "ج", "س", "ح")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    routerState: RouterUiState,
    extState: ExtendedUiState,
    extVm: ExtendedViewModel,
    onRebootRouterNow: () -> Unit,
    onRefreshDashboard: () -> Unit,
    onCopyMacStructureClick: ((String) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    // Expandable sections — Parental Controls starts OPEN and FIRST!
    var openParental by remember { mutableStateOf(true) }
    var openStats by remember { mutableStateOf(false) }
    var openSms by remember { mutableStateOf(false) }
    var openDevices by remember { mutableStateOf(false) }
    var openWifi by remember { mutableStateOf(false) }
    var openNetwork by remember { mutableStateOf(false) }
    var openSecurity by remember { mutableStateOf(false) }
    var openDhcp by remember { mutableStateOf(false) }
    var openSystem by remember { mutableStateOf(false) }
    var openMaintenance by remember { mutableStateOf(true) }

    // Parental new-rule form
    var showAddRule by remember { mutableStateOf(false) }
    var ruleMac by remember { mutableStateOf("") }
    var ruleName by remember { mutableStateOf("") }
    var ruleStart by remember { mutableStateOf("08:00") }
    var ruleEnd by remember { mutableStateOf("22:00") }
    var ruleDays by remember { mutableStateOf((0..6).toSet()) }

    // Confirmation dialogs
    var confirmClearTraffic by remember { mutableStateOf(false) }
    var confirmFactoryStep by remember { mutableIntStateOf(0) }
    var confirmAdminPassDialog by remember { mutableStateOf(false) }

    // Forms state
    var smsPhone by remember { mutableStateOf("") }
    var smsBody by remember { mutableStateOf("") }
    var renameMac by remember { mutableStateOf("") }
    var renameNewName by remember { mutableStateOf("") }
    var deleteMac by remember { mutableStateOf("") }
    var urlFilterDraft by remember { mutableStateOf("") }
    var dmzIpDraft by remember(extState.securityState.dmzIp) { mutableStateOf(extState.securityState.dmzIp) }
    var staticMac by remember { mutableStateOf("") }
    var staticIp by remember { mutableStateOf("") }
    var pingTarget by remember { mutableStateOf("192.168.1.1") }
    var oldAdminPass by remember { mutableStateOf("") }
    var newAdminPass by remember { mutableStateOf("") }
    var oldSimPin by remember { mutableStateOf("") }
    var newSimPin by remember { mutableStateOf("") }
    var routerRebootH by remember { mutableIntStateOf(4) }
    var routerRebootM by remember { mutableIntStateOf(0) }
    var routerRebootEnabled by remember { mutableStateOf(false) }
    var advChannel by remember(extState.wifiState.channel) { mutableStateOf(extState.wifiState.channel ?: "0") }
    var advBw by remember(extState.wifiState.bandwidth) { mutableStateOf(extState.wifiState.bandwidth ?: "0") }
    var advMode by remember(extState.wifiState.wifiMode) { mutableStateOf(extState.wifiState.wifiMode ?: "b/g/n/ax") }

    val knownDevices = remember(routerState.snapshot.connectedDevices, routerState.snapshot.blockedDevices) {
        val list = mutableListOf<Pair<String, String>>()
        routerState.snapshot.connectedDevices.forEach { list.add(it.macAddress.uppercase(Locale.US) to it.displayName) }
        routerState.snapshot.blockedDevices.forEach { b ->
            val m = b.macAddress.uppercase(Locale.US)
            if (list.none { it.first == m }) list.add(m to b.displayName)
        }
        list
    }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.fillMaxSize()
    ) {
        item {
            Column {
                Text(
                    text = "إعدادات الراوتر",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "التحكم الأسري، الواي فاي، الشبكة، الحماية، SMS، والصيانة التشخيصية",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Busy indicator
        if (extState.isBusy) {
            item {
                Surface(
                    color = OrangePrimary.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        CircularProgressIndicator(color = OrangeBright, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Text(extState.busyLabel ?: "جارٍ الاتصال بالراوتر…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // Copyable error / status banner
        if (!extState.lastError.isNullOrBlank() || !extState.lastMessage.isNullOrBlank()) {
            item {
                val isErr = !extState.lastError.isNullOrBlank()
                val text = extState.lastError ?: extState.lastMessage.orEmpty()
                Surface(
                    color = if (isErr) DangerCoralContainer else SuccessGreenContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, (if (isErr) DangerCoral else SuccessGreen).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth().testTag("settings_feedback_banner")
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                        IconButton(onClick = { clipboard.setText(AnnotatedString(text)) }) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "نسخ الخطأ أو النتيجة", tint = OrangeBright)
                        }
                        IconButton(onClick = extVm::clearNotices) {
                            Icon(Icons.Rounded.Close, contentDescription = "إغلاق")
                        }
                    }
                }
            }
        }

        // ============================================================
        // 1. PARENTAL CONTROLS (FIRST & HIGHLIGHTED!)
        // ============================================================
        item {
            SettingsAccordion(
                title = "التحكم الأسري (childrenprotect)",
                subtitle = "الأولوية الأولى • مسار مرشّح — تحقق عبر الفحص التشخيصي",
                icon = Icons.Rounded.FamilyRestroom,
                accentColor = OrangeBright,
                expanded = openParental,
                onToggle = { openParental = !openParental },
                testTag = "section_parental_controls"
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = extVm::loadParentalControls,
                        enabled = !extState.isBusy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("قراءة القواعد") }
                    Button(
                        onClick = { showAddRule = !showAddRule },
                        colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إضافة قاعدة")
                    }
                }
                if (extState.parentalState.endpointUsed.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LtrMonoText("endpoint: ${extState.parentalState.endpointUsed}", fontSize = 11, color = SuccessGreen)
                }

                // Inline add-rule form (works even when 0 rules exist!)
                AnimatedVisibility(visible = showAddRule || extState.parentalState.rules.isEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 10.dp)
                    ) {
                        if (extState.parentalState.rules.isEmpty()) {
                            Text(
                                "لا توجد قواعد بعد — يمكنك إنشاء أول قاعدة من الصفر مباشرة:",
                                style = MaterialTheme.typography.bodySmall,
                                color = OrangeBright
                            )
                        }
                        if (knownDevices.isNotEmpty()) {
                            Text("اختر جهازًا سريعًا:", style = MaterialTheme.typography.labelSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                knownDevices.take(12).forEach { (mac, name) ->
                                    FilterChip(
                                        selected = ruleMac.equals(mac, true),
                                        onClick = { ruleMac = mac; ruleName = name },
                                        label = { Text(name.take(18)) }
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = ruleName,
                            onValueChange = { ruleName = it },
                            label = { Text("اسم الجهاز") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = ruleMac,
                            onValueChange = { ruleMac = it.uppercase(Locale.US) },
                            label = { Text("عنوان MAC") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = {
                                    TimePickerDialog(context, { _, h, m ->
                                        ruleStart = String.format(Locale.US, "%02d:%02d", h, m)
                                    }, 8, 0, true).show()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) { Text("بدء: $ruleStart") }
                            OutlinedButton(
                                onClick = {
                                    TimePickerDialog(context, { _, h, m ->
                                        ruleEnd = String.format(Locale.US, "%02d:%02d", h, m)
                                    }, 22, 0, true).show()
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            ) { Text("انتهاء: $ruleEnd") }
                        }
                        Text("أيام التفعيل:", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ArabicWeekDays.forEachIndexed { idx, label ->
                                FilterChip(
                                    selected = ruleDays.contains(idx),
                                    onClick = {
                                        ruleDays = if (ruleDays.contains(idx)) ruleDays - idx else ruleDays + idx
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Button(
                            onClick = {
                                if (ruleMac.isNotBlank()) {
                                    extVm.saveParentalRule(
                                        ParentalControlRule(
                                            id = System.currentTimeMillis().toString().takeLast(4),
                                            deviceName = ruleName.ifBlank { ruleMac },
                                            macAddress = ruleMac.trim().uppercase(Locale.US),
                                            enabled = true,
                                            startTime = ruleStart,
                                            endTime = ruleEnd,
                                            activeDays = ruleDays
                                        )
                                    )
                                    showAddRule = false
                                }
                            },
                            enabled = !extState.isBusy && ruleMac.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        ) { Text("حفظ القاعدة في الراوتر") }
                    }
                }

                if (extState.parentalState.rules.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        extState.parentalState.rules.forEach { rule ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(rule.deviceName, style = MaterialTheme.typography.titleSmall)
                                        LtrMonoText("${rule.macAddress} • ${rule.startTime}-${rule.endTime}", fontSize = 11, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Switch(
                                        checked = rule.enabled,
                                        onCheckedChange = { extVm.saveParentalRule(rule.copy(enabled = it)) }
                                    )
                                    IconButton(onClick = { extVm.deleteParentalRule(rule.id) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "حذف القاعدة", tint = DangerCoral)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ============================================================
        // 2. STATISTICS
        // ============================================================
        item {
            SettingsAccordion(
                title = "الإحصائيات والرسوم البيانية",
                subtitle = "الجلسة، الشهر، التصفير، والسجل المحلي",
                icon = Icons.Rounded.DataUsage,
                expanded = openStats,
                onToggle = { openStats = !openStats }
            ) {
                val t = routerState.snapshot.traffic
                Text(
                    text = "الجلسة: " + if (t.hasSessionStats) LocalNetworkHelper.formatBytes(t.currentDownloadBytes + t.currentUploadBytes) else "غير متاح",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "الشهر: " + if (t.hasMonthlyStats) LocalNetworkHelper.formatBytes(t.monthDownloadBytes + t.monthUploadBytes) else "غير متاح",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(10.dp))
                UsageHistoryChart(points = extState.usageHistory)
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { confirmClearTraffic = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerCoral),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("تصفير عدّاد استهلاك الراوتر") }
            }
        }

        // ============================================================
        // 3. SMS
        // ============================================================
        item {
            SettingsAccordion(
                title = "الرسائل القصيرة (SMS)",
                subtitle = "الوارد: ${extState.smsState.inboxCount} • غير مقروء: ${extState.smsState.unreadCount}",
                icon = Icons.Rounded.Sms,
                expanded = openSms,
                onToggle = { openSms = !openSms }
            ) {
                OutlinedButton(
                    onClick = extVm::loadSms,
                    enabled = !extState.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("تحديث صندوق الرسائل") }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = smsPhone,
                    onValueChange = { smsPhone = it },
                    label = { Text("رقم المستلم") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = smsBody,
                    onValueChange = { smsBody = it },
                    label = { Text("نص الرسالة") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = {
                        extVm.sendSms(smsPhone, smsBody)
                        smsBody = ""
                    },
                    enabled = !extState.isBusy && smsPhone.isNotBlank() && smsBody.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("إرسال SMS") }

                if (extState.smsState.messages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        extState.smsState.messages.forEach { msg ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(10.dp)) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(msg.phone, style = MaterialTheme.typography.titleSmall, color = OrangeBright)
                                        Text(msg.content, style = MaterialTheme.typography.bodySmall)
                                        Text(msg.date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    IconButton(onClick = { extVm.deleteSms(msg.index) }) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "حذف الرسالة", tint = DangerCoral)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ============================================================
        // 4. DEVICES (rename / delete candidates)
        // ============================================================
        item {
            SettingsAccordion(
                title = "إدارة الأجهزة (تسمية/حذف)",
                subtitle = "مسارات مرشّحة — قد يرفضها الفيرموير",
                icon = Icons.Rounded.Devices,
                expanded = openDevices,
                onToggle = { openDevices = !openDevices }
            ) {
                if (knownDevices.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        knownDevices.take(12).forEach { (mac, name) ->
                            FilterChip(
                                selected = renameMac == mac,
                                onClick = { renameMac = mac; renameNewName = name; deleteMac = mac },
                                label = { Text(name.take(16)) }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = renameMac,
                    onValueChange = { renameMac = it.uppercase(Locale.US) },
                    label = { Text("MAC لإعادة التسمية") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = renameNewName,
                    onValueChange = { renameNewName = it },
                    label = { Text("الاسم الجديد") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = { extVm.renameDevice(renameMac, renameNewName) { onRefreshDashboard() } },
                    enabled = !extState.isBusy,
                    colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("إرسال إعادة التسمية") }
                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
                OutlinedTextField(
                    value = deleteMac,
                    onValueChange = { deleteMac = it.uppercase(Locale.US) },
                    label = { Text("MAC لحذف جهاز غير متصل") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { extVm.deleteOfflineDevice(deleteMac) { onRefreshDashboard() } },
                    enabled = !extState.isBusy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = DangerCoral),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("حذف الجهاز من قائمة الراوتر") }
            }
        }

        // ============================================================
        // 5. WI-FI (4 SSIDs, Guest, WPS, Advanced)
        // ============================================================
        item {
            SettingsAccordion(
                title = "الواي فاي (الشبكات، الضيوف، WPS)",
                subtitle = "تعديل الأسماء، كلمات المرور، القناة، وعرض النطاق",
                icon = Icons.Rounded.Wifi,
                expanded = openWifi,
                onToggle = { openWifi = !openWifi }
            ) {
                OutlinedButton(
                    onClick = extVm::loadWifi,
                    enabled = !extState.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("قراءة إعدادات الواي فاي") }

                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("الواي فاي الرئيسي", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = extState.wifiState.wifiEnabled == true, onCheckedChange = extVm::toggleWifi)
                }
                Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("شبكة الضيوف", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = extState.wifiState.guestEnabled == true, onCheckedChange = extVm::toggleGuestWifi)
                }
                OutlinedButton(
                    onClick = extVm::triggerWps,
                    enabled = !extState.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("تفعيل زر WPS PBC") }

                extState.wifiState.ssids.forEach { s ->
                    var editSsid by remember(s.index, s.ssid) { mutableStateOf(s.ssid) }
                    var editPass by remember(s.index, s.password) { mutableStateOf(s.password) }
                    var editEnabled by remember(s.index, s.enabled) { mutableStateOf(s.enabled) }
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(12.dp)) {
                            Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("SSID ${s.index}" + if (s.isGuest) " (ضيف)" else "", style = MaterialTheme.typography.titleSmall, color = OrangeBright)
                                Switch(checked = editEnabled, onCheckedChange = { editEnabled = it })
                            }
                            OutlinedTextField(value = editSsid, onValueChange = { editSsid = it }, label = { Text("اسم الشبكة") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(
                                value = editPass,
                                onValueChange = { editPass = it },
                                label = { Text("كلمة المرور (8 أحرف على الأقل)") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = { extVm.updateSsid(s.index, editSsid, editPass, editEnabled) },
                                enabled = !extState.isBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            ) { Text("حفظ SSID ${s.index}") }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Text("إعدادات متقدمة", style = MaterialTheme.typography.titleSmall)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = advChannel, onValueChange = { advChannel = it }, label = { Text("القناة") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = advBw, onValueChange = { advBw = it }, label = { Text("النطاق") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = advMode, onValueChange = { advMode = it }, label = { Text("الوضع") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(
                    onClick = { extVm.updateWifiAdvanced(advChannel, advBw, advMode) },
                    enabled = !extState.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("حفظ الإعدادات المتقدمة") }
            }
        }

        // ============================================================
        // 6. NETWORK
        // ============================================================
        item {
            SettingsAccordion(
                title = "الشبكة والاتصال",
                subtitle = "بيانات الجوال، وضع 4G/3G، APN، والإيثرنت",
                icon = Icons.Rounded.NetworkCell,
                expanded = openNetwork,
                onToggle = { openNetwork = !openNetwork }
            ) {
                OutlinedButton(
                    onClick = extVm::loadNetwork,
                    enabled = !extState.isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("قراءة إعدادات الشبكة") }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("بيانات الجوال", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = extState.networkState.mobileDataEnabled == true, onCheckedChange = extVm::setMobileData)
                }
                Text("وضع الشبكة المفضل (مع الحفاظ على الترددات):", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("00" to "تلقائي", "03" to "4G فقط", "02" to "3G فقط").forEach { (code, label) ->
                        FilterChip(
                            selected = extState.networkState.networkMode == code,
                            onClick = { extVm.setNetworkMode(code) },
                            label = { Text(label) }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text("APN: ${extState.networkState.apnName ?: "غير متاح"} • الإيثرنت: ${extState.networkState.ethernetStatus ?: "غير متاح"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // ============================================================
        // 7. SECURITY
        // ============================================================
        item {
            SettingsAccordion(
                title = "الحماية وجدار النار",
                subtitle = "Firewall، UPnP، SIP ALG، DMZ، وحظر المواقع",
                icon = Icons.Rounded.Security,
                expanded = openSecurity,
                onToggle = { openSecurity = !openSecurity }
            ) {
                OutlinedButton(onClick = extVm::loadSecurity, enabled = !extState.isBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("قراءة إعدادات الحماية")
                }
                Spacer(modifier = Modifier.height(8.dp))
                ToggleRow("جدار الحماية", extState.securityState.firewallEnabled == true, extVm::toggleFirewall)
                ToggleRow("UPnP", extState.securityState.upnpEnabled == true, extVm::toggleUpnp)
                ToggleRow("SIP ALG", extState.securityState.sipAlgEnabled == true, extVm::toggleSipAlg)
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(value = dmzIpDraft, onValueChange = { dmzIpDraft = it }, label = { Text("عنوان IP لـ DMZ") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = { extVm.setDmz(true, dmzIpDraft) }, colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("تفعيل DMZ") }
                    OutlinedButton(onClick = { extVm.setDmz(false, dmzIpDraft) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text("إيقاف DMZ") }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(value = urlFilterDraft, onValueChange = { urlFilterDraft = it }, label = { Text("رابط موقع للحظر") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(onClick = { extVm.addUrlFilter(urlFilterDraft); urlFilterDraft = "" }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("إضافة موقع لفلتر URL")
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "NAT: ${extState.securityState.natType ?: "—"} • VPN: ${extState.securityState.vpnSummary ?: "—"} • Bridge: ${extState.securityState.bridgeModeEnabled?.let { if (it) "مفعّل" else "مغلق" } ?: "—"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ============================================================
        // 8. DHCP & MESH
        // ============================================================
        item {
            SettingsAccordion(
                title = "DHCP و EasyMesh",
                subtitle = "تثبيت IP للأجهزة، مدة الإيجار، وحالة Mesh",
                icon = Icons.Rounded.Router,
                expanded = openDhcp,
                onToggle = { openDhcp = !openDhcp }
            ) {
                OutlinedButton(onClick = extVm::loadDhcp, enabled = !extState.isBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("قراءة DHCP و Mesh")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("النطاق: ${extState.dhcpState.startIp} – ${extState.dhcpState.endIp}", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("3600" to "ساعة", "43200" to "12 ساعة", "86400" to "يوم", "604800" to "أسبوع").forEach { (sec, label) ->
                        FilterChip(selected = extState.dhcpState.leaseTimeSeconds == sec, onClick = { extVm.updateDhcpLease(sec) }, label = { Text(label) })
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(value = staticMac, onValueChange = { staticMac = it.uppercase(Locale.US) }, label = { Text("MAC لتثبيت IP") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(value = staticIp, onValueChange = { staticIp = it }, label = { Text("عنوان IP الثابت") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                Button(onClick = { extVm.pinStaticIp(staticMac, staticIp) }, colors = ButtonDefaults.buttonColors(containerColor = OrangePrimary), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("تثبيت عنوان IP")
                }
                if (extState.dhcpState.meshNodes.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("عقد Mesh: ${extState.dhcpState.meshNodes.joinToString("، ")}", style = MaterialTheme.typography.bodySmall, color = SignalTeal)
                }
            }
        }

        // ============================================================
        // 9. SYSTEM
        // ============================================================
        item {
            SettingsAccordion(
                title = "النظام",
                subtitle = "المعلومات، Ping، التحديث، كلمة المرور، PIN، وإعادة الضبط",
                icon = Icons.Rounded.Info,
                expanded = openSystem,
                onToggle = { openSystem = !openSystem }
            ) {
                OutlinedButton(onClick = extVm::loadSystem, enabled = !extState.isBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("قراءة معلومات النظام")
                }
                if (extState.systemState.fields.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        extState.systemState.fields.take(18).forEach { (k, v) ->
                            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                LtrMonoText(v, fontSize = 11)
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = pingTarget, onValueChange = { pingTarget = it }, label = { Text("Ping") }, singleLine = true, modifier = Modifier.weight(1f))
                    Button(onClick = { extVm.runPing(pingTarget) }, colors = ButtonDefaults.buttonColors(containerColor = SignalTeal), modifier = Modifier.heightIn(min = 48.dp)) { Text("فحص") }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(onClick = extVm::checkUpdate, enabled = !extState.isBusy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("فحص تحديثات الراوتر")
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(String.format(Locale.US, "إعادة تشغيل مجدولة بالراوتر (%02d:%02d)", routerRebootH, routerRebootM), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = {
                        TimePickerDialog(context, { _, h, m -> routerRebootH = h; routerRebootM = m }, routerRebootH, routerRebootM, true).show()
                    }) { Text("الوقت", color = OrangeBright) }
                    Switch(checked = routerRebootEnabled, onCheckedChange = {
                        routerRebootEnabled = it
                        extVm.setScheduledReboot(routerRebootH, routerRebootM, it)
                    })
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                OutlinedTextField(value = oldAdminPass, onValueChange = { oldAdminPass = it }, label = { Text("كلمة مرور الأدمن الحالية") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(value = newAdminPass, onValueChange = { newAdminPass = it }, label = { Text("كلمة مرور الأدمن الجديدة") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(onClick = { confirmAdminPassDialog = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("تغيير كلمة مرور الأدمن") }
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(value = oldSimPin, onValueChange = { oldSimPin = it }, label = { Text("PIN الحالي") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = newSimPin, onValueChange = { newSimPin = it }, label = { Text("PIN الجديد") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.weight(1f))
                }
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedButton(onClick = { extVm.changeSimPin(oldSimPin, newSimPin) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("تغيير PIN الشريحة") }
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = onRebootRouterNow, colors = ButtonDefaults.outlinedButtonColors(contentColor = OrangeBright), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("إعادة تشغيل الآن")
                    }
                    Button(onClick = { confirmFactoryStep = 1 }, colors = ButtonDefaults.buttonColors(containerColor = DangerCoral), modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                        Text("ضبط المصنع")
                    }
                }
            }
        }

        // ============================================================
        // 10. MAINTENANCE — Read-only 51-endpoint Diagnostic Scan
        // ============================================================
        item {
            SettingsAccordion(
                title = "صيانة > الفحص التشخيصي الشامل",
                subtitle = "GET فقط • أسماء الوسوم بدون أي قيم أو أسرار",
                icon = Icons.Rounded.BugReport,
                accentColor = SignalTeal,
                expanded = openMaintenance,
                onToggle = { openMaintenance = !openMaintenance },
                testTag = "section_maintenance_scan"
            ) {
                Text(
                    text = "هذا الفحص يرسل طلبات قراءة GET فقط لمعرفة المسارات المدعومة في فيرموير جهازك (HTTP، كود الخطأ، الحجم، وأسماء الوسوم فقط بدون كلمات مرور أو MAC).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = extVm::runDiagnosticScan,
                        enabled = !extState.isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = SignalTeal),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("run_diagnostic_scan_button")
                    ) { Text("بدء الفحص (51)") }
                    OutlinedButton(
                        onClick = {
                            onCopyMacStructureClick { str -> clipboard.setText(AnnotatedString(str)) }
                        },
                        enabled = !routerState.isLoadingMacStructure,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) { Text("بنية الحظر") }
                }
                if (extState.diagnosticReportText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(extState.diagnosticReportText)) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("copy_diagnostic_report_button")
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نسخ تقرير الفحص كاملًا")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SelectionContainer {
                                Text(
                                    text = extState.diagnosticReportText,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClearTraffic) {
        AlertDialog(
            onDismissRequest = { confirmClearTraffic = false },
            title = { Text("تأكيد تصفير الإحصائيات") },
            text = { Text("هل تريد إرسال أمر تصفير عدّادات استهلاك البيانات داخل الراوتر؟") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearTraffic = false
                    extVm.clearTrafficStats { onRefreshDashboard() }
                }) { Text("تأكيد", color = DangerCoral) }
            },
            dismissButton = { TextButton(onClick = { confirmClearTraffic = false }) { Text("إلغاء") } }
        )
    }

    if (confirmAdminPassDialog) {
        AlertDialog(
            onDismissRequest = { confirmAdminPassDialog = false },
            title = { Text("تأكيد تغيير كلمة المرور") },
            text = { Text("تغيير كلمة مرور الأدمن سيُخرج الجلسة الحالية عند التنفيذ. هل تريد المتابعة؟") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAdminPassDialog = false
                    extVm.changeAdminPassword(oldAdminPass, newAdminPass)
                }) { Text("متابعة", color = OrangeBright) }
            },
            dismissButton = { TextButton(onClick = { confirmAdminPassDialog = false }) { Text("إلغاء") } }
        )
    }

    if (confirmFactoryStep == 1) {
        AlertDialog(
            onDismissRequest = { confirmFactoryStep = 0 },
            title = { Text("تحذير خطير: ضبط المصنع") },
            text = { Text("سيؤدي هذا لمسح جميع إعدادات الراوتر وشبكة الواي فاي وكلمة المرور نهائيًا. هل أنت متأكد؟") },
            confirmButton = {
                TextButton(onClick = { confirmFactoryStep = 2 }) { Text("متأكد، أكمل", color = DangerCoral) }
            },
            dismissButton = { TextButton(onClick = { confirmFactoryStep = 0 }) { Text("إلغاء") } }
        )
    }
    if (confirmFactoryStep == 2) {
        AlertDialog(
            onDismissRequest = { confirmFactoryStep = 0 },
            title = { Text("التأكيد النهائي لضبط المصنع") },
            text = { Text("اضغط تنفيذ فقط إذا كنت تريد بالفعل إعادة راوتر Flybox لحالة المصنع.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmFactoryStep = 0
                        extVm.restoreFactoryDefaults()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerCoral)
                ) { Text("تنفيذ ضبط المصنع") }
            },
            dismissButton = { TextButton(onClick = { confirmFactoryStep = 0 }) { Text("إلغاء") } }
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingsAccordion(
    title: String,
    subtitle: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    accentColor: Color = OrangePrimary,
    testTag: String? = null,
    content: @Composable () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, if (expanded) accentColor.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(22.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "طي" else "توسيع",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(bottom = 12.dp))
                    content()
                }
            }
        }
    }
}
