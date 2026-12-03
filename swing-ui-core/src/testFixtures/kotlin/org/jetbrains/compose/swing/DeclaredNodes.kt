// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing

import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.visitDeclaredNodes
import org.jetbrains.compose.swing.node.SwingComponentNode
import org.jetbrains.compose.swing.node.SwingNodeHolder
import org.jetbrains.compose.swing.tooling.findDeclaringGroup
import java.awt.Component
import kotlin.test.assertNotNull

/**
 * The modifier nodes attached to the node that declared this component, in declaration order, including delegates.
 *
 * The node is reached through the declaring group, so the composition must have inspection turned on.
 */
fun Component.declaredNodes(): List<SwingModifier.Node> {
    val node = assertNotNull(findDeclaringGroup()?.node as? SwingComponentNode<*>, "no composition declared $this")
    return buildList { (node as SwingNodeHolder<*>).visitDeclaredNodes { add(it) } }
}
