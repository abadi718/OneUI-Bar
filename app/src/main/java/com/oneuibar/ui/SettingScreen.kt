package com.oneuibar.ui

import android.os.Build
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oneuibar.R
import com.oneuibar.common.ONE_UI_VERSION
import com.oneuibar.common.Preference
import com.oneuibar.common.StatusBarPosition
import com.oneuibar.ui.component.SwitchItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingScreen(
    viewModel: SettingViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val preference by viewModel.preference.collectAsState()
    val isModuleActive by viewModel.isModuleActive.collectAsState()

    var localMax by remember(preference.statusBarMaxNotificationIcons) {
        mutableIntStateOf(preference.statusBarMaxNotificationIcons)
    }

    var localTopHeight by remember(preference.dualStatusBarTopHeightDp) {
        mutableFloatStateOf(preference.dualStatusBarTopHeightDp.toFloat())
    }

    var localBottomHeight by remember(preference.dualStatusBarBottomHeightDp) {
        mutableFloatStateOf(preference.dualStatusBarBottomHeightDp.toFloat())
    }

    var activeDialogItem by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Module Status Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isModuleActive) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                    } else {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                    }
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .background(
                                color = if (isModuleActive) Color(0xFF2E7D32) else Color(0xFFC62828),
                                shape = CircleShape
                            )
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = if (isModuleActive) {
                                stringResource(R.string.status_module_active)
                            } else {
                                stringResource(R.string.status_module_inactive)
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (!isModuleActive) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.status_module_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // System Info Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = if (ONE_UI_VERSION > 0) "One UI $ONE_UI_VERSION" else "One UI 8.5 / 9",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // Dual Status Bar Card (NEW)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
            ) {
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    SwitchItem(
                        title = stringResource(R.string.dual_sb_title),
                        summary = stringResource(R.string.dual_sb_summary),
                        icon = ImageVector.vectorResource(id = R.drawable.notifications),
                        checked = preference.enableDualStatusBar,
                        onCheckedChange = { enabled ->
                            viewModel.setEnableDualStatusBar(enabled)
                        }
                    )

                    AnimatedVisibility(visible = preference.enableDualStatusBar) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            // Top Row Height
                            Column {
                                Text(
                                    text = stringResource(R.string.dual_sb_top_height, localTopHeight.roundToInt()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = localTopHeight,
                                    onValueChange = { localTopHeight = it },
                                    valueRange = Preference.MIN_ROW_HEIGHT_DP.toFloat()..Preference.MAX_ROW_HEIGHT_DP.toFloat(),
                                    steps = Preference.MAX_ROW_HEIGHT_DP - Preference.MIN_ROW_HEIGHT_DP - 1,
                                    onValueChangeFinished = {
                                        viewModel.setDualStatusBarTopHeight(localTopHeight.roundToInt())
                                    }
                                )
                            }

                            // Bottom Row Height
                            Column {
                                Text(
                                    text = stringResource(R.string.dual_sb_bottom_height, localBottomHeight.roundToInt()),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Slider(
                                    value = localBottomHeight,
                                    onValueChange = { localBottomHeight = it },
                                    valueRange = Preference.MIN_ROW_HEIGHT_DP.toFloat()..Preference.MAX_ROW_HEIGHT_DP.toFloat(),
                                    steps = Preference.MAX_ROW_HEIGHT_DP - Preference.MIN_ROW_HEIGHT_DP - 1,
                                    onValueChangeFinished = {
                                        viewModel.setDualStatusBarBottomHeight(localBottomHeight.roundToInt())
                                    }
                                )
                            }

                            // Notification Placement Switcher
                            Column {
                                Text(
                                    text = stringResource(R.string.dual_sb_noti_placement),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.dual_sb_noti_placement_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    FilledTonalButton(
                                        onClick = { viewModel.setDualStatusBarNotificationRow(1) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.dual_sb_row_bottom),
                                            fontWeight = if (preference.dualStatusBarNotificationRow == 1) FontWeight.Bold else FontWeight.Normal
                                        )
                                    }
                                    Button(
                                        onClick = { viewModel.setDualStatusBarNotificationRow(0) },
                                        enabled = preference.dualStatusBarNotificationRow != 0,
                                        modifier = Modifier.weight(0.7f)
                                    ) {
                                        Text(stringResource(R.string.dual_sb_row_top))
                                    }
                                }
                            }

                            // Status Bar Items Positions Section (ATN PRO style)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        shape = RoundedCornerShape(16.dp)
                                    )
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.sb_positions_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.sb_positions_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )

                                Spacer(modifier = Modifier.height(6.dp))

                                PositionRowItem(
                                    title = stringResource(R.string.item_clock),
                                    positionName = StatusBarPosition.getDisplayName(preference.clockPosition),
                                    onClick = { activeDialogItem = "clock" }
                                )

                                PositionRowItem(
                                    title = stringResource(R.string.item_ongoing_call),
                                    positionName = StatusBarPosition.getDisplayName(preference.ongoingCallPosition),
                                    onClick = { activeDialogItem = "call" }
                                )

                                PositionRowItem(
                                    title = stringResource(R.string.item_notifications),
                                    positionName = StatusBarPosition.getDisplayName(preference.notificationPosition),
                                    onClick = { activeDialogItem = "notif" }
                                )

                                PositionRowItem(
                                    title = stringResource(R.string.item_status_icons),
                                    positionName = StatusBarPosition.getDisplayName(preference.statusIconsPosition),
                                    onClick = { activeDialogItem = "icons" }
                                )
                            }
                        }
                    }
                }
            }

            // Notification Icons Count Limit Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize()
            ) {
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    SwitchItem(
                        title = stringResource(R.string.setStatusBarMaxNotificationIcons_title),
                        summary = stringResource(R.string.setStatusBarMaxNotificationIcons_summary),
                        icon = ImageVector.vectorResource(id = R.drawable.notifications),
                        checked = preference.modifyStatusBarMaxNotificationIcons,
                        onCheckedChange = { enabled ->
                            viewModel.setModifyMaxNotificationIcons(enabled)
                        }
                    )

                    AnimatedVisibility(visible = preference.modifyStatusBarMaxNotificationIcons) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.max_icons_label, localMax),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    FilledTonalIconButton(
                                        onClick = {
                                            if (localMax > Preference.MIN_ICONS) {
                                                localMax -= 1
                                                viewModel.setMaxNotificationIcons(localMax)
                                            }
                                        },
                                        enabled = localMax > Preference.MIN_ICONS
                                    ) {
                                        Text("-", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                    }

                                    FilledTonalIconButton(
                                        onClick = {
                                            if (localMax < Preference.MAX_ICONS) {
                                                localMax += 1
                                                viewModel.setMaxNotificationIcons(localMax)
                                            }
                                        },
                                        enabled = localMax < Preference.MAX_ICONS
                                    ) {
                                        Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Slider(
                                value = localMax.toFloat(),
                                onValueChange = { localMax = it.roundToInt() },
                                valueRange = Preference.MIN_ICONS.toFloat()..Preference.MAX_ICONS.toFloat(),
                                steps = Preference.MAX_ICONS - Preference.MIN_ICONS - 1,
                                onValueChangeFinished = {
                                    viewModel.setMaxNotificationIcons(localMax)
                                }
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "${Preference.MIN_ICONS}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                                Text(
                                    text = "${Preference.MAX_ICONS}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }

            // Quick Actions & Root Tools Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.restart_systemui),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.restart_systemui_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                val success = restartSystemUI()
                                Toast.makeText(
                                    context,
                                    if (success) {
                                        context.getString(R.string.restart_success)
                                    } else {
                                        context.getString(R.string.restart_failed)
                                    },
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.restart_systemui))
                    }
                }
            }

            // Explanatory Info Card
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.info_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.info_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Positions Picker Dialog
        activeDialogItem?.let { itemKey ->
            val titleRes: Int
            val currentPos: Int
            val onSelect: (Int) -> Unit

            when (itemKey) {
                "clock" -> {
                    titleRes = R.string.item_clock
                    currentPos = preference.clockPosition
                    onSelect = { pos -> viewModel.setClockPosition(pos) }
                }
                "call" -> {
                    titleRes = R.string.item_ongoing_call
                    currentPos = preference.ongoingCallPosition
                    onSelect = { pos -> viewModel.setOngoingCallPosition(pos) }
                }
                "notif" -> {
                    titleRes = R.string.item_notifications
                    currentPos = preference.notificationPosition
                    onSelect = { pos -> viewModel.setNotificationPosition(pos) }
                }
                "icons" -> {
                    titleRes = R.string.item_status_icons
                    currentPos = preference.statusIconsPosition
                    onSelect = { pos -> viewModel.setStatusIconsPosition(pos) }
                }
                else -> return@let
            }

            AlertDialog(
                onDismissRequest = { activeDialogItem = null },
                title = {
                    Text(text = stringResource(titleRes), fontWeight = FontWeight.Bold)
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        StatusBarPosition.ALL_POSITIONS.forEach { pos ->
                            val isSelected = pos == currentPos
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelect(pos)
                                        activeDialogItem = null
                                    }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        onSelect(pos)
                                        activeDialogItem = null
                                    }
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = StatusBarPosition.getDisplayName(pos),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { activeDialogItem = null }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }
}

@Composable
private fun PositionRowItem(
    title: String,
    positionName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium
        )
        Box(
            modifier = Modifier
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(8.dp)
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = positionName,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

private suspend fun restartSystemUI(): Boolean = withContext(Dispatchers.IO) {
    try {
        val process = ProcessBuilder("su", "-c", "killall com.android.systemui || pkill -f com.android.systemui")
            .redirectErrorStream(true)
            .start()
        val exitCode = process.waitFor()
        exitCode == 0
    } catch (_: Exception) {
        false
    }
}
