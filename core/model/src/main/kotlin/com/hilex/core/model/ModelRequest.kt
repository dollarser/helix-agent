package com.hilex.core.model

import com.hilex.core.model.internal.JsonNode
import com.hilex.core.model.internal.ModelJson

/**
 * Role of one model request message (doc 02 section 6.1, doc 10 section 2.1: all vendor
 * protocols normalize into the internal contract before the Agent Loop sees anything).
 */
enum class ModelRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

/**
 * Vendor-neutral reasoning preference. Adapters map this onto their native knob
 * (e.g. OpenAI `reasoning_effort`, Anthropic thinking budget) or drop it when the capability
 * snapshot says `reasoning=false` (doc 10 section 2.4).
 */
@JvmInline
value class ReasoningEffort private constructor(
    val name: String,
) {
    override fun toString(): String = name

    companion object {
        val OFF = ReasoningEffort("OFF")
        val LOW = ReasoningEffort("LOW")
        val MEDIUM = ReasoningEffort("MEDIUM")
        val HIGH = ReasoningEffort("HIGH")
        val FALLBACK = listOf(OFF, LOW, MEDIUM, HIGH)

        /** Preserve old persisted names while accepting bounded, future server-defined effort tokens. */
        fun valueOf(name: String): ReasoningEffort {
            require(name.matches(Regex("[A-Z][A-Z0-9_-]{0,31}")))
            return ReasoningEffort(name)
        }

        fun fromWire(value: String): ReasoningEffort {
            require(value.matches(Regex("[a-z][a-z0-9_-]{0,31}")) && value != "off")
            return valueOf(value.uppercase(java.util.Locale.ROOT))
        }
    }
}

/**
 * Opaque reference to an image the model may see (vision). The bytes live in the content
 * store and are resolved by the adapter/transport layer — the contract never carries inline
 * image data (doc 02 section 4: Agent Core never touches vendor DTOs or raw payloads).
 *
 * [mediaType] is a closed allowlist; unknown types are rejected at construction (fail closed).
 */
data class ImageReference(
    val ref: ArtifactRef,
    val mediaType: String,
    val binding: ImageBinding? = null,
) {
    init {
        require(mediaType in MEDIA_TYPES) { "image mediaType is not supported: $mediaType" }
    }

    internal companion object {
        val MEDIA_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
    }
}

/**
 * One tool call the ASSISTANT message made (roadmap HXA-037: tool results are back-filled
 * into the model context, so the next request must re-carry the assistant's calls — the
 * vendor protocols key the following tool-result messages by these ids).
 *
 * [argumentsJson] is the model's argument JSON exactly as produced (a JSON object in the
 * RFC 8259 syntax, including decimal/exponent numbers); it is re-encoded
 * verbatim by the adapters, never re-serialized from a parsed tree (no key-order drift).
 */
data class AssistantToolCall(
    val id: ToolCallId,
    val name: ToolName,
    val argumentsJson: String,
) {
    init {
        requireReplayableArguments(argumentsJson)
    }

    companion object {
        internal const val MAX_ARGUMENT_ENTRIES = 512

        /** The pre-dispatch gate must not execute an object that the next request cannot represent. */
        fun requireReplayableArguments(argumentsJson: String) {
            require(argumentsJson.isNotBlank()) { "tool call arguments must not be blank" }
            require(argumentsJson.none { it == '\u0000' }) { "tool call arguments must not contain NUL" }
            val parsed = ModelJson.parse(argumentsJson)
            require(parsed is JsonNode.Obj) { "tool call arguments must be a JSON object" }
            require(parsed.entries.size <= MAX_ARGUMENT_ENTRIES) {
                "tool call arguments have too many entries (max $MAX_ARGUMENT_ENTRIES)"
            }
        }
    }
}

/**
 * One message of a model request. Role/content rules (enforced at construction):
 *
 * - [text] is non-blank for every role EXCEPT an assistant tool-call step: when
 *   [toolCalls] is non-empty the assistant message may be textless (its content IS the
 *   calls — the vendor protocols accept an assistant message without text); NUL is
 *   rejected (other C0 characters such as newlines are legitimate text, e.g. code blocks);
 * - [images] are allowed on [ModelRole.USER] and provenance-bound [ModelRole.TOOL] observations;
 *   assistant/system turns cannot carry images;
 * - a [ModelRole.TOOL] message answers exactly one call: [toolCallId] and [toolName] are
 *   mandatory (the vendor APIs key tool results by the call id — doc 02 section 5.3);
 * - all other roles must leave [toolCallId]/[toolName] null;
 * - [toolCalls] is only allowed on [ModelRole.ASSISTANT] and carries the calls in the
 *   model's original order (results back-fill in that same call sequence — doc 11 section 3.2).
 */
data class ModelMessage(
    val role: ModelRole,
    val text: String,
    val images: List<ImageReference> = emptyList(),
    val toolCallId: ToolCallId? = null,
    val toolName: ToolName? = null,
    val toolCalls: List<AssistantToolCall> = emptyList(),
    val imageOmission: ToolImageOmission? = null,
    val isToolError: Boolean = false,
    val responseReviewControl: Boolean = false,
    val omittedUserImages: Int = 0,
    val toolMediaOmissions: Set<ToolMediaOmission> = emptySet(),
    val toolImageSelection: ToolImageSelection? = null,
    val toolTextPreview: ToolTextPreview? = null,
    val toolTextDelivery: ToolTextDelivery? = null,
) {
    /** The review instruction remains at the historical answer boundary. */
    val leadingSystem: Boolean get() = role == ModelRole.SYSTEM && !responseReviewControl

    /** Wire text includes a closed observation notice without changing canonical history text. */
    val modelText: String
        get() {
            val notice =
                when {
                    omittedUserImages > 0 -> {
                        "\n[Trailing user image attachments omitted from this request: $omittedUserImages.]"
                    }

                    toolImageSelection != null -> {
                        toolImageSelection.notice + imageOmission?.notice.orEmpty()
                    }

                    else -> {
                        return text + imageOmission?.notice.orEmpty()
                    }
                }
            if (text.length + notice.length <= MAX_TEXT_LENGTH) return text + notice
            val suffix = "\n[End of earlier message text omitted.]$notice"
            return text.take(MAX_TEXT_LENGTH - suffix.length).dropLastWhile { it.isHighSurrogate() } + suffix
        }

    /** Strip only typed visual projection, never arbitrary text, identity or tool-call changes. */
    fun withoutVisualProjection(): ModelMessage =
        copy(images = emptyList(), imageOmission = null, omittedUserImages = 0, toolImageSelection = null)

    init {
        require(!responseReviewControl || role == ModelRole.SYSTEM)
        val isToolCallStep = role == ModelRole.ASSISTANT && toolCalls.isNotEmpty()
        require(text.isNotBlank() || isToolCallStep) { "message text must not be blank" }
        require(text.none { it == '\u0000' }) { "message text must not contain NUL" }
        require(omittedUserImages >= 0 && (omittedUserImages == 0 || role == ModelRole.USER))
        require(text.length <= MAX_TEXT_LENGTH && modelText.length <= MAX_TEXT_LENGTH) {
            "message text exceeds $MAX_TEXT_LENGTH chars"
        }
        require(imageOmission == null || (role == ModelRole.TOOL && images.isEmpty())) {
            "only a tool result without pixels may carry an image omission"
        }
        require(omittedUserImages <= MAX_IMAGES_PER_MESSAGE - images.size) {
            "at most $MAX_IMAGES_PER_MESSAGE images per message"
        }
        when (role) {
            ModelRole.TOOL -> {
                require(toolCallId != null) { "a tool result message must carry the toolCallId" }
                require(toolName != null) { "a tool result message must carry the toolName" }
            }

            else -> {
                require(toolCallId == null && toolName == null && !isToolError) {
                    "only tool result messages may carry toolCallId/toolName/isToolError"
                }
            }
        }
        if (role != ModelRole.ASSISTANT) {
            require(toolCalls.isEmpty()) { "only assistant messages may carry toolCalls" }
        }
        require(toolCalls.size <= MAX_TOOL_CALLS_PER_MESSAGE) {
            "at most $MAX_TOOL_CALLS_PER_MESSAGE tool calls per assistant message"
        }
        require(toolCalls.map { it.id.value }.toSet().size == toolCalls.size) {
            "duplicate tool call ids in one assistant message"
        }
        if (role != ModelRole.USER && role != ModelRole.TOOL) {
            require(images.isEmpty()) { "only user messages and tool observations may carry images" }
        }
    }

    companion object {
        internal const val MAX_TEXT_LENGTH = 262_144
        const val MAX_IMAGES_PER_MESSAGE = 4
        internal const val MAX_TOOL_CALLS_PER_MESSAGE = 32
    }
}

/**
 * A tool offered to the model in this request (filtered by mode/capability/scope before
 * building — doc 02 section 5.1: unavailable tools never enter the model tool table).
 *
 * [inputSchemaJson] must be a JSON object with RFC 8259 numbers, including decimals and
 * exponents. Duplicate keys and malformed JSON are rejected. The original numeric tokens
 * are retained without rounding; adapters re-encode it into their vendor shape.
 */
data class ModelToolSchema(
    val name: ToolName,
    val description: String,
    val inputSchemaJson: String,
    /** Trusted host identity; provider encoders never put it on the wire. */
    val bindingRef: ToolBindingRef? = null,
    /** Host-only expansion of Skill selectors offered by this specific request. */
    val skillReadBindings: Map<String, Map<String, String>> = emptyMap(),
) {
    init {
        require(description.isNotBlank()) { "tool description must not be blank" }
        require(description.length <= MAX_DESCRIPTION_LENGTH) {
            "tool ${name.value} description exceeds $MAX_DESCRIPTION_LENGTH chars (actual ${description.length})"
        }
        require(description.none { it.code in 0x00..0x1F || it.code in 0x7F..0x9F }) {
            "tool description contains a control character"
        }
        require(inputSchemaJson.isNotBlank()) { "inputSchemaJson must not be blank" }
        val parsed = ModelJson.parse(inputSchemaJson)
        require(parsed is JsonNode.Obj) { "inputSchemaJson must be a JSON object" }
        require(parsed.entries.size <= MAX_SCHEMA_ENTRIES) {
            "input schema has too many entries (max $MAX_SCHEMA_ENTRIES)"
        }
    }

    internal companion object {
        const val MAX_DESCRIPTION_LENGTH = 1024
        const val MAX_SCHEMA_ENTRIES = 256
    }
}

/**
 * The vendor-neutral model request (doc 02 section 4 `ModelProvider.stream(request)`,
 * doc 10 section 2.1). Pure data: no secrets, no provider configuration, no transport
 * concerns — the adapter resolves credentials from the SecretStore (HXA-020) and applies
 * its protocol encoding (HXA-022/023/024).
 *
 * Invariants (all fail closed at construction):
 * - [model] is a non-blank model id without whitespace/control characters;
 * - [messages] is 1..[MAX_MESSAGES] and the **last** message is user input, a tool result, or a typed host review
 *   immediately following the delivered assistant answer;
 * - [tools] has unique names; provider and context capacity are checked at request admission;
 * - [temperature] (when set) is a finite value in 0.0..2.0;
 * - [maxOutputTokens] (when set) is at least 1;
 * - [stopSequences] is at most 4 bounded, control-character-free strings;
 * - [seed] is an optional reproducibility hint;
 * - [reasoning] defaults to [ReasoningEffort.OFF].
 */
data class ModelRequest(
    val model: String,
    val messages: List<ModelMessage>,
    val tools: List<ModelToolSchema> = emptyList(),
    val temperature: Double? = null,
    val maxOutputTokens: Long? = null,
    val seed: Long? = null,
    val stopSequences: List<String> = emptyList(),
    val reasoning: ReasoningEffort = ReasoningEffort.OFF,
    /** Host-authorized public-web retrieval within this model request; never a model argument. */
    val nativeWebSearch: Boolean = false,
) {
    init {
        require(model.isNotBlank() && model.length <= MAX_MODEL_LENGTH) {
            "model must be 1..$MAX_MODEL_LENGTH non-blank chars"
        }
        require(model.none { it.isWhitespace() || it.code in 0x00..0x1F || it.code in 0x7F..0x9F }) {
            "model contains a control character"
        }
        require(messages.isNotEmpty()) { "a model request needs at least one message" }
        require(messages.size <= MAX_MESSAGES) { "at most $MAX_MESSAGES messages per request" }
        require(
            messages.all { message ->
                message.images.all {
                    it.binding?.modelId == null ||
                        it.binding.modelId == model
                }
            },
        ) {
            "Image disclosure belongs to a different model"
        }
        require(messages.hasRequestBoundary()) { "request must end with user input, a tool result or an answer review" }
        val names = tools.map { it.name.value }
        require(names.toSet().size == names.size) { "duplicate tool name in request tools" }
        temperature?.let { t ->
            require(t.isFinite()) { "temperature must be finite" }
            require(t in 0.0..2.0) { "temperature must be in 0.0..2.0: $t" }
        }
        maxOutputTokens?.let { n -> require(n >= 1) { "maxOutputTokens must be >= 1" } }
        require(stopSequences.size <= MAX_STOP_SEQUENCES) {
            "at most $MAX_STOP_SEQUENCES stop sequences"
        }
        stopSequences.forEach { s ->
            require(s.isNotBlank() && s.length <= MAX_STOP_SEQUENCE_LENGTH) {
                "stop sequence must be 1..$MAX_STOP_SEQUENCE_LENGTH non-blank chars"
            }
            require(s.none { c -> c.code in 0x00..0x1F || c.code in 0x7F..0x9F }) {
                "stop sequence contains a control character"
            }
        }
    }

    companion object {
        const val MAX_MODEL_LENGTH = 256
        const val MAX_MESSAGES = 512
        const val MAX_STOP_SEQUENCES = 4
        const val MAX_STOP_SEQUENCE_LENGTH = 64
    }
}

/** Only the host's typed review of an actual assistant answer can end a request in SYSTEM. */
fun List<ModelMessage>.hasRequestBoundary(): Boolean {
    val last = lastOrNull() ?: return false
    val preceding = getOrNull(lastIndex - 1)
    return last.role == ModelRole.USER || last.role == ModelRole.TOOL ||
        (last.responseReviewControl && preceding?.role == ModelRole.ASSISTANT && preceding.toolCalls.isEmpty())
}
