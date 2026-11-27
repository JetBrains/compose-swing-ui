// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.rules.internal

import org.jetbrains.kotlin.psi.KtDotQualifiedExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The rule skips partial updates that construct the member's own class and default every parameter to the
 * corresponding receiver property. Other defaults leave the member eligible for reporting.
 */
internal fun WrapperCall.isCopyOfReceiver(function: KtNamedFunction): Boolean {
    val containingClass = function.containingClassOrObject ?: return false
    val calleeName = (call.calleeExpression as? KtNameReferenceExpression)?.getReferencedName()
    return receiver == null &&
        calleeName != null &&
        calleeName == containingClass.name &&
        function.valueParameters.isNotEmpty() &&
        function.valueParameters.all { parameter -> parameter.defaultsToOwnProperty() }
}

private fun KtParameter.defaultsToOwnProperty(): Boolean =
    (defaultValue as? KtDotQualifiedExpression)?.let { default ->
        default.receiverExpression is KtThisExpression &&
            (default.selectorExpression as? KtNameReferenceExpression)?.getReferencedName() == name
    } == true
