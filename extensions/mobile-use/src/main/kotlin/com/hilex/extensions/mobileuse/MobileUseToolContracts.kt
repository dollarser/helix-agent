package com.hilex.extensions.mobileuse

import com.hilex.tools.framework.ToolDescriptor

/** Routing facts only. The dispatcher still verifies the live registered binding and permission. */
internal class MobileUseToolContracts(
    descriptors: List<ToolDescriptor>,
) {
    private val owned = descriptors.associateBy { it.name.value }

    fun owns(descriptor: ToolDescriptor?): Boolean = descriptor != null && owned[descriptor.name.value] == descriptor

    fun containsName(name: String?): Boolean = name != null && name in owned
}
