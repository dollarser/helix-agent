package com.hilex.app.proot

import android.os.Build
import android.os.Process

// id observes PRoot's simulated UID. The kernel reports the Android UID in procfs.
internal const val ANDROID_SHELL_IDENTITY_CHECK =
    "PATH=/system/bin /system/bin/sh -c 'pwd && id -u && " +
        "grep ^Uid: /proc/self/status | cut -f2 && getprop ro.product.model'"

internal fun expectedAndroidShellIdentity(): List<String> =
    listOf("/workspace", "0", Process.myUid().toString(), Build.MODEL)
