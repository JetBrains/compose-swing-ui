// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.node

import org.jetbrains.compose.swing.RecordingMeasurementLayout
import org.jetbrains.compose.swing.layout.MeasurementLayoutManager
import org.jetbrains.compose.swing.layout.ParentLayoutElement
import org.jetbrains.compose.swing.layout.ParentLayoutNode
import org.jetbrains.compose.swing.layout.ParentLayoutNodeElement
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.DeclaredNodesListener
import org.jetbrains.compose.swing.modifier.SwingModifier
import java.awt.Container
import java.awt.FlowLayout
import javax.swing.JLabel

/** Accepts only an [InsetLayout] parent. */
public val InsetProtocol: ParentProtocol<Container> = parentProtocolOf("inset parent") { it.layout is InsetLayout }

/** The protocol every measuring parent interprets; one instance, as protocols compare by identity. */
public val MeasuringParent: ParentProtocol<Container> = MeasurementLayoutManager.parentProtocol("measuring parent")

/** An inheritable node-backed declaration with a class key unless an explicit key is supplied. */
public class Inset(
    /** The inset the node is created and updated with. */
    public val amount: Int,
    override val key: Any = Inset::class.java,
    /** Called with [amount] on every update, so tests can observe or fail the write. */
    public val onWrite: (Int) -> Unit = {},
) : ParentLayoutNodeElement<InsetNode>() {
    override val declaredValues: Map<String, Any?> get() = mapOf("amount" to amount, "key" to key)

    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true

    override fun create(): InsetNode = InsetNode(amount)

    override fun update(node: InsetNode) {
        node.amount = amount
        onWrite(amount)
    }

    override fun equals(other: Any?): Boolean =
        other is Inset && amount == other.amount && key == other.key && onWrite == other.onWrite

    override fun hashCode(): Int = 31 * (31 * amount + key.hashCode()) + onWrite.hashCode()
}

/** The node an [Inset] creates; tests read [amount] to see what the last update wrote. */
public class InsetNode(
    /** The amount of the [Inset] that last created or updated this node. */
    public var amount: Int,
) : ParentLayoutNode() {
    override val parentProtocol: ParentProtocol<*> get() = InsetProtocol

    override val inheritable: Boolean get() = true
}

/** The measuring manager [InsetProtocol] accepts. */
public open class InsetLayout : RecordingMeasurementLayout(FlowLayout())

/** A declaration every measuring parent interprets. */
public data object MeasuredAnywhere : ParentLayoutElement {
    override val parentProtocol: ParentProtocol<*> = MeasuringParent
}

/** A measuring manager [InsetProtocol] refuses. */
public class OtherMeasuringLayout : RecordingMeasurementLayout(FlowLayout())

/** A label that records the declarations last reported to it, for tests of declared-node delivery. */
public class DeclaredLayoutLabel(
    text: String = "",
) : JLabel(text),
    DeclaredNodesListener {
    /** The nodes passed to the latest [onDeclaredNodesChanged]. */
    public var declared: List<SwingModifier.Node> = emptyList()
        private set

    override fun onDeclaredNodesChanged(
        componentNode: SwingComponentNode<*>,
        nodes: List<SwingModifier.Node>,
    ) {
        declared = nodes
    }
}
