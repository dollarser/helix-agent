package com.helix.tools.deviceaccess

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Dispatch the user's request without retaining a window behind the Shizuku manager. */
class ShizukuPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (savedInstanceState != null) return
            check(Shizuku.pingBinder())
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                if (Shizuku.shouldShowRequestPermissionRationale()) {
                    startActivity(
                        requireNotNull(packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")),
                    )
                } else {
                    Shizuku.requestPermission(REQUEST)
                }
            }
        } catch (_: RuntimeException) {
            Toast.makeText(this, R.string.shizuku_request_unavailable, Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }

    private companion object {
        const val REQUEST = 4812
    }
}
