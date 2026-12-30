package com.mooddsu.app;

import android.content.Intent;
import android.gsi.GsiProgress;
import android.os.ParcelFileDescriptor;

interface IPrivilegedService {
    void exit() = 1;
    void destroy() = 16777114;

    int getUid() = 1000;
    void setDynProp() = 1001;
    void startActivity(in Intent intent) = 1002;
    void forceStopPackage(String packageName) = 1003;

    // Allowlisted gsi_tool operations only (status, enable -s, enable, disable, wipe)
    String execGsiTool(String args) = 2001;
    // Reboot host to boot armed DSU (svc power reboot)
    String execReboot() = 2002;

    // Safe vault operations strictly scoped under /data/local/tmp/mooddsu/
    boolean ensureVaultDirectory(String relativePath) = 2010;
    String findZstdBinary() = 2011;
    boolean stageSystemImageFromFd(String profileId, String fileName, in ParcelFileDescriptor sourceFd, long expectedSize) = 2012;
    boolean ensureReadableStagingFile(String relativePath) = 2013;
    boolean clearStagedImage(String profileId) = 2014;
    long getReadableFileSize(String relativePath) = 2015;

    // Native Android DynamicSystemService forwarding (requires root / MANAGE_DYNAMIC_SYSTEM)
    GsiProgress getInstallationProgress() = 4001;
    boolean abort() = 4002;
    boolean isInUse() = 4003;
    boolean isInstalled() = 4004;
    boolean isEnabled() = 4005;
    boolean remove() = 4006;
    boolean setEnable(boolean enable, boolean oneShot) = 4007;
    boolean finishInstallation() = 4008;
    boolean startInstallation(String dsuSlot) = 4009;
    int createPartition(@utf8InCpp String name, long size, boolean readOnly) = 4010;
    boolean closePartition() = 4011;
    boolean setAshmem(in ParcelFileDescriptor fd, long size) = 4012;
    boolean submitFromAshmem(long bytes) = 4013;
    long suggestScratchSize() = 4014;
}
