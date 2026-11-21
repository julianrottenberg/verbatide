package com.julianrottenberg.verbatide.testing

import android.app.Instrumentation
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import com.julianrottenberg.verbatide.WhisperAccessibilityService
import java.io.FileInputStream

/** Shell access and service control shared by the instrumented tests. */
object DeviceSupport {
    const val APP_PACKAGE = "com.julianrottenberg.verbatide"
    const val SERVICE_ID = "$APP_PACKAGE/$APP_PACKAGE.WhisperAccessibilityService"

    val instrumentation: Instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private const val FLAGS = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES

    /**
     * UiAutomator's connection must leave other accessibility services running:
     * the default one suppresses them while it is open, which would unbind
     * Verbatide's service and make every test here meaningless. The flag is
     * set on UiAutomator's [Configurator] and used for our own calls too, so
     * only one connection, with one set of flags, is ever opened (asking for
     * a different set disconnects the first, and the service with it).
     */
    val uiAutomation: UiAutomation
        get() {
            Configurator.getInstance().uiAutomationFlags = FLAGS
            return instrumentation.getUiAutomation(FLAGS)
        }

    /** UiDevice on that same connection. */
    val device: UiDevice
        get() {
            Configurator.getInstance().uiAutomationFlags = FLAGS
            return UiDevice.getInstance(instrumentation)
        }

    /** Runs a shell command with shell privileges and returns its output. */
    fun shell(command: String): String {
        val pfd: ParcelFileDescriptor = uiAutomation.executeShellCommand(command)
        return FileInputStream(pfd.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }.also { pfd.close() }
    }

    fun secure(key: String): String = shell("settings get secure $key").trim()

    /** Turns Verbatide's accessibility service on and waits until it is bound. */
    fun enableService(timeoutMs: Long = 20_000) {
        val current = secure("enabled_accessibility_services").takeIf { it != "null" && it.isNotBlank() }
        val list = current?.split(':').orEmpty()
        // Take it out first, then put it in. A service that was already listed
        // (left by an earlier run) or was marked crashed when its process was
        // killed is not bound again by a write of the same value.
        val others = list - SERVICE_ID
        if (SERVICE_ID in list) {
            if (others.isEmpty()) shell("settings delete secure enabled_accessibility_services") else shell("settings put secure enabled_accessibility_services ${others.joinToString(":")}")
            SystemClock.sleep(1_000)
        }
        shell("settings put secure enabled_accessibility_services ${(others + SERVICE_ID).joinToString(":")}")
        shell("settings put secure accessibility_enabled 1")
        waitFor("the accessibility service to connect", timeoutMs) { WhisperAccessibilityService.instance != null }
    }

    /** Restores the two settings to what [enableService] found. */
    fun restoreServices(
        services: String,
        enabled: String,
    ) {
        if (services == "null" || services.isBlank()) {
            shell("settings delete secure enabled_accessibility_services")
        } else {
            shell("settings put secure enabled_accessibility_services $services")
        }
        if (enabled == "null" || enabled.isBlank()) shell("settings delete secure accessibility_enabled") else shell("settings put secure accessibility_enabled $enabled")
    }

    /** Wakes the screen and dismisses the keyguard, so the test activity is what the service sees. */
    fun unlockScreen() {
        val d = device
        d.wakeUp()
        shell("wm dismiss-keyguard")
        shell("input keyevent 82")
    }

    fun waitFor(
        what: String,
        timeoutMs: Long = 10_000,
        condition: () -> Boolean,
    ) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (runCatching(condition).getOrDefault(false)) return
            SystemClock.sleep(100)
        }
        throw AssertionError("Timed out after $timeoutMs ms waiting for $what")
    }
}
