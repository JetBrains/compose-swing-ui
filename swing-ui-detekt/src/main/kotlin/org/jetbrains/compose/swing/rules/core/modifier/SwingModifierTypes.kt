// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.core.modifier

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName

private val swingModifierClassId = ClassId.topLevel(FqName(SWING_MODIFIER_FQN))

/** Whether this type, with type aliases expanded, is `SwingModifier`, nullable or not. */
internal fun KaSession.isChain(type: KaType): Boolean =
    (type.fullyExpandedType as? KaClassType)?.classId == swingModifierClassId

/** Context parameter types of a function type, read from its type arguments, which list them before the receiver. */
internal fun KaFunctionType.contextParameterTypes(): List<KaType> {
    val count = typeArguments.size - parameterTypes.size - (if (receiverType != null) 1 else 0) - 1
    return typeArguments.take(count.coerceAtLeast(0)).mapNotNull { it.type }
}
