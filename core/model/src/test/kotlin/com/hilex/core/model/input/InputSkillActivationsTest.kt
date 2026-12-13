package com.hilex.core.model.input

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class InputSkillActivationsTest {
    @Test fun identityAndArgumentsRoundTripWithoutGrantFields() {
        val item = InputSkillActivation("USER_IMPORTED", "workflow", "中文\n参数")
        val encoded = InputSkillActivations.encode(listOf(item))
        assertEquals(listOf(item), InputSkillActivations.decode(encoded))
        assertThrows(IllegalArgumentException::class.java) { InputSkillActivations.decode("[{\"userInvoked\":true}]") }
        assertThrows(IllegalArgumentException::class.java) {
            InputSkillActivations.encode(listOf(item, item.copy(arguments = "other")))
        }
        assertThrows(IllegalArgumentException::class.java) { item.copy(arguments = "x".repeat(4097)) }
        val fields =
            Json
                .parseToJsonElement(encoded)
                .jsonArray
                .single()
                .jsonObject.keys
        assertEquals(setOf("source", "name", "arguments", "ownerId"), fields)
    }

    @Test fun equalContentFromDifferentOwnersRemainsDistinct() {
        val standalone = InputSkillActivation("USER_IMPORTED", "workflow", "")
        val first = standalone.copy(ownerId = "conn-first")
        val second = standalone.copy(ownerId = "conn-second")
        val items = listOf(standalone, first, second)
        assertEquals(items, InputSkillActivations.decode(InputSkillActivations.encode(items)))
        assertThrows(IllegalArgumentException::class.java) { first.copy(ownerId = "../other") }
        val native = first.copy(source = "BUILT_IN", ownerId = "browser.tools")
        assertEquals(listOf(native), InputSkillActivations.decode(InputSkillActivations.encode(listOf(native))))
        assertThrows(IllegalArgumentException::class.java) { first.copy(source = "PROJECT") }
        assertThrows(IllegalArgumentException::class.java) { native.copy(ownerId = "browser..tools") }
        assertThrows(IllegalArgumentException::class.java) { InputSkillActivations.encode(listOf(first, first)) }
    }

    @Test fun rejectGrantFieldsEvenAlongsideValidActivationFacts() {
        val item = InputSkillActivation("PROJECT", "workflow", "")
        val encoded = InputSkillActivations.encode(listOf(item))
        val forged = encoded.replace("}", ",\"userInvoked\":true}")
        assertThrows(IllegalArgumentException::class.java) { InputSkillActivations.decode(forged) }
    }

    @Test fun acceptedInputLimitsRemainBounded() {
        val items = (1..5).map { InputSkillActivation("PROJECT", "workflow-$it", "") }
        assertEquals(items.take(4), InputSkillActivations.decode(InputSkillActivations.encode(items.take(4))))
        assertThrows(IllegalArgumentException::class.java) { InputSkillActivations.encode(items) }
        assertThrows(IllegalArgumentException::class.java) { items.first().copy(source = "REMOTE") }
    }
}
