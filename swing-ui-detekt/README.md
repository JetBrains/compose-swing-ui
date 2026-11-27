# Module swing-ui-detekt

Detekt rules for Compose Swing UI and the Compose runtime. Add `swing-ui-detekt` to `detektPlugins` to load the rules.

[Static analysis](../docs/STATIC-ANALYSIS.md) explains what each public rule reports and shows a better pattern.

See [`META-INF/NOTICE`](src/main/resources/META-INF/NOTICE) for source attribution.

## Usage

```kotlin
plugins {
    kotlin("jvm")
    id("dev.detekt")
}

dependencies {
    implementation("org.jetbrains.compose.swing:swing-ui:<version>")
    detektPlugins("org.jetbrains.compose.swing:swing-ui-detekt:<version>")
}
```

Use `buildUponDefaultConfig` to apply the bundled defaults alongside your own configuration.

```kotlin
detekt {
    buildUponDefaultConfig.set(true)
    config.setFrom(file("config/detekt.yml"))
}
```

Use the guide's rule-set IDs as top-level keys in your Detekt YAML. Put each rule ID under its rule set.

The `RestrictedApi` rule needs the build to supply Maven coordinates; [Static analysis](../docs/STATIC-ANALYSIS.md#restrictedapi) shows the convention.

Run `detektMain`, `detektTest`, or the type-resolving task for your source set to include rules that need type information.

Set `failOnSeverity` to `Warning` to make warnings fail the build, or to `Info` to make every report fail it.

## Platform-specific calls

Use `additionalReportedFunctions` under a rule to include platform methods with the same behavior as its built-in calls. List fully qualified function names. Each entry matches all overloads of that declaration and its overrides, including calls through import aliases.

```yaml
compose-swing-core:
  BlockingCallInComposition:
    additionalReportedFunctions:
      - com.example.storage.Archive.loadBlocking
```

| Rule | Calls to add |
|---|---|
| `BlockingCallInComposition` | Functions that can block the event dispatch thread |
| `DirectSchedulingInSwingNode` | Functions that defer node work outside the node's validation queue |
| `SwingComponentTreeChangedInComposition` | Functions that change the Swing component tree or its layout |
| `SwingInvalidationInComposition` | Functions that request Swing layout or validation |
| `SynchronousRecursiveValidation` | Functions that synchronously validate or lay out a whole component subtree |
| `WorkScheduledDuringComposition` | Functions that enqueue or start work during composition |

## Related

- [`swing-ui-core`](../swing-ui-core/README.md) - the core library.
- [Writing components](../docs/CUSTOM-COMPONENTS.md) - designing and writing a component the rules apply to.
