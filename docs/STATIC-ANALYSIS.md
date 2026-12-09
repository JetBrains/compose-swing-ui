# Static analysis

Use the rule ID in a Detekt finding to find the examples and decide how to fix the issue. The headings group rules by rule-set ID for configuration. See the [module README](../swing-ui-detekt/README.md) to add the rules to a build.

Some examples show only the body of a composable. The examples that call `SwingNode` or `MenuNode` require opt-in to `SwingComponentLibraryApi`.

<!--- INCLUDE .*
import androidx.annotation.*
import androidx.annotation.IntRange
import androidx.compose.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.annotation.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import java.awt.*
import java.awt.Dimension
import java.awt.event.*
import javax.swing.*
import javax.swing.Box.createHorizontalBox
import kotlin.collections.List
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jetbrains.compose.swing.animation.AnimatedContent
import org.jetbrains.compose.swing.animation.core.*
import org.jetbrains.compose.swing.components.*
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.*
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.PanelLayout
import org.jetbrains.compose.swing.components.menu.*
import org.jetbrains.compose.swing.components.modifier.interaction.*
import org.jetbrains.compose.swing.components.modifier.listener.*
import org.jetbrains.compose.swing.components.selection.*
import org.jetbrains.compose.swing.components.selection.Table
import org.jetbrains.compose.swing.components.style.LabelStyleScope
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.Canvas
import org.jetbrains.compose.swing.foundation.graphics.*
import org.jetbrains.compose.swing.foundation.layout.*
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.modifier.*
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.composed
import org.jetbrains.compose.swing.modifier.appearance.*
import org.jetbrains.compose.swing.modifier.interaction.*
import org.jetbrains.compose.swing.modifier.listener.*
import org.jetbrains.compose.swing.node.*
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.foreground
import org.jetbrains.compose.swing.style.then
import org.jetbrains.compose.swing.tooling.Preview
import org.jetbrains.compose.swing.window.LocalWindow
-->

## Compose Swing UI core rules

Rule-set ID `compose-swing-core`.

### BlockingCallInComposition

Reports `Thread.sleep`, `Thread.join`, potentially blocking `Future.get` calls, `CountDownLatch.await`, semaphore acquires that can wait, `runBlocking`, `SwingUtilities.invokeAndWait`, and `EventQueue.invokeAndWait` in composable code and in the `update` block of a node. Composition, applying changes, and effects run on the event dispatch thread. A `@Composable` function declares the UI for the current state. Every recomposition that reaches a blocking call freezes painting and input for as long as it waits.

Use a suspending wait such as `delay` in `LaunchedEffect` or `produceState`. Compose cancels the effect when its key changes or it leaves the composition. If a library only offers blocking I/O, call it in `withContext(Dispatchers.IO)`. Calling `invokeAndWait` on the event dispatch thread throws. Run the UI action directly in the effect that owns it.

<!--- INCLUDE example-BlockingCallInComposition-(?:reported|instead)\.kt
@Composable
fun StatusBanner(load: () -> String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-BlockingCallInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The window freezes until load returns.
val message = runBlocking {
    withContext(Dispatchers.IO) { load() }
}
Label(message, modifier = modifier)
```

<!--- KNIT reported/example-BlockingCallInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val message by produceState("Loading", load) {
    value = withContext(Dispatchers.IO) { load() }
}
Label(message, modifier = modifier)
```

<!--- KNIT example-BlockingCallInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableNestingDepth

Layout code gets harder to scan when several levels of containers hide the parts a caller cares about. Extract a nested region into a composable named for what it displays. A restartable composable function is also the unit the runtime can skip, so an extracted region can be skipped when its own inputs are unchanged. This rule is off by default. It reports nested Swing content emitters when their depth exceeds `composableNestingDepthThreshold`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x23F8;&#xFE0F; No</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun SettingsSummary(message: String, modifier: SwingModifier = SwingModifier) {
    Column(modifier = modifier) {
        Label("Settings")
        Row {
            Label("Sync")
            Column {
                Label("Current status")
                Row { Label(message) }
            }
        }
    }
}
```

<!--- KNIT reported/example-ComposableNestingDepth-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun SettingsSummary(message: String, modifier: SwingModifier = SwingModifier) {
    Column(modifier = modifier) {
        Label("Settings")
        Row {
            Label("Sync")
            // The sync region keeps its own layout when extracted.
            SyncDetails(message)
        }
    }
}

@Composable
private fun SyncDetails(message: String) {
    Column {
        Label("Current status")
        Row { Label(message) }
    }
}
```

<!--- KNIT example-ComposableNestingDepth-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableParamOrder

Callers should be able to pass the required arguments and then a `SwingModifier` by position across components. Put required parameters first. On a composable that emits an element, make the defaulted modifier the first optional parameter, including when the component takes an optional event callback. Reserve the trailing lambda for content. A composable that ends with a required parameter can keep an optional callback among the other optional parameters to avoid making it a trailing lambda, as long as those optional parameters are already in order. Any other composable, including one that emits nothing, is reported when its modifier is not the first optional parameter.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    title: String,
    // This option pushes the modifier out of its usual argument position.
    withPrefix: Boolean = false,
    modifier: SwingModifier = SwingModifier,
) {
    Label(text = if (withPrefix) "Status: $title" else title, modifier = modifier)
}
```

<!--- KNIT reported/example-ComposableParamOrder-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    title: String,
    modifier: SwingModifier = SwingModifier,
    withPrefix: Boolean = false,
) {
    Label(text = if (withPrefix) "Status: $title" else title, modifier = modifier)
}
```

<!--- KNIT example-ComposableParamOrder-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableSwingModifierFactory

This rule reports `@Composable` factories with an explicit `SwingModifier` return type. Callers can use a plain modifier builder outside composition. Pass values the caller owns to the builder as parameters. State remembered at the factory call site is shared if the same chain reaches several components. Keep state that belongs to each attachment in its `SwingModifier.ComponentNode`. A node that implements `CompositionLocalConsumerModifierNode` can call `currentValueOf(local)` to read the value provided where its component is declared. See [Writing a builder](MODIFIERS.md#writing-a-builder).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
private fun SwingModifier.previewOnHover(load: suspend () -> Unit): SwingModifier {
    val scope = rememberCoroutineScope()
    return onHover(onEnter = { scope.launch { load() } })
}

@Composable
fun FileName(name: String, loadPreview: suspend () -> Unit, modifier: SwingModifier = SwingModifier) {
    Label(name, modifier = modifier.previewOnHover(loadPreview))
}
```

<!--- KNIT reported/example-ComposableSwingModifierFactory-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
private fun SwingModifier.previewOnHover(scope: CoroutineScope, load: suspend () -> Unit) =
    onHover(onEnter = { scope.launch { load() } })

@Composable
fun FileName(name: String, loadPreview: suspend () -> Unit, modifier: SwingModifier = SwingModifier) {
    val scope = rememberCoroutineScope()
    Label(name, modifier = modifier.previewOnHover(scope, loadPreview))
}
```

<!--- KNIT example-ComposableSwingModifierFactory-instead.kt -->

</td></tr>
</tbody>
</table>

### ConditionHoist

A layout with a single conditional child can stay in its parent when the child is absent. An empty Swing container can still take up space. A composable appears in the UI only while it is in the composition. Put the condition around the layout if both should appear and disappear together. Keep the condition inside when it needs a value from the layout’s content scope. The rule reports this pattern on plain layouts such as `Column` and `Row` with no other content or layout arguments.

<!--- INCLUDE example-ConditionHoist-(?:reported|instead)\.kt
@Composable
fun Profile(showGreeting: Boolean, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ConditionHoist-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
Column(modifier) {
    Label("Profile")
    // The row stays in the column when the greeting is hidden.
    Row {
        if (showGreeting) {
            Label("Hello")
        }
    }
}
```

<!--- KNIT reported/example-ConditionHoist-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Column(modifier) {
    Label("Profile")
    if (showGreeting) {
        Row {
            Label("Hello")
        }
    }
}
```

<!--- KNIT example-ConditionHoist-instead.kt -->

</td></tr>
</tbody>
</table>

### ContentEmitterReturningValues

A function that emits Swing content and returns a result forces callers to add a component just to get the result. The rule reports that mixed contract. Return `Unit` from the component and expose the value independently, so callers can place the content and use the result where each is needed. Emission follows call order, and a returned value ties the caller's code to that position. If the caller needs to control the component or observe its changes, accept a state holder or an event callback as a parameter.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun searchHint(query: String): Boolean {
    val canSearch = query.length >= 3
    Label(if (canSearch) "Ready to search" else "Enter at least 3 characters")
    // Getting this result also adds a label to the parent.
    return canSearch
}
```

<!--- KNIT reported/example-ContentEmitterReturningValues-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun canSearch(query: String) = query.length >= 3

@Composable
fun SearchHint(query: String, modifier: SwingModifier = SwingModifier) {
    Label(if (canSearch(query)) "Ready to search" else "Enter at least 3 characters", modifier = modifier)
}
```

<!--- KNIT example-ContentEmitterReturningValues-instead.kt -->

</td></tr>
</tbody>
</table>

### ContentLambdaTakesModifier

The rule reports a content lambda that receives a `SwingModifier`. When a component hands a modifier to caller code, the caller decides where it lands, and a listener in it can attach to every component it reaches. Give the content a scope receiver. Expose a custom modifier as an extension on `SwingModifier` in that scope, so the caller can apply it to the child that needs it. `BoxScope.align` is one example. See [how to define a scope and its modifier builders](CUSTOM-CONTAINERS.md#placing-children-under-constraints).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun Highlighted(
    modifier: SwingModifier = SwingModifier,
    content: @Composable (SwingModifier) -> Unit,
) {
    Box(modifier) { content(SwingModifier.align(Alignment.Center)) }
}

@Composable
fun SavedNotice(modifier: SwingModifier = SwingModifier) {
    Highlighted(modifier = modifier) { childModifier -> Label("Saved", modifier = childModifier) }
}
```

<!--- KNIT reported/example-ContentLambdaTakesModifier-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun Highlighted(
    modifier: SwingModifier = SwingModifier,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier) { content() }
}

@Composable
fun SavedNotice(modifier: SwingModifier = SwingModifier) {
    Highlighted(modifier = modifier) { Label("Saved", modifier = SwingModifier.align(Alignment.Center)) }
}
```

<!--- KNIT example-ContentLambdaTakesModifier-instead.kt -->

</td></tr>
</tbody>
</table>

### DirectSchedulingInSwingNode

The rule reports calls such as `SwingUtilities.invokeLater` from a node. Posted work can run repeatedly or after the component has left the composition. The rule also reports construction of a zero-delay Swing timer. Its callbacks begin when the timer starts. Manage a node-owned timer in a modifier node and stop it on detach.

Apply ordinary property changes directly in the updater's `set`, `update` or `reconcile` block. For work that depends on a new component size, use the `onComponentResized` callback of `SwingModifier.componentListener`.

When a callback must leave an active validation pass, call `requestAfterValidation` on an attached modifier or component node on the event dispatch thread. While the component tree lock is held, repeated requests with the same node and callback run once on the next event-queue turn. Outside the lock the callback runs immediately, even when layout is pending, and cancels a matching queued request. Node detachment or composition disposal cancels pending requests. See [Modifiers](MODIFIERS.md).

<!--- INCLUDE .*DirectSchedulingInSwingNode.*
class MyLabel : JLabel()
-->

<!--- INCLUDE example-DirectSchedulingInSwingNode-(?:reported|instead)\.kt
@Composable
fun StatusBanner(message: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-DirectSchedulingInSwingNode-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { MyLabel() },
    modifier = modifier,
    update = {
        set(message) {
            // The deferred write can run after the node has left the composition.
            SwingUtilities.invokeLater { text = it }
        }
    },
)
```

<!--- KNIT reported/example-DirectSchedulingInSwingNode-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { MyLabel() },
    modifier = modifier,
    update = {
        set(message) {
            text = it
        }
    },
)
```

<!--- KNIT example-DirectSchedulingInSwingNode-instead.kt -->

</td></tr>
</tbody>
</table>

### LambdaParameterEventTrailing

A trailing lambda on a composable conventionally declares child content. A required event handler in that position makes the two uses hard to distinguish at the call site. The rule reports a required trailing event lambda named `on...` when the composable emits Swing content and accepts a modifier. Move a required event callback before the modifier, with the other required parameters, which state the component's contract. Give an optional callback a default when the component can work without it. Place it after the modifier and before the main content slot when there is one.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// DismissibleNotice("Sync failed") { ... } supplies a click handler.
@Composable
fun DismissibleNotice(message: String, modifier: SwingModifier = SwingModifier, onDismiss: () -> Unit) {
    Row(modifier) {
        Label(message)
        Button("Dismiss", onClick = onDismiss)
    }
}
```

<!--- KNIT reported/example-LambdaParameterEventTrailing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun DismissibleNotice(message: String, onDismiss: () -> Unit, modifier: SwingModifier = SwingModifier) {
    Row(modifier) {
        Label(message)
        Button("Dismiss", onClick = onDismiss)
    }
}
```

<!--- KNIT example-LambdaParameterEventTrailing-instead.kt -->

</td></tr>
</tbody>
</table>

### ListenerAddedInComposition

The rule reports `add*Listener` calls on a component in composable code, effects, and node updates. In a node factory, it reports registration on the returned component when a matching listener modifier exists. For example, replace `addMouseListener(listener)` with `modifier.mouseListener(listener)` to attach the same listener. The modifier removes it on detach. Its callback overloads use the latest handler after recomposition.

Adding a listener in the composition body or a repeating node update can make one event call the handler several times. Some listener modifiers, including `actionListener`, come from `swing-ui-components`. When your dependencies have no modifier for the event, Core provides `SwingModifier.listener`. Pass a `ListenerRegistration` for a listener instance or a `CallbackRegistration` for a callback. See [Attaching a listener](MODIFIERS.md#attaching-a-listener).

<!--- INCLUDE .*ListenerAddedInComposition.*
class MyLabel : JLabel("Press here")
-->

<!--- INCLUDE example-ListenerAddedInComposition-(?:reported|instead)\.kt
@Composable
fun PressableLabel(onPress: () -> Unit, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ListenerAddedInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val currentOnPress by rememberUpdatedState(onPress)
SwingNode(
    factory = {
        MyLabel().apply {
            addMouseListener(
                object : MouseAdapter() {
                    override fun mousePressed(event: MouseEvent) = currentOnPress()
                },
            )
        }
    },
    modifier = modifier,
)
```

<!--- KNIT reported/example-ListenerAddedInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { MyLabel() },
    modifier = modifier.mouseListener(onMousePressed = { onPress() }),
)
```

<!--- KNIT example-ListenerAddedInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### MirrorStateBypassed

A Swing widget the user can change is a second writer of its own property: the user ticks a box, drags a slider or picks a row, and the widget no longer holds what the composition last declared. A node that listens for the change, copies it into state and writes the property back from its update or from an effect such as `SideEffect` rebuilds the library's mirror, without the part that tells the composition's write from the user's. A guard such as comparing before assigning does not supply it. Mirror the property: report the user's change through the mirror from the listener and declare the value through it in the update. See [Taking a value in and reporting a change out](COMPONENT-STATE.md#taking-a-value-in-and-reporting-a-change-out).

If the caller declines a change, the declared value stays the same. A node updater can skip the write and leave the widget showing the value the caller declined. For a discrete change, `report` calls the caller's callback first and then settles the composition on its answer. When the composition can run inside the event, the widget settles before repaint.

<!--- INCLUDE .*MirrorStateBypassed.*
class MyCheckBox : JCheckBox()
-->

<!--- INCLUDE example-MirrorStateBypassed-(?:reported|instead)\.kt
@Composable
fun ControlledCheckBox(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-MirrorStateBypassed-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { MyCheckBox() },
    modifier = modifier.itemListener<JCheckBox> {
        onCheckedChange(isSelected)
    },
    // The guard cannot tell this write from the user's.
    update = { set(checked) { if (isSelected != it) isSelected = it } },
)
```

<!--- KNIT reported/example-MirrorStateBypassed-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val mirror = rememberMirrorState(checked)
SwingNode(
    factory = { MyCheckBox() },
    modifier = modifier.itemListener<JCheckBox> {
        mirror.report(isSelected, onCheckedChange)
    },
    update = {
        declare(checked, mirror, { isSelected }, { isSelected = it })
    },
)
```

<!--- KNIT example-MirrorStateBypassed-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierComposed

This rule reports a `composed` result in a regular modifier factory. Each call creates an unequal element, which prevents a composable that receives it from skipping. The builder also runs separately for every component it reaches. Chain existing builders directly when they already express the behavior. A custom `ComponentNode` can hold per-component state and read composition locals. Reserve `composed` for a modifier whose construction requires a composable call at each component where it is applied.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit) = composed {
    onHover(onEnter = showPreview).onFocus(onGained = showPreview)
}
```

<!--- KNIT reported/example-ModifierComposed-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit) =
    onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT example-ModifierComposed-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierMissing

By default, this rule reports public `Unit` composables that emit Swing content and take no modifier. A component implements its internal behavior and appearance; the modifier is how a caller sets the external ones, such as placement or event handling. The empty default keeps every caller who passes none working unchanged. Add `modifier: SwingModifier = SwingModifier` and pass it to the root component.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun SyncStatus(message: String) {
    Column {
        Label("Sync status")
        Label(message)
    }
}
```

<!--- KNIT reported/example-ModifierMissing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun SyncStatus(message: String, modifier: SwingModifier = SwingModifier) {
    Column(modifier) {
        Label("Sync status")
        Label(message)
    }
}
```

<!--- KNIT example-ModifierMissing-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierNaming

Name a component's only modifier parameter `modifier` so callers can use the same named argument across components. If a signature also exposes a modifier for a particular part, name that target, as in `iconModifier`. [`MultipleSwingModifierParameters`](#multipleswingmodifierparameters) checks how many `SwingModifier` parameters a signature accepts.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun SyncStatus(message: String, statusModifier: SwingModifier = SwingModifier) {
    Column(statusModifier) {
        Label("Sync status")
        Label(message)
    }
}
```

<!--- KNIT reported/example-ModifierNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Callers use modifier = ... here and on the library's components.
@Composable
fun SyncStatus(message: String, modifier: SwingModifier = SwingModifier) {
    Column(modifier) {
        Label("Sync status")
        Label(message)
    }
}
```

<!--- KNIT example-ModifierNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierNodeInspectableProperties

A concrete `SwingModifier.InspectableElement` carrying non-callback constructor values must describe itself. By default the inspector shows only the class name, hiding the values the caller supplied. Override `declaredValues` with the values a reader can use to diagnose the component. Override `name` if the class name is unclear. Either override satisfies the rule, including an inherited override. See [Reading the modifier a component carries](INSPECTING-COMPOSITIONS.md#reading-the-modifier-a-component-carries).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
internal data class StatusBadge(
    val text: String,
) : SwingModifier.Element,
    SwingModifier.InspectableElement
```

<!--- KNIT reported/example-ModifierNodeInspectableProperties-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
internal data class StatusBadge(
    val text: String,
) : SwingModifier.Element,
    SwingModifier.InspectableElement {
    // Show the badge text alongside the element in the inspector.
    override val declaredValues: Map<String, Any?> get() = mapOf("text" to text)
}
```

<!--- KNIT example-ModifierNodeInspectableProperties-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierNotUsedAtRoot

This rule reports a caller modifier applied inside another component. A caller's modifier describes the component from outside, so it belongs on the outermost element, and parent layout data belongs on the direct child. Applying the chain to a nested child hides the placement from the caller's layout and directs listeners and decoration to the child. Pass the caller's chain to the root component and append any modifiers the wrapper adds.

<!--- INCLUDE example-ModifierNotUsedAtRoot-(?:reported|instead)\.kt
@Composable
fun SyncStatus(message: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ModifierNotUsedAtRoot-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
Column {
    Label("Sync status")
    // The column's parent cannot see layout constraints on this label.
    Label(message, modifier = modifier)
}
```

<!--- KNIT reported/example-ModifierNotUsedAtRoot-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Column(modifier) {
    Label("Sync status")
    Label(message)
}
```

<!--- KNIT example-ModifierNotUsedAtRoot-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierReused

The rule reports the same modifier parameter applied more than once along one execution path. A modifier parameter carries the caller's placement, listeners and decoration for the one component the caller places, so applying it to a second component repeats them there. A listener in that chain can be installed on both the root and a child. Appending a child-specific modifier still carries the caller's chain. Pass it once to the root. Children may share a separate chain when every child should receive all of its behavior.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun RowScope.AmountWithUnit(amount: String, unit: String, modifier: SwingModifier = SwingModifier) {
    // A click listener in the caller's chain attaches to both labels.
    Label(amount, modifier = modifier.weight(1f))
    Label(unit, modifier = modifier)
}
```

<!--- KNIT reported/example-ModifierReused-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun AmountWithUnit(amount: String, unit: String, modifier: SwingModifier = SwingModifier) {
    Row(modifier) {
        Label(amount, modifier = SwingModifier.weight(1f))
        Label(unit)
    }
}
```

<!--- KNIT example-ModifierReused-instead.kt -->

</td></tr>
</tbody>
</table>

### ModifierShouldBeForwardedToEveryBranch

When branches render alternate roots, they should honor the same placement and listeners. This rule reports a branch that drops a modifier another branch forwards, when that branch's component can accept it. Pass the chain to each applicable root so customizations persist when the displayed component changes.

<!--- INCLUDE example-ModifierShouldBeForwardedToEveryBranch-(?:reported|instead)\.kt
@Composable
fun SaveStatus(failed: Boolean, onRetry: () -> Unit, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ModifierShouldBeForwardedToEveryBranch-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
if (failed) {
    // The retry button loses any placement the caller set.
    Button("Retry", onClick = onRetry)
} else {
    Label("Saved", modifier = modifier)
}
```

<!--- KNIT reported/example-ModifierShouldBeForwardedToEveryBranch-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
if (failed) {
    Button("Retry", onClick = onRetry, modifier = modifier)
} else {
    Label("Saved", modifier = modifier)
}
```

<!--- KNIT example-ModifierShouldBeForwardedToEveryBranch-instead.kt -->

</td></tr>
</tbody>
</table>

### MultipleEmitters

A component composable should emit a single component or nothing, so that its caller can place and decorate it as one child. A Swing layout receives each top-level component as a separate child. Their arrangement then depends on whether the caller happens to use a `Row`, a `Column`, or another layout. The rule reports multiple top-level emitters on the same path. Put the content in one root container and let the caller customize that root, or expose the pieces separately for callers to arrange.

A helper deliberately tied to a layout can take its scope as an extension receiver, such as `ColumnScope`, and contribute children directly to that layout. A function marked `@SwingMenuComposable` can contribute several sibling entries to its parent menu.

<!--- INCLUDE example-MultipleEmitters-(?:reported|instead)\.kt
@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-MultipleEmitters-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The parent has to place each label separately.
Label("Saved", modifier = modifier)
Label("Autosave on")
```

<!--- KNIT reported/example-MultipleEmitters-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// The caller can place the whole banner with one modifier.
Column(modifier) {
    Label("Saved")
    Label("Autosave on")
}
```

<!--- KNIT example-MultipleEmitters-instead.kt -->

</td></tr>
</tbody>
</table>

### MultipleSwingModifierParameters

The rule reports additional `SwingModifier` parameters in a composable or composable function type. A modifier applies to the root the caller places in its layout. Exposing child modifiers on the same signature makes the caller depend on which children the component currently owns. Expose a slot to let callers declare and modify the child directly, or split the component into separately reusable composables. When migrating a call to a slot, move the same child, callback, and modifier into the slot.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    message: String,
    onRetry: () -> Unit,
    modifier: SwingModifier = SwingModifier,
    retryButtonModifier: SwingModifier = SwingModifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8)) {
        Label(message)
        Button("Retry", onClick = onRetry, modifier = retryButtonModifier)
    }
}

@Composable
fun SyncStatus(message: String, onRetry: () -> Unit, modifier: SwingModifier = SwingModifier) {
    StatusBanner(
        message = message,
        onRetry = onRetry,
        modifier = modifier,
        retryButtonModifier = SwingModifier.defaultButton(),
    )
}
```

<!--- KNIT reported/example-MultipleSwingModifierParameters-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    message: String,
    modifier: SwingModifier = SwingModifier,
    content: @Composable () -> Unit,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8)) {
        Label(message)
        content()
    }
}

@Composable
fun SyncStatus(message: String, onRetry: () -> Unit, modifier: SwingModifier = SwingModifier) {
    StatusBanner(
        message = message,
        modifier = modifier,
    ) {
        Button("Retry", onClick = onRetry, modifier = SwingModifier.defaultButton())
    }
}
```

<!--- KNIT example-MultipleSwingModifierParameters-instead.kt -->

</td></tr>
</tbody>
</table>

### PreviewAnnotationNaming

Use a name beginning with `Preview` for a reusable Swing preview annotation. At the use site, the prefix identifies the annotation as a rendering configuration. A configuration can set a width or bundle several rendering variants.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Preview(width = 280)
annotation class CompactStatus
```

<!--- KNIT reported/example-PreviewAnnotationNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// The annotation reads as a preview configuration at the use site.
@Preview(width = 280)
annotation class PreviewCompactStatus
```

<!--- KNIT example-PreviewAnnotationNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### PreviewNaming

This optional rule is off by default. Enable it for a consistent way to recognize preview entry points when browsing composables. It reports names that fail the configured `previewNamingStrategy`. The default strategy is `suffix`, which requires names ending in `Preview`. Use `prefix` to require it at the start or `anywhere` to allow it anywhere in the name.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x23F8;&#xFE0F; No</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Preview
@Composable
private fun StatusBanner() {
    Label("Connected")
}
```

<!--- KNIT reported/example-PreviewNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// The default naming strategy looks for the Preview suffix.
@Preview
@Composable
private fun StatusBannerPreview() {
    Label("Connected")
}
```

<!--- KNIT example-PreviewNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### PreviewNeedsComposableAnnotation

This rule reports a Swing preview function that lacks Compose Runtime's `@Composable`, including a function marked with a reusable preview annotation. Swing previews show widgets declared in a composition, and composables can be called only from composable code. Add `@Composable` and call the composable you want to render.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Preview
private fun ConnectionStatusPreview() {
    // This label sits outside the preview composition.
    JLabel("Connected")
}
```

<!--- KNIT reported/example-PreviewNeedsComposableAnnotation-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Preview
@Composable
private fun ConnectionStatusPreview() {
    Label("Connected")
}
```

<!--- KNIT example-PreviewNeedsComposableAnnotation-instead.kt -->

</td></tr>
</tbody>
</table>

### PreviewPublic

The rule reports a public Swing preview composable. A public preview becomes part of the module API. Keeping that API available to callers can keep preview code in the production binary. Make the preview private. If application code calls the function, move its preview annotation to a separate private composable that calls it with sample data.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Preview
@Composable
fun StatusBannerPreview() {
    Label(text = "Connected")
}
```

<!--- KNIT reported/example-PreviewPublic-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Sample data stays in a tooling entry point outside the public API.
@Preview
@Composable
private fun StatusBannerPreview() {
    Label(text = "Connected")
}
```

<!--- KNIT example-PreviewPublic-instead.kt -->

</td></tr>
</tbody>
</table>

### PreviewSignature

The preview renderer calls a top-level function without arguments. This rule reports previews nested inside other declarations, extension receivers, context parameters, and any value parameters, including ones with defaults. A component takes its inputs as parameters, and its caller owns the values. Put the annotation on a parameterless top-level composable and supply sample values to the component from there.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Preview
@Composable
private fun ConnectionStatusPreview(status: String = "Connected") {
    Label(status)
}
```

<!--- KNIT reported/example-PreviewSignature-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Preview
@Composable
private fun ConnectionStatusPreview() {
    // Supply the sample value inside the zero-argument entry point.
    Label("Connected")
}
```

<!--- KNIT example-PreviewSignature-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberedSwingModifier

The rule reports a `SwingModifier` that is kept across recompositions, held in a property, or applied to more than one component. A modifier can depend on the lifecycle of the component it is applied to, so a kept or shared one can end up on a component it was not built for. A kept modifier also holds the callbacks and values of the recomposition that built it, while a modifier built in place reads the newest ones and writes nothing when equal to the last pass. Remember the state the modifier needs and build the modifier in place from it. To reuse a combination of modifiers, write a function that returns it.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun SelectableStatus(text: String, onSelect: () -> Unit, modifier: SwingModifier = SwingModifier) {
    // The remembered modifier keeps the first onSelect it saw.
    val clicks = remember { modifier.mouseListener(onMouseClicked = { onSelect() }) }
    Label(text, modifier = clicks)
}
```

<!--- KNIT reported/example-RememberedSwingModifier-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun SelectableStatus(text: String, onSelect: () -> Unit, modifier: SwingModifier = SwingModifier) {
    // After recomposition, a click invokes the current onSelect.
    Label(text, modifier = modifier.mouseListener(onMouseClicked = { onSelect() }))
}
```

<!--- KNIT example-RememberedSwingModifier-instead.kt -->

</td></tr>
</tbody>
</table>

### StateHolderApiBypassed

Use the widget's state holder for selection, scroll position, document text or window geometry. A direct Swing read in composition does not subscribe to later changes, and a setter can overwrite the user's change. The rule also reports listeners that copy selection or document state into a second observable value, and a separate `UndoManager` created in composable code. Pass the holder as `state` and read or change the value there.

<!--- INCLUDE example-StateHolderApiBypassed-(?:reported|instead)\.kt
@Composable
fun Names(names: ListModel<String>, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-StateHolderApiBypassed-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
Column(modifier) {
    var selected by remember { mutableStateOf(IntArray(0)) }
    // The listener keeps a second copy of the selection.
    ListBox(model = names, modifier = SwingModifier.listSelectionListener<JList<String>> { selected = selectedIndices })
    Label("${selected.size} selected")
}
```

<!--- KNIT reported/example-StateHolderApiBypassed-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Column(modifier) {
    val state = rememberListState()
    ListBox(model = names, state = state)
    val selected = state.selectedIndices
    Label("${selected.size} selected")
}
```

<!--- KNIT example-StateHolderApiBypassed-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingComponentInComposableSignature

A composable describes the UI for its current inputs and reports user actions through callbacks. Requiring a Swing widget makes callers supply and manage a particular instance. Handing out a widget the composition creates lets callers overwrite a property it declares, move a child it manages, or keep the widget after its node is released.

Accept values or models for data and composable slots for content. For an imperative operation such as requesting focus, expose a handle scoped to that operation.

The rule reports `java.awt.Component` and its subclasses in composable signatures, including in generic arguments and callback parameters. Reserve `@SwingComponentLibraryApi` for APIs meant for component authors. The rule exempts annotated declarations and members of annotated classes. See [What the composition owns](CUSTOM-COMPONENTS.md#what-the-composition-owns).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun FocusSearchButton(field: JTextField, modifier: SwingModifier = SwingModifier) {
    Button("Focus search", onClick = { field.requestFocusInWindow() }, modifier = modifier)
}
```

<!--- KNIT reported/example-SwingComponentInComposableSignature-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun FocusSearchButton(requester: FocusRequester, modifier: SwingModifier = SwingModifier) {
    Button("Focus search", onClick = { requester.requestFocus() }, modifier = modifier)
}
```

<!--- KNIT example-SwingComponentInComposableSignature-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingComponentTreeChangedInComposition

A composable describes which children belong in a container for the current inputs. Compose applies the changes to the Swing tree. Adding or removing children by hand puts the Swing tree out of step with the composition, so later updates can affect the wrong child or fail. Changing the layout by hand can interfere with how the composable measures and places its children. Declare children in the node's content block. When wrapping a Swing widget that owns its internal children, configure the widget through its API and leave those children to the widget.

<!--- INCLUDE example-SwingComponentTreeChangedInComposition-(?:reported|instead)\.kt
@Composable
fun StatusLine(message: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingComponentTreeChangedInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { createHorizontalBox() },
    modifier = modifier,
    update = { set(message) { add(JLabel(it)) } },
) {
    Label("Status")
}
```

<!--- KNIT reported/example-SwingComponentTreeChangedInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { createHorizontalBox() },
    modifier = modifier,
) {
    Label("Status")
    Label(message)
}
```

<!--- KNIT example-SwingComponentTreeChangedInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingInvalidationInComposition

The rule reports `revalidate`, `repaint`, `invalidate`, `validate`, `doLayout` and `paintImmediately` during composition. They reach Swing before Compose applies the pass. In particular, `validate`, `doLayout` and `paintImmediately` can lay out or paint the old tree immediately. Apply component changes through their composable, a modifier or a node updater.

The rule also checks effects, where a call can repeat a setter's request or hide a missing one. For example, changing `JLabel.text` already requests layout and repaint. If a custom property changes the preferred size, have its setter call `revalidate()`. If it changes only the pixels, call `repaint()`. An effect may call `repaint()` when a component draws from state outside its Swing properties. See [Writing components](CUSTOM-COMPONENTS.md).

<!--- INCLUDE example-SwingInvalidationInComposition-reported\.kt
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- INCLUDE example-SwingInvalidationInComposition-instead\.kt
@Composable
@NonRestartableComposable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingInvalidationInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val title = remember { JLabel() }
val titleContent = remember(title) { movableComponentOf(title) }
titleContent(modifier = modifier)
SideEffect {
    title.text = text
    title.revalidate()
}
```

<!--- KNIT reported/example-SwingInvalidationInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Label(text, modifier = modifier)
```

<!--- KNIT example-SwingInvalidationInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingModifierFactoryExtensionFunction

A modifier factory should extend the chain the caller already built. A standalone factory starts a fresh chain and makes the caller combine it manually. The rule reports a factory that returns a `SwingModifier` and is not an extension on it. Declare an extension and append its behavior to the receiver.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Callers must append this result to any modifier chain they already have.
fun previewOnHoverOrFocus(showPreview: () -> Unit) =
    SwingModifier.onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT reported/example-SwingModifierFactoryExtensionFunction-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit) =
    onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT example-SwingModifierFactoryExtensionFunction-instead.kt -->

</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val primaryAction: SwingModifier get() = SwingModifier.defaultButton().focusTraversalIndex(0)
```

<!--- KNIT reported/example-SwingModifierFactoryExtensionFunction-property-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val SwingModifier.primaryAction: SwingModifier get() = defaultButton().focusTraversalIndex(0)
```

<!--- KNIT example-SwingModifierFactoryExtensionFunction-property-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingModifierFactoryReturnType

Expose the resulting chain as `SwingModifier` so you can change the concrete modifier type without breaking callers. The rule reports a factory whose return type is a non-null subtype more specific than `SwingModifier`. Keep the implementation private and return `SwingModifier`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class PreviewModifier(base: SwingModifier, showPreview: () -> Unit) :
    SwingModifier by base.onHover(onEnter = showPreview).onFocus(onGained = showPreview)

// Returning PreviewModifier makes the concrete modifier type part of the public API.
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit): PreviewModifier =
    PreviewModifier(this, showPreview)
```

<!--- KNIT reported/example-SwingModifierFactoryReturnType-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit): SwingModifier =
    onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT example-SwingModifierFactoryReturnType-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingModifierThen

Calling a modifier factory already appends its elements to the receiver. Passing that result back to the same chain's `then` duplicates the receiver's existing elements in the resulting chain and can install each existing listener twice. The rule reports a factory called on that implicit receiver inside `then`. With type resolution it recognizes imported factories too. Call the factory directly. When you need a separate chain to pass to `then`, start that chain from `SwingModifier`. See [Order and merge](MODIFIERS.md#order-and-merge).

<!--- INCLUDE .*SwingModifierThen-.*
@Composable
fun SaveButton(primary: Boolean, onSave: () -> Unit, onFocus: () -> Unit, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX .*SwingModifierThen-.*
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun SwingModifier.defaultIfPrimary() = if (primary) this then defaultButton() else this

Button("Save", onSave, modifier.onFocus(onGained = onFocus).defaultIfPrimary())
```

<!--- KNIT reported/example-SwingModifierThen-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun SwingModifier.defaultIfPrimary() = if (primary) defaultButton() else this

Button("Save", onSave, modifier.onFocus(onGained = onFocus).defaultIfPrimary())
```

<!--- KNIT example-SwingModifierThen-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingModifierUnreferencedReceiver

A caller expects earlier elements to survive a factory call. If the factory starts from the empty `SwingModifier`, the chain it returns drops earlier elements such as a layout constraint or a listener. The rule reports a modifier factory that starts its chain from `SwingModifier` and leaves out the receiver. Inside a `SwingModifier` extension, calling another builder as `mouseListener(...)` already appends to `this`. See [Writing a modifier builder](MODIFIERS.md#writing-a-builder).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit): SwingModifier =
    // Starting with the empty chain drops listeners and layout data from the receiver.
    SwingModifier.onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT reported/example-SwingModifierUnreferencedReceiver-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun SwingModifier.previewOnHoverOrFocus(showPreview: () -> Unit): SwingModifier =
    this.onHover(onEnter = showPreview).onFocus(onGained = showPreview)
```

<!--- KNIT example-SwingModifierUnreferencedReceiver-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingModifierWithoutDefault

A caller should be able to omit the modifier or supply a chain of their own. With a nonempty parameter default, supplying a modifier also replaces the default chain. The rule checks externally reachable composables for a missing or nonempty `SwingModifier` default. Default to `SwingModifier` and add the component's own behavior after the caller's modifier inside the composable, so a supplied modifier never removes it.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    onEnter: () -> Unit,
    // A supplied modifier replaces this hover handler.
    modifier: SwingModifier = SwingModifier.onHover(onEnter = onEnter),
) {
    Label(text = "Connected", modifier = modifier)
}
```

<!--- KNIT reported/example-SwingModifierWithoutDefault-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    onEnter: () -> Unit,
    modifier: SwingModifier = SwingModifier,
) {
    Label(text = "Connected", modifier = modifier.onHover(onEnter = onEnter))
}
```

<!--- KNIT example-SwingModifierWithoutDefault-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeFactoryReadsDeclaredValue

When state changes, Compose can call the same composable again with different arguments. The composable must update the Swing component to reflect the new value of each parameter that changed. A `SwingNode` or `MenuNode` factory runs only when it creates the widget, so a property set only there keeps its initial value.

Call the widget's setter in the node's `update` block. Use `set(value)` to apply the initial value and each change to the same widget. If the constructor already applied the initial value, use `update(value)` for later changes. See [Updating a value the constructor applied](CUSTOM-COMPONENTS.md#updatevalue------for-what-the-constructor-already-applied). For a property the user can also change, declare the value through its mirror with `declare`. See [Properties the user can also change](COMPONENT-STATE.md#properties-the-user-can-also-change).

For an event callback, pass the current callback to its listener modifier when one exists. If the constructor must keep a callback, have it read the latest one through `rememberUpdatedState` when invoked. Reserve an enclosing `key` for inputs the widget cannot change after construction. Changing the key replaces the widget and discards its local state.

<!--- INCLUDE .*SwingNodeFactoryReadsDeclaredValue.*
class StatusView(text: String = "") : JLabel(text)
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    // Changing text later leaves this view showing its initial value.
    SwingNode(
        factory = { StatusView(text) },
        modifier = modifier,
    )
}
```

<!--- KNIT reported/example-SwingNodeFactoryReadsDeclaredValue-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    SwingNode(
        factory = { StatusView() },
        modifier = modifier,
        update = { set(text) { this.text = it } },
    )
}
```

<!--- KNIT example-SwingNodeFactoryReadsDeclaredValue-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeFactoryReusesComponent

Create a fresh component each time a `SwingNode` or `MenuNode` factory runs. A Swing component can have only one parent. Reusing a component after a node is recreated can also carry widget state into the new node. The rebuilt node can receive a component that the old node still controls. The rule reports direct references returned by factory lambdas when the component is declared outside the lambda. The rule also reports when a container built in the factory adds an outside component by reference, such as a variable, a property or `this`. `Container.add` moves the component out of its previous parent, so the earlier node loses that child. The rule also reports assigning a component built in the factory to an outside variable or property when the assigned value is a name or `this`. After release, an outside reference can still point to the old widget. A helper that creates a fresh component on each call is safe. To show a component that the caller builds and keeps, use `movableComponentOf`, the component counterpart of `movableContentOf`: it moves the component between places without creating it again. See [Showing a component the caller owns](CUSTOM-COMPONENTS.md#showing-a-component-the-caller-owns). If the parent already owns the part you want to configure, use `ExistingSwingNode`. See [Configuring a component its parent owns](CUSTOM-COMPONENTS.md#configuring-a-component-its-parent-owns).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

<!--- INCLUDE
class BadgeView : JComponent()
-->

```kotlin
private val statusBadge = BadgeView()

@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier) {
    // Two nodes can try to attach this same badge to different parents.
    SwingNode(factory = { statusBadge }, modifier = modifier)
}
```

<!--- KNIT reported/example-SwingNodeFactoryReusesComponent-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

<!--- INCLUDE
class BadgeView : JComponent()
-->

```kotlin
@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier) {
    SwingNode(factory = { BadgeView() }, modifier = modifier)
}
```

<!--- KNIT example-SwingNodeFactoryReusesComponent-instead.kt -->

</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

<!--- INCLUDE
class FrameView : JComponent() {
    init { layout = BorderLayout() }
}
-->

```kotlin
class Editor(private val editor: JTextArea) {
    @Composable
    fun Frame(modifier: SwingModifier = SwingModifier) {
        // Each new node moves the caller's editor into its own view.
        SwingNode(factory = { FrameView().apply { add(editor, BorderLayout.CENTER) } }, modifier = modifier)
    }
}
```

<!--- KNIT reported/example-SwingNodeFactoryReusesComponent-adds-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class Editor(editor: JTextArea) {
    private val movableEditor = movableComponentOf(editor)

    @Composable
    fun Frame(modifier: SwingModifier = SwingModifier) {
        Panel(PanelLayout.Border(), modifier = modifier) { movableEditor() }
    }
}
```

<!--- KNIT example-SwingNodeFactoryReusesComponent-adds-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeMixedWithContent

A composable that calls `SwingNode`, `MenuNode` or `ExistingSwingNode` should emit nothing else. The rule reports another component emitted by the same wrapper, including a surrounding layout, a sibling or an alternative branch. A content slot invoked alongside the node also counts. A container can declare its children inside the node's own content block. Placing a raw Swing widget directly in a layout leaves the widget's own layout, state, and listeners outside the composable API. A dedicated wrapper gives callers a modifier that targets the widget itself. Use the library's composable when it already wraps the widget. When you implement a new wrapper, give it responsibility for creating and updating one widget, and let a layout arrange the widget composables.

<!--- INCLUDE .*SwingNodeMixedWithContent.*
class MySwingComponent : JComponent()
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun MyPanel(modifier: SwingModifier = SwingModifier) {
    Panel(modifier) {
        SwingNode(factory = { MySwingComponent() })
    }
}
```

<!--- KNIT reported/example-SwingNodeMixedWithContent-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
private fun MyComponent(modifier: SwingModifier = SwingModifier) {
    SwingNode(factory = { MySwingComponent() }, modifier = modifier)
}

@Composable
fun MyPanel(modifier: SwingModifier = SwingModifier) {
    Panel(modifier) {
        MyComponent()
    }
}
```

<!--- KNIT example-SwingNodeMixedWithContent-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeUpdateConditionalCall

When state changes, Compose can call the composable again with different arguments. To apply every changed parameter to the right property, keep `set`, `update`, and `declare` in the same order on every pass. If a call disappears, the next call can compare its input against the previous value for a different property. If the values compare equal, the updater skips a required write.

The rule reports updater calls that a branch, loop, or early return can skip. Use direct statements in the node's `update` block and put the condition into the value each call receives. When a property can be cleared, pass its empty or null value through the same updater call.

<!--- INCLUDE example-SwingNodeUpdateConditionalCall-(?:reported|instead)\.kt
// Stands for a library's own status widget.
class StatusView : JLabel()

@Composable
fun StatusBanner(message: String, details: String?, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingNodeUpdateConditionalCall-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        // Skipping this call can leave the old text on screen.
        if (details != null) set(details) { toolTipText = it }
        set(message) { text = it }
    },
)
```

<!--- KNIT reported/example-SwingNodeUpdateConditionalCall-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        // Clearing the tooltip keeps the text update in the same position.
        set(details) { toolTipText = it }
        set(message) { text = it }
    },
)
```

<!--- KNIT example-SwingNodeUpdateConditionalCall-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeUpdateIgnoresValue

A composable is a function of its parameters and the snapshot state it reads. When one of them changes, Compose calls it again, and each `set` block in a node's `update` applies its value to the component when that value differs from the one before. A block that never reads its value uses the value only to say that something changed, and takes what it shows from somewhere else. The component then depends on input that goes around Compose, and is right only while the signal and that input change together. Pass `set` the value the component shows and apply it in the block. Work that cannot take a value reads the state where it runs, so the snapshot system records the read. See [Writing components](CUSTOM-COMPONENTS.md).

<!--- INCLUDE example-SwingNodeUpdateIgnoresValue-reported\.kt
class StatusModel {
    var status by mutableStateOf("")
}

// Stands for a library's own status widget.
class StatusView : JLabel()

@Composable
fun StatusBanner(model: StatusModel, revision: Int, modifier: SwingModifier = SwingModifier) {
-->

<!--- INCLUDE example-SwingNodeUpdateIgnoresValue-instead\.kt
class StatusModel {
    var status by mutableStateOf("")
}

// Stands for a library's own status widget.
class StatusView : JLabel()

@Composable
fun StatusBanner(model: StatusModel, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingNodeUpdateIgnoresValue-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        // The revision only says that the status changed.
        set(revision) { text = model.status }
    },
)
```

<!--- KNIT reported/example-SwingNodeUpdateIgnoresValue-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        set(model.status) { text = it }
    },
)
```

<!--- KNIT example-SwingNodeUpdateIgnoresValue-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeUpdateRepeatsInvalidation

The rule reports extra `revalidate`, `invalidate` or `repaint` calls in a node updater when the setters in that block already request the same work. Changing a `JComponent`'s font requests both layout and repaint. Changing a `JTextField`'s column count only invalidates the field, so keep the `revalidate()` call that schedules layout. See [Updating a value the constructor applied](CUSTOM-COMPONENTS.md#updatevalue------for-what-the-constructor-already-applied).

<!--- INCLUDE example-SwingNodeUpdateRepeatsInvalidation-(?:reported|instead)\.kt
class StatusView : JComponent()

@Composable
fun StatusBanner(textFont: Font, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingNodeUpdateRepeatsInvalidation-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        set(textFont) {
            font = it
            // The font setter already requests layout.
            revalidate()
        }
    },
)
```

<!--- KNIT reported/example-SwingNodeUpdateRepeatsInvalidation-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SwingNode(
    factory = { StatusView() },
    modifier = modifier,
    update = {
        set(textFont) {
            font = it
        }
    },
)
```

<!--- KNIT example-SwingNodeUpdateRepeatsInvalidation-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeUpdateStoresCallback

A composable receives state from its caller and reports user events back through callbacks. Recomposition can supply a new callback while the same Swing component stays on screen. The rule reports a callback assigned in a node updater and read by a listener the component registers on itself at construction. Swing components publish events to registered listeners. Subscribe to those events from the composable with a listener modifier. It calls the latest callback and removes the listener on detach. See [Attaching a listener](MODIFIERS.md#attaching-a-listener).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
private class ClickAreaPeer : JComponent() {
    var onClick: () -> Unit = {}

    override fun getPreferredSize() = Dimension(120, 40)

    // This listener can still call onClick after the component leaves the composition.
    init {
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                onClick()
            }
        })
    }
}

@Composable
fun ClickArea(onClick: () -> Unit, modifier: SwingModifier = SwingModifier) {
    SwingNode(factory = { ClickAreaPeer() }, modifier = modifier, update = { set(onClick) { this.onClick = it } })
}
```

<!--- KNIT reported/example-SwingNodeUpdateStoresCallback-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
private class ClickAreaPeer : JComponent() {
    override fun getPreferredSize() = Dimension(120, 40)
}

@Composable
fun ClickArea(onClick: () -> Unit, modifier: SwingModifier = SwingModifier) {
    SwingNode(factory = { ClickAreaPeer() }, modifier = modifier.mouseListener(onMouseClicked = { onClick() }))
}
```

<!--- KNIT example-SwingNodeUpdateStoresCallback-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeUpdateWritesComponentPart

The rule reports node updates that write to children built by the Swing container in source. With only the container in the composition, `update` must set child values by hand, and Compose test tags can target only the container. Declare ordinary children as composables in a library container so the composition updates and releases each child, and each child can receive its own modifier and style. When wrapping an existing Swing widget that owns its internal children, update it through the widget's API and let it manage those children. See [What the composition owns](CUSTOM-COMPONENTS.md#what-the-composition-owns).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    SwingNode(
        factory = { StatusPanel() },
        modifier = modifier,
        update = {
            // The message label has no composition node.
            set(text) { messageLabel.text = it }
        },
    )
}

private class StatusPanel : JPanel() {
    val messageLabel = JLabel()

    init {
        add(JLabel("Sync status"))
        add(messageLabel)
    }
}
```

<!--- KNIT reported/example-SwingNodeUpdateWritesComponentPart-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    Panel(modifier = modifier) {
        Label("Sync status")
        Label(text)
    }
}
```

<!--- KNIT example-SwingNodeUpdateWritesComponentPart-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingStyleWithoutDefault

Callers should be able to omit the style and still get the component's own appearance. A nonempty parameter default disappears as soon as a caller supplies an unrelated property such as a font. The rule checks externally reachable composables for a missing or nonempty `SwingStyle` default. Use the empty `SwingStyle` for the parameter and combine the component's own style before the caller's. The caller then overrides the properties they set. See [Reusing a style](STYLES.md#reusing-a-style).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    modifier: SwingModifier = SwingModifier,
    // Supplying a style that only sets the font also drops the blue foreground.
    style: SwingStyle<LabelStyleScope> = SwingStyle { foreground(Color.BLUE) },
) {
    Label(text = "Connected", modifier = modifier, style = style)
}
```

<!--- KNIT reported/example-SwingStyleWithoutDefault-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<LabelStyleScope> = SwingStyle,
) {
    Label(text = "Connected", modifier = modifier, style = connectionStyle then style)
}

private val connectionStyle = SwingStyle<LabelStyleScope> { foreground(Color.BLUE) }
```

<!--- KNIT example-SwingStyleWithoutDefault-instead.kt -->

</td></tr>
</tbody>
</table>

### SynchronousRecursiveValidation

Request layout where the change happens. When a custom Swing component changes its preferred size, it calls `revalidate()` on itself. When code adds or removes children, it calls `revalidate()` on their container. Swing can then combine pending changes in its next layout pass.

When a state change leaves the layout stale, walking the tree can hide the missing request and spend time on unchanged components on the event dispatch thread. Fix the request at the point of change. The rule reports walks that call `invalidate()`, `revalidate()`, `validate()` or `doLayout()` on visited components. It also reports configured subtree validation helpers and direct calls to `validateTree()`, apart from `super.validateTree()` in an override. In Compose, declare the UI from state. A wrapper applies changed inputs through the Swing widget's setters in its node updater. See [Writing components](CUSTOM-COMPONENTS.md).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun replaceContent(panel: JPanel, content: Component) {
    panel.removeAll()
    panel.add(content)
    invalidateTree(panel)
}

private fun invalidateTree(component: Component) {
    component.invalidate()
    if (component is Container) {
        for (child in component.components) {
            invalidateTree(child)
        }
    }
}
```

<!--- KNIT reported/example-SynchronousRecursiveValidation-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun replaceContent(panel: JPanel, content: Component) {
    panel.removeAll()
    panel.add(content)
    panel.revalidate()
}
```

<!--- KNIT example-SynchronousRecursiveValidation-instead.kt -->

</td></tr>
</tbody>
</table>

### ThrowawayComponent

A component built only to read something from it, such as a default color or font metrics, answers for a component nobody shows. Its look-and-feel defaults are those installed when it was built, not those of the component they are applied to, and a look-and-feel change never reaches it. Its font metrics use a default rendering context, not that of the component that is shown. In a composable it is also built again on every recomposition unless remembered. For a default, leave the property undeclared: the component keeps what its look and feel installs and follows a look-and-feel change. For metrics or a size, measure in layout, from the component that is placed. See [A layout of your own](CUSTOM-CONTAINERS.md#a-layout-of-your-own).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(connected: Boolean, modifier: SwingModifier = SwingModifier) {
    // A label nobody shows, built again on every recomposition.
    val color = JLabel().foreground
    Label(
        text = if (connected) "Connected" else "Offline",
        modifier = modifier,
        style = { foreground(if (connected) color else Color.RED) },
    )
}
```

<!--- KNIT reported/example-ThrowawayComponent-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(connected: Boolean, modifier: SwingModifier = SwingModifier) {
    // Connected, the label keeps the foreground its look and feel installs.
    Label(
        text = if (connected) "Connected" else "Offline",
        modifier = modifier,
        style = if (connected) SwingStyle else offlineStyle,
    )
}

private val offlineStyle = SwingStyle<LabelStyleScope> { foreground(Color.RED) }
```

<!--- KNIT example-ThrowawayComponent-instead.kt -->

</td></tr>
</tbody>
</table>

### ValidateRootOverride

`Container.isValidateRoot` promises that a change inside a validate root does not affect the layout of its parent. `JScrollPane`, `JRootPane` and `JTextField` are validate roots because they absorb the change themselves. An override that turns a validate root off lets revalidation reach the next validate root above it, often the window's root pane, so a change inside can lay out all of those ancestors. An override that turns one on stops revalidation before it reaches the host whose size depends on it, so a size change no longer reaches the parent through layout, and code then has to carry it by hand. Let layout carry the size: the parent sizes its child, and a container that must follow its content asks for it during its own validation.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class ContentHost : JPanel(BorderLayout()) {
    // A size change inside stops here and never reaches the parent.
    override fun isValidateRoot(): Boolean = true
}
```

<!--- KNIT reported/example-ValidateRootOverride-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class ContentHost : JPanel(BorderLayout())
```

<!--- KNIT example-ValidateRootOverride-instead.kt -->

</td></tr>
</tbody>
</table>

### WorkScheduledDuringComposition

The rule reports posting work with `SwingUtilities.invokeLater` or `EventQueue.invokeLater`, starting a Swing timer, and calls to schedulers listed in `additionalReportedFunctions` during composition. Compose can run the body again or discard a pass before applying its changes. An event already on the queue can therefore run for a UI change that never took effect, and recomposition can enqueue it again.

Start work tied to the composable in an effect keyed on the inputs that should restart it. For a timer, use `DisposableEffect` to start it and stop it in `onDispose`. Schedule work triggered by user input from the event handler.

<!--- INCLUDE example-WorkScheduledDuringComposition-(?:reported|instead)\.kt
@Composable
fun Clock(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-WorkScheduledDuringComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
var seconds by remember { mutableIntStateOf(0) }
// Every pass of the composition starts another timer.
Timer(1000) { seconds++ }.start()
Label("$seconds s", modifier = modifier)
```

<!--- KNIT reported/example-WorkScheduledDuringComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
var seconds by remember { mutableIntStateOf(0) }
DisposableEffect(Unit) {
    val timer = Timer(1000) { seconds++ }
    timer.start()
    onDispose { timer.stop() }
}
Label("$seconds s", modifier = modifier)
```

<!--- KNIT example-WorkScheduledDuringComposition-instead.kt -->

</td></tr>
</tbody>
</table>

## Compose Swing UI foundation rules

Rule-set ID `compose-swing-foundation`.

### ComponentBoundCallInDrawScope

Drawing should update when the data it displays changes. Compose observes snapshot state read during drawing. A Swing image can finish loading or advance to its next frame while the `Image` instance stays the same. Use `DrawScope.drawImage` so those updates request a repaint of the surface displaying the image. A `BufferedImage` or `VolatileImage` needs no image observer.

Icons, borders, UI delegates and text drawing can also depend on the appearance of the component being drawn. Use the scope's `drawIcon` or `drawText` where applicable. A draw modifier node can pass its own `component` to a Swing API that needs it.

<!--- INCLUDE example-ComponentBoundCallInDrawScope-(?:reported|instead)\.kt
@Composable
fun Avatar(image: Image, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ComponentBoundCallInDrawScope-(?:reported|instead)\.kt
}
-->

<!--- INCLUDE example-ComponentBoundCallInDrawScope-icon-(?:reported|instead)\.kt
@Composable
fun StatusGlyph(icon: Icon, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-ComponentBoundCallInDrawScope-icon-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
Canvas(modifier = modifier) {
    // The image does not redraw when it finishes loading or advances to the next frame.
    graphics.drawImage(image, 0, 0, width, height, null)
}
```

<!--- KNIT reported/example-ComponentBoundCallInDrawScope-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Canvas(modifier = modifier) {
    drawImage(image, 0f, 0f, width.toFloat(), height.toFloat())
}
```

<!--- KNIT example-ComponentBoundCallInDrawScope-instead.kt -->

</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
Canvas(modifier = modifier) {
    // The icon gets no component, so it cannot ask for its next frame.
    icon.paintIcon(null, graphics, (width - icon.iconWidth) / 2, (height - icon.iconHeight) / 2)
}
```

<!--- KNIT reported/example-ComponentBoundCallInDrawScope-icon-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Canvas(modifier = modifier) {
    drawIcon(icon, (width - icon.iconWidth) / 2, (height - icon.iconHeight) / 2)
}
```

<!--- KNIT example-ComponentBoundCallInDrawScope-icon-instead.kt -->

</td></tr>
</tbody>
</table>

### PreferFoundationLayout

In a module that uses Compose, the rule suggests a Foundation layout for a direct implementation of `LayoutManager` or `LayoutManager2`. A `Row`, `Column` or `Box` lets callers declare each child's placement alongside its content. Use `Layout` with a measure policy for a custom arrangement. When snapshot state changes, `Layout` remeasures if the policy read that state during measurement, or repeats placement if it read the state only while placing children. See [A layout of your own](CUSTOM-CONTAINERS.md#a-layout-of-your-own).

The rule also reports a `getPreferredSize`, `getMinimumSize` or `getMaximumSize` override that reads the component's own `width`, `height`, `size`, `bounds`, `x` or `y`. Those bounds come from an earlier layout pass, so the answer follows the previous pass and the layout may need another pass to settle. Size the content with `Layout` and a measure policy, or an existing Foundation layout. The rule allows `Constrainable` components, which can measure at the extent the parent offers.

<!--- INCLUDE example-PreferFoundationLayout-instead\.kt
@Composable
fun Stack(modifier: SwingModifier = SwingModifier, content: @Composable ColumnScope.() -> Unit) {
-->

<!--- INCLUDE example-PreferFoundationLayout-size-getter-instead\.kt
@Composable
fun ConstrainedScope.Banner(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-PreferFoundationLayout-(?:size-getter-)?instead\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
interface StackLayoutManager : LayoutManager
```

<!--- KNIT reported/example-PreferFoundationLayout-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Column(modifier = modifier, content = content)
```

<!--- KNIT example-PreferFoundationLayout-instead.kt -->

</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class Banner : JLabel("Banner") {
    override fun getPreferredSize() = Dimension(width, width * 9 / 16)
}
```

<!--- KNIT reported/example-PreferFoundationLayout-size-getter-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Label("Banner", modifier = modifier.aspectRatio(16f / 9f))
```

<!--- KNIT example-PreferFoundationLayout-size-getter-instead.kt -->

</td></tr>
</tbody>
</table>

### PreferCanvasDrawing

Use `Canvas` for a component whose purpose is custom drawing. Its draw scope starts inside the border and participates in the Foundation decoration order. Reading snapshot state in the `Canvas` draw block makes the canvas repaint when that state changes, while a plain Swing component that reads it in `paintComponent` must arrange its own repaint. A Swing `paintComponent(Graphics)` override receives the component's full drawing area, including its insets. The rule reports such custom drawing in a component built by `SwingNode` or `MenuNode`. Keep a custom widget that needs its own look-and-feel delegate. For drawing around existing content, use `drawBehind` or `drawWithContent` on a component that implements `Decoratable`, such as `Box`. See [Drawing with `Canvas` and `DrawScope`](FOUNDATION.md#drawing-with-canvas-and-drawscope).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
private class Dot : JComponent() {
    override fun paintComponent(graphics: Graphics) {
        graphics.color = Color.BLUE
        graphics.fillOval(0, 0, width, height)
    }
}

@Composable
fun BlueDot(modifier: SwingModifier = SwingModifier) {
    // The component draws itself, outside the library's drawing order.
    SwingNode(factory = { Dot() }, modifier = modifier)
}
```

<!--- KNIT reported/example-PreferCanvasDrawing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun BlueDot(modifier: SwingModifier = SwingModifier) {
    // The drawing runs inside the component's border and the decoration order.
    Canvas(modifier = modifier) {
        drawOval(Color.BLUE)
    }
}
```

<!--- KNIT example-PreferCanvasDrawing-instead.kt -->

</td></tr>
</tbody>
</table>

## Compose Swing UI component rules

Rule-set ID `compose-swing-components`.

### PreferComposableCells

For a custom cell, declare the display content on the list, combo box, table or tree. The cell scope supplies selection and focus state. Swing reuses the renderer to paint different items, so a composable cell is display-only and its remembered state does not belong to an individual row. The rule reports Swing cell renderer declarations and direct renderer installation. To keep an existing list or combo box renderer, pass it through `SwingModifier.listItemRenderer`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class NameRenderer : DefaultListCellRenderer() {
    override fun setText(text: String?) = super.setText(text?.uppercase())
}

@Composable
fun Names(names: ListModel<String>, modifier: SwingModifier = SwingModifier) {
    // The list uses the Swing renderer supplied by the factory.
    ListBox(factory = { JList<String>().apply { cellRenderer = NameRenderer() } }, model = names, state = null, modifier = modifier)
}
```

<!--- KNIT reported/example-PreferComposableCells-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun Names(names: ListModel<String>, modifier: SwingModifier = SwingModifier) {
    ListBox(model = names, modifier = modifier, itemContent = { Label(it.uppercase()) })
}
```

<!--- KNIT example-PreferComposableCells-instead.kt -->

</td></tr>
</tbody>
</table>

### RevealApiBypassed

Pass the same state holder to the widget and to code that reveals an item. Call `revealIndex`, `revealRow` or `revealPath` after the widget has received the data. A list must already contain the requested index. A table translates a model row to its sorted view position and returns `false` for a filtered row. A bound scroll pane can accept a `revealRect` request before it has content. The rule reports direct Swing reveal calls on lists, tables, trees and viewports in composable code or effects, and direct writes to a viewport's scroll position. Use `scroll { scrollTo(x, y) }` for a position and `revealRect` for a region.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class Inbox(private val list: JList<String>) {
    @Composable
    fun RevealNewest(newest: Int) {
        SideEffect(newest) { list.ensureIndexIsVisible(newest) }
    }
}
```

<!--- KNIT reported/example-RevealApiBypassed-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class Inbox(private val state: ListState) {
    @Composable
    fun RevealNewest(newest: Int) {
        SideEffect(newest) { state.revealIndex(newest) }
    }
}
```

<!--- KNIT example-RevealApiBypassed-instead.kt -->

</td></tr>
</tbody>
</table>

### SwingNodeFactoryBuildsWrappedComponent

The library has a composable for the JDK components it wraps. A `SwingNode` or `MenuNode` factory that builds one of them itself lacks the composable's style kind. Call the composable named in the report. `ScrollPane`, `ListBox`, `Table`, `Tree`, and the state forms of `TextField`, `TextArea` and `PasswordField`, accept a `factory` when you need a subclass.

<!--- INCLUDE example-SwingNodeFactoryBuildsWrappedComponent-reported\.kt
@Composable
fun SaveStatus(text: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- INCLUDE example-SwingNodeFactoryBuildsWrappedComponent-instead\.kt
@Composable
@NonRestartableComposable
fun SaveStatus(text: String, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-SwingNodeFactoryBuildsWrappedComponent-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The library already has a composable for JLabel.
SwingNode(factory = { JLabel() }, modifier = modifier, update = { set(text) { this.text = it } })
```

<!--- KNIT reported/example-SwingNodeFactoryBuildsWrappedComponent-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
Label(text, modifier = modifier)
```

<!--- KNIT example-SwingNodeFactoryBuildsWrappedComponent-instead.kt -->

</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Stands for a library's own audit table.
private class AuditTable : JTable()

@Composable
fun AuditLog(modifier: SwingModifier = SwingModifier) {
    // The library already has a composable for JTable, and it takes a factory for a subclass.
    SwingNode(factory = { AuditTable() }, modifier = modifier)
}
```

<!--- KNIT reported/example-SwingNodeFactoryBuildsWrappedComponent-subclass-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Stands for a library's own audit table.
private class AuditTable : JTable()

@Composable
fun AuditLog(modifier: SwingModifier = SwingModifier) {
    Table(factory = { AuditTable() }, rows = emptyList<String>(), columns = {}, state = null, modifier = modifier)
}
```

<!--- KNIT example-SwingNodeFactoryBuildsWrappedComponent-subclass-instead.kt -->

</td></tr>
</tbody>
</table>

### UnheldColumnComparator

Giving a sorted column a different comparator instance makes the table sort its rows again. The rule flags comparators built inline and calls that may return a new comparator. Hold one instance in a top-level or member value. If the ordering depends on a changing option, use `remember` keyed on that option so the table sorts again when the order changes.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusTable(rows: SnapshotStateList<String>, modifier: SwingModifier = SwingModifier) {
    Table(rows = rows.toList(), columns = {
        // A fresh comparator can sort the rows again.
        column("Status", value = { it }, comparator = compareBy<Any?> { it.toString() })
    }, modifier = modifier, sortable = true)
}
```

<!--- KNIT reported/example-UnheldColumnComparator-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
private val statusOrder: Comparator<Any?> = compareBy<Any?> { it.toString() }

@Composable
fun StatusTable(rows: SnapshotStateList<String>, modifier: SwingModifier = SwingModifier) {
    Table(rows = rows.toList(), columns = {
        column("Status", value = { it }, comparator = statusOrder)
    }, modifier = modifier, sortable = true)
}
```

<!--- KNIT example-UnheldColumnComparator-instead.kt -->

</td></tr>
</tbody>
</table>

## Compose Swing UI animation rules

Rule-set ID `compose-swing-animation`.

### UnusedAnimatedContentTargetState

The `content` lambda of `AnimatedContent` and `Crossfade` is a lookup from a state to the content for that state. During a transition, the outgoing and incoming content both need their own state. Reading the outer target can make outgoing content display the incoming state. An `AnimatedContent` key that ignores the state can also treat distinct states as the same content and skip the transition. The rule reports a content or content key lambda that ignores its state parameter. Use the parameter to render the content and compute its key.

<!--- INCLUDE example-UnusedAnimatedContentTargetState-(?:reported|instead)\.kt
enum class SyncState(val text: String) {
    Idle("Up to date"),
    Syncing("Syncing..."),
}

@Composable
fun StatusBanner(state: SyncState, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-UnusedAnimatedContentTargetState-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The outgoing label also reads the new state.
AnimatedContent(state, modifier = modifier) { Label(state.text) }
```

<!--- KNIT reported/example-UnusedAnimatedContentTargetState-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
AnimatedContent(state, modifier = modifier) { Label(it.text) }
```

<!--- KNIT example-UnusedAnimatedContentTargetState-instead.kt -->

</td></tr>
</tbody>
</table>

### UnusedTransitionTargetState

A transition asks its value lambda what value belongs to each state, including states other than the current one, as when it seeks or previews an animation. Capturing the outer target can give both endpoints the same value. The rule reports a transition value lambda that ignores its state parameter. Map that parameter to the value. Keep constant values outside the transition.

<!--- INCLUDE example-UnusedTransitionTargetState-(?:reported|instead)\.kt
@Composable
fun statusOpacity(visible: Boolean): State<Float> {
-->

<!--- SUFFIX example-UnusedTransitionTargetState-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val transition = updateTransition(visible)
// Both ends of the transition read the same visibility.
return transition.animateFloat { if (visible) 1f else 0f }
```

<!--- KNIT reported/example-UnusedTransitionTargetState-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val transition = updateTransition(visible)
return transition.animateFloat { if (it) 1f else 0f }
```

<!--- KNIT example-UnusedTransitionTargetState-instead.kt -->

</td></tr>
</tbody>
</table>

## Compose runtime rules

Rule-set ID `compose-runtime`.

### AutoboxingStateValueProperty

Reports access through the generic `value` property on specialized state such as `IntState`. On the JVM, that access boxes the primitive even though the state stores it unboxed. Keep the specialized type at the call site and read or write its primitive property, such as `intValue`. Property delegation with `by` also uses the specialized accessor when the delegate has that type.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun hasUnread(count: IntState) = count.value > 0
```

<!--- KNIT reported/example-AutoboxingStateValueProperty-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun hasUnread(count: IntState) = count.intValue > 0
```

<!--- KNIT example-AutoboxingStateValueProperty-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableAnnotationNaming

Mark a custom composable target annotation with a name ending in `Composable`. A target identifies the kind of tree a composable can emit into. For example, `@SwingComposable` marks component content and `@SwingMenuComposable` marks menu content. The suffix makes that role visible at the use site. The rule reports a `@ComposableTargetMarker` annotation without that suffix.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@ComposableTargetMarker(description = "Status Banner")
// At the use site, @StatusBanner can look like a component annotation.
annotation class StatusBanner
```

<!--- KNIT reported/example-ComposableAnnotationNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@ComposableTargetMarker(description = "Status Banner")
annotation class StatusBannerComposable
```

<!--- KNIT example-ComposableAnnotationNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableLambdaParameterNaming

Name a sole composable slot with no value parameters `content` in a `Unit` composable. The shared name makes the main slot recognizable at a named call site. This check is off by default.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x23F8;&#xFE0F; No</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier, details: @Composable () -> Unit) {
    Column(modifier) {
        Label("Sync status")
        details()
    }
}
```

<!--- KNIT reported/example-ComposableLambdaParameterNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// A named call reads as StatusBanner(content = { ... }).
@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier, content: @Composable () -> Unit) {
    Column(modifier) {
        Label("Sync status")
        content()
    }
}
```

<!--- KNIT example-ComposableLambdaParameterNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableLambdaParameterPosition

Put the sole composable slot last in a `Unit` composable. That lets callers write the child declarations in a trailing lambda so they can read the layout in the order it appears. This check is off by default.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x23F8;&#xFE0F; No</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    status: @Composable (String) -> Unit,
    modifier: SwingModifier = SwingModifier,
    message: String = "Saved",
) {
    Panel(modifier = modifier) {
        status(message)
    }
}
```

<!--- KNIT reported/example-ComposableLambdaParameterPosition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Callers can write StatusBanner(message = "Ready") { Label(it) }.
@Composable
fun StatusBanner(
    modifier: SwingModifier = SwingModifier,
    message: String = "Saved",
    status: @Composable (String) -> Unit,
) {
    Panel(modifier = modifier) {
        status(message)
    }
}
```

<!--- KNIT example-ComposableLambdaParameterPosition-instead.kt -->

</td></tr>
</tbody>
</table>

### ComposableNaming

Start names of `Unit` composables with an uppercase letter. A `Unit` composable is content or an effect that enters the composition when the caller's control flow reaches it and leaves when it no longer does. That gives it an identity and a lifecycle. Start names of value-returning composables with a lowercase letter so the call reads as a computation: a capitalized name reads like a constructor call and hides that the function may remember its result or read a `CompositionLocal`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun RememberCount() = remember { mutableIntStateOf(0) }
```

<!--- KNIT reported/example-ComposableNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun rememberCount() = remember { mutableIntStateOf(0) }
```

<!--- KNIT example-ComposableNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### CompositionLocalAllowlist

A `CompositionLocal` lets an ancestor supply a value that any descendant may need, such as the window hosting the composition. Intermediate composables can pass their content through without taking that value as a parameter. A composable's signature does not show that it reads the local. To find the value it sees, follow its ancestors to the nearest provider. If only a few children need a value, pass it to them directly. If they need to ask their caller to do something, pass a callback.

The rule reports declarations whose names are absent from `allowedCompositionLocals`. Add a name when the value belongs to the subtree and has a useful default for callers, previews and tests. If there is no sensible default, the ancestor that owns the subtree must reliably install a provider wherever that content can run.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
private val LocalStatusText = compositionLocalOf { "" }

@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier) {
    Label("Status: ${LocalStatusText.current}", modifier = modifier)
}
```

<!--- KNIT reported/example-CompositionLocalAllowlist-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    Label("Status: $text", modifier = modifier)
}
```

<!--- KNIT example-CompositionLocalAllowlist-instead.kt -->

</td></tr>
</tbody>
</table>

### CompositionLocalNaming

Start a composition local's name with `Local` and name the value it provides. The prefix makes reads from an enclosing provider recognizable at the call site.

<!--- INCLUDE example-CompositionLocalNaming-(?:reported|instead)\.kt
class WindowContext(window: ProvidableCompositionLocal<Window?>) {
-->

<!--- SUFFIX example-CompositionLocalNaming-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val CurrentWindow: CompositionLocal<Window?> = window
```

<!--- KNIT reported/example-CompositionLocalNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val LocalWindow: CompositionLocal<Window?> = window
```

<!--- KNIT example-CompositionLocalNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### ComputedStateNeverEqualPolicy

`computedStateOf` only invalidates its readers when the result of its calculation changes according to its `policy`. With `neverEqualPolicy()` no two results are equal, so every change in the state the calculation reads invalidates the readers, which defeats the skipping `computedStateOf` provides. The rule checks the whole file, because `computedStateOf` is also used in state holder classes. It matches by name, so a policy passed through a variable is not reported.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Recomposes on every scroll change.
val showScrollToTop by remember {
    computedStateOf(neverEqualPolicy()) { listState.firstVisibleItemIndex > 0 }
}
```

<!--- CLEAR -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Recomposes only when the result changes.
val showScrollToTop by remember {
    computedStateOf { listState.firstVisibleItemIndex > 0 }
}
```

<!--- CLEAR -->

</td></tr>
</tbody>
</table>

### ComputedStateWrite

The calculation of `computedStateOf` runs in a read-only snapshot, so writing to any state in it throws an `IllegalStateException` when the value is read. `derivedStateOf` allows such writes, so code migrated from it compiles and then crashes at runtime. The rule needs the Analysis API and reports direct writes in the calculation: assignments and increments of a state value or of a property delegated to state, including inside lambdas that run eagerly such as `forEach`. A write in a function the calculation calls, such as a helper or `SnapshotStateList.add`, is not reported.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Throws when the value is read.
var calculations by remember { mutableIntStateOf(0) }
val showScrollToTop by remember {
    computedStateOf {
        calculations++
        listState.firstVisibleItemIndex > 0
    }
}
```

<!--- CLEAR -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// The calculation only reads state.
val showScrollToTop by remember {
    computedStateOf { listState.firstVisibleItemIndex > 0 }
}
```

<!--- CLEAR -->

</td></tr>
</tbody>
</table>

### ContentSlotReused

Separate calls to `content()` have separate remembered state, because remembered state belongs to the call site. Moving a slot between distinct call sites disposes its remembered state at the old site and creates fresh state at the new one. A composable that accepts a slot keeps it composed for as long as it shows it. The rule reports repeated calls to the content slot. When only placement changes, a custom `Layout` can measure and place the child differently while keeping a single slot invocation. When the parent layout changes, remember a movable slot. Pass the current content lambda to the movable slot so it can also display updated content.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun SearchPanel(compact: Boolean, modifier: SwingModifier = SwingModifier, content: @Composable () -> Unit) {
    if (compact) {
        Column(modifier) {
            Label("Search")
            content()
        }
    } else {
        Row(modifier) {
            Label("Search")
            content()
        }
    }
}
```

<!--- KNIT reported/example-ContentSlotReused-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun SearchPanel(compact: Boolean, modifier: SwingModifier = SwingModifier, content: @Composable () -> Unit) {
    // The slot's remembered state moves with its content.
    val movableSlot = remember { movableContentOf<@Composable () -> Unit> { slot -> slot() } }
    if (compact) {
        Column(modifier) {
            Label("Search")
            movableSlot(content)
        }
    } else {
        Row(modifier) {
            Label("Search")
            movableSlot(content)
        }
    }
}
```

<!--- KNIT example-ContentSlotReused-instead.kt -->

</td></tr>
</tbody>
</table>

### ContentTrailingLambda

Put the main content slot last so callers can write children in a trailing lambda after the component arguments. When there are several slots, give the secondary slots descriptive names and leave the trailing position for the main content. The rule reports a composable lambda named `content` followed by another parameter.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(
    content: @Composable () -> Unit,
    modifier: SwingModifier = SwingModifier,
    footer: @Composable () -> Unit,
) {
    Column(modifier) {
        content()
        footer()
    }
}
```

<!--- KNIT reported/example-ContentTrailingLambda-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
// Callers can write StatusBanner(footer = { Label("Saved") }) { ... }.
fun StatusBanner(
    footer: @Composable () -> Unit,
    modifier: SwingModifier = SwingModifier,
    content: @Composable () -> Unit,
) {
    Column(modifier) {
        content()
        footer()
    }
}
```

<!--- KNIT example-ContentTrailingLambda-instead.kt -->

</td></tr>
</tbody>
</table>

### CoroutineCreationDuringComposition

A composable describes the UI for its current inputs. Its body should be free of side effects because Compose can repeat it or discard the result. Calling `launch`, `async`, or `launchIn` in the body starts work even if that pass never applies. If the body runs again, two coroutines can write to the same state.

Start work tied to the composable in `LaunchedEffect` after composition applies. Key it on the inputs that should restart the work. Compose cancels it when a key changes or the effect leaves composition. For work triggered by user input, launch from the event handler using a scope from `rememberCoroutineScope`.

<!--- INCLUDE example-CoroutineCreationDuringComposition-(?:reported|instead)\.kt
@Composable
fun StatusBanner(message: String, onTimeout: () -> Unit, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-CoroutineCreationDuringComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val currentOnTimeout by rememberUpdatedState(onTimeout)
val scope = rememberCoroutineScope()
// An unrelated recomposition can start another timer for the same message.
scope.launch {
    delay(5_000L)
    currentOnTimeout()
}
Label(message, modifier = modifier)
```

<!--- KNIT reported/example-CoroutineCreationDuringComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val currentOnTimeout by rememberUpdatedState(onTimeout)
LaunchedEffect(message) {
    delay(5_000L)
    currentOnTimeout()
}
Label(message, modifier = modifier)
```

<!--- KNIT example-CoroutineCreationDuringComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### DefaultsVisibility

Callers who want to reuse a component's default, such as its text, need access to the declaration that supplies it. A wrapper can then forward the same default, or use it as the fallback in a condition, instead of copying the value. The rule reports an `XDefaults` class or object that is less visible than a corresponding composable `X` that uses it in a parameter default. Match the visibility of the most visible overload that exposes those defaults.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Callers can use the banner but cannot reuse its default text.
private object StatusBannerDefaults {
    val text = "Saved"
}

@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier, text: String = StatusBannerDefaults.text) {
    Label(text, modifier)
}
```

<!--- KNIT reported/example-DefaultsVisibility-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
object StatusBannerDefaults {
    val text = "Saved"
}

@Composable
fun StatusBanner(modifier: SwingModifier = SwingModifier, text: String = StatusBannerDefaults.text) {
    Label(text, modifier)
}
```

<!--- KNIT example-DefaultsVisibility-instead.kt -->

</td></tr>
</tbody>
</table>

### FlowOperatorInvokedInComposition

Reports Flow transformations such as `map` during composition. Recreating the transformed flow on recomposition can restart collection even if the source stays the same. A cold flow may repeat the upstream work. Remember the transformed flow with the source and any inputs that change the transformation as keys. If an effect owns collection, create the transformation inside that effect.

<!--- INCLUDE example-FlowOperatorInvokedInComposition-(?:reported|instead)\.kt
@Composable
fun StatusBanner(statuses: Flow<String>, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-FlowOperatorInvokedInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// A new transformed flow can make the collector repeat upstream work.
val label by statuses.map { it.uppercase() }.collectAsState(initial = "")
Label(label, modifier = modifier)
```

<!--- KNIT reported/example-FlowOperatorInvokedInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val upper = remember(statuses) { statuses.map { it.uppercase() } }
val label by upper.collectAsState(initial = "")
Label(label, modifier = modifier)
```

<!--- KNIT example-FlowOperatorInvokedInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### FrequentlyChangingValue

Reports reads of properties or calls to functions marked `@FrequentlyChangingValue` during composition. A direct read subscribes the composable to every change, even when the value it displays changes less often. Use `derivedStateOf` when the UI depends on a result that changes less often. To observe snapshot state outside composition, collect `snapshotFlow` in an effect. For a value needed only during painting, read it in the [draw block](FOUNDATION.md#drawing-with-canvas-and-drawscope).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class StatusModel {
    @get:FrequentlyChangingValue
    var progress by mutableIntStateOf(0)
}

@Composable
fun StatusBanner(model: StatusModel, modifier: SwingModifier = SwingModifier) {
    // Changing progress from 50 to 51 can recompose the same "Working" label.
    val isDone = model.progress >= 100
    Label(if (isDone) "Complete" else "Working", modifier = modifier)
}
```

<!--- KNIT reported/example-FrequentlyChangingValue-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class StatusModel {
    @get:FrequentlyChangingValue
    var progress by mutableIntStateOf(0)
}

@Composable
fun StatusBanner(model: StatusModel, modifier: SwingModifier = SwingModifier) {
    val isDone by remember(model) { derivedStateOf { model.progress >= 100 } }
    Label(if (isDone) "Complete" else "Working", modifier = modifier)
}
```

<!--- KNIT example-FrequentlyChangingValue-instead.kt -->

</td></tr>
</tbody>
</table>

### InvalidReadOnlyComposable

Reports a read-only composable that calls a composable function or getter without `@ReadOnlyComposable`. The annotation promises that a function only reads from the composition, which lets other read-only functions call it. The compiler omits the group around its body and rejects a direct call to a composable that can emit or remember. It fits helpers that read a composition local. A function that declares a component such as `Label` needs ordinary `@Composable`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@ReadOnlyComposable
@Composable
fun SyncStatus(syncing: Boolean, modifier: SwingModifier = SwingModifier) {
    // Emitting a label requires a composable that can write to the composition.
    Label(if (syncing) "Syncing" else "Ready", modifier)
}
```

<!--- CLEAR -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun SyncStatus(syncing: Boolean, modifier: SwingModifier = SwingModifier) {
    Label(if (syncing) "Syncing" else "Ready", modifier)
}
```

<!--- KNIT example-InvalidReadOnlyComposable.kt -->

</td></tr>
</tbody>
</table>

### LambdaParameterInRestartableEffect

Reports callback parameters invoked or passed to other calls inside `LaunchedEffect`, `DisposableEffect`, `produceState`, `LifecycleStartEffect`, or `LifecycleResumeEffect` unless they are keys. An effect whose keys stay the same can keep invoking an earlier callback after the caller replaces it. For a subscription, key the effect by the source so switching sources ends the old subscription. Read the callback through `rememberUpdatedState` when events arrive to keep the subscription alive across handler changes. Use the callback as a key when replacing it should restart the work.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun ObserveStatus(statuses: Flow<String>, onStatus: (String) -> Unit) {
    LaunchedEffect(statuses) {
        // Changing only onStatus leaves this collector using the previous handler.
        statuses.collect { onStatus(it) }
    }
}
```

<!--- KNIT reported/example-LambdaParameterInRestartableEffect-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun ObserveStatus(statuses: Flow<String>, onStatus: (String) -> Unit) {
    val currentOnStatus by rememberUpdatedState(onStatus)
    LaunchedEffect(statuses) {
        statuses.collect { currentOnStatus(it) }
    }
}
```

<!--- KNIT example-LambdaParameterInRestartableEffect-instead.kt -->

</td></tr>
</tbody>
</table>

### MissingNonRestartableComposable

Reports a `Unit` composable function or getter that only forwards constants or existing values to another `Unit` composable. A separate restart and skip boundary adds work for a forwarding wrapper that reads no state of its own. Use `@NonRestartableComposable` for this shape to remove the wrapper's separate restart and skip boundary. Reconsider the annotation if the wrapper gains its own state reads or other substantial work. Preview functions are exempt by default. Set `ignoresPreviews` to `false` to check them.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    Label(text, modifier)
}
```

<!--- KNIT reported/example-MissingNonRestartableComposable-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Reconsider this annotation if the wrapper starts reading its own state.
@Composable
@NonRestartableComposable
fun StatusBanner(text: String, modifier: SwingModifier = SwingModifier) {
    Label(text, modifier)
}
```

<!--- KNIT example-MissingNonRestartableComposable-instead.kt -->

</td></tr>
</tbody>
</table>

### MissingReadOnlyComposable

Reports non-overriding composable functions and getters that can be marked `@ReadOnlyComposable`, such as a helper that only reads a composition local. The annotation lets other read-only composables call the helper and lets the compiler omit its composition group. The helper and the functions it calls must only read from the composition.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun hasOwnerWindow() = LocalWindow.current != null
```

<!--- KNIT reported/example-MissingReadOnlyComposable-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Read-only composables can call this helper.
@ReadOnlyComposable
@Composable
fun hasOwnerWindow() = LocalWindow.current != null
```

<!--- KNIT example-MissingReadOnlyComposable-instead.kt -->

</td></tr>
</tbody>
</table>

### MutableCollectionMutableState

The rule reports mutable collections stored in `MutableState` because in-place edits leave the state value unchanged. Replace the value with a new read-only list, or use a snapshot-aware collection such as `SnapshotStateList` for in-place edits.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class ConnectionLog {
    val messages = mutableStateOf(mutableListOf("Connecting"))

    fun onConnected() {
        // The list changes in place, so no state write triggers recomposition.
        messages.value.add("Connected")
    }
}
```

<!--- KNIT reported/example-MutableCollectionMutableState-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class ConnectionLog {
    val messages = mutableStateOf(listOf("Connecting"))

    fun onConnected() {
        messages.value = messages.value + "Connected"
    }
}
```

<!--- KNIT example-MutableCollectionMutableState-instead.kt -->

</td></tr>
</tbody>
</table>

### MutableParams

The rule reports mutable parameter types such as `MutableList`. Editing an ordinary list in place does not schedule recomposition. Pass the value the component displays and report edits through a callback so the caller owns updates. The caller can observe in-place edits with a `SnapshotStateList` or publish a replacement list through snapshot state.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun MessageCount(messages: MutableList<String>, modifier: SwingModifier = SwingModifier) {
    // Adding a message can leave the displayed count stale.
    Label("Messages: ${messages.size}", modifier)
}
```

<!--- KNIT reported/example-MutableParams-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun MessageCount(count: Int, modifier: SwingModifier = SwingModifier) {
    Label("Messages: $count", modifier)
}
```

<!--- KNIT example-MutableParams-instead.kt -->

</td></tr>
</tbody>
</table>

### MutableStateAutoboxing

Reports `mutableStateOf` with structural equality for a non-null `Int`, `Long`, `Float`, or `Double`. Use the matching factory, such as `mutableIntStateOf`, to avoid boxing values when state is read and written. Use generic state when the value can be null or needs a custom equality policy.

The rule also covers collections of boxed primitives stored in state. Where the API accepts a primitive-backed collection, a type such as `IntList` avoids boxing its elements. The same approach applies to lists, sets, and maps of non-null `Int`, `Long`, or `Float` values, including map keys. Assign a replacement collection to `state.value` to publish changes.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class InboxState {
    // Generic state stores this Int as a boxed value.
    val unreadCount = mutableStateOf(0)
}
```

<!--- KNIT reported/example-MutableStateAutoboxing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class InboxState {
    val unreadCount = mutableIntStateOf(0)
}
```

<!--- KNIT example-MutableStateAutoboxing-instead.kt -->

</td></tr>
</tbody>
</table>

### MutableStateParam

A composable that receives `MutableState` can overwrite the caller's value directly. The rule also covers specialized state such as `MutableIntState` and mutable primitive collections such as `MutableIntList`. Pass the current value and an edit callback so the caller can accept, transform, or reject an edit. A controlled `CheckBox` displays the value the caller supplies on the next pass. For operations such as sharing a document or undoing an edit, expose a state holder with those operations. See [component state](COMPONENT-STATE.md).

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun NotificationsToggle(
    enabled: MutableState<Boolean>,
    modifier: SwingModifier = SwingModifier,
) {
    // Each toggle writes directly to the caller's state.
    CheckBox("Notifications", checked = enabled.value, onCheckedChange = { enabled.value = it }, modifier = modifier)
}
```

<!--- KNIT reported/example-MutableStateParam-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
@NonRestartableComposable
fun NotificationsToggle(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    modifier: SwingModifier = SwingModifier,
) {
    CheckBox("Notifications", checked = enabled, onCheckedChange = onEnabledChange, modifier = modifier)
}
```

<!--- KNIT example-MutableStateParam-instead.kt -->

</td></tr>
</tbody>
</table>

### OpaqueUnitKey

An expression that returns `Unit` gives `remember` the same key every time, even when the expression's inputs change. The cached result can then become stale. The rule reports these implicit `Unit` keys. Use the inputs that determine the result as keys. Pass `Unit` explicitly only for work that should run once per entry to the composition.

<!--- INCLUDE example-OpaqueUnitKey-(?:reported|instead)\.kt
@Composable
fun rememberOrderedMessages(text: String) =
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// require returns Unit, so a change to the text leaves the key unchanged.
remember(require(text.isNotBlank())) {
    text.lines().sorted()
}
```

<!--- KNIT reported/example-OpaqueUnitKey-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
remember(text) {
    require(text.isNotBlank())
    text.lines().sorted()
}
```

<!--- KNIT example-OpaqueUnitKey-instead.kt -->

</td></tr>
</tbody>
</table>

### ParameterNaming

Name event callbacks with `on` followed by a present-tense verb so they read consistently at the call site, as in `onClick` and `onValueChange`. The rule reports past-tense event names such as `onDismissed`. A past-tense name implies the action has already happened when the callback runs. Use `onDismiss`, or allow a name your API needs to retain through `allowedLambdaParameterNames`.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun DismissibleNotice(message: String, onDismissed: () -> Unit, modifier: SwingModifier = SwingModifier) {
    Row(modifier) {
        Label(message)
        Button("Dismiss", onClick = onDismissed)
    }
}
```

<!--- KNIT reported/example-ParameterNaming-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun DismissibleNotice(message: String, onDismiss: () -> Unit, modifier: SwingModifier = SwingModifier) {
    Row(modifier) {
        Label(message)
        // The caller decides whether to remove the notice.
        Button("Dismiss", onClick = onDismiss)
    }
}
```

<!--- KNIT example-ParameterNaming-instead.kt -->

</td></tr>
</tbody>
</table>

### ProduceStateDoesNotAssignValue

A `produceState` block publishes a result by assigning to `value`. Returning a result from the block leaves observers with the initial or last published value. Changing a key restarts the producer, and observers see a new value when the producer assigns it. Use `LaunchedEffect` when the work produces no state to display.

<!--- INCLUDE example-ProduceStateDoesNotAssignValue-(?:reported|instead)\.kt
@Composable
fun rememberDocumentTitle(documentId: String, loadTitle: suspend (String) -> String): State<String> =
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
produceState("Loading", documentId, loadTitle) {
    // The title is discarded, so the state stays at "Loading".
    loadTitle(documentId)
}
```

<!--- KNIT reported/example-ProduceStateDoesNotAssignValue-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
produceState("Loading", documentId, loadTitle) {
    value = loadTitle(documentId)
}
```

<!--- KNIT example-ProduceStateDoesNotAssignValue-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberContentMissing

Recreating movable content loses its identity and can discard its remembered state on recomposition. Only the same instance carries the state and nodes it rendered at one position to the next, and `remember` keeps that instance for as long as its call stays in the composition. The rule reports movable content created during composition without `remember`. Remember the movable content once and pass any changing inputs when you invoke it. The runtime also marks `movableContentOf` with `@RememberInComposition`, so the same call triggers [RememberInComposition](#rememberincomposition).

<!--- INCLUDE example-RememberContentMissing-(?:reported|instead)\.kt
@Composable
fun EditorDock(horizontal: Boolean, modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-RememberContentMissing-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Recomposition creates a new slot and can discard the draft.
val editor = movableContentOf {
    val draft = rememberDocumentState("")
    TextField(state = draft)
}
if (horizontal) {
    Row(modifier) { editor() }
} else {
    Column(modifier) { editor() }
}
```

<!--- KNIT reported/example-RememberContentMissing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val editor = remember {
    movableContentOf {
        val draft = rememberDocumentState("")
        TextField(state = draft)
    }
}
if (horizontal) {
    Row(modifier) { editor() }
} else {
    Column(modifier) { editor() }
}
```

<!--- KNIT example-RememberContentMissing-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberInComposition

Recreating an object on an unrelated recomposition can discard the state it holds. A `remember` prefix tells callers that the factory remembers the object itself, so they need no `remember` of their own. The rule reports calls to a constructor, function, or getter marked `@RememberInComposition` when they occur outside a remembering scope during composition. Use a remembering factory such as `rememberListState`, construct the value inside `remember`, or pass an existing value from the caller.

<!--- INCLUDE example-RememberInComposition-(?:reported|instead)\.kt
private val filters = listOf("All", "Unread", "Flagged")

@Composable
fun FilterList(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-RememberInComposition-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// Recomposition can reset the selection to the first filter.
val selection = ListState(setOf(0))
ListBox(filters, modifier = modifier, state = selection)
```

<!--- KNIT reported/example-RememberInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val selection = rememberListState(initialSelectedIndices = setOf(0))
ListBox(filters, modifier = modifier, state = selection)
```

<!--- KNIT example-RememberInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberMissing

Recreating state on recomposition can discard the change that triggered it. The rule reports Compose state created during composition without `remember`. A remembered value belongs to a call site and is forgotten when that call leaves the composition. If an edit must survive closing and reopening a component, keep the state in a caller that outlives it and pass the current value with an edit callback.

<!--- INCLUDE example-RememberMissing-(?:reported|instead)\.kt
@Composable
fun StatusEditor(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-RememberMissing-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The edit can be replaced with the initial value on the next recomposition.
var saved by mutableStateOf(true)
CheckBox("Saved", checked = saved, onCheckedChange = { saved = it }, modifier = modifier)
```

<!--- KNIT reported/example-RememberMissing-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
var saved by remember { mutableStateOf(true) }
CheckBox("Saved", checked = saved, onCheckedChange = { saved = it }, modifier = modifier)
```

<!--- KNIT example-RememberMissing-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberReturnType

Reports a `remember` block that returns `Unit`. Publishing from that block can update an external object even if composition is abandoned. Without keys, `remember` reuses its first result, so later input changes can go unpublished. Publish the current value in `SideEffect` to update the object after each successful recomposition. Use `remember` when you need the calculation's result on later recompositions.

<!--- INCLUDE example-RememberReturnType-(?:reported|instead)\.kt
class StatusSink(var value: String)

@Composable
fun PublishStatus(status: String, sink: StatusSink) {
-->

<!--- SUFFIX example-RememberReturnType-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// An abandoned composition can still write to the sink.
remember { sink.value = status }
```

<!--- KNIT reported/example-RememberReturnType-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SideEffect { sink.value = status }
```

<!--- KNIT example-RememberReturnType-instead.kt -->

</td></tr>
</tbody>
</table>

### RememberSaveableSaverParameter

Reports a `Saver` passed to `rememberSaveable` as the only input. Inputs reset the remembered value when they change. With a positional saver argument, Compose still uses the default saver, which may reject a value that requires conversion. Name the `saver` argument to use the custom conversion.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class Status(val message: String)
private val statusSaver = Saver<Status, String>(save = { it.message }, restore = ::Status)

// This passes statusSaver as a reset key and leaves the default saver active.
@Composable
fun rememberStatus() = rememberSaveable(statusSaver) { Status("Ready") }
```

<!--- KNIT reported/example-RememberSaveableSaverParameter-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class Status(val message: String)
private val statusSaver = Saver<Status, String>(save = { it.message }, restore = ::Status)

@Composable
fun rememberStatus() = rememberSaveable(saver = statusSaver) { Status("Ready") }
```

<!--- KNIT example-RememberSaveableSaverParameter-instead.kt -->

</td></tr>
</tbody>
</table>

### RetainRememberObserver

Reports a call to `retain` whose declared result type implements `RememberObserver` without `RetainObserver`. Retaining such an object throws. A retained object can outlive the composition that created it. Keep an object that depends on remember callbacks in the composition that owns it. For an object you own that needs to survive between compositions, implement `RetainObserver` to manage its retained lifetime.

<!--- INCLUDE example-RetainRememberObserver-(?:reported|instead)\.kt
@Composable
fun TitleEditor(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-RetainRememberObserver-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
val document = rememberDocumentState()
TextField(state = retain { document }, modifier = modifier)
```

<!--- KNIT reported/example-RetainRememberObserver-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
val document = rememberDocumentState()
TextField(state = document, modifier = modifier)
```

<!--- KNIT example-RetainRememberObserver-instead.kt -->

</td></tr>
</tbody>
</table>

### RetainUnitType

Reports a `retain` block that returns `Unit`. Running an action inside the calculation can make it happen before composition succeeds, and a composition can be abandoned and started over without undoing it. Use `SideEffect(Unit)` for a one-time notification on successful entry, or `RetainedEffect` for work with cleanup tied to the lifetime of a retained value.

<!--- INCLUDE example-RetainUnitType(?:-reported)?\.kt
@Composable
fun AnnounceEntry() {
-->

<!--- SUFFIX example-RetainUnitType(?:-reported)?\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// The beep can run before composition commits.
retain { Toolkit.getDefaultToolkit().beep() }
```

<!--- KNIT reported/example-RetainUnitType-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
SideEffect(Unit) { Toolkit.getDefaultToolkit().beep() }
```

<!--- KNIT example-RetainUnitType.kt -->

</td></tr>
</tbody>
</table>

### RetainingDoNotRetainType

Reports a `retain` value or key of a type marked `@DoNotRetain`. Keys stay alive along with the retained value, so either can keep a shorter-lived resource alive after it should be released. Use `remember` when the object belongs to the current composition. For retained state, use a stable identifier as the key and keep references to shorter-lived resources out of the retained value.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@DoNotRetain("The editor owns this session.")
class EditorSession(val documentId: String)

class PreviewCache(val documentId: String)

@Composable
fun retainPreviewCache(session: EditorSession) =
    // Retaining this key can keep the editor session alive.
    retain(session) { PreviewCache(session.documentId) }
```

<!--- KNIT reported/example-RetainingDoNotRetainType-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@DoNotRetain("The editor owns this session.")
class EditorSession(val documentId: String)

class PreviewCache(val documentId: String)

@Composable
fun retainPreviewCache(session: EditorSession): PreviewCache {
    val documentId = session.documentId
    return retain(documentId) { PreviewCache(documentId) }
}
```

<!--- KNIT example-RetainingDoNotRetainType-instead.kt -->

</td></tr>
</tbody>
</table>

### StaleRememberUpdatedStateInRemember

Reading the value from `rememberUpdatedState` while creating a remembered action can capture the original callback. Later compositions update the state while the action keeps calling the original callback. The rule reports eager reads in `remember`, `rememberSaveable`, and `retain` when the result stays cached as the source changes.

If the result must keep its identity, read the current callback when the action runs. A long-lived lambda then sees newer values without being recreated. If the result represents a calculation that should change with an input, use that input as a key.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun rememberDismissAction(onDismiss: () -> Unit): () -> Unit {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    return remember { latestOnDismiss }
}
```

<!--- KNIT reported/example-StaleRememberUpdatedStateInRemember-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun rememberDismissAction(onDismiss: () -> Unit): () -> Unit {
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    // Read the current callback when the stable action runs.
    return remember { { latestOnDismiss() } }
}
```

<!--- KNIT example-StaleRememberUpdatedStateInRemember-instead.kt -->

</td></tr>
</tbody>
</table>

### StateFlowValueCalledInComposition

Compose recomposes a composable when snapshot state it read changes. `StateFlow.value` is not snapshot state, so a later emission does not trigger recomposition. The rule reports these reads during composition. Use `collectAsState()` to collect the flow while the composable is in the composition and expose the latest value as Compose state.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(status: StateFlow<String>, modifier: SwingModifier = SwingModifier) {
    // A later flow emission alone leaves the label unchanged.
    Label(text = status.value, modifier = modifier)
}
```

<!--- KNIT reported/example-StateFlowValueCalledInComposition-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(status: StateFlow<String>, modifier: SwingModifier = SwingModifier) {
    val message by status.collectAsState()
    Label(text = message, modifier = modifier)
}
```

<!--- KNIT example-StateFlowValueCalledInComposition-instead.kt -->

</td></tr>
</tbody>
</table>

### StateParam

A `State` parameter couples a composable's API to how its input is stored. Take the value directly when the component uses it during composition. If only drawing needs it, accept a function such as `() -> Float` and invoke it inside `Canvas`'s draw block. A change to snapshot state read there can repaint the canvas without recomposing the caller.

When a component edits caller-owned state, give it a callback that reports the requested change. The caller still decides how to apply it and remains the owner of the state.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun StatusBanner(message: State<String>, modifier: SwingModifier = SwingModifier) {
    Column(modifier) {
        Label("Sync status")
        Label(message.value)
    }
}
```

<!--- KNIT reported/example-StateParam-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Callers can pass a constant or read state before calling the banner.
@Composable
fun StatusBanner(message: String, modifier: SwingModifier = SwingModifier) {
    Column(modifier) {
        Label("Sync status")
        Label(message)
    }
}
```

<!--- KNIT example-StateParam-instead.kt -->

</td></tr>
</tbody>
</table>

### UnnecessaryComposable

The rule reports `@Composable` functions and getters that can run without composition. `@Composable` lets only composable code call the function, a restriction that a function computing only from its arguments does not need. Remove the annotation so the helper can also be called outside composition. Keep it when a composable slot or an overridden declaration requires it.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun buildWindowTitle(project: String) = "$project - Build status"
```

<!--- KNIT reported/example-UnnecessaryComposable-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// A Swing listener can call the formatter directly.
fun buildWindowTitle(project: String) = "$project - Build status"
```

<!--- KNIT example-UnnecessaryComposable-instead.kt -->

</td></tr>
</tbody>
</table>

### UnnecessaryLaunchedEffect

Use a keyed `SideEffect` to publish a value with a synchronous call. It runs after a successful composition when the effect enters or a key changes. For a synchronous call, `LaunchedEffect` adds a coroutine launch and leaves the call's timing to the coroutine scheduler. The rule reports a `LaunchedEffect` whose work needs no coroutine when the runtime provides a keyed `SideEffect` overload.

Keep `LaunchedEffect` for work that suspends or needs cancellation, such as collecting a flow. Some synchronous APIs depend on coroutine scheduling. Use `allowedCallReceiverTypes` or `allowedCallNames` to keep those calls in `LaunchedEffect`.

<!--- INCLUDE example-UnnecessaryLaunchedEffect-(?:reported|instead)\.kt
@Composable
fun PublishStatus(status: String, publish: (String) -> Unit) {
-->

<!--- SUFFIX example-UnnecessaryLaunchedEffect-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
LaunchedEffect(status, publish) {
    publish(status)
}
```

<!--- KNIT reported/example-UnnecessaryLaunchedEffect-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
// Publish after a successful composition on entry or when either key changes.
SideEffect(status, publish) {
    publish(status)
}
```

<!--- KNIT example-UnnecessaryLaunchedEffect-instead.kt -->

</td></tr>
</tbody>
</table>

### UnstableCollections

Kotlin's `List` type allows a mutable implementation. With strong skipping, Compose compares an unstable parameter by identity, so a fresh list of the same items can prevent skipping. This opt-in rule reports collection parameters such as `List`. If the component needs the items, declare an immutable collection type such as `kotlinx.collections.immutable.ImmutableList`. When the component uses only a value derived from the collection, accept that value directly.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x23F8;&#xFE0F; No</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
@Composable
fun RecipientSummary(recipients: List<String>, modifier: SwingModifier = SwingModifier) {
    Label("To: ${recipients.joinToString()}", modifier)
}
```

<!--- KNIT reported/example-UnstableCollections-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
@Composable
fun RecipientSummary(names: String, modifier: SwingModifier = SwingModifier) {
    Label("To: $names", modifier)
}
```

<!--- KNIT example-UnstableCollections-instead.kt -->

</td></tr>
</tbody>
</table>

### VarsWithoutStateBacking

Compose tracks reads of snapshot state during composition. Changing a plain Kotlin local from a callback does not trigger recomposition, and the next execution of its declaration reinitializes it. The rule reports mutable locals in composable scopes that lack observable state backing.

For state the composable owns, remember a snapshot state object so the value survives recomposition and writes invalidate the scopes that read it. For caller-owned state, read the supplied value and report changes through a callback. Move temporary mutation for a calculation into a regular function.

<!--- INCLUDE example-VarsWithoutStateBacking-(?:reported|instead)\.kt
@Composable
fun Counter(modifier: SwingModifier = SwingModifier) {
-->

<!--- SUFFIX example-VarsWithoutStateBacking-(?:reported|instead)\.kt
}
-->

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x2139;&#xFE0F; Info</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
// A click can change this counter without refreshing the button text.
var count = 0
Button(count.toString(), onClick = { count++ }, modifier = modifier)
```

<!--- KNIT reported/example-VarsWithoutStateBacking-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
var count by remember { mutableIntStateOf(0) }
Button(count.toString(), onClick = { count++ }, modifier = modifier)
```

<!--- KNIT example-VarsWithoutStateBacking-instead.kt -->

</td></tr>
</tbody>
</table>

## AndroidX annotation rules

Rule-set ID `androidx-annotations`.

### ArgumentOutsideDeclaredRange

Range and size annotations tell callers what a parameter accepts. The rule reports constants outside an `@IntRange` or `@FloatRange`, known sizes that violate `@Size`, and declared ranges that no value can satisfy. It also reports an argument whose own declared range permits values outside the parameter's range.

Pass a value within the declared bounds or correct the annotation if the API accepts a different range. Check user-provided data at runtime before calling an API that expects a bounded value.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
fun progressText(@IntRange(from = 0, to = 100) percent: Int) = "$percent%"
// The annotation lets Detekt flag a call that would return "120%".
fun taskStatus() = progressText(120)
```

<!--- KNIT reported/example-ArgumentOutsideDeclaredRange-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
fun progressText(@IntRange(from = 0, to = 100) percent: Int) = "$percent%"
fun taskStatus() = progressText(85)
```

<!--- KNIT example-ArgumentOutsideDeclaredRange-instead.kt -->

</td></tr>
</tbody>
</table>

### RestrictedApi

The rule reports references outside the library, test, or subclass scope named by `@RestrictTo`. A helper reserved for subclasses can assume those callers maintain the object's invariants. A regular caller should use the supported operation that enforces those invariants.

`LIBRARY` reserves an API for the same Maven group and artifact. Use `LIBRARY_GROUP` to share it across artifacts in the same group, or `LIBRARY_GROUP_PREFIX` to share it across groups with a common prefix. To check library scopes, supply the Maven coordinates under `androidx-annotations` > `RestrictedApi`. The test and subclass checks run without them.

- `moduleCoordinates` holds the analyzed module's `group:name`.
- `libraryCoordinates` lists `<class directory or jar>=group:name` for each resolved dependency, project or external.

For compiled dependencies, the checker reports a `LIBRARY` violation only when both the group and artifact differ. Sharing either name can hide a cross-library violation.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x1F6D1; Error</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
open class StatusHistory {
    private val entries = mutableListOf<String>()

    fun record(status: String) {
        require(status.isNotBlank())
        appendUnchecked(status)
    }

    @RestrictTo(RestrictTo.Scope.SUBCLASSES)
    fun appendUnchecked(status: String) {
        entries.add(status)
    }
}

class StatusReporter {
    fun reportReady(history: StatusHistory) {
        // Calling the helper directly bypasses the validation in record.
        history.appendUnchecked("Ready")
    }
}
```

<!--- KNIT reported/example-RestrictedApi-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
open class StatusHistory {
    private val entries = mutableListOf<String>()

    fun record(status: String) {
        require(status.isNotBlank())
        appendUnchecked(status)
    }

    @RestrictTo(RestrictTo.Scope.SUBCLASSES)
    fun appendUnchecked(status: String) {
        entries.add(status)
    }
}

class StatusReporter {
    fun reportReady(history: StatusHistory) {
        history.record("Ready")
    }
}
```

<!--- KNIT example-RestrictedApi-instead.kt -->

</td></tr>
</tbody>
</table>

### VisibleForTests

`@VisibleForTesting` can let tests inspect how a value is stored while production callers use the public operation. The rule reports production references outside the intended visibility named by `otherwise`. The default is private to the declaring class or file. `PACKAGE_PRIVATE` allows the package, `PROTECTED` allows the declaring class and subclasses, and `NONE` reserves the declaration for tests.

Use the supported operation in production so the stored representation can change. If production callers need the underlying member, make it part of the intended API.

<table>
<tbody>
<tr><th scope="row">Active by default</th><td>&#x2705; Yes</td></tr>
<tr><th scope="row">Severity</th><td>&#x26A0;&#xFE0F; Warning</td></tr>
<tr><th scope="row">&#x274C; Reported</th><td markdown="block">

```kotlin
class StatusStore(status: String) {
    @VisibleForTesting
    val rawStatus: String = status

    fun displayStatus() = rawStatus.trim().ifEmpty { "Idle" }
}

fun statusText(store: StatusStore) = store.rawStatus.trim().ifEmpty { "Idle" }
```

<!--- KNIT reported/example-VisibleForTests-reported.kt -->

</td></tr>
<tr><th scope="row">&#x2705; Instead</th><td markdown="block">

```kotlin
class StatusStore(status: String) {
    @VisibleForTesting
    val rawStatus: String = status

    fun displayStatus() = rawStatus.trim().ifEmpty { "Idle" }
}

// Production callers get "Idle" when the stored status is blank.
fun statusText(store: StatusStore) = store.displayStatus()
```

<!--- KNIT example-VisibleForTests-instead.kt -->

</td></tr>
</tbody>
</table>
