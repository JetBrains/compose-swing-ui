// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmMultifileClass
@file:JvmName("StyleKt")

package org.jetbrains.compose.swing.components.style

import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor
import org.jetbrains.compose.swing.modifier.ComponentPropertyDescriptor.Companion.accessor
import org.jetbrains.compose.swing.modifier.ComponentPropertyScope
import org.jetbrains.compose.swing.modifier.PropertyModifierNode
import org.jetbrains.compose.swing.modifier.RestorePolicy
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.runReportingUncaught
import org.jetbrains.compose.swing.style.stylePropertyOf
import java.awt.event.KeyEvent
import javax.swing.AbstractButton
import javax.swing.JComponent
import javax.swing.JLabel

/*
 * Mnemonics - the underlined letter that activates a component when pressed with Alt - Ctrl+Alt on macOS - and
 * which occurrence of that letter is underlined. On a button the mnemonic activates the button; on a label it moves
 * focus to the label's `labelFor` target.
 */

/**
 * Sets the label's keyboard mnemonic to the key identified by [keyCode], a `KeyEvent.VK_*` value.
 * `KeyEvent.VK_UNDEFINED` sets no mnemonic.
 *
 * This is the form to use for a key that types no character - a function key, an arrow - and the form a character
 * mnemonic resolves to.
 *
 * @param keyCode the `KeyEvent.VK_*` code of the key that moves focus to the label's target.
 * @see javax.swing.JLabel.setDisplayedMnemonic
 */
public fun LabelStyleScope.mnemonic(keyCode: Int): Unit = MnemonicProperty.provide(keyCode)

/**
 * Sets the label's keyboard mnemonic to the key that types [mnemonic], resolved with
 * `KeyEvent.getExtendedKeyCodeForChar` - so `'s'` and `'S'` both set the S key. A character that appears on no
 * known keyboard layout resolves to `KeyEvent.VK_UNDEFINED`, setting no mnemonic.
 *
 * @param mnemonic the character to use as the mnemonic.
 * @see javax.swing.JLabel.setDisplayedMnemonic
 */
public fun LabelStyleScope.mnemonic(mnemonic: Char): Unit =
    MnemonicProperty.provide(KeyEvent.getExtendedKeyCodeForChar(mnemonic.code))

/**
 * Sets the button's keyboard mnemonic to the key identified by [keyCode], a `KeyEvent.VK_*` value.
 * `KeyEvent.VK_UNDEFINED` sets no mnemonic.
 *
 * This is the form to use for a key that types no character - a function key, an arrow - and the form a character
 * mnemonic resolves to.
 *
 * @param keyCode the `KeyEvent.VK_*` code of the key that activates the button.
 * @see javax.swing.AbstractButton.setMnemonic
 */
public fun ButtonStyleScope.mnemonic(keyCode: Int): Unit = MnemonicProperty.provide(keyCode)

/**
 * Sets the button's keyboard mnemonic to the key that types [mnemonic], resolved with
 * `KeyEvent.getExtendedKeyCodeForChar` - so `'s'` and `'S'` both set the S key. A character that appears on no
 * known keyboard layout resolves to `KeyEvent.VK_UNDEFINED`, setting no mnemonic.
 *
 * @param mnemonic the character to use as the mnemonic.
 * @see javax.swing.AbstractButton.setMnemonic
 */
public fun ButtonStyleScope.mnemonic(mnemonic: Char): Unit =
    MnemonicProperty.provide(KeyEvent.getExtendedKeyCodeForChar(mnemonic.code))

/**
 * Sets which occurrence of the mnemonic letter in the label's text is underlined, as a zero-based index into the
 * text; `-1` underlines none of them. Use it when the letter appears more than once and the first one is not the
 * one to decorate - `displayedMnemonicIndex(5)` underlines the `A` of `Save As`.
 *
 * Declare the index after the [mnemonic] to override the index the mnemonic derives. When its last contributor
 * leaves, the original index is restored if it still fits. Otherwise, Swing derives the index from the
 * current text and mnemonic. A later direct text or mnemonic write can change the index.
 *
 * Setting an index below `-1` or past the end of the text throws [IllegalArgumentException].
 *
 * @param index the zero-based index into the text of the character to underline, or `-1` to underline none of them.
 * @see javax.swing.JLabel.setDisplayedMnemonicIndex
 */
public fun LabelStyleScope.displayedMnemonicIndex(index: Int): Unit = LabelMnemonicIndexProperty.provide(index)

/**
 * Sets which occurrence of the mnemonic letter in the button's text is underlined, as a zero-based index into the
 * text; `-1` underlines none of them. Use it when the letter appears more than once and the first one is not the
 * one to decorate - `displayedMnemonicIndex(5)` underlines the `A` of `Save As`.
 *
 * Declare the index after the [mnemonic] to override the index the mnemonic derives. When its last contributor
 * leaves, the original index is restored if it still fits. Otherwise, Swing derives the index from the
 * current text and mnemonic. A later direct text or mnemonic write can change the index.
 *
 * Setting an index below `-1` or past the end of the text throws [IllegalArgumentException].
 *
 * @param index the zero-based index into the text of the character to underline, or `-1` to underline none of them.
 * @see javax.swing.AbstractButton.setDisplayedMnemonicIndex
 */
public fun ButtonStyleScope.displayedMnemonicIndex(index: Int): Unit = ButtonMnemonicIndexProperty.provide(index)

/**
 * The index slot, written after the mnemonic's so a mnemonic write that derives another index is written over. It
 * skips an index the text no longer reaches, which Swing would refuse, and is never restored by the slot: the node
 * puts the index back when it leaves.
 */
private val MnemonicIndexDescriptor =
    ComponentPropertyDescriptor(
        "displayedMnemonicIndex",
        accessor<AbstractButton, Int>(
            read = { it.displayedMnemonicIndex },
            write = { component, index ->
                if (index < (component.text?.length ?: 0)) {
                    runReportingUncaught { component.displayedMnemonicIndex = index }
                }
            },
        ),
        accessor<JLabel, Int>(
            read = { it.displayedMnemonicIndex },
            write = { component, index ->
                if (index < (component.text?.length ?: 0)) {
                    runReportingUncaught { component.displayedMnemonicIndex = index }
                }
            },
        ),
        restores = RestorePolicy.None,
    )

/**
 * `AbstractButton` and `JLabel` each declare the mnemonic for themselves and under different names, so the
 * accessors are named separately.
 */
internal val MnemonicDescriptor =
    ComponentPropertyDescriptor(
        "mnemonic",
        accessor<AbstractButton, Int>(
            read = { it.mnemonic },
            write = { component, value -> component.mnemonic = value },
        ),
        accessor<JLabel, Int>(
            read = { it.displayedMnemonic },
            write = { component, value -> component.displayedMnemonic = value },
        ),
        alsoOverwrites = listOf(MnemonicIndexDescriptor),
    )

private val MnemonicProperty = stylePropertyOf(MnemonicDescriptor)

private val LabelMnemonicIndexProperty =
    stylePropertyOf { index: Int ->
        DisplayedMnemonicIndexElement(
            index,
            JLabel::class.java,
            JLabel::getText,
            JLabel::setText,
            JLabel::getDisplayedMnemonicIndex,
            JLabel::setDisplayedMnemonicIndex,
        )
    }

private val ButtonMnemonicIndexProperty =
    stylePropertyOf { index: Int ->
        DisplayedMnemonicIndexElement(
            index,
            AbstractButton::class.java,
            AbstractButton::getText,
            AbstractButton::setText,
            AbstractButton::getDisplayedMnemonicIndex,
            AbstractButton::setDisplayedMnemonicIndex,
        )
    }

/**
 * The live state behind a displayed mnemonic index: the index the modifier declared and the index the component
 * held when the node attached. The declared index is written through [MnemonicIndexDescriptor]; the node puts the
 * attached index back where the text still reaches it, and otherwise has the widget derive one, when the modifier
 * leaves the component.
 */
internal class DisplayedMnemonicIndexNode<C : JComponent>(
    private val getText: (C) -> String?,
    private val setText: (C, String?) -> Unit,
    private val getIndex: (C) -> Int,
    private val setIndex: (C, Int) -> Unit,
) : SwingModifier.ComponentNode<C>(),
    PropertyModifierNode {
    private var index: Int = -1
    private var original: Int = -1

    override fun onAttach() {
        original = getIndex(component)
    }

    fun apply(newIndex: Int) {
        if (newIndex != index) {
            // Swing refuses an index its text does not carry; that refusal belongs to the caller.
            require(newIndex in -1 until (getText(component)?.length ?: 0)) {
                "displayedMnemonicIndex $newIndex lies outside the text"
            }
        }
        index = newIndex
    }

    override fun ComponentPropertyScope.applyProperties() {
        set(MnemonicIndexDescriptor, index)
    }

    override fun onDetach() {
        if (original < (getText(component)?.length ?: 0)) {
            report { setIndex(component, original) }
        } else {
            // The read refuses a widget without text, and that refusal stays the caller's; only the write's
            // listeners are reported.
            val text = getText(component)
            report { setText(component, text) }
        }
    }
}

/** The element a displayed mnemonic index is written through; see [DisplayedMnemonicIndexNode]. */
internal class DisplayedMnemonicIndexElement<C : JComponent>(
    private val index: Int,
    override val targetType: Class<C>,
    private val getText: (C) -> String?,
    private val setText: (C, String?) -> Unit,
    private val getIndex: (C) -> Int,
    private val setIndex: (C, Int) -> Unit,
) : SwingModifier.NodeElement<C, DisplayedMnemonicIndexNode<C>>() {
    override val name: String get() = "displayedMnemonicIndex"

    override val restores: RestorePolicy get() = RestorePolicy.None

    override val declaredValues: Map<String, Any?> get() = mapOf(name to index)

    override fun create(): DisplayedMnemonicIndexNode<C> =
        DisplayedMnemonicIndexNode(getText, setText, getIndex, setIndex)

    override fun update(node: DisplayedMnemonicIndexNode<C>) {
        node.apply(index)
    }

    override fun equals(other: Any?): Boolean =
        other is DisplayedMnemonicIndexElement<*> && other.targetType == targetType && other.index == index

    override fun hashCode(): Int = 31 * targetType.hashCode() + index
}
