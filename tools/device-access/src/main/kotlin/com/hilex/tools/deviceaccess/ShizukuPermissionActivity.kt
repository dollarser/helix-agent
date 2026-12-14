package com.hilex.tools.deviceaccess

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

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
            val manager = requireNotNull(packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api"))
            if (intent.hasExtra(CODE)) {
                manager.removeFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                manager.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            }
            startActivity(manager)
        } else {
            Shizuku.requestPermission(intent.getIntExtra(CODE, REQUEST))
            // This no-display trampoline must finish now. The SDK, not Activity.finish(), owns the result.
            if (intent.hasExtra(CODE)) setResult(RESULT_FIRST_USER)
        }
    }

    private fun showUnavailable() {
        Toast.makeText(this, R.string.shizuku_request_unavailable, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val REQUEST = 4812
        private const val CODE = "permission.requestCode"
        private val nextCode = AtomicInteger(100_000 + SecureRandom().nextInt(1_000_000_000))

        fun observe(
            intent: Intent,
            complete: () -> Unit,
        ): () -> Unit {
            val code = nextCode.getAndIncrement()
            intent.putExtra(CODE, code)
            val listener =
                Shizuku.OnRequestPermissionResultListener { returned, _ ->
                    if (returned == code) complete()
                }
            Shizuku.addRequestPermissionResultListener(listener)
            return { Shizuku.removeRequestPermissionResultListener(listener) }
        }
    }
}
