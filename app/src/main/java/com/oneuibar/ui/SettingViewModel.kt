package com.oneuibar.ui

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.oneuibar.XposedServiceManager
import com.oneuibar.common.Action
import com.oneuibar.common.Package
import com.oneuibar.common.Preference
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingViewModel(application: Application) : AndroidViewModel(application) {

    private val dataStore: DataStore<Preference> = application.dataStore

    val preference: StateFlow<Preference> = dataStore.data.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = Preference()
    )

    val isModuleActive: StateFlow<Boolean> = XposedServiceManager.xposedServiceFlow
        .map { it != null }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = XposedServiceManager.isModuleActive
        )

    private fun notifySystemUI() {
        try {
            val intent = Intent(Action.PREFERENCE_CHANGED).apply {
                setPackage(Package.SYSTEMUI)
            }
            getApplication<Application>().sendBroadcast(intent)
        } catch (e: Exception) {
            Log.e("SettingViewModel", "notifySystemUI error", e)
        }
    }

    fun setModifyMaxNotificationIcons(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(modifyStatusBarMaxNotificationIcons = enabled) }
            notifySystemUI()
        }
    }

    fun setMaxNotificationIcons(count: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(statusBarMaxNotificationIcons = count) }
            notifySystemUI()
        }
    }

    fun setEnableDualStatusBar(enabled: Boolean) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(enableDualStatusBar = enabled) }
            notifySystemUI()
        }
    }

    fun setDualStatusBarTopHeight(heightDp: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(dualStatusBarTopHeightDp = heightDp) }
            notifySystemUI()
        }
    }

    fun setDualStatusBarBottomHeight(heightDp: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(dualStatusBarBottomHeightDp = heightDp) }
            notifySystemUI()
        }
    }

    fun setDualStatusBarNotificationRow(row: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(dualStatusBarNotificationRow = row) }
            notifySystemUI()
        }
    }

    fun setClockPosition(pos: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(clockPosition = pos) }
            notifySystemUI()
        }
    }

    fun setOngoingCallPosition(pos: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(ongoingCallPosition = pos) }
            notifySystemUI()
        }
    }

    fun setNotificationPosition(pos: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(notificationPosition = pos) }
            notifySystemUI()
        }
    }

    fun setStatusIconsPosition(pos: Int) {
        viewModelScope.launch {
            dataStore.updateData { it.copy(statusIconsPosition = pos) }
            notifySystemUI()
        }
    }
}
