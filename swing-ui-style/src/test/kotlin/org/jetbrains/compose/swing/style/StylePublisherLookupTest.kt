// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.style

import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.property
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.test.runComposeSwingTest
import javax.swing.JLabel
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a lookup below a publishing style reads. */
class StylePublisherLookupTest {
    @Test
    fun aLookupBelowAPublishingStyleReachesTheEarlierWriterOfAPropertyNamedStyleResolved() = runComposeSwingTest {
        val seen = mutableListOf<String?>()
        setContent {
            SwingNode(
                factory = { MarkerBean() },
                modifier =
                    SwingModifier
                        .property(StyleResolved, "ready")
                        .styleable { provideNestedStyle(AllComponents) { enabled(false) } }
                        .then(MirrorBelow(seen)),
            )
        }
        awaitIdle()

        assertEquals(listOf<String?>("ready"), seen.distinct(), "the lookup reads the earlier writer, not null")
    }

    private class MarkerBean : JLabel() {
        var styleResolved: String? = null
    }

    private class MirrorNode : SwingModifier.ComponentNode<MarkerBean>() {
        fun below(): String? = propertyValueBelow(StyleResolved)
    }

    private class MirrorBelow(
        private val seen: MutableList<String?>,
    ) : SwingModifier.NodeElement<MarkerBean, MirrorNode>() {
        override val targetType: Class<MarkerBean> get() = MarkerBean::class.java

        override val name: String get() = "MirrorBelow"

        override val heldProperties: Set<String> get() = emptySet()

        override val declaredValues: Map<String, Any?> get() = emptyMap()

        override fun create(): MirrorNode = MirrorNode()

        override fun update(node: MirrorNode) {
            seen += node.below()
        }

        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = System.identityHashCode(this)
    }

    private companion object {
        val StyleResolved =
            ComponentPropertyDescriptor<MarkerBean, String?>(
                "styleResolved",
                { it.styleResolved },
                { bean, value -> bean.styleResolved = value },
            )
    }
}
