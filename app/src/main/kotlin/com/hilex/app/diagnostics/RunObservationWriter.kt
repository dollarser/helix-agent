package com.hilex.app.diagnostics

import com.hilex.core.model.RunObservationSink

/** Queue only bounded producer metadata; the archive assigns producer sequence and capture time. */
internal val runObservationSink =
    RunObservationSink { scope, event, fields, failure ->
        DiagnosticArchives.record(
            if (failure) DiagnosticKind.FAILURE else DiagnosticKind.LOG,
            event,
            fields.toString(),
            owner = scope.turnId,
            context =
                DiagnosticContext(
                    sessionId = scope.sessionId,
                    turnId = scope.turnId,
                    modelCallId = scope.modelCallId,
                    toolCallId = scope.toolCallId,
                    attempt = scope.attempt,
                    toolName = scope.toolName,
                    operationClass = scope.operationClass,
                ),
        )
    }
