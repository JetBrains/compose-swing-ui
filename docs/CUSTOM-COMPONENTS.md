# Writing components

> [!IMPORTANT]
> Build layouts and screens by composing the existing components. You need this document only when the UI must use a Swing component that you already have: a widget of your own or one from another library. `SwingNode`, `ExistingSwingNode` and `movableComponentOf` are not for regular layouts.

Build reusable UI by composing existing components. When you need a Swing binding those components do not provide, wrap the widget in a composable of your own.

Further documents carry the rest:

- [Component state](COMPONENT-STATE.md) - a property the user can change as well as the composition, and the state holders that carry what a declared value cannot.
- [Containers and item cells](CUSTOM-CONTAINERS.md) - containers, the placements they offer their children, and rendering items with a composable cell.

## When to write a component

Start by combining the existing components at the call site. Give the result a name when it is a reusable piece of UI, such as a search field with its own actions. That composable needs no `SwingNode`. If the behavior attaches to a single existing component, expose it as a [modifier builder](MODIFIERS.md#writing-a-builder). Keep ordinary Swing operations as ordinary calls. For example, a click callback can open a `JFileChooser`.

Use `SwingNode` to implement a new Swing binding, with an opt-in to `SwingComponentLibraryApi`. Give each wrapped widget its own composable and combine those wrappers to build the UI. A composable that emits UI returns `Unit`. The caller creates a state holder or a handle separately and passes it in, so they can read state or invoke an action wherever they need to.

## The mental model

To wrap a Swing widget, create it with `SwingNode` and let Compose keep it in sync with state:

```kotlin
@Composable
public fun MyWidget(
    /* state + callbacks */
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<MyWidgetStyleScope> = SwingStyle,
) {
    SwingNode(
        factory = { /* create the Swing component */ },
        modifier = modifier.styleable(MyWidgetKind, style),
        update = { /* reactively push state onto it */ },
        onRelease = { /* optional cleanup */ },
    )
}
```

<!--- CLEAR -->

Use [`modifier`](MODIFIERS.md) for placement, listeners and decoration, and `style` for the component's own properties. Declare it with `modifier.styleable(MyWidgetKind, style)`, last in the modifier, so the style applies after the caller's modifier. [Styles](STYLES.md) covers the scope, the kind and the keys. See [Choosing the signature](#choosing-the-signature) for the rest of the signature.

- `factory` runs once per node. Create a fresh component and any models or layout managers it owns in each call. A caller can supply an existing model or declare a layout policy as an input. When parked content reactivates, a new node creates a new component. Use `ExistingSwingNode` to configure a component its parent already owns.
- `update` applies values from the composable to the component. Apply every declared input for the component's whole life, including a change back to the default. Read Compose state in the composable body and pass the values to `update`. When `update` and a modifier or style write the same property, the latest write stands; see [Order and merge](MODIFIERS.md#order-and-merge). See also [Resolution order and precedence](STYLES.md#resolution-order-and-precedence).
- `onRelease` runs **once**, when the node leaves the composition for good. A throw from it is reported to the thread's uncaught-exception handler, and the node is released as if it had returned.

`SwingNode` is `inline` and `reified` on the component type, so inside `update` the component is available as the strongly-typed `this`.

## What the composition owns

Two things about every component belong to the composition rather than to your code:

- **the value of any property it declares** - what a property gives back when the last style or modifier that sets it goes follows [Restore](STYLES.md#restore);
- **the children of any container it builds** - insertion, order and removal are the applier's.

A component a parent built and keeps - a scroll pane's scroll bar, a layer's glass pane - stays its parent's; the composition owns only what it declares on it (see [Configuring a component its parent owns](#configuring-a-component-its-parent-owns)).

So leave a component your composition built to the composition. A direct write to a property the composition also writes stands only until the composition next writes it ([Order and merge](MODIFIERS.md#order-and-merge)), so your write is gone; adding or removing a child behind the applier's back leaves the two disagreeing about what the container holds. Neither failure is loud - the value simply reverts, or the tree drifts.

The only component your code constructs is the one its own `factory` returns. A container's children arrive as composables the container emits, and the applier turns each into a component and places it; a child your code instantiates has no node behind it, so nothing updates it, reuses it or releases it.

Structural change is the applier's too. A container re-composes the children this composition declares and the applier settles the difference: a child that has gone leaves, a new one arrives, one that moved is carried to its new position with the component it already had. Which child is which is the place in the caller's code that declared it, so an `if` around one leaves the components its siblings already have, and everything those components hold, alone. Children written at one place - a loop over a list - share that place, and are told apart by the position they arrive in until `key` gives each an identity of its own. Key a child by what identifies it among its siblings rather than by where it sits in the loop that emits it: children keyed by position are the same children whatever the declarations did, so an insertion hands every component to the declaration that used to follow it, along with the state it had. If what the caller declared carries nothing that tells one sibling from another, the key is the caller's to supply. Holding a previous structure and re-adding children from it costs the applier the identity it was tracking.

Emitting is declaring, not doing. The content a container composes runs on every pass, so work done there lands again each time: a layout that is asked for another sub-grid while children are being emitted accumulates one per composition. Whatever a child needs allocated on something that outlives it belongs in a `remember` inside that child's own `key` block, where it lives and dies with the child, and is given back from a `DisposableEffect` there. Inside the block is the part that is easy to miss: a `remember` sitting in the emitting loop but outside the child's `key` is identified by its position in that loop, whatever you pass as its keys, so it survives the child it belongs to and is re-run for a child it does not. What the container has to say about a child, the child says for itself: the placement it declares on its own modifier.

The API you write for others should not hand out the component either. Keep `java.awt.Component` and its subclasses out of parameters, callback types, return types, and type bounds, at every visibility. Take data, callbacks, value types (`Icon`, `Border`, `Color`, `Insets`, `KeyStroke`) and models (`ListModel`, `TableModel`, `Document`) - the composition manages none of *their* internals, so there is nothing to race.

A property that only your component has is a parameter of your component. One that many unrelated components have is a style property, so a caller sets it with everything else in one style. See [A property several components share](STYLES.md#a-property-several-components-share).

## Choosing the signature

| What the caller supplies | Where it goes | Example |
| --- | --- | --- |
| Data or behavior specific to the component | Parameter | `SplitPane`'s `resizeWeight` |
| A response to a component event | Callback parameter | `Button`'s `onClick` |
| Properties shared by several component types | `SwingStyle` | Enabled state, font, tooltip |
| Placement, decoration, or an attached behavior | `SwingModifier` | A border layout region, a shadow, a focus listener |
| Components the caller builds | Content slot | The pages of a `TabbedPane` |

Use a data parameter when the widget renders that data itself. `Button` takes text because its `JButton` paints the label. Use a content slot when callers should choose the components or their arrangement. [A container of your own](CUSTOM-CONTAINERS.md#a-container-of-your-own) covers content and its scope.

Pass a component's own inputs as parameters, not through a `CompositionLocal`. Use [nested styles](STYLES.md#nested-styles) when an appearance setting should apply to a subtree.

Put required inputs and callbacks first, optional configuration next, and the main content slot last. For a component the caller places, make a single `modifier: SwingModifier = SwingModifier` the first optional parameter. Pass it to the root so the caller can place and decorate the component. Append any modifiers the component needs after the caller's chain. Declare placements for its own children where it emits them. Use the trailing lambda for content, such as children or drawing commands. [Taking a value in and reporting a change out](COMPONENT-STATE.md#taking-a-value-in-and-reporting-a-change-out) gives the order for state and its callbacks, and [Static analysis](STATIC-ANALYSIS.md) describes the checks.

## Keeping the widget's behavior and defaults

A wrapper keeps the widget's behavior and defaults. Offer any additional behavior as a separate choice for the caller. Use the Swing or AWT name for the concept the API exposes. For example, `DocumentState` holds a `Document`.

Default a widget property to its Swing value. For example, `TextField` uses `columns = 0`, the value of a new `JTextField`. Keep a Swing sentinel such as `SplitPane`'s `dividerLocation = -1`. Require the input when it has no meaningful default. `Window` and `Dialog` default to visible so declaring one shows it.

For a wrapped widget property, use a `null` default when the JDK default is `null` or when omitting the value leaves it to Swing. For example, `Spinner` preserves the model's nullable bounds, and omitting `viewportBorder` keeps the look and feel's border. When Swing supplies a concrete default independent of the look and feel, use that value. A window whose size is unspecified packs to its content. See [A property the look and feel decides](#a-property-the-look-and-feel-decides) to resolve a nullable property.

Type a parameter that takes one of a closed set of JDK constants as an `Int`, or a `String` for string constants, with a `@MagicConstant` annotation over the JDK's own constants. Do not wrap the constants in an enum or a value class. See [Typed constants](../CONTRIBUTING.md#typed-constants).

When the API adds declarations that conflict, reject the conflict and tell the caller how to fix it. A layout that exposes Swing's own placement policy preserves that policy instead, including how `BorderLayout` resolves two children in one region and how `PanelLayout.Card`, like `CardLayout`, gives a card name to one child: a child declared under a name another child holds takes that card.

## The `SwingNode` signatures

There are two overloads. The leaf overload wraps a component that has no composable children:

```kotlin
@Composable
@SwingComposable
public inline fun <reified T : Component> SwingNode(
    noinline factory: () -> T,
    modifier: SwingModifier = SwingModifier,
    crossinline update: @DisallowComposableCalls SwingNodeUpdater<T>.() -> Unit = {},
    noinline onRelease: (T.() -> Unit)? = null,
    childPlacement: ChildPlacement<T> = ChildPlacement.Indexed,
)
```

<!--- CLEAR -->

The container overload additionally hosts composable `content` as children - use it when your component is a `java.awt.Container` (e.g. a custom `JPanel`) that should contain further composables:

```kotlin
@Composable
@SwingComposable
public inline fun <reified T : Component> SwingNode(
    noinline factory: () -> T,
    modifier: SwingModifier = SwingModifier,
    crossinline update: @DisallowComposableCalls SwingNodeUpdater<T>.() -> Unit = {},
    noinline onRelease: (T.() -> Unit)? = null,
    childPlacement: ChildPlacement<T> = ChildPlacement.Indexed,
    crossinline content: @Composable @SwingComposable () -> Unit,
)
```

<!--- CLEAR -->

`childPlacement` says how the component holds the children `content` emits. The default, `ChildPlacement.Indexed`, adds them to the container by index and lets its layout manager place them. A component that instead shows one child per region of its own - a `JScrollPane`'s row header, column header and corners, reached through `setRowHeaderView` and friends rather than through `Container.add` - declares `ChildPlacement.Slots("SwingModifier.rowHeader()", ...)`; one that holds any number of them in order, as a `JTabbedPane` holds pages, declares `ChildPlacement.OrderedSlots("SwingModifier.tab(title)")`. Each name is the call that fills the region, written exactly as a caller of your container writes it, because a refusal prints those names and a caller acts on them by typing them. Under either placement every child names the region it fills, through `SwingModifier.slot(parentProtocol, name, attachment)` - and a child that names none, or one that names a region of a container that has none, is refused as it arrives, naming the component and the calls that would place it.

`ChildPlacement.Slots` can also declare a main child that needs no name, the way `JLayer` holds its view: `ChildPlacement.Slots.withContent("GlassPane { }", content = viewAttachment)`, where `viewAttachment` is a `SlotAttachment<JLayer<Component>>` of your own, typed by the host it installs into. `withContent` keeps that host type in the result, so a node whose component is not a `JLayer` cannot declare it, and the attachment receives the host typed. A `SlotAttachment` passed as `content` installs the one created child that names no region, and the host shows at most one such child; a second one, or a component claimed with `ExistingSwingNode` that names no region, is refused. Without `content`, a child naming no region is refused. A `Slots` declaration names at least one region or declares `content` through `withContent`. Declare the attachment once, as a `val`, since it is compared by identity.

### Writing a `SlotAttachment`

A `SlotAttachment` installs one child into one region and returns the action that removes it again. It takes the host, typed as the `ParentProtocol` passed to `slot` declares it, the child, and the child's position among the host's slot children - `0` for a region holding a single child. Give the caller a modifier builder per region rather than the region's name, so the name stays yours to change:

<!--- INCLUDE .*custom-01.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.annotations.SwingComposable
import org.jetbrains.compose.swing.layout.ChildPlacement
import org.jetbrains.compose.swing.layout.LayoutScopeMarker
import org.jetbrains.compose.swing.layout.ParentProtocol
import org.jetbrains.compose.swing.layout.SlotAttachment
import org.jetbrains.compose.swing.layout.parentProtocolOf
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.layout.slot
import org.jetbrains.compose.swing.node.SwingNode
import java.awt.BorderLayout
import javax.swing.JPanel
-->

```kotlin
/** A panel showing a header above a body. */
public class BannerPanel : JPanel(BorderLayout())

private const val HEADER_REGION: String = "SwingModifier.header()"
private const val BODY_REGION: String = "SwingModifier.body()"

private val BannerProtocol: ParentProtocol<BannerPanel> = parentProtocolOf("BannerPanel slot")

private fun edgeAttachment(edge: String) =
    SlotAttachment<BannerPanel> { host, component, _ ->
        host.add(component, edge)
        return@SlotAttachment { host.remove(component) }
    }

@LayoutScopeMarker
public object BannerScope {
    public fun SwingModifier.header(): SwingModifier =
        slot(BannerProtocol, HEADER_REGION, edgeAttachment(BorderLayout.NORTH))

    public fun SwingModifier.body(): SwingModifier =
        slot(BannerProtocol, BODY_REGION, edgeAttachment(BorderLayout.CENTER))
}

@Composable
public fun Banner(
    modifier: SwingModifier = SwingModifier,
    content: @Composable @SwingComposable BannerScope.() -> Unit,
) {
    SwingNode(
        factory = { BannerPanel() },
        modifier = modifier,
        childPlacement = ChildPlacement.Slots(HEADER_REGION, BODY_REGION),
        content = { BannerScope.content() },
    )
}
```

<!--- KNIT example-custom-01.kt -->

The uninstall action must remove the child **by identity** - the positions of a host's children shift as siblings come and go, so an index captured at install time can name another child by the time uninstall runs. The `ParentProtocol` passed to `slot` names the containers the region belongs to: a component declaring your region under any other container is refused before your attachment runs, with a message naming the region and the protocol's `description` and telling the caller to declare it on a direct child of the host type. The attachment receives the host already of that type, so it needs no cast. See [Parent data and layout modifiers](CUSTOM-CONTAINERS.md#parent-data-and-layout-modifiers) for protocols.

Uninstall is also where a region gives back the space it took. `setRowHeaderView(null)` on a scroll pane leaves an empty header viewport still claiming layout space, so the library's own row-header attachment clears the whole header instead - `if (pane.rowHeader?.view === component) pane.setRowHeader(null)`, identity-checked so a child already replaced by another does not clear the new one.

A `SlotAttachment` also places a nested composition's top-level component: pass it to `OnDemandComposition(parent, host, placement) { ... }`, where `placement` is a `SlotAttachment` of the host's own type. It installs the component into `host` and returns the action that takes it out. See [Hosting nested compositions](CUSTOM-CONTAINERS.md#hosting-nested-compositions).

### `@SwingComposable`: keeping Swing and `compose.ui` apart

`@SwingComposable` marks Swing-target content so the compiler can tell it apart from `compose.ui`'s own `@UiComposable`: calling a foreign-applier composable (e.g. `androidx.compose.material.Text`) inside a Swing composition - or a Swing composable inside a `compose.ui` composition - is then a compile-time warning that names both targets, instead of compiling silently and failing at runtime.

The compiler infers an ordinary wrapper's target from the nodes it calls. To forward a content parameter to `SwingNode`, `ExistingSwingNode`, or a Swing composition entry point such as `JComponent.setContent`, declare it as `@Composable @SwingComposable () -> Unit`. For a parameter forwarded to `MenuNode` or `JMenuBar.setContent`, use `@Composable @SwingMenuComposable () -> Unit`. A slot you call inline gets its target from that call.

A composable that installs content into the enclosing Swing tree through a separate composition declares its target on the function. For example, `WindowScope.MenuBar` has a Swing target and takes menu-target content.

## Configuring a component its parent owns

Some Swing components build parts of themselves and keep them: a `JScrollPane` builds its viewport and both scroll bars, a `JLayer` its glass pane, a `JTable` its header. `ExistingSwingNode` configures such a part the way `SwingNode` configures a component its `factory` builds, with the same `modifier`, `update` and, for a container, `content`. `claim` runs once, on the parent - the component of the node this one is composed directly under - and returns the part; a function reference infers the type parameters, a lambda needs them written, with `_` for the type the claim returns: `ExistingSwingNode<TitledPanel, _, JLabel>(claim = { title })`. `TitledPanel` builds its `title` label and keeps it:

<!--- INCLUDE .*custom-02.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.ExistingSwingNode
import org.jetbrains.compose.swing.node.SwingNode
import javax.swing.JLabel
import javax.swing.JPanel
-->

```kotlin
class TitledPanel : JPanel() { val title = JLabel().also { add(it) } }

@Composable
fun Titled(text: String, modifier: SwingModifier = SwingModifier) {
    SwingNode(factory = { TitledPanel() }, modifier = modifier) {
        ExistingSwingNode(claim = TitledPanel::title, update = { set(text) { this.text = it } })
    }
}
```

<!--- KNIT example-custom-02.kt -->

A wrapper offers this call to its callers through its content scope. The `ExistingSwingNode` KDoc holds the lifecycle contract. `update` writes stay on the part, so declare a property that must be given back through the part's style or modifier. To expose the part's properties to callers, accept a `style` parameter and apply it with `styleable` on the part's modifier. Within one composition, a component is claimed by at most one node at a time; a second claim is refused. When Swing types a getter wider than the part it returns, write the part's type as the third type argument: `ExistingSwingNode<JInternalFrame, Component, Container>(claim = JInternalFrame::getGlassPane)`. Under a host that uses indexed children, `declaringCall` names the declaration in that refusal.

## Showing a component the caller owns

A caller that owns a console widget can call `movableComponentOf(console)` on the event dispatch thread and pass the resulting `MovableComponent` to `ConsoleArea`. Invoking it places the widget in the chosen container.

<!--- INCLUDE .*custom-03.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.components.layout.Panel
import org.jetbrains.compose.swing.components.layout.ScrollPane
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.MovableComponent
-->

```kotlin
@Composable
fun ConsoleArea(console: MovableComponent, scrolling: Boolean, modifier: SwingModifier = SwingModifier) {
    if (scrolling) {
        ScrollPane(modifier = modifier) { Viewport { console() } }
    } else {
        Panel(modifier = modifier) { console() }
    }
}
```

<!--- KNIT example-custom-03.kt -->

When `scrolling` changes, the same `console` moves between the two containers and keeps its text, caret and listeners. A changed `key` around the call and a move into a nested content composition relocate it the same way.

The component stays the caller's:

- Placing it takes it out of the container it is in. When the placement ends, what the modifier wrote is given back as [Restore](STYLES.md#restore) says, and the component leaves the container the placement put it in. The library never puts it back: add it where you keep it, from the code that ends the placement or later.
- While the call stays composed, the composition decides where the component is. Do not add it to another container.
- One component is placed by one call at a time. Two calls composed at once in one `Recomposer` throw `IllegalStateException`. Under independent roots, such as two windows, the call composed last takes the component over.

The `movableComponentOf` KDoc holds the full contract.

## Inside `update`: `set` for properties, `SwingModifier` for styling and listeners

The `update` block runs with a `SwingNodeUpdater<T>` receiver. Its core tool is `set`; for lifecycle-safe listeners you apply a `SwingModifier`, and the properties a caller sets are its style.

### `set(value) { ... }` - reactive property updates

```kotlin
set(value) { /* this: T */ this.someProperty = it }
```

<!--- CLEAR -->

`set` records `value` and runs the block (with the component as `this` and `value` as `it`) on the first composition, then again **only when `value` changes** between recompositions. This is the idiomatic way to push one piece of state onto one Swing property. Call `set` once per property you want kept in sync.

A call is matched with the value it declared last pass by where it sits among the others, so an `update` block makes the same calls in the same order on every pass. A `set` inside a conditional is a bug - state the condition in the value, not in whether the call happens. The same holds for `declare` (see [Component state](COMPONENT-STATE.md)), which makes one such call of its own.

`set` compares this recomposition's declaration only against the last one, so it is the right tool for a property only the composition writes. When a modifier or style writes the same property, the latest write stands ([Order and merge](MODIFIERS.md#order-and-merge)). See [Component state](COMPONENT-STATE.md) for a property the widget itself can also change.

### `update(value) { ... }` - for what the constructor already applied

If a text field's constructor takes `columns`, its node only needs to apply later changes.

```kotlin
update(columns) {
    this.columns = it
    revalidate()
}
```

<!--- CLEAR -->

`update` behaves like `set` but skips the first composition, so use it - and only it - for a value the `factory` passed to the constructor. `set` would write that value a second time on the composition that just created the component.

Reaching for the constructor does not excuse you from writing the value: a parameter consumed only there is honored once and then silently ignored, though it reads at the call site as reactive state. `update` reaches it on every pass that declares a different value; the constructor runs exactly once, when the node is built, and not again for as long as that same node lives.

A property that changes the size a component asks for needs a layout pass to go with it. Several Swing setters only invalidate - `JTextField.setColumns` and `JTextArea.setRows` among them - and nothing in the update pass asks for a layout on their behalf, so call `revalidate()` after the write.

### A property the look and feel decides

Some Swing properties have no fixed default - the installed look and feel decides them. Declare those as nullable, so `null` says "whatever the look and feel decides", and resolve them one of two ways.

Where the look and feel only publishes the value and nothing writes it onto the widget, read the key in the node's update. A split pane uses the look and feel's continuous layout setting when the caller leaves it unspecified.

```kotlin
set(continuousLayout) {
    isContinuousLayout = it ?: (UIManager.get("SplitPane.continuousLayout") as? Boolean ?: false)
}
```

<!--- CLEAR -->

Where a look and feel writes the property onto the widget itself, the key is not enough: a look and feel may install the property from a style table no key reaches, and reading the key would hand the widget a value it never carried. Declare those with `property`, over a `ComponentPropertyDescriptor` handle built once, folded into the modifier only while a value is declared:

```kotlin
private val DividerSizeProperty =
    ComponentPropertyDescriptor<JSplitPane, Int>(
        name = "dividerSize",
        read = { it.dividerSize },
        write = { pane, value -> pane.dividerSize = value },
    )

private fun SwingModifier.declaredDividerSize(dividerSize: Int?): SwingModifier =
    if (dividerSize == null) this else property(DividerSizeProperty, dividerSize)
```

<!--- CLEAR -->

Withdrawing the last declaration of the property hands the widget back the value its look and feel gave it. The descriptor's `restores` says what a withdrawal writes: the default `RestorePolicy.EverythingWritten` writes the original back, and `RestorePolicy.None` leaves the component as it is, for a property it offers no way to give back. A setter that changes other properties names them: `alsoOverwrites` for properties whose later declaration wins, and `resets` for properties the setter puts back to a default, which are rewritten right after the setter's write whichever side of it they are declared on. Declare the handle as a top-level `val`, as above, rather than inline at a call site. The `ComponentPropertyDescriptor` documentation says why.

### `init { ... }` - one-time setup after creation

In a text field's node update, place the initial selection after the text assignment.

```kotlin
set(text) { this.text = it }
init { selectAll() }
```

<!--- CLEAR -->

`init` runs once, on the pass that builds the component - reach for it when a one-time setup step needs a value `set`/`update` just computed, one the `factory` cannot see. The blocks run in the order the `update` lambda declares them, so declare `init` after the blocks whose values it reads.

## `onRelease` for cleanup

If your component holds a resource that must be released - a timer, a native handle, a registration on a shared bus - release it in `onRelease`. It runs once, when the node leaves the composition for good (the typed component is `this`):

```kotlin
SwingNode(
    factory = { ExpensiveComponent() },
    update = { /* ... */ },
    onRelease = { dispose() }, // this: ExpensiveComponent
)
```

`onRelease` is for your own resources. Listeners installed via `SwingModifier.listener` are detached automatically - you do not need to remove them in `onRelease`.

<!--- CLEAR -->

## A worked example: wrapping a stepper

The wrapper takes a `value` and reports user changes through `onValueChange`. Here `StepperView` stands for a component library's number stepper.

<!--- INCLUDE .*custom-04.*
import androidx.compose.runtime.Composable
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.node.declare
import org.jetbrains.compose.swing.node.rememberMirrorState
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.components.modifier.listener.changeListener
import org.jetbrains.compose.swing.components.style.Spinners
import org.jetbrains.compose.swing.style.ComponentStyleScope
import org.jetbrains.compose.swing.style.SwingComponentStyleScope
import org.jetbrains.compose.swing.style.SwingStyle
import org.jetbrains.compose.swing.style.SwingStyleKind
import org.jetbrains.compose.swing.style.styleable
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel
-->

```kotlin
class StepperView : JSpinner(SpinnerNumberModel())

@Composable
fun MySpinner(
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: SwingModifier = SwingModifier,
    style: SwingStyle<SwingComponentStyleScope> = SwingStyle,
    min: Int = 0,
    max: Int = 100,
    step: Int = 1,
) {
    val mirror = rememberMirrorState(value)
    SwingNode(
        factory = { StepperView() },
        // The component adds its own element onto the caller's modifier; the changeListener
        // builder owns the listener's lifecycle. The typed overload hands the spinner over as the
        // receiver, and `this` is needed because the composable's own `value` parameter shadows it.
        // The style comes last, so it applies after the caller's modifier.
        modifier =
            modifier
                .changeListener<StepperView> { mirror.report(this.value as Int, onValueChange) }
                .styleable(SpinnerKind, style),
        update = {
            // Reactive property updates: each block re-runs only when its value changes.
            set(min) { numberModel.minimum = it }
            set(max) { numberModel.maximum = it }
            set(step) { numberModel.stepSize = it }
            declare(value, mirror, { this.value as Int }, { this.value = it })
        },
    )
}

// The kind names the shared styles this component picks up, so a style provided for `Spinners` reaches it.
private val SpinnerKind =
    SwingStyleKind<SwingComponentStyleScope, Unit>(
        scope = { base, _ -> object : SwingComponentStyleScope, ComponentStyleScope by base {} },
        default = { applyNestedStyle(Spinners) },
    )

// A `StepperView` keeps the range and the step on its model, so that is where those parameters land.
private val StepperView.numberModel: SpinnerNumberModel get() = model as SpinnerNumberModel
```

<!--- KNIT example-custom-04.kt -->

The listener reports user steps through the mirror. A change event raised while applying the declared value does not call `onValueChange`. See [Component state](COMPONENT-STATE.md) for how the mirror settles the value after the callback.
