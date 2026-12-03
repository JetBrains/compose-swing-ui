// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules

import io.nlopez.compose.rules.ComposableAnnotationNaming
import io.nlopez.compose.rules.ComputedStateNeverEqualPolicy
import io.nlopez.compose.rules.ContentSlotReused
import io.nlopez.compose.rules.ContentTrailingLambda
import io.nlopez.compose.rules.MutableParameters
import io.nlopez.compose.rules.MutableStateParameter
import io.nlopez.compose.rules.ParameterNaming
import io.nlopez.compose.rules.StateParameter
import io.nlopez.compose.rules.UnstableCollections
import org.jetbrains.compose.swing.rules.androidx.ArgumentOutsideDeclaredRange
import org.jetbrains.compose.swing.rules.androidx.RestrictedApi
import org.jetbrains.compose.swing.rules.androidx.VisibleForTests
import org.jetbrains.compose.swing.rules.animation.UnusedAnimatedContentTargetState
import org.jetbrains.compose.swing.rules.animation.UnusedTransitionTargetState
import org.jetbrains.compose.swing.rules.components.PreferComposableCells
import org.jetbrains.compose.swing.rules.components.RevealApiBypassed
import org.jetbrains.compose.swing.rules.components.SwingNodeFactoryBuildsWrappedComponent
import org.jetbrains.compose.swing.rules.components.UnheldColumnComparator
import org.jetbrains.compose.swing.rules.core.BlockingCallInComposition
import org.jetbrains.compose.swing.rules.core.ComposableNestingDepth
import org.jetbrains.compose.swing.rules.core.ConditionHoist
import org.jetbrains.compose.swing.rules.core.ContentEmitterReturningValues
import org.jetbrains.compose.swing.rules.core.DirectSchedulingInSwingNode
import org.jetbrains.compose.swing.rules.core.LambdaParameterEventTrailing
import org.jetbrains.compose.swing.rules.core.ListenerAddedInComposition
import org.jetbrains.compose.swing.rules.core.MultipleContentEmitters
import org.jetbrains.compose.swing.rules.core.StateHolderApiBypassed
import org.jetbrains.compose.swing.rules.core.SwingComponentInComposableSignature
import org.jetbrains.compose.swing.rules.core.SwingComponentTreeChangedInComposition
import org.jetbrains.compose.swing.rules.core.SwingInvalidationInComposition
import org.jetbrains.compose.swing.rules.core.SwingStyleWithoutDefault
import org.jetbrains.compose.swing.rules.core.SynchronousRecursiveValidation
import org.jetbrains.compose.swing.rules.core.ThrowawayComponent
import org.jetbrains.compose.swing.rules.core.ValidateRootOverride
import org.jetbrains.compose.swing.rules.core.WorkScheduledDuringComposition
import org.jetbrains.compose.swing.rules.core.modifier.ComposableSwingModifierFactory
import org.jetbrains.compose.swing.rules.core.modifier.ContentLambdaTakesModifier
import org.jetbrains.compose.swing.rules.core.modifier.ModifierComposed
import org.jetbrains.compose.swing.rules.core.modifier.ModifierMissing
import org.jetbrains.compose.swing.rules.core.modifier.ModifierNaming
import org.jetbrains.compose.swing.rules.core.modifier.ModifierNodeInspectableProperties
import org.jetbrains.compose.swing.rules.core.modifier.ModifierNotUsedAtRoot
import org.jetbrains.compose.swing.rules.core.modifier.ModifierReused
import org.jetbrains.compose.swing.rules.core.modifier.ModifierShouldBeForwardedToEveryBranch
import org.jetbrains.compose.swing.rules.core.modifier.MultipleSwingModifierParameters
import org.jetbrains.compose.swing.rules.core.modifier.ParameterOrder
import org.jetbrains.compose.swing.rules.core.modifier.RememberedSwingModifier
import org.jetbrains.compose.swing.rules.core.modifier.SwingModifierFactoryExtensionFunction
import org.jetbrains.compose.swing.rules.core.modifier.SwingModifierFactoryReturnType
import org.jetbrains.compose.swing.rules.core.modifier.SwingModifierThen
import org.jetbrains.compose.swing.rules.core.modifier.SwingModifierUnreferencedReceiver
import org.jetbrains.compose.swing.rules.core.modifier.SwingModifierWithoutDefault
import org.jetbrains.compose.swing.rules.core.node.MirrorStateBypassed
import org.jetbrains.compose.swing.rules.core.node.SwingNodeFactoryReadsDeclaredValue
import org.jetbrains.compose.swing.rules.core.node.SwingNodeFactoryReusesComponent
import org.jetbrains.compose.swing.rules.core.node.SwingNodeMixedWithContent
import org.jetbrains.compose.swing.rules.core.node.SwingNodeUpdateConditionalCall
import org.jetbrains.compose.swing.rules.core.node.SwingNodeUpdateIgnoresValue
import org.jetbrains.compose.swing.rules.core.node.SwingNodeUpdateRepeatsInvalidation
import org.jetbrains.compose.swing.rules.core.node.SwingNodeUpdateStoresCallback
import org.jetbrains.compose.swing.rules.core.node.SwingNodeUpdateWritesComponentPart
import org.jetbrains.compose.swing.rules.core.preview.PreviewAnnotationNaming
import org.jetbrains.compose.swing.rules.core.preview.PreviewNaming
import org.jetbrains.compose.swing.rules.core.preview.PreviewNeedsComposableAnnotation
import org.jetbrains.compose.swing.rules.core.preview.PreviewPublic
import org.jetbrains.compose.swing.rules.core.preview.PreviewSignature
import org.jetbrains.compose.swing.rules.foundation.ComponentBoundCallInDrawScope
import org.jetbrains.compose.swing.rules.foundation.PreferCanvasDrawing
import org.jetbrains.compose.swing.rules.foundation.PreferFoundationLayout
import org.jetbrains.compose.swing.rules.internal.MissingLicenseHeader
import org.jetbrains.compose.swing.rules.internal.NoUselessWrapperFunctions
import org.jetbrains.compose.swing.rules.internal.PreferImportsOverFqn
import org.jetbrains.compose.swing.rules.internal.PublicDataClass
import org.jetbrains.compose.swing.rules.runtime.AutoboxingStateValueProperty
import org.jetbrains.compose.swing.rules.runtime.ComposableLambdaParameterNaming
import org.jetbrains.compose.swing.rules.runtime.ComposableLambdaParameterPosition
import org.jetbrains.compose.swing.rules.runtime.ComposableNaming
import org.jetbrains.compose.swing.rules.runtime.CompositionLocalAllowlist
import org.jetbrains.compose.swing.rules.runtime.CompositionLocalNaming
import org.jetbrains.compose.swing.rules.runtime.ComputedStateWrite
import org.jetbrains.compose.swing.rules.runtime.CoroutineCreationDuringComposition
import org.jetbrains.compose.swing.rules.runtime.DefaultsVisibility
import org.jetbrains.compose.swing.rules.runtime.FlowOperatorInvokedInComposition
import org.jetbrains.compose.swing.rules.runtime.FrequentlyChangingValue
import org.jetbrains.compose.swing.rules.runtime.InvalidReadOnlyComposable
import org.jetbrains.compose.swing.rules.runtime.LambdaParameterInRestartableEffect
import org.jetbrains.compose.swing.rules.runtime.MissingNonRestartableComposable
import org.jetbrains.compose.swing.rules.runtime.MissingReadOnlyComposable
import org.jetbrains.compose.swing.rules.runtime.MutableCollectionMutableState
import org.jetbrains.compose.swing.rules.runtime.MutableStateAutoboxing
import org.jetbrains.compose.swing.rules.runtime.OpaqueUnitKey
import org.jetbrains.compose.swing.rules.runtime.ProduceStateDoesNotAssignValue
import org.jetbrains.compose.swing.rules.runtime.RememberContentMissing
import org.jetbrains.compose.swing.rules.runtime.RememberInComposition
import org.jetbrains.compose.swing.rules.runtime.RememberMissing
import org.jetbrains.compose.swing.rules.runtime.RememberReturnType
import org.jetbrains.compose.swing.rules.runtime.RememberSaveableSaverParameter
import org.jetbrains.compose.swing.rules.runtime.RetainRememberObserver
import org.jetbrains.compose.swing.rules.runtime.RetainUnitType
import org.jetbrains.compose.swing.rules.runtime.RetainingDoNotRetainType
import org.jetbrains.compose.swing.rules.runtime.StaleRememberUpdatedStateInRemember
import org.jetbrains.compose.swing.rules.runtime.StateFlowValueCalledInComposition
import org.jetbrains.compose.swing.rules.runtime.UnnecessaryComposable
import org.jetbrains.compose.swing.rules.runtime.UnnecessaryLaunchedEffect
import org.jetbrains.compose.swing.rules.runtime.VarsWithoutStateBacking

/** Every rule this library carries, by the id of the rule set that holds it. */
public object ComposeSwingRuleSets {
    /** The library's rules grouped by the APIs and conventions they check. */
    public val ruleSets: Map<String, List<ComposeSwingRule>> =
        mapOf(
            "compose-swing-core" to
                listOf(
                    BlockingCallInComposition,
                    ComposeRulesRule(
                        id = "ComposableNestingDepth",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Limit how deeply content emitters can be nested inside a @Composable",
                        configuredVisitor = ::ComposableNestingDepth,
                        activeByDefault = false,
                    ),
                    ParameterOrder,
                    ComposableSwingModifierFactory,
                    ConditionHoist,
                    ContentEmitterReturningValues,
                    ContentLambdaTakesModifier,
                    DirectSchedulingInSwingNode,
                    ComposeRulesRule(
                        id = "LambdaParameterEventTrailing",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Event lambda parameters should be placed at the end of parameter list",
                        configuredVisitor = ::LambdaParameterEventTrailing,
                    ),
                    ListenerAddedInComposition,
                    MirrorStateBypassed,
                    ModifierComposed,
                    ModifierMissing,
                    ComposeRulesRule(
                        id = "ModifierNaming",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Composable modifier parameters should use consistent names",
                        configuredVisitor = ::ModifierNaming,
                    ),
                    ModifierNodeInspectableProperties,
                    ComposeRulesRule(
                        id = "ModifierNotUsedAtRoot",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Modifier parameters should be used at the root level composable",
                        configuredVisitor = ::ModifierNotUsedAtRoot,
                    ),
                    ComposeRulesRule(
                        id = "ModifierReused",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Modifiers should not be reused",
                        configuredVisitor = ::ModifierReused,
                    ),
                    ModifierShouldBeForwardedToEveryBranch,
                    MultipleContentEmitters,
                    MultipleSwingModifierParameters,
                    PreviewAnnotationNaming,
                    PreviewNaming,
                    PreviewNeedsComposableAnnotation,
                    PreviewPublic,
                    PreviewSignature,
                    RememberedSwingModifier,
                    StateHolderApiBypassed,
                    SwingComponentInComposableSignature,
                    SwingComponentTreeChangedInComposition,
                    SwingInvalidationInComposition,
                    SwingModifierFactoryExtensionFunction,
                    SwingModifierFactoryReturnType,
                    SwingModifierThen,
                    SwingModifierUnreferencedReceiver,
                    SwingModifierWithoutDefault,
                    SwingNodeFactoryReadsDeclaredValue,
                    SwingNodeFactoryReusesComponent,
                    SwingNodeMixedWithContent,
                    SwingNodeUpdateConditionalCall,
                    SwingNodeUpdateIgnoresValue,
                    SwingNodeUpdateRepeatsInvalidation,
                    SwingNodeUpdateStoresCallback,
                    SwingNodeUpdateWritesComponentPart,
                    SwingStyleWithoutDefault,
                    SynchronousRecursiveValidation,
                    ThrowawayComponent,
                    ValidateRootOverride,
                    WorkScheduledDuringComposition,
                ),
            "compose-swing-foundation" to
                listOf(ComponentBoundCallInDrawScope, PreferFoundationLayout, PreferCanvasDrawing),
            "compose-swing-components" to
                listOf(
                    PreferComposableCells,
                    RevealApiBypassed,
                    SwingNodeFactoryBuildsWrappedComponent,
                    UnheldColumnComparator,
                ),
            "compose-swing-animation" to listOf(UnusedAnimatedContentTargetState, UnusedTransitionTargetState),
            "compose-runtime" to
                listOf(
                    AutoboxingStateValueProperty,
                    ComposeRulesRule(
                        id = "ComposableAnnotationNaming",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Composable annotation classes should be properly named",
                        visitor = ::ComposableAnnotationNaming,
                        findingMessage = COMPOSABLE_ANNOTATION_NAMING_MESSAGE,
                    ),
                    ComposableLambdaParameterNaming,
                    ComposableLambdaParameterPosition,
                    ComposableNaming,
                    CompositionLocalAllowlist,
                    CompositionLocalNaming,
                    ComposeRulesRule(
                        id = "ComputedStateNeverEqualPolicy",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "neverEqualPolicy should not be used with computedStateOf",
                        visitor = ::ComputedStateNeverEqualPolicy,
                        findingMessage = COMPUTED_STATE_NEVER_EQUAL_POLICY_MESSAGE,
                    ),
                    ComputedStateWrite,
                    ComposeRulesRule(
                        id = "ContentSlotReused",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Content lambda parameters should not be invoked more than once",
                        visitor = ::ContentSlotReused,
                        findingMessage = CONTENT_SLOT_REUSED_MESSAGE,
                    ),
                    ComposeRulesRule(
                        id = "ContentTrailingLambda",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Content lambda parameters should be placed at the end of parameter list",
                        visitor = ::ContentTrailingLambda,
                        findingMessage = CONTENT_TRAILING_LAMBDA_MESSAGE,
                    ),
                    CoroutineCreationDuringComposition,
                    ComposeRulesRule(
                        id = "DefaultsVisibility",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Composable function defaults should have appropriate visibility",
                        configuredVisitor = { DefaultsVisibility() },
                    ),
                    FlowOperatorInvokedInComposition,
                    FrequentlyChangingValue,
                    InvalidReadOnlyComposable,
                    LambdaParameterInRestartableEffect,
                    MissingNonRestartableComposable,
                    MissingReadOnlyComposable,
                    MutableCollectionMutableState,
                    ComposeRulesRule(
                        id = "MutableParams",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Composable function parameters should be immutable",
                        visitor = ::MutableParameters,
                        findingMessage = MUTABLE_PARAMS_MESSAGE,
                    ),
                    MutableStateAutoboxing,
                    ComposeRulesRule(
                        id = "MutableStateParam",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Avoid passing MutableState as a parameter",
                        visitor = ::MutableStateParameter,
                        findingMessage = MUTABLE_STATE_PARAM_MESSAGE,
                    ),
                    OpaqueUnitKey,
                    ComposeRulesRule(
                        id = "ParameterNaming",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Parameters in Composable functions should follow proper naming conventions",
                        visitor = ::ParameterNaming,
                        findingMessage = PARAMETER_NAMING_MESSAGE,
                    ),
                    ProduceStateDoesNotAssignValue,
                    ComposeRulesRule(
                        id = "RememberContentMissing",
                        severity = ComposeSwingRule.Severity.Warning,
                        description = "Movable content should be remembered",
                        visitor = ::RememberContentMissing,
                        findingMessage = REMEMBER_CONTENT_MISSING_MESSAGE,
                    ),
                    RememberInComposition,
                    RememberMissing,
                    RememberReturnType,
                    RememberSaveableSaverParameter,
                    RetainRememberObserver,
                    RetainUnitType,
                    RetainingDoNotRetainType,
                    StaleRememberUpdatedStateInRemember,
                    StateFlowValueCalledInComposition,
                    ComposeRulesRule(
                        id = "StateParam",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Avoid passing State as a parameter",
                        visitor = ::StateParameter,
                        findingMessage = STATE_PARAM_MESSAGE,
                    ),
                    UnnecessaryComposable,
                    UnnecessaryLaunchedEffect,
                    ComposeRulesRule(
                        id = "UnstableCollections",
                        severity = ComposeSwingRule.Severity.Info,
                        description = "Avoid using unstable collections in Composable function signatures",
                        visitor = ::UnstableCollections,
                        activeByDefault = false,
                        findingMessage = UNSTABLE_COLLECTIONS_MESSAGE,
                    ),
                    VarsWithoutStateBacking,
                ),
            "androidx-annotations" to
                listOf(
                    ArgumentOutsideDeclaredRange,
                    RestrictedApi,
                    VisibleForTests,
                ),
            "compose-swing-internal" to
                listOf(
                    MissingLicenseHeader,
                    NoUselessWrapperFunctions,
                    PreferImportsOverFqn,
                    PublicDataClass,
                ),
        )
}

private const val COMPOSABLE_ANNOTATION_NAMING_MESSAGE =
    "This annotation marks composable targets but its name is missing the `Composable` suffix. " +
        "The suffix makes its purpose clear at use sites. Rename the annotation to end in `Composable`."

private const val COMPUTED_STATE_NEVER_EQUAL_POLICY_MESSAGE =
    "Using `neverEqualPolicy()` with `computedStateOf` defeats all the skipping behavior it provides, " +
        "as every change in the states it reads will invalidate its readers. " +
        "Use the default policy (or `referentialEqualityPolicy()`), or read the state directly instead."

private const val CONTENT_SLOT_REUSED_MESSAGE =
    "This content slot is used in multiple places. Each use has its own state. " +
        "Invoke the slot once, or remember it as movable content if it needs to move between branches."

private const val CONTENT_TRAILING_LAMBDA_MESSAGE =
    "The main content parameter is followed by other parameters. This prevents callers from using trailing lambda " +
        "syntax for the content. Move the main content parameter to the end of the parameter list."

private const val MUTABLE_PARAMS_MESSAGE =
    "This composable takes a mutable parameter whose changes Compose cannot observe. " +
        "The UI may show stale data after a mutation. Pass an immutable value or use observable state."

private const val PARAMETER_NAMING_MESSAGE =
    "This event callback has a past-tense name. It describes an event as already completed " +
        "instead of naming what the callback handles. Rename it in the present tense."

private const val UNSTABLE_COLLECTIONS_MESSAGE =
    "This composable takes a collection type that the Compose compiler cannot infer as stable, " +
        "even when its element type is stable. That can limit when the compiler skips recomposition. " +
        "Use a Kotlinx immutable collection or wrap the collection in a genuinely immutable type marked `@Immutable`."

private const val MUTABLE_STATE_PARAM_MESSAGE =
    "This composable takes mutable state directly. That gives both the component and its caller control of " +
        "the same state. Pass the current value and callbacks so the caller owns changes. If the component must " +
        "update the state directly, give it a state holder with named, observable properties for the values it manages."

private const val STATE_PARAM_MESSAGE =
    "This composable takes a `State` object. That ties the component's inputs to how the caller stores its state. " +
        "Pass the current value and use callbacks to request changes."

private const val REMEMBER_CONTENT_MISSING_MESSAGE =
    "This movable content is created during composition without being remembered. " +
        "Recreating it gives it a new identity and can discard its state. Remember the movable content."
