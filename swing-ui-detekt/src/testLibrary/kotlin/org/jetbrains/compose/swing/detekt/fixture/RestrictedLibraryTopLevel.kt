// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt.fixture

import androidx.annotation.RestrictTo

/** A top-level function compiled apart from the rule tests, restricted to the library. */
@RestrictTo(RestrictTo.Scope.LIBRARY)
fun restrictedTopLevelFunction(): Unit = Unit

/** A top-level property compiled apart from the rule tests, restricted to the library. */
@get:RestrictTo(RestrictTo.Scope.LIBRARY)
val restrictedTopLevelProperty: Int = 0

/** A top-level function compiled apart from the rule tests, with no restriction. */
fun unrestrictedTopLevelFunction(): Unit = Unit
