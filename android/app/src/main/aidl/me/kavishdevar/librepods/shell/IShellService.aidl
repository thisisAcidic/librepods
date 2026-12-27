package me.kavishdevar.librepods.shell;

import me.kavishdevar.librepods.shell.IRecordingListener;

interface IShellService {
    void destroy() = 16777114; // transaction id fixed by Shizuku
    void startMicrophone(in ParcelFileDescriptor pcm, IRecordingListener listener) = 1;
    void stopMicrophone() = 2;
    boolean setAudioConnected(String address, boolean connected, boolean muteMusic) = 3;
    String getBluetoothAddress() = 4;
    void setStatusIconsHidden(boolean hidden) = 5;
}
