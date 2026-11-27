// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.experimental

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaPartiallyAppliedSymbol
import org.jetbrains.kotlin.analysis.api.resolution.KaReceiverValue
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import java.lang.reflect.Method

// This file is the only place in the module that reaches members the Analysis API marks experimental, and it
// reaches them by reflection. The rules run in the Analysis API the build analyzes with and in the one the IDE
// loads them into, whose version follows the IDE. An experimental member can be renamed or removed in
// either, and a compiled call to a member that is gone fails with NoSuchMethodError when the rule runs. Looked
// up by name once, a missing member is null instead: callers treat it as unknown and report nothing, and
// `unresolvedMembers` makes ExperimentalAnalysisApiTest fail against the build's Analysis API.
//
// These signatures were verified in the Analysis API bundled with detekt 2.0.0-alpha.6 and in Kotlin 2.5.0
// and 2.5.20. In detekt's version, only KaContextParameterOwnerSymbol exposes `contextParameters`, so the
// lookup also tries that interface when KaCallableSymbol has no getter.

private val loader: ClassLoader? = KaSession::class.java.classLoader

private fun analysisClass(name: String): Class<*>? = runCatching { Class.forName(name, false, loader) }.getOrNull()

private fun analysisMethod(
    owner: String,
    name: String,
    vararg parameters: Class<*>,
): Method? = analysisClass(owner)?.let { runCatching { it.getMethod(name, *parameters) }.getOrNull() }

private val contextParametersGetter: Method? by lazy {
    listOf(
        "org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol",
        "org.jetbrains.kotlin.analysis.api.symbols.markers.KaContextParameterOwnerSymbol",
    ).firstNotNullOfOrNull { analysisMethod(it, "getContextParameters") }
}

private val contextArgumentsGetter: Method? by lazy {
    analysisMethod("org.jetbrains.kotlin.analysis.api.resolution.KaPartiallyAppliedSymbol", "getContextArguments")
}

private val containingJvmClassNameGetter: Method? by lazy {
    analysisMethod(
        "org.jetbrains.kotlin.analysis.api.components.KaJavaInteroperabilityComponent",
        "getContainingJvmClassName",
        KaCallableSymbol::class.java,
    )
}

/**
 * The dotted JVM class that holds [symbol] in a compiled library; `containingJvmClassName` is marked experimental
 * and the PSI of a library symbol is not available in a standalone analysis. Null when the getter is unavailable
 * or the symbol has no class, which callers treat as an unknown declaring library.
 */
internal fun containingJvmClassName(
    session: KaSession,
    symbol: KaCallableSymbol,
): String? {
    val getter = containingJvmClassNameGetter?.takeIf { it.declaringClass.isInstance(session) } ?: return null
    return runCatching { getter.invoke(session, symbol) as? String }.getOrNull()
}

/**
 * The types of [symbol]'s context parameters; the getter is marked experimental and no stable member exposes
 * a library callable's context parameters. Null when the getter is unavailable, which callers treat as no finding.
 */
internal fun contextParameterTypes(symbol: KaCallableSymbol): List<KaType>? {
    val getter = contextParametersGetter?.takeIf { it.declaringClass.isInstance(symbol) }
    val parameters = getter?.let { runCatching { it.invoke(symbol) as? List<*> }.getOrNull() }
    return parameters?.mapNotNull { (it as? KaCallableSymbol)?.returnType }
}

/**
 * The context arguments a call passes through [symbol]; `contextArguments` is marked experimental and the
 * declared parameter types of a binary callee are not reachable by a stable form. Null when unavailable,
 * which callers treat as unknown, never as no context arguments.
 */
internal fun contextArguments(symbol: KaPartiallyAppliedSymbol<*, *>): List<KaReceiverValue>? {
    val getter = contextArgumentsGetter ?: return null
    return runCatching { getter.invoke(symbol) as? List<*> }.getOrNull()?.filterIsInstance<KaReceiverValue>()
}

/** The names of the experimental members this file could not find on the running Analysis API. */
internal fun unresolvedMembers(): List<String> =
    listOfNotNull(
        "KaCallableSymbol.contextParameters".takeIf { contextParametersGetter == null },
        "KaPartiallyAppliedSymbol.contextArguments".takeIf { contextArgumentsGetter == null },
        "KaJavaInteroperabilityComponent.containingJvmClassName".takeIf { containingJvmClassNameGetter == null },
    )
