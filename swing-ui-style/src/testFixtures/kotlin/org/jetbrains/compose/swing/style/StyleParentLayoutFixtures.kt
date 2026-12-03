// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingComponentNode
import java.awt.Container
import java.awt.FlowLayout
import javax.swing.JLabel

/** Accepts only an [InsetLayout] parent. */
internal val InsetProtocol: ParentProtocol<Container> = parentProtocolOf("inset parent") { it.layout is InsetLayout }

/** The style property of an [Inset]. */
val InsetProperty = stylePropertyOf<Int> { Inset(it) }

/** An inheritable node-backed declaration with a class key unless an explicit key is supplied. */
class Inset(
    /** The inset. */
    val amount: Int,
    override val key: Any = Inset::class.java,
    /** Called with each amount the declaration writes. */
    val onWrite: (Int) -> Unit = {},
) : ParentLayoutNodeElement<InsetNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount, "key" to key)

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun create(): InsetNode = InsetNode(amount, key)

    override fun update(node: InsetNode) {
        node.amount = amount
        onWrite(amount)
    }

    override fun equals(other: Any?): Boolean =
        other is Inset && amount == other.amount && key == other.key && onWrite == other.onWrite

    override fun hashCode(): Int = 31 * (31 * amount + key.hashCode()) + onWrite.hashCode()
}

/** A node keyed as the element that created it, so a style's declarations replace one another as its elements do. */
class InsetNode(
    /** The inset. */
    var amount: Int,
    override val key: Any = InsetNode::class.java,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true
}

/** The measuring manager [InsetProtocol] accepts. */
class InsetLayout : RecordingMeasurementLayout(FlowLayout())

/** A declaration every measuring parent interprets. */
internal data object MeasuredAnywhere : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> = MeasuringParent
}

/** A measuring manager [InsetProtocol] refuses. */
internal class OtherMeasuringLayout : RecordingMeasurementLayout(FlowLayout())

/** A label that keeps the parent layout declarations it was last told of. */
class DeclaredLayoutLabel(
    text: String = "",
) : JLabel(text),
    DeclaredNodesListener {
    /** The parent layout declarations of the last notification. */
    var declared: List<ParentLayoutNode> = emptyList()
        private set

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        declared = nodes.filterIsInstance<ParentLayoutNode>()
    }
}
