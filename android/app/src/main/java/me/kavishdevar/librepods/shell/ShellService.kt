package me.kavishdevar.librepods.shell

import android.annotation.SuppressLint
import android.app.Application
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import androidx.annotation.Keep
import kotlin.system.exitProcess

/** Runs in its own process with shell rights, started by Shizuku. */
@Keep
@SuppressLint("PrivateApi")
class ShellService @Keep constructor(context: Context) : IShellService.Stub() {
    private val shell = shellContext(context)
    private val audioSwitch by lazy { AudioSwitch(shell) }
    private var microphone: MicrophoneInjector? = null

    override fun destroy() {
        stopMicrophone()
        exitProcess(0)
    }

    @Synchronized
    override fun startMicrophone(pcm: ParcelFileDescriptor, listener: IRecordingListener) {
        microphone?.close()
        // AudioPolicy checks the permissions of the binder caller, which would be the app instead of the shell.
        val caller = Binder.clearCallingIdentity()
        try {
            microphone = MicrophoneInjector(shell, pcm, listener)
        } finally {
            Binder.restoreCallingIdentity(caller)
        }
    }

    @Synchronized
    override fun stopMicrophone() {
        microphone?.close()
        microphone = null
    }

    override fun setAudioConnected(address: String, connected: Boolean, muteMusic: Boolean) =
        if (muteMusic) audioSwitch.withMutedMusic { audioSwitch.setConnected(address, connected) }
        else audioSwitch.setConnected(address, connected)

    override fun getBluetoothAddress(): String =
        Runtime.getRuntime().exec(arrayOf("settings", "get", "secure", "bluetooth_address"))
            .inputStream.bufferedReader().use { it.readLine().orEmpty().trim() }

    /** The system undoes this by itself when this process dies. */
    @SuppressLint("WrongConstant")
    override fun setStatusIconsHidden(hidden: Boolean) {
        val statusBar = shell.getSystemService("statusbar")
        statusBar.javaClass.getMethod("disable", Int::class.javaPrimitiveType)
            .invoke(statusBar, if (hidden) DISABLE_CLOCK or DISABLE_SYSTEM_INFO or DISABLE_NOTIFICATION_ICONS else 0)
    }

    /** The audio server only accepts callers whose package belongs to their uid, so everything has to come from com.android.shell. */
    private fun shellContext(context: Context): Context {
        val shell = object : ContextWrapper(context.createPackageContext(SHELL_PACKAGE, 0)) {
            override fun getOpPackageName() = SHELL_PACKAGE
            override fun getApplicationContext() = this
            override fun getAttributionSource() =
                AttributionSource.Builder(Process.myUid()).setPackageName(SHELL_PACKAGE).build()
        }
        val application = Application()
        ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }.invoke(application, shell)
        val activityThread = Class.forName("android.app.ActivityThread")
        activityThread.getDeclaredField("mInitialApplication").apply { isAccessible = true }
            .set(activityThread.getMethod("currentActivityThread").invoke(null), application)
        return shell
    }

    private companion object {
        const val SHELL_PACKAGE = "com.android.shell"

        // Hidden constants of StatusBarManager.
        const val DISABLE_NOTIFICATION_ICONS = 0x00020000
        const val DISABLE_SYSTEM_INFO = 0x00100000
        const val DISABLE_CLOCK = 0x00800000
    }
}
