package com.hilex.app.localmodel

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.hilex.provider.api.local.verifyModelBytes
import java.util.concurrent.Executors

/** Single native owner, no Room, credentials, Agent state, or network access initiated here. */
@Suppress("SwallowedException") // Closed result pipe means interrupted delivery, never a success receipt.
class LocalModelRuntimeService : Service() {
    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor()
    private var loaded = false
    private var active: String? = null
    private var output: ParcelFileDescriptor? = null
    private val binder =
        object : ILocalModelRuntime.Stub() {
            override fun load(
                asset: ParcelFileDescriptor,
                size: Long,
                sha256: String,
                contextTokens: Int,
                threads: Int,
            ): Int =
                synchronized(lock) {
                    asset.use {
                        checkCaller()
                        check(active == null)
                        require(contextTokens in 512..32768 && threads in 1..8)
                        verifyDescriptor(asset, size, sha256)
                        LlamaNative.unload()
                        loaded = false
                        val memory = android.app.ActivityManager.MemoryInfo()
                        getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(memory)
                        val budget = (memory.availMem - 256L * 1024 * 1024).coerceAtLeast(1)
                        val window = LlamaNative.load(asset.fd, contextTokens, threads, budget)
                        loaded = window > 0
                        window
                    }
                }

            override fun generate(
                generationId: String,
                request: ParcelFileDescriptor,
                result: ParcelFileDescriptor,
            ) {
                var handedOff = false
                try {
                    checkCaller()
                    synchronized(lock) {
                        check(loaded && active == null)
                        require(generationId.matches(Regex("[A-Za-z0-9_-]{1,64}")))
                        LlamaNative.prepare()
                        active = generationId
                        output = result
                        try {
                            worker.execute { runGeneration(request, result) }
                            handedOff = true
                        } finally {
                            if (!handedOff) {
                                active = null
                                output = null
                            }
                        }
                    }
                } finally {
                    if (!handedOff) {
                        try {
                            request.close()
                        } finally {
                            result.close()
                        }
                    }
                }
            }

            override fun cancel(generationId: String): Int {
                checkCaller()
                return synchronized(lock) {
                    if (active == null) {
                        2
                    } else {
                        check(active == generationId)
                        LlamaNative.cancel()
                        output?.close()
                        0
                    }
                }
            }

            override fun unload(): Boolean {
                checkCaller()
                return synchronized(lock) {
                    if (active != null) {
                        false
                    } else {
                        LlamaNative.unload()
                        loaded = false
                        true
                    }
                }
            }

            override fun shutdown() {
                checkCaller()
                Process.killProcess(Process.myPid())
            }
        }

    private fun verifyDescriptor(
        asset: ParcelFileDescriptor,
        expectedSize: Long,
        expectedSha256: String,
    ) {
        try {
            val fd = asset.fileDescriptor
            val stat = Os.fstat(fd)
            require(OsConstants.S_ISREG(stat.st_mode) && stat.st_size == expectedSize)
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd)).use {
                verifyModelBytes(it, expectedSize, expectedSha256)
            }
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
        } catch (failure: java.io.IOException) {
            throw IllegalArgumentException("Unreadable model asset", failure)
        } catch (failure: android.system.ErrnoException) {
            throw IllegalArgumentException("Invalid model descriptor", failure)
        }
    }

    private fun runGeneration(
        request: ParcelFileDescriptor,
        result: ParcelFileDescriptor,
    ) {
        try {
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(request).use { it.readBounded() }
            val reply = LlamaNative.generate(bytes)
            require(reply.size <= MAX_MESSAGE_BYTES)
            ParcelFileDescriptor.AutoCloseOutputStream(result).use { it.write(reply) }
        } catch (_: java.io.IOException) {
            // Closed result pipe is client loss, not success.
            LlamaNative.cancel()
        } finally {
            try {
                request.close()
            } finally {
                try {
                    result.close()
                } finally {
                    synchronized(lock) {
                        active = null
                        output = null
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onDestroy() {
        LlamaNative.cancel()
        worker.shutdownNow()
        super.onDestroy()
        // A lost main-process binding must not leave an unobserved native executor or loaded weights.
        Process.killProcess(Process.myPid())
    }

    private fun checkCaller() {
        check(android.os.Binder.getCallingUid() == Process.myUid())
    }

    private fun java.io.InputStream.readBounded(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_MESSAGE_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private companion object {
        const val MAX_MESSAGE_BYTES = 1024 * 1024
    }
}
