package me.kavishdevar.librepods.shell

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import me.kavishdevar.librepods.BuildConfig
import rikka.shizuku.Shizuku

/** Connection to [ShellService]. [service] is null while Shizuku is not running or LibrePods may not use it. */
class ShellClient(context: Context, private val onChange: () -> Unit) : AutoCloseable {
    @Volatile
    var service: IShellService? = null
        private set

    private val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellService::class.java.name))
        .daemon(false)
        .processNameSuffix("shell")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            Log.d(TAG, "connected")
            service = IShellService.Stub.asInterface(binder)
            onChange()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.d(TAG, "disconnected")
            service = null
            onChange()
        }
    }

    private val onBinder = Shizuku.OnBinderReceivedListener { bind() }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ -> bind() }

    init {
        Shizuku.addRequestPermissionResultListener(onPermission)
        Shizuku.addBinderReceivedListenerSticky(onBinder)
    }

    private fun bind() {
        if (isGranted()) Shizuku.bindUserService(args, connection)
    }

    override fun close() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        if (Shizuku.pingBinder()) Shizuku.unbindUserService(args, connection, true)
    }

    companion object {
        private const val TAG = "ShellClient"

        fun isRunning() = Shizuku.pingBinder()

        fun isGranted() =
            isRunning() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

        /** False once the user has denied the request for good. */
        fun canAsk() = isRunning() && !isGranted() && !Shizuku.shouldShowRequestPermissionRationale()

        fun requestPermission() = Shizuku.requestPermission(0)
    }
}
