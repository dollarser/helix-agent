package com.hilex.runtime.proot.ipc

import android.os.IBinder

/** Binder contract between the host and its non-exported :proot service. */
object ProotRuntimeProtocol {
    /** The handshake rejects an unsupported revision before exposing the runtime descriptor. */
    const val PROTOCOL_VERSION = 1

    /** Interface token written by the client and enforced by the server. */
    const val INTERFACE_DESCRIPTOR = "com.hilex.runtime.proot.IRuntimeService/1"

    /** Bound-only service; cold-started by an explicit [android.content.ComponentName] bind. */
    const val SERVICE_CLASS = "com.hilex.runtime.proot.app.ProotRuntimeService"

    /** Minimal user-gated settings/repair entry (ADR-0007 decision 1). */
    const val EXTRA_UI_LANGUAGE_TAGS = "uiLanguageTags"
    const val REPAIR_ACTIVITY_CLASS = "com.hilex.runtime.proot.app.ProotRepairActivity"

    /** Offline legal/build-manifest page (HXA-087 法律页; user-click only). */
    const val LEGAL_ACTIVITY_CLASS = "com.hilex.runtime.proot.app.ProotLegalActivity"

    /**
     * Hard cap for ANY manifest crossing the wire (handshake descriptor today; job
     * input/output manifests from HXA-084). Both ends enforce it; oversized payloads
     * are a protocol failure, never a partial read.
     */
    const val MAX_MANIFEST_BYTES = 64L * 1024L

    /** Cold-start + handshake budget; exceeded -> stable HANDSHAKE_TIMEOUT, no retry storm. */
    const val HANDSHAKE_DEADLINE_MS = 20_000L

    // ------------------------------------------------------------------
    // Transaction codes (hand-rolled; FIRST_CALL_TRANSACTION + stable offsets)
    // ------------------------------------------------------------------

    /** Reply status: manifest follows over a pipe PFD. */
    const val REPLY_OK: Byte = 0

    /** The client offered a protocol version the server cannot serve. */
    const val REPLY_UNSUPPORTED_PROTOCOL: Byte = 1

    /** The server could not build a valid manifest (corrupt embedded lock, etc.). */
    const val REPLY_MANIFEST_FAILED: Byte = 2

    /**
     * The transaction's calling identity failed the server's caller re-verification
     * (section 6.6). The client maps this to SIGNATURE_MISMATCH. Every transaction
     * is verified — this is the ONLY place the live Binder caller identity exists
     * (see ProotRuntimeServiceBinder).
     */
    const val REPLY_CALLER_MISMATCH: Byte = 3

    const val TX_HANDSHAKE = IBinder.FIRST_CALL_TRANSACTION

    /**
     * DEBUG-BUILD-ONLY crash-injection seam (same house pattern as
     * `:runtime:quickjs`): the debug service serves this transaction to kill its
     * own process mid-binding so the device test can prove the binder-death path
     * (DeadObjectException -> DEAD_OBJECT -> cold rebind) on a real device.
     * Release builds never serve it.
     */
    const val TX_DEBUG_SELF_KILL = IBinder.FIRST_CALL_TRANSACTION + 1

    // ------------------------------------------------------------------
    // Job transactions (HXA-084). Every one of them carries the
    // live Binder caller identity and is verified per-transaction by the
    // service binder, exactly like the handshake.
    // ------------------------------------------------------------------

    /** Submit a job: the request carries the spec + an input read PFD + an output write PFD. */
    const val TX_JOB_SUBMIT = IBinder.FIRST_CALL_TRANSACTION + 2

    /** Query a job by id (the ONLY operation allowed after a Binder disconnect). */
    const val TX_JOB_QUERY = IBinder.FIRST_CALL_TRANSACTION + 3

    /** Cancel a job: kill its process group; terminal state CANCELLED. */
    const val TX_JOB_CANCEL = IBinder.FIRST_CALL_TRANSACTION + 4

    /** Reconcile a terminal job: the main app verified the proof; the payload is deleted. */
    const val TX_JOB_RECONCILE = IBinder.FIRST_CALL_TRANSACTION + 5

    /** Non-destructive read-only result descriptor; never acknowledges receipt. */
    const val TX_JOB_FETCH_RESULT = IBinder.FIRST_CALL_TRANSACTION + 6
    const val TX_JOB_ACK_RESULT = IBinder.FIRST_CALL_TRANSACTION + 7

    /** Submit with a process death token; unsupported peers must not receive a legacy retry. */
    const val TX_JOB_SUBMIT_OWNED = IBinder.FIRST_CALL_TRANSACTION + 8
    const val TX_JOB_LOG_READ = IBinder.FIRST_CALL_TRANSACTION + 9
    const val MAX_RESULT_ARCHIVE_BYTES = 136L * 1024L * 1024L

    /** Job reply: the record was accepted and starts (or already started). */
    const val REPLY_JOB_ACCEPTED: Byte = 4

    /** The jobId was already known: the existing record is returned, no second start. */
    const val REPLY_JOB_DUPLICATE: Byte = 5

    /** The job was refused up front; the payload is a closed-set refusal wire string. */
    const val REPLY_JOB_REJECTED: Byte = 6

    /** No job with this id exists (query/cancel/reconcile). */
    const val REPLY_JOB_NOT_FOUND: Byte = 7

    /** The job state was read (query) or changed (cancel/reconcile): the record follows. */
    const val REPLY_JOB_STATE: Byte = 8

    /** The server has no job handler (misconfiguration; production always has one). */
    const val REPLY_JOB_UNAVAILABLE: Byte = 9

    /**
     * DEBUG-BUILD-ONLY intent extra (runtime service): when set, the debug
     * service's onBind returns a NULL binder so the device test can drive the
     * client's onNullBinding path (an immediate BIND_REFUSED, never a timeout).
     * Release builds ignore it.
     */
    const val EXTRA_DEBUG_NULL_BIND = "com.hilex.runtime.proot.extra.debug_null_bind"
}
