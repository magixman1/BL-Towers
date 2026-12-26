package com.lighttowers.ble

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.lighttowers.ble.ble.LedEffect
import com.lighttowers.ble.ble.LightTowersController
import com.lighttowers.ble.ble.RgbOrder
import com.lighttowers.ble.webhook.WebhookService

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    val controller = LightTowersController.getInstance(appContext)

    val uiState = controller.state
    val isBluetoothEnabled = controller.isBluetoothEnabled
    val isScanning = controller.isScanning
    val scannedDevices = controller.scannedDevices
    val savedDevices = controller.savedDevices
    val connectedDevices = controller.connectedDevices
    val customPresets = controller.customPresets
    val lastHexPacket = controller.lastHexPacket
    val statusMessage = controller.statusMessage

    val webhookEnabled = controller.webhookEnabled
    val webhookRunning = controller.webhookRunning
    val webhookPort = controller.webhookPort
    val webhookToken = controller.webhookToken
    val webhookLogs = controller.webhookLogs

    fun refreshBluetoothState(): Boolean = controller.refreshBluetoothState()
    fun getLocalIpAddress(): String = controller.getLocalIpAddress()
    fun connectSavedAutoDevices() = controller.connectSavedAutoDevices()

    fun selectTarget(address: String?) = controller.selectTarget(address)
    fun toggleShowAllBle(showAll: Boolean) = controller.toggleShowAllBle(showAll)

    fun startScan() = controller.startScan()
    fun stopScan() = controller.stopScan()
    fun connect(address: String, name: String) = controller.connect(address, name)
    fun disconnect(address: String) = controller.disconnect(address)

    fun saveDevice(address: String, name: String) = controller.saveDevice(address, name, true)
    fun removeSavedDevice(address: String) = controller.removeSavedDevice(address)
    fun setAutoConnect(address: String, enabled: Boolean) = controller.setAutoConnect(address, enabled)
    fun renameDevice(address: String, newName: String) = controller.renameDevice(address, newName)

    fun addCustomPreset(name: String) = controller.addCustomPreset(name)
    fun removeCustomPreset(id: String) = controller.removeCustomPreset(id)

    fun setPower(on: Boolean) = controller.setPower(on)
    fun setRgb(r: Int, g: Int, b: Int, forceImmediate: Boolean = false) =
        controller.setRgb(r, g, b, forceImmediate)
    fun setHsv(hue: Float, saturation: Float, forceImmediate: Boolean = false) =
        controller.setHsv(hue, saturation, forceImmediate)
    fun setKelvin(kelvin: Int, forceImmediate: Boolean = false) =
        controller.setKelvin(kelvin, forceImmediate)
    fun applyHexColor(hexInput: String): Boolean = controller.applyHexColor(hexInput)

    fun setBrightness(percent: Int, forceImmediate: Boolean = false) =
        controller.setBrightness(percent, forceImmediate)
    fun setEffect(effect: LedEffect) = controller.setEffect(effect)
    fun setSpeed(percent: Int, forceImmediate: Boolean = false) =
        controller.setSpeed(percent, forceImmediate)
    fun setSpeedFormat(format: Int) = controller.setSpeedFormat(format)
    fun setRgbOrder(order: RgbOrder) = controller.setRgbOrder(order)

    fun setWebhookEnabled(enabled: Boolean) {
        controller.setWebhookEnabledPref(enabled)
        if (enabled) {
            WebhookService.start(appContext)
        } else {
            WebhookService.stop(appContext)
        }
    }

    fun updateWebhookSettings(port: Int, token: String) {
        controller.setWebhookConfig(port, token)
        if (controller.webhookEnabled.value) {
            WebhookService.stop(appContext)
            WebhookService.start(appContext)
        }
    }

    fun clearWebhookLogs() = controller.clearWebhookLogs()
}
