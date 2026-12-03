# Modifiers: concepts and authoring

A `SwingModifier` gives a component its listeners, decoration and its place in its parent. The component's own properties, such as its colors and fonts, are set by its [style](STYLES.md). This page explains how a modifier is applied, and how to accept one in your own component. Building the component itself is covered in [Writing components](CUSTOM-COMPONENTS.md).

<!--- INCLUDE .*modifier.*
import org.jetbrains.compose.swing.modifier.SwingModifier
import javax.swing.JComponent
-->

## What a modifier is

A modifier is an immutable, ordered list of elements. The empty modifier is `SwingModifier` itself - the companion object - and it is the default of every `modifier` parameter. A builder is an extension function that appends one element with `then`. In this example, `north()` places the search field at the top of the panel, and `onFocus` shows a hint when the field gains focus.

<!--- INCLUDE .*modifier-placement-01.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.modifier.interaction.onFocus
-->

```kotlin
@Composable
fun SearchPanel(
    query: String,
    updateQuery: (String) -> Unit,
    showSearchHint: () -> Unit,
    modifier: SwingModifier = SwingModifier,
) {
    Panel(PanelLayout.Border(), modifier = modifier) {
        TextField(
            value = query,
            onValueChange = updateQuery,
            modifier = SwingModifier.north().onFocus(onGained = showSearchHint),
        )
    }
}
```

<!--- KNIT example-modifier-placement-01.kt -->
<!--- CLEAR -->

`a then b` combines the elements of `a` followed by those of `b`. Combining with the empty modifier on either side returns the other side. `foldIn` visits the elements in declaration order.

An element can set a client property, install a listener, or declare something its [immediate parent](#parent-declarations) reads.

A property of the component itself - a color, a font, an icon, a size - is not a modifier element. The component's `style` sets it, and a style writes after the modifier; see [Style or modifier](STYLES.md#style-or-modifier).

A modifier is immutable, and two modifiers built the same way from equal elements are equal, so one built in place on every pass matches the previous pass. Reuse is a builder function: an extension that appends the elements. [Scoped modifiers](FOUNDATION.md#scoped-modifiers) shows one that declares a scope.

When a modifier binds a handle to a component, create a separate handle for each component that needs one. For example, a popup anchor targets one component. Applying the same anchor to two components leaves only one target for the popup.

## Order and merge

Elements apply in declaration order. Two listeners from the same builder both install and receive events. When two declarations set the same property, the later declaration's value stands. A `styleable` element sets its properties at its position, and a component's `style` parameter follows the supplied modifier.

`SwingModifier.property(descriptor, value)` declares one property value through a `ComponentPropertyDescriptor`. What the property gives back once every declaration has left is in [Restore](STYLES.md#restore).

Between the `update` block of `SwingNode` and a declaration, the latest write stands: `update` writes when its inputs change, and a declaration writes when its value changes. A default the caller may override belongs in the kind's default style, not in `update`.

## Updating on recomposition

A matched declaration keeps its node and its state. Inserting or removing a listener before a style leaves the style's node in place. A modifier matches its elements by position and class. A style matches its elements by key instead: a node element by its class, a parent-layout element by its `key`, and a property by its slot. Unmatched nodes detach, and unmatched declarations create nodes. Declare an element of another class for each target that `create()` captures and `update()` cannot change.

### Equality and skipping

A declaration equal to the one its node last received skips `update(node)`, so equality decides what is written again. Your `NodeElement` implements `equals` and `hashCode` for what it declares. Use structural equality for values and compare listener instances, callbacks and bindings by identity where the registration depends on their identity: an element that compares such an input structurally skips the update that would register the new one. Declare an element with no inputs as an `object`. An inline modifier needs no `remember`.

Bindings that accept only one declaration, such as `popupAnchor` and `buttonGroup`, reject conflicting declarations.

A modifier can include more than one `styleable` declaration. An empty style clears its own contribution. Removing a later declaration restores the earlier declaration's value for properties they share. See [When a style runs](STYLES.md#when-a-style-runs).

## Node lifecycle

A node is the stateful object an element creates for one component: a `ComponentNode` for an element that writes to the component, or a `ParentLayoutNode` for a declaration its parent reads (see [Parent declarations](#parent-declarations)).

Each new element creates its node with `create()`. The new nodes are attached before the first `onAttach()` runs. Callbacks run in declaration order, with the element's first `update(node)` following its `onAttach()`. On removal, `onDetach()` runs in reverse declaration order while the nodes are still attached. `isAttached` reports whether a node can use its [node capabilities](#node-capabilities).

When the composition parks a component for reuse or deactivation, it runs `onReset()` before detaching its nodes.

A reused component creates every node again from the next modifier applied to it; a component moved to another parent with `movableContent` keeps its nodes. A move within one composition runs no callback, except that a declaration the new position needs a node for attaches one. Moved into another composition, such as out of content set with `setContent` into the composition around it, the nodes of every component in the moved content detach as a whole from the one and attach as a whole to the other: each runs `onDetach()`, then `onAttach()` and its element's `update(node)` again. A node keeps its fields across the move, so a node that skips a write equal to the last one it made must forget that write in `onDetach()`, or the `update(node)` after the move skips it. Detaching drops the reads a node observed and the work it requested there, so a node observes again from `onAttach()`, as on its first attach. The nodes of a deactivated component are already detached and run nothing.

### Rebuilding with `key`

Use `SwingModifier.key(vararg keys)` when the component nodes of a modifier must start over although no declaration changed.

The keys are compared by `equals`. When one changes, or the modifier starts or stops declaring keys, every component node of the modifier detaches and attaches again; whatever such a node binds - a caret, a document, an installed listener - is built again with it. Parent-layout nodes stay attached and keep their state. A new key also reapplies client properties, so a look and feel can derive its properties again.

Keys apply to the whole modifier regardless of where they appear. `key(a).key(b)` is equivalent to `key(a, b)`. Repeating the same declaration counts once.

## Parent declarations

Parent declarations name the family of immediate parents that accepts them. A parent reads layout declarations such as `GridBagConstraints` or a weight in a `Row`. A parent requirement checks where the component is placed. A declaration under an incompatible parent is refused with an error naming the accepted family. An inheritable declaration, one that a style property can write, is left out under such a parent instead, as Foundation's [`paintOutsets`](FOUNDATION.md#paint-outsets-taken-from-the-insets) is under a Swing parent. Writing a declaration of your own, and what the parent receives, is covered in [Parent data and layout modifiers](CUSTOM-CONTAINERS.md#parent-data-and-layout-modifiers).

A [`VirtualSwingNode`](CUSTOM-CONTAINERS.md#grouping-children-without-a-component) takes stateless parent-layout declarations for a group of children, and has no component of its own to carry it.

## Node capabilities

`ComponentNode` and `ParentLayoutNode` both extend `SwingModifier.Node`. An attached node has these capabilities, and each of them fails on a node that is not attached. `invalidateProperties`, `observeReads` and `requestAfterValidation` also fail off the Event Dispatch Thread:

- `coroutineScope` runs on the composition's own effect context, so `withFrameNanos` inside it follows the window's frame clock. The scope is cancelled after `onDetach()`.
- A node that also implements `ObserverModifierNode` can call `observeReads { ... }`. When a snapshot value read in the block changes, `onObservedReadsChanged()` runs on the event dispatch thread during delivery. It may still see group declarations from before recomposition. Settlement requested by a discrete event inside the callback runs after delivery finishes. Call `observeReads` again from the callback to keep observing. `onObservedReadsChanged()` runs only while the node is attached. A change made before the node detached can reach it once, if the node attaches again before the change is delivered.
- A node can call `observeReads(onChanged) { ... }` to record a set of reads under a callback of its own. Reads are grouped by the `onChanged` instance: a later call with the same instance replaces that set, and leaves the sets recorded under other instances alone. Use a stable instance, such as a top-level `val`. A change made before the node detached can still reach `onChanged` after it, so a callback that acts only on an attached node checks `isAttached`.
- A node that also implements `PropertyModifierNode` contributes component property values from `applyProperties()`, with `set(descriptor, value)` on its `ComponentPropertyScope`; the last `set` for a property stands. `get(descriptor)` returns the value earlier declarations set, or the property's original. `fallback(descriptor)` returns the value the component keeps if the contribution being made leaves: the earlier declaration's value, else the original where the descriptor restores it, else, for `RestorePolicy.None`, the value shown now; ask before setting the property from the same node. `applyProperties()` runs when the node attaches or updates, and again when a snapshot state it read changes. Call `invalidateProperties()` to run it for a change that state does not carry. `set`, `get` and `fallback` refuse a descriptor whose target the component does not satisfy, with an error naming the descriptor and the component class. Change shared component properties only through `set`, never by writing the component from the node.
- `requestAfterValidation(action)` defers work while the component tree lock is held. Reuse a stable callback to coalesce requests; detaching the node cancels pending work.
- A node implementing `CompositionLocalConsumerModifierNode` reads locals in scope where its component was declared through `currentValueOf(local)`. Read the local in `applyProperties`, in layout or paint, or inside `observeReads`. Changes to a node's local providers invalidate its property, layout and paint outputs. A local read only in `onAttach` or `update` is read again the next time that callback runs for its own reason.
- Implement `TraversableNode` to let other nodes find yours by `traverseKey`. Keep the key constant while attached. On the Event Dispatch Thread, an attached node can call `findNearestAncestor(key)` for the nearest match or `traverseAncestors(key) { ... }` to visit matches until the visitor returns `false`. Both start with earlier attached nodes on the same component, in reverse declaration order, then visit ancestor components in the same composition through virtual groups. A null key matches no node. Read a matched node's snapshot state inside `observeReads` to observe it. Moving a node alone triggers no snapshot notification.

`visitDeclaredNodes { ... }` visits the attached `ComponentNode`s and `ParentLayoutNode`s of the modifier in declaration order, including delegates immediately after their delegator. A component that implements `DeclaredNodesListener` receives its `SwingComponentNode` and that list after an update attaches, detaches, or moves a node, or updates a node whose `shouldAutoInvalidate` is `true`. A provider change also hands over attached paint consumers that opt into automatic invalidation. A property resolution that receives a contribution or restores a property notifies the listener after the property writes, even when resolution throws. The component can use these nodes to paint or lay itself out. `ComponentNode.shouldAutoInvalidate` is `false` by default because component nodes write or repaint their own component. Override it when the component's `DeclaredNodesListener` must reread this node's state. A `ParentLayoutNode` defaults to `true`, so its parent measures the component again after an update; return `false` when the node requests its own layout invalidation. Structural changes always hand over the node list. Call the extension `SwingComponentNode.invalidateLayout()` when such a node changes the component's measured size. It invalidates immediately; revalidation runs at once, or on the next event-queue turn when the component tree lock is held. `swing-ui-foundation` paints a component through such nodes; see [Writing a decorator or draw node](FOUNDATION.md#writing-a-decorator-or-draw-node).

A component that implements `SwingComponentNodeListener` is told each `SwingComponentNode` holding it as the node attaches and detaches. Two kinds of node hold it: the node a composition declares for it, and the root node of the content `setContent` mounts on it. A `SwingComponentNode` is typed by its component, and the listener types the node it is told with `node.asNodeOf(this)`. On an attached node, the extensions `observeReads(onChanged) { ... }` and `requestAfterValidation(action)` work as the node capabilities above do, so a component can follow state without a modifier node; both throw on a node that is not attached. The extension `invalidateLayout()` does nothing on such a node.

A listener that throws from `onAttached` has the throw reported to the thread's uncaught-exception handler, and the node stays attached, as if the call had returned. A listener that throws from `onDetached` has the throw reported the same way, and the node detaches as if the call had returned: the reads and pending requests recorded under the node are dropped. A node that moves to another composition, or is reused, after such a throw is still told it attached again.

### Delegating to another node

Extend `DelegatingNode<T>` when a modifier node should own other node instances. Call `delegate(node)`
to add a node. Use an instance that can target the same component. One node can belong to one delegator.

Delegates installed before attachment attach before their delegator's `onAttach()`. Call `delegate(node)`
on the Event Dispatch Thread once the delegator is attached. The delegate attaches immediately. A delegate
added in `onAttach()` is visible to later nodes' attachment callbacks.

Delegates contribute properties and parent layout data immediately after their delegator, in the order added.
`visitDeclaredNodes` follows that order, and ancestor traversal uses its reverse. Removing a delegate with
`undelegate(node)` detaches it immediately when attached and withdraws its contributions. When a delegator
detaches, its `onDetach()` runs before its remaining delegates' callbacks, which run in reverse delegation order.
Parking a component resets its delegates along with their delegator.

### Attaching nodes

Override `NodeElement.needsNode()`, a member extension on `NodeAttachScope`, to decide whether an element needs a node. The scope's `findNearestAncestor(key)` and `traverseAncestors(key, block)` read the nodes on ancestor components, starting at the parent of the component the element is asked about. Core checks the element's `targetType` against the component first, so a misplaced element fails whether or not it needs a node. Core asks during a modifier update on the Event Dispatch Thread. Snapshot reads in this method create no subscriptions. Include each input in the declaration's equality and declare a new element when an input changes. When an ancestor changes something that `needsNode()` reads, its attached node can call `invalidateBelow()` on the Event Dispatch Thread to ask again whether the declarations below it are attached. A component moved to another parent asks again for each declaration of the moved subtree.

When a retained declaration stops needing its node, core detaches and removes the node at once, as it does when the declaration is removed. If it needs a node again, a new node attaches.

An attached node can call `provideImplicitElement(key)` on the Event Dispatch Thread to supply a declaration to its descendants, including components with an empty modifier. Use a shared `ImplicitElementKey` with an immutable element that targets every `Component`. Each descendant applies one element per key after its explicit modifier, in order from the farthest provider to the nearest. An explicit element of the same class masks the inherited element even when it needs no node.

Call `withdrawImplicitElement(key)` on the Event Dispatch Thread to withdraw a declaration. Detaching the provider withdraws its declarations. A node stays attached while another ancestor supplies its key. Losing the last provider detaches its node.

## Failure

A throw out of an element's `needsNode()`, `create()` or `update(node)`, or a node's `onAttach()`, ends the recomposer that drives the content, as any throw while changes are applied does. A throw out of a node's `onReset()` or `onDetach()` does not: it is reported to the thread's uncaught-exception handler, and the node resets or detaches as if the callback had returned. A style or property contribution can also throw during apply. When it throws in response to an observed change outside apply, the thread's uncaught-exception handler receives the failure. A later valid declaration can update the component.

- A node whose `onAttach()` threw is detached at once: its `onDetach()` runs, its `coroutineScope` is cancelled and its observed reads are cleared. `onDetach()` must therefore tolerate an `onAttach()` that did not finish. For a node the modifier declares, a throw from that `onDetach()` is reported to the thread's uncaught-exception handler and the `onAttach()` failure propagates; for a delegate it is suppressed on the `onAttach()` failure.
- A node whose `onAttach()` returned runs `onDetach()` exactly once when it detaches, even where its element's `update` then threw.
- A property setter that throws leaves the property unwritten as far as the modifier is concerned: the next update writes the value again, and [Restore](STYLES.md#restore) still applies when its last declaration leaves. What the setter changed before it threw stays changed.

## Styling with a `style` parameter

Give your component a `modifier: SwingModifier = SwingModifier` parameter and a `style` parameter next to it, and hand both to the node. The style declares the component's properties and the modifier its place and listeners:

```kotlin
@Composable
public fun MyWidget(
    /* state + callbacks */
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<MyWidgetStyleScope> = SwingStyle,
) {
    SwingNode(
        factory = { /* ... */ },
        modifier = modifier.styleable(MyWidgetKind, style),
        update = {
            set(/* ... */) { /* ... */ }
        },
    )
}
```

<!--- CLEAR -->

Always pass `modifier` to the node. A child's place in its parent (a `BorderLayout` region, `GridBagConstraints`, a cell in your own layout) is declared on its modifier, so a component that drops the parameter cannot be placed. Add your component's own elements after the caller's, as [Order and merge](#order-and-merge) says. Put `styleable` last to give the style precedence. Write a default the caller may override as the kind's default style, not in `update` ([Order and merge](#order-and-merge)). [Components that take a style](STYLES.md#components-that-take-a-style) explains how to write the scope and the kind.

## Writing a builder

The simplest builder chains builders that already exist. It extends `this`, so the elements the caller declared before it stay in the modifier; a builder that starts again from `SwingModifier` drops them.

<!--- INCLUDE .*custom-modifier-01.*
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.graphics.shadow
import java.awt.Color
-->

```kotlin
public fun SwingModifier.card(): SwingModifier =
    shadow(radius = 8, color = Color(0, 0, 0, 96)).background(Color.WHITE, RectangleShape)
```

<!--- KNIT example-custom-modifier-01.kt -->
<!--- CLEAR -->

Where a builder needs a value the caller holds or shares - a handle, an anchor, a renderer - split it in two: a `remember*` composable that creates the value, and a plain builder that takes it. `rememberPopupAnchor()` with `popupAnchor(anchor)`, and `rememberListItemRenderer { }` with `listItemRenderer(renderer)`, are both that pair. A builder or factory that serves one family of components carries the family in its name: `listItemRenderer`, not `itemRenderer`.

State private to each component the modifier reaches, such as whether that component is hovered, belongs on a `ComponentNode`, created once per component: it holds that state in its fields, runs coroutines in its `coroutineScope` and, implementing `CompositionLocalConsumerModifierNode`, reads composition locals through `currentValueOf` (see [A property written by an element](STYLES.md#a-property-written-by-an-element) and [Node capabilities](#node-capabilities)).

`composed` is not recommended; use it only when the modifier can only be built by calling composables. What its factory returns is applied where `composed` stands in the modifier, and a `remember` inside it keeps one value per component. The factory runs a composition for every component the modifier reaches, and each `composed` call creates an element unequal to the previous pass's, so the composable taking it cannot skip:

<!--- INCLUDE .*custom-modifier-02.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.modifier.composed
import org.jetbrains.compose.swing.modifier.interaction.onHover
import java.awt.Color
-->

```kotlin
public fun SwingModifier.hoverBackground(color: Color): SwingModifier =
    composed {
        var hovered by remember { mutableStateOf(false) }
        val hover = onHover(onEnter = { hovered = true }, onExit = { hovered = false })
        if (hovered) hover.background(color, RectangleShape) else hover
    }
```

<!--- KNIT reported/example-custom-modifier-02.kt -->
<!--- CLEAR -->

## Writing an element of your own

To declare a property value from a builder, use `SwingModifier.property(descriptor, value)`; a descriptor states its target type, how it reads and writes, and whether the component keeps the written value when the last declaration leaves.

```kotlin
public fun SwingModifier.saveTooltip(): SwingModifier = property(ToolTipTextProperty, "Save")
```

To contribute from state that a node holds, implement `PropertyModifierNode` on a `ComponentNode` and set values in `applyProperties()`. Call `invalidateProperties()` when the node's own fields change:

```kotlin
private class AccentNode(var accent: Color) : SwingModifier.ComponentNode<JComponent>(), PropertyModifierNode {
    override fun ComponentPropertyScope.applyProperties() {
        set(ForegroundProperty, accent)
    }
}
```

See [Node capabilities](#node-capabilities) for what `applyProperties()` may do and [Delegating to another node](#delegating-to-another-node) to reuse an existing node implementation. For a property that a style sets, see [Declaring a property](STYLES.md#declaring-a-property) and [A property several components share](STYLES.md#a-property-several-components-share). A property that a component declares through one of its own parameters stays `SwingModifier.property`: see [A property the look and feel decides](CUSTOM-COMPONENTS.md#a-property-the-look-and-feel-decides).

## Attaching a listener

### Typed instance builders - attach an existing listener object

To attach an existing Swing/AWT listener **object** as-is, use the typed instance builders, one per listener interface and named after it - `mouseListener`, `actionListener`, `documentListener`. Each declaration adds its instance when the node attaches and removes it when the node detaches. Remember the instance to keep its registration. Providing a different instance removes the old listener and adds the new one. A builder whose event source only some components have - `documentListener` needs a `JTextComponent` - rejects any other component at apply. See [The node lifecycle and listeners](ARCHITECTURE.md#the-node-lifecycle-and-listeners) for listener lifetimes and why listeners the host app attached are untouched.

```kotlin
val onMove = remember { object : MouseAdapter() { override fun mouseMoved(e: MouseEvent) { /* ... */ } } }
SwingModifier.name("canvas").mouseMotionListener(onMove)
```

<!--- CLEAR -->

### Lambda overloads - write the handler at the call site

Every builder above also takes a lambda, and a lambda selects that overload rather than the instance one. The library builds the listener and reads the lambda when the event fires, so declaring a fresh lambda on every pass registers nothing again and needs no `remember`:

```kotlin
SwingModifier.actionListener { event -> println(event.actionCommand) }
```

<!--- CLEAR -->

Where the listener interface has a single method, the lambda is that method's. For `propertyChangeListener` bound to a property name, declaring a different name moves the registration to that property.

Where it has several methods there are two overloads: one lambda that every method of the interface calls, and one parameter per method for a caller that tells them apart.

```kotlin
SwingModifier
    .documentListener { println("the document changed") }
    .mouseListener(onMouseClicked = { println("clicked") }, onMouseExited = { println("left") })
```

<!--- CLEAR -->

A method you leave out does nothing, and the per-method overload requires at least one handler. The single-lambda overload runs once per method, so one mouse interaction reaches it more than once. `treeWillExpandListener`'s lambdas answer with a boolean instead: returning `false` leaves the node as it was.

A throw from a lambda is reported to the thread's uncaught-exception handler where Swing raises the event inside a write, so the write finishes and the remaining listeners run. That covers the action, item, change, property-change, document, container, selection and tree-expansion lambdas, among others. The mouse, key, focus, component and hyperlink lambdas are reached only by a gesture or a posted event, and Swing's event pump handles their throw.

### `SwingModifier.listener(callback, registration)` - a lambda over a listener the library has no builder for

Use `listener(callback, registration)` when the event source has no builder (a listener kind the library does not ship, or one registered on a model rather than on the component) and you have a lambda.

A registration is where a listener is registered, named by the event source it registers on. Declare one per event source, at the top level or in a companion, and hand it to every declaration that registers there:

<!--- INCLUDE .*custom-modifier-03.*
import org.jetbrains.compose.swing.modifier.listener.CallbackRegistration
import org.jetbrains.compose.swing.modifier.listener.ListenerRegistration
import org.jetbrains.compose.swing.modifier.listener.listener
import javax.swing.event.AncestorEvent
import javax.swing.event.AncestorListener
-->

```kotlin
private val ANCESTOR_EVENTS =
    CallbackRegistration<JComponent, (AncestorEvent) -> Unit, AncestorListener>(
        adapter = { callback ->
            object : AncestorListener {
                override fun ancestorAdded(event: AncestorEvent) = callback.report { it(event) }

                override fun ancestorRemoved(event: AncestorEvent) = callback.report { it(event) }

                override fun ancestorMoved(event: AncestorEvent) = callback.report { it(event) }
            }
        },
        registration =
            ListenerRegistration(
                "ancestorListener",
                { component, listener -> component.addAncestorListener(listener) },
                { component, listener -> component.removeAncestorListener(listener) },
            ),
    )

public fun SwingModifier.onAncestorChange(onChange: (AncestorEvent) -> Unit): SwingModifier =
    listener(onChange, ANCESTOR_EVENTS)
```

<!--- KNIT example-custom-modifier-03.kt -->

It registers the listener `adapter` builds and hands that listener the latest `callback` every time an event fires, so a `callback` written at the call site needs no `remember`.

The registration is what identifies where the listener sits. One with no `key` is the same registration only when it is the same object, so hold it in a `val`: one built afresh inside the call is a new registration on every pass and re-registers the listener each time. Declaring a *different* registration moves the listener to it. Where the add/remove pair closes over something that varies between call sites - the name of a bound property, say - wrap it in a key type of the site's own and pass that as `key`: two registrations with equal keys are the same registration.

### `SwingModifier.listener(instance, registration)` - the last resort

Use `listener(instance, registration)` only when you hold a listener object for an event source that has no builder.

<!--- INCLUDE .*custom-modifier-04.*
import org.jetbrains.compose.swing.modifier.listener.ListenerRegistration
import org.jetbrains.compose.swing.modifier.listener.listener
import javax.swing.JMenu
import javax.swing.event.MenuListener
-->

```kotlin
private val MENU_EVENTS =
    ListenerRegistration<JMenu, MenuListener>(
        "menuListener",
        { menu, listener -> menu.addMenuListener(listener) },
        { menu, listener -> menu.removeMenuListener(listener) },
    )

public fun SwingModifier.menuListener(instance: MenuListener): SwingModifier = listener(instance, MENU_EVENTS)
```

<!--- KNIT example-custom-modifier-04.kt -->

The instance is added when the node attaches and removed when it detaches. The add and remove functions receive the component, typed as the registration names it, and any other component is rejected when the modifier is applied. Register and unregister there, and change nothing the composition declares for it (see [What the composition owns](CUSTOM-COMPONENTS.md#what-the-composition-owns)).

## Domain callbacks stay component parameters

Per-component semantic callbacks - `onClick` on a button, `onValueChange` on a slider - are parameters of your composable function, not modifiers. A callback your component calls from `update` needs one extra guard: see [A callback your component calls itself](COMPONENT-STATE.md#a-callback-your-component-calls-itself).
