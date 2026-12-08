package com.hilex.tools.deviceaccess

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import rikka.shizuku.Shizuku

/** Dispatch the user's request without retaining a window behind the Shizuku manager. */
class ShizukuPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            if (savedInstanceState != null) return
            when (readShizukuGrant()) {
                ShizukuGrant.GRANTED -> return
                ShizukuGrant.DENIED -> requestGrant()
                else -> showUnavailable()
            }
        } catch (_: RuntimeException) {
            showUnavailable()
        } finally {
            finish()
        }
    }

    private fun requestGrant() {
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            startActivity(requireNotNull(packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")))
        } else {
            Shizuku.requestPermission(REQUEST)
        }
    }

    private fun showUnavailable() {
        Toast.makeText(this, R.string.shizuku_request_unavailable, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val REQUEST = 4812
    }
}
