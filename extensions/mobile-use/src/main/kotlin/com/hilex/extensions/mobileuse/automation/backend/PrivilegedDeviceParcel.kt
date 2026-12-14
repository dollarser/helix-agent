package com.hilex.extensions.mobileuse.automation.backend

import android.os.Parcel
import com.hilex.core.policy.AutomationSessionScope
import com.hilex.core.policy.UserScopeCodec
import com.hilex.extensions.mobileuse.automation.AndroidPackageName
import com.hilex.extensions.mobileuse.automation.AutomationDeviceOperation
import com.hilex.extensions.mobileuse.automation.AutomationDeviceRequest
import com.hilex.extensions.mobileuse.automation.AutomationDisplayTarget
import com.hilex.extensions.mobileuse.automation.AutomationNodeAction
import com.hilex.extensions.mobileuse.automation.AutomationNodeBounds
import com.hilex.extensions.mobileuse.automation.AutomationPoint
import com.hilex.extensions.mobileuse.automation.AutomationStroke
import com.hilex.extensions.mobileuse.automation.privilegedClickFieldNames

/** Closed, size-bounded IPC fields. Image bytes travel only through read-only shared memory. */
internal object PrivilegedDeviceParcel {
    fun writeTarget(
        parcel: Parcel,
        target: AutomationDisplayTarget?,
    ) {
        parcel.writeInt(if (target == null) 0 else 1)
        if (target == null) return
        parcel.writeString(target.packageName)
        val values =
            listOf(
                target.windowId,
                target.displayId,
                target.width,
                target.height,
                target.rotation,
                target.bounds.left,
                target.bounds.top,
                target.bounds.right,
                target.bounds.bottom,
            )
        values.forEach(parcel::writeInt)
        parcel.writeString(target.displaySession)
        parcel.writeInt(if (target.independentFocus) 1 else 0)
        parcel.writeInt(if (target.semanticAvailable) 1 else 0)
        parcel.writeInt(target.taskId)
    }

    fun readTarget(parcel: Parcel): AutomationDisplayTarget? {
        if (parcel.readInt() == 0) return null
        val name = requireNotNull(parcel.readString())
        require(name.length in 1..255)
        val values = List(9) { parcel.readInt() }
        require(values[1] >= 0 && values[2] in 1..32768 && values[3] in 1..32768 && values[4] in 0..3)
        val session = requireNotNull(parcel.readString()).also { require(it.length <= 64) }
        val independentFocus = parcel.readInt() == 1
        val semanticAvailable = parcel.readInt().also { require(it in 0..1) } == 1
        val taskId = parcel.readInt().also { require(it >= -1) }
        require(semanticAvailable || (values[1] > 0 && taskId >= 0))
        require(values[1] == 0 || session.isNotEmpty())
        val bounds = AutomationNodeBounds(values[5], values[6], values[7], values[8])
        return AutomationDisplayTarget(
            name,
            values[0],
            values[1],
            values[2],
            values[3],
            values[4],
            bounds,
            session,
            independentFocus,
            semanticAvailable,
            taskId,
        )
    }

    fun writeRequest(
        parcel: Parcel,
        request: AutomationDeviceRequest,
    ) {
        parcel.writeString(request.background?.key)
        request.background?.let {
            parcel.writeStrongBinder(it.owner)
            parcel.writeInt(if (it.allowMoveFromMain) 1 else 0)
        }
        parcel.writeInt(request.operation.ordinal)
        writeTarget(parcel, request.target)
        parcel.writeInt(if (request.wholeDisplay) 1 else 0)
        if (request.operation == AutomationDeviceOperation.GESTURE && request.target == null) {
            parcel.writeString(
                UserScopeCodec.encode(requireNotNull(request.pressScope)),
            )
        }
        writeStrokes(parcel, request.strokes)
        parcel.writeString(request.launchPackage)
        if (request.operation == AutomationDeviceOperation.LAUNCH) {
            parcel.writeString(request.navigation?.action)
            request.navigation?.let {
                parcel.writeString(it.data)
                parcel.writeString(it.handler.flattenToString())
                parcel.writeString(it.displayIdentity)
            }
        }
        parcel.writeString(request.globalAction?.name)
        parcel.writeString(request.nodeFingerprint)
        parcel.writeString(request.nodeAction?.action?.name)
        request.nodeAction?.let {
            parcel.writeString(it.token)
            parcel.writeString(it.text)
            parcel.writeInt(if (it.progress == null) 0 else 1)
            it.progress?.let(parcel::writeDouble)
        }
        if (request.operation == AutomationDeviceOperation.NODE_ACTION &&
            request.nodeAction?.action == AutomationNodeAction.CLICK
        ) {
            val fields = request.clickFieldDigests
            require(fields.isEmpty() || fields.size == privilegedClickFieldNames.size)
            parcel.writeInt(fields.size)
            fields.forEach(parcel::writeLong)
        } else {
            require(request.clickFieldDigests.isEmpty())
        }
    }

    private fun readNodeAction(parcel: Parcel): com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest? =
        parcel.readString()?.let { name ->
            val token = requireNotNull(parcel.readString()).also { require(it.length == 32) }
            val text = parcel.readString()?.also { require(it.length <= 65_536) }
            val progress = if (parcel.readInt() == 1) parcel.readDouble().also { require(it.isFinite()) } else null
            com.hilex.extensions.mobileuse.automation.AutomationNodeActionRequest(
                com.hilex.extensions.mobileuse.automation.AutomationNodeAction
                    .valueOf(name),
                token,
                text,
                progress,
            )
        }

    private fun readBackground(parcel: Parcel): com.hilex.extensions.mobileuse.automation.AutomationBackgroundRoute? =
        parcel.readString()?.let { key ->
            require(key.matches(Regex("[a-f0-9]{64}")))
            com.hilex.extensions.mobileuse.automation.AutomationBackgroundRoute(
                key,
                requireNotNull(parcel.readStrongBinder()),
                parcel.readInt() == 1,
            )
        }

    fun readRequest(parcel: Parcel): AutomationDeviceRequest {
        val background = readBackground(parcel)
        val operation =
            AutomationDeviceOperation.entries[
                parcel.readInt().also {
                    require(it in AutomationDeviceOperation.entries.indices)
                },
            ]
        val target = readTarget(parcel)
        val whole = parcel.readInt() == 1
        val directPress = operation == AutomationDeviceOperation.GESTURE && target == null
        val pressScope = if (directPress) readPressScope(parcel, whole) else null
        val strokes = readStrokes(parcel)
        if (directPress) {
            val stroke = strokes.single()
            require(stroke.points.size == 1 && stroke.startMillis == 0L && stroke.durationMillis in 1..10_000)
        }
        val launchPackage =
            parcel.readString()?.also {
                require(AndroidPackageName.isValid(it))
            }
        val navigation =
            if (operation == AutomationDeviceOperation.LAUNCH) {
                readNavigation(parcel, background, launchPackage)
            } else {
                null
            }
        val globalAction =
            parcel.readString()?.let {
                com.hilex.extensions.mobileuse.automation.AutomationGlobalAction
                    .valueOf(it)
            }
        val fingerprint = parcel.readString()?.also { require(it.length == 32) }
        val action = readNodeAction(parcel)
        require(
            (directPress || operation in setOf(AutomationDeviceOperation.OBSERVE, AutomationDeviceOperation.LAUNCH)) ==
                (target == null),
        )
        require((operation == AutomationDeviceOperation.LAUNCH) == (launchPackage != null))
        require((operation == AutomationDeviceOperation.GLOBAL_ACTION) == (globalAction != null))
        require((operation == AutomationDeviceOperation.GESTURE) == strokes.isNotEmpty())
        require((operation == AutomationDeviceOperation.NODE_ACTION) == (action != null))
        require((operation == AutomationDeviceOperation.NODE_ACTION) == (fingerprint != null))
        return AutomationDeviceRequest(
            operation,
            target,
            strokes,
            whole,
            action,
            fingerprint,
            launchPackage,
            globalAction,
            background,
            if (action?.action == AutomationNodeAction.CLICK) readClickFieldDigests(parcel) else emptyList(),
            navigation,
            pressScope,
        )
    }

    private fun readClickFieldDigests(parcel: Parcel): List<Long> {
        require(parcel.dataAvail() >= Int.SIZE_BYTES)
        val count = parcel.readInt()
        require(count == 0 || count == privilegedClickFieldNames.size)
        require(parcel.dataAvail() >= count * Long.SIZE_BYTES)
        return List(count) { parcel.readLong() }
    }
}

private fun readNavigation(
    parcel: Parcel,
    background: com.hilex.extensions.mobileuse.automation.AutomationBackgroundRoute?,
    launchPackage: String?,
): com.hilex.extensions.mobileuse.automation.ExternalNavigation? {
    val action = parcel.readString() ?: return null
    require(background != null)
    val data = requireNotNull(parcel.readString())
    val component =
        requireNotNull(android.content.ComponentName.unflattenFromString(requireNotNull(parcel.readString())))
    require(component.packageName == launchPackage)
    return com.hilex.extensions.mobileuse.automation
        .ExternalNavigation(action, data, component, parcel.readString())
}

private fun readStrokes(parcel: Parcel): List<AutomationStroke> {
    val count = parcel.readInt().also { require(it in 0..10) }
    return List(count) {
        val start = parcel.readLong()
        val duration = parcel.readLong()
        val hold = parcel.readLong().also { require(it in 0 until duration) }
        val points = parcel.readInt().also { require(it in 1..512) }
        val coordinates = List(points) { AutomationPoint(parcel.readFloat(), parcel.readFloat()) }
        AutomationStroke(coordinates, start, duration, hold)
    }
}

private fun writeStrokes(
    parcel: Parcel,
    strokes: List<AutomationStroke>,
) {
    parcel.writeInt(strokes.size)
    strokes.forEach { stroke ->
        parcel.writeLong(stroke.startMillis)
        parcel.writeLong(stroke.durationMillis)
        parcel.writeLong(stroke.holdMillis)
        parcel.writeInt(stroke.points.size)
        stroke.points.forEach {
            parcel.writeFloat(it.x)
            parcel.writeFloat(it.y)
        }
    }
}

private fun readPressScope(
    parcel: Parcel,
    wholeDisplay: Boolean,
): AutomationSessionScope {
    val scope = UserScopeCodec.decode(requireNotNull(parcel.readString()))
    require(scope is AutomationSessionScope)
    require(wholeDisplay == (scope.allApplications && scope.deniedPackages.isEmpty()))
    return scope
}
