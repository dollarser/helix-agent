package com.hilex.app.infrastructure.agent

import android.util.Log
import com.hilex.core.agent.runtime.TurnDiagnostics
import com.hilex.core.agent.runtime.TurnEngine
import com.hilex.core.model.Clock
import com.hilex.core.storage.HelixStorage

/** Android composition only; lifecycle decisions and live ownership are in Core. */
internal fun createRoomTurnEngine(
    storage: HelixStorage,
    clock: Clock,
    idGenerator: () -> String,
    beforeAdmission: () -> Unit = {},
): TurnEngine =
    TurnEngine(
        RoomTurnLifecycleStore(storage, clock, idGenerator, beforeAdmission),
        TurnDiagnostics { message, failure ->
            if (failure == null) Log.i("TurnEngine", message) else Log.e("TurnEngine", message, failure)
        },
    )
