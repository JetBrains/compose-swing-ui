/*
 * Copyright 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.compose.swing.rules.runtime

import org.jetbrains.compose.swing.rules.ComposeSwingRuleReporter
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.annotations.KaAnnotation
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.analysis.api.types.KaFlexibleType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.KaTypeParameterType
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtCallExpression

private val containerTypes =
    setOf(
        "androidx.collection.ArraySet",
        "androidx.collection.CircularArray",
        "androidx.collection.FloatObjectMap",
        "androidx.collection.IntObjectMap",
        "androidx.collection.LongObjectMap",
        "androidx.collection.LruCache",
        "androidx.collection.ObjectFloatMap",
        "androidx.collection.ObjectIntMap",
        "androidx.collection.ObjectLongMap",
        "androidx.collection.OrderedScatterSet",
        "androidx.collection.ScatterMap",
        "androidx.collection.SparseArrayCompat",
        "androidx.lifecycle.LiveData",
        "arrow.core.Either",
        "arrow.core.Option",
        "com.google.common.base.Optional",
        "com.google.common.collect.Multimap",
        "com.google.common.collect.Table",
        "java.util.Collection",
        "java.util.Map",
        "kotlin.Pair",
        "kotlin.Result",
        "kotlin.Triple",
        "kotlin.collections.Collection",
        "kotlin.collections.Map",
        "kotlinx.collections.immutable.ImmutableCollection",
        "kotlinx.collections.immutable.ImmutableMap",
        "kotlinx.coroutines.flow.Flow",
    )

private val doNotRetainId = ClassId.topLevel(FqName("androidx.compose.runtime.annotation.DoNotRetain"))

private fun KaType.unwrapped(): KaType = if (this is KaFlexibleType) lowerBound else this

private fun KaSession.hasError(type: KaType): Boolean =
    type is KaErrorType ||
        (type is KaClassType && type.typeArguments.any { argument -> argument.type?.let { hasError(it) } == true })

private fun KaSession.containerParameters(type: KaType): List<KaType> {
    val classType = type.unwrapped() as? KaClassType ?: return emptyList()
    val isContainer =
        (sequenceOf<KaType>(classType) + classType.allSupertypes).any {
            (it as? KaClassType)?.classId?.asFqNameString() in containerTypes
        }
    return if (isContainer) classType.typeArguments.mapNotNull { it.type } else emptyList()
}

internal fun KaSession.doNotRetainAnnotation(type: KaType): KaAnnotation? {
    val unwrapped = type.unwrapped()
    return unwrapped.expandedSymbol
        ?.annotations
        ?.get(doNotRetainId)
        ?.firstOrNull()
        ?: unwrapped.directSupertypes.firstNotNullOfOrNull {
            it.expandedSymbol
                ?.annotations
                ?.get(doNotRetainId)
                ?.firstOrNull()
        }
        ?: containerParameters(unwrapped).firstNotNullOfOrNull { doNotRetainAnnotation(it) }
}

internal fun KaSession.typeText(type: KaType): String =
    when (val unwrapped = type.unwrapped()) {
        is KaClassType -> {
            unwrapped.classId.asFqNameString() +
                if (unwrapped.typeArguments.isEmpty()) {
                    ""
                } else {
                    unwrapped.typeArguments.joinToString(", ", "<", ">") { argument ->
                        argument.type?.let { typeText(it) } ?: "*"
                    }
                }
        }

        is KaTypeParameterType -> {
            unwrapped.name.asString()
        }

        else -> {
            ""
        }
    }

internal fun checkRetainTypes(
    expression: KtCallExpression,
    reporter: ComposeSwingRuleReporter,
    message: KaSession.(KaType, Boolean) -> String?,
) {
    analyze(expression) {
        val call = expression.resolveToCall()?.successfulFunctionCallOrNull() ?: return@analyze
        val id = call.symbol.callableId ?: return@analyze
        if (id.packageName.asString() != "androidx.compose.runtime.retain" || id.callableName.asString() != "retain") {
            return@analyze
        }
        val location = expression.calleeExpression ?: expression
        expression.expressionType?.takeUnless { hasError(it) }?.let { type ->
            this.message(type, false)?.let { reporter.report(location, it) }
        }
        expression.valueArguments.forEach { argument ->
            val value = argument.getArgumentExpression() ?: return@forEach
            val type = value.expressionType?.takeUnless { hasError(it) } ?: return@forEach
            this.message(type, true)?.let { reporter.report(location, it) }
        }
    }
}
