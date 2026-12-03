# Module swing-ui-style

Styles for Compose Swing UI. A `SwingStyle` sets the properties of one component, such as its colors, font and sizes, through setters on a style scope. A container can provide nested styles, keyed by `NestedStyleKey`, to the descendants that apply the key. A style local, built with `styleLocalOf`, is a property a descendant inherits from the nearest styled ancestor. `SwingModifier.styleable` styles a composable that takes no `style` parameter, and `animate` inside a style block changes the writes it wraps over time.

The public packages are under `org.jetbrains.compose.swing.style`.

## Usage

A component takes a `style` parameter next to its `modifier`. A container provides a nested style to the components below it.

```kotlin
Panel(
    style = {
        provideNestedStyle(AllComponents) { enabled(false) }
        provideNestedStyle(Labels) { background(card) }
    },
) {
    Label("disabled, on the card color")
    Label("own style wins", style = { enabled(true) })
}
```

A component's properties go in its `style`. A listener, a parent-layout declaration or a decoration goes in its `SwingModifier`; see [Styles](../docs/STYLES.md#style-or-modifier).

## Related

- [Compose Swing UI](../README.md) - project overview and quick start.
- [Styles](../docs/STYLES.md) - concepts, nested styles, style locals and authoring.
- [`swing-ui-core`](../swing-ui-core/README.md) - the core library.
