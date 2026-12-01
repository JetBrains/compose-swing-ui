// Copyright 2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.compose.swing.detekt

import kotlin.test.Test

class NoUselessWrapperFunctionsTest {
    @Test
    fun `reports plain passthrough wrapper`() {
        assertSingleFinding(
            """
            fun bar(x: Int) = Unit
            fun foo(x: Int) = bar(x)
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `reports constructor wrapper`() {
        assertSingleFinding(
            """
            class MyClass
            fun create() = MyClass()
            """.trimIndent(),
            "create",
        )
    }

    @Test
    fun `reports builder-style passthrough`() {
        assertSingleFinding(
            """
            class User(name: String)
            fun build(name: String) = User(name)
            """.trimIndent(),
            "build",
        )
    }

    @Test
    fun `reports default-adding wrapper`() {
        assertSingleFinding(
            """
            fun bar(x: Int) = Unit
            fun foo(x: Int = 5) = bar(x)
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `reports visibility-narrowing wrapper`() {
        assertSingleFinding(
            """
            fun publicHelper() = Unit
            private fun foo() = publicHelper()
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `reports argument-rename wrapper`() {
        assertSingleFinding(
            """
            fun bar(userName: String) = Unit
            fun foo(name: String) = bar(userName = name)
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `reports argument-reorder wrapper`() {
        assertSingleFinding(
            """
            fun bar(a: String, b: String) = Unit
            fun foo(a: String, b: String) = bar(b, a)
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `reports extension-form passthrough wrapper`() {
        assertSingleFinding(
            """
            fun String.bar() = Unit
            fun foo(value: String) = value.bar()
            """.trimIndent(),
            "foo",
        )
    }

    @Test
    fun `does not report overload forwarder to original function`() {
        assertNoFindings(
            """
            fun describe(a: Int, b: String) = Unit
            fun describe(b: String, a: Int) = describe(a, b)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report same-count overload forwarder to original function`() {
        assertNoFindings(
            """
            fun show(a: CharSequence, b: Int) = Unit
            fun show(b: Int, a: String) = show(a, b)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report member overload forwarder to original function`() {
        assertNoFindings(
            """
            class NativeApi {
                fun describe(a: Int, b: String) = Unit
                fun describe(b: String, a: Int) = describe(a, b)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report factory constructing a private same-file type`() {
        assertNoFindings(
            """
            interface Api
            private class Impl(value: Int) : Api
            fun api(value: Int): Api = Impl(value)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a companion function that builds through a private secondary constructor`() {
        assertNoFindings(
            """
            class PointerArray(size: Int) {
                private constructor(values: LongArray) : this(values.size)

                companion object {
                    fun pointerArrayOf(values: LongArray) = PointerArray(values)
                }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report annotated entry point wrapper`() {
        assertNoFindings(
            """
            annotation class EntryPoint
            fun bar(x: Int) = Unit
            @EntryPoint
            fun foo(x: Int) = bar(x)
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a nested implementation behind a factory operator`() {
        assertNoFindings(
            """
            interface Api {
                companion object {
                    operator fun invoke(value: Int): Api = Impl(value)
                }

                private class Impl(value: Int) : Api
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report transformed delegation to another class`() {
        assertNoFindings(
            """
            class OtherApi {
                fun nativeFunction(name: String) = Unit
            }
            class NativeApi {
                val other = OtherApi()
                fun nativeFunction(value: Int) = other.nativeFunction(value.toString())
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report a function whose call resolves to itself`() {
        assertNoFindings("fun nativeFunction(value: Int): Unit = nativeFunction(value)")
    }

    @Test
    fun `does not report an operator function whose call syntax is the API`() {
        assertNoFindings(
            """
            class Store {
                fun put(key: String, value: Int) = Unit
            }
            operator fun Store.set(key: String, value: Int) = put(key, value)
            """.trimIndent(),
        )
    }

    @Test
    fun `reports parameter member access passthrough wrapper`() {
        assertSingleFinding(
            """
            class OutputFile(val name: String)
            fun isSharedLibraryFileName(name: String): Boolean {
                return name.length > 1
            }
            fun isSharedLibraryOutput(outputFile: OutputFile) = isSharedLibraryFileName(outputFile.name)
            """.trimIndent(),
            "isSharedLibraryOutput",
        )
    }

    @Test
    fun `reports private delegate with parameter-derived argument`() {
        assertSingleFinding(
            $$"""
            class IrClass(val name: Name)
            class Name {
                fun asString(): String = "Paint"
            }
            private fun generatedJvmNativeOwnerClassName(kotlinName: String): String = "${kotlinName}NativeKt"
            private fun resolveJvmOwnerClassName(irClass: IrClass): String =
                generatedJvmNativeOwnerClassName(irClass.name.asString())
            """.trimIndent(),
            "resolveJvmOwnerClassName",
        )
    }

    @Test
    fun `does not report parameter member access that hides private state`() {
        assertNoFindings(
            """
            class OutputFile(private val name: String) {
                fun isSharedLibraryOutput(other: OutputFile) = isSharedLibraryFileName(other.name)
            }
            fun isSharedLibraryFileName(name: String): Boolean {
                return name.length > 1
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report wrapper that expands a parameter into multiple constructor fields`() {
        assertNoFindings(
            """
            data class NativeTypeSignature(val cType: String, val jniType: String)
            data class TypeMapping(val cType: String, val jniType: String)
            fun typeMapping(native: NativeTypeSignature) = TypeMapping(
                cType = native.cType,
                jniType = native.jniType,
            )
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report transformed argument`() {
        assertNoFindings(
            """
            fun bar(x: String) = Unit
            fun foo(x: String) = bar(x.trim())
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report public member that forwards to a private member of the same class`() {
        assertNoFindings(
            """
            class SourceRewriter {
                fun rewriteJavaFile(source: String): String = rerootPackages(source)
                fun rewriteKotlinFile(source: String): String = "k" + rerootPackages(source)
                private fun rerootPackages(source: String): String = source + "!"
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report interface default method that forwards`() {
        assertNoFindings(
            """
            fun helper(value: Int): Int = value + 1
            interface Backend {
                fun build(value: Int): Int = helper(value)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report an open member calling a top-level function`() {
        assertNoFindings(
            """
            fun helper(value: Int): Int = value + 1
            open class Backend {
                open fun build(value: Int): Int = helper(value)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `does not report override passthrough`() {
        assertNoFindings(
            """
            fun helper(x: Int) = Unit
            interface Base {
                fun foo(x: Int)
            }
            class Impl : Base {
                override fun foo(x: Int) = helper(x)
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `reports final non-override passthrough with the same body as an override`() {
        assertSingleFinding(
            """
            fun helper(x: Int) = Unit
            fun bar(x: Int) = helper(x)
            """.trimIndent(),
            "bar",
        )
    }

    @Test
    fun `does not report actual declaration that forwards`() {
        assertNoFindings(
            """
            fun helper(value: Int): Int = value + 1
            actual fun build(value: Int): Int = helper(value)
            """.trimIndent(),
            allowCompilationErrors = true,
        )
    }

    @Test
    fun `does not report bodies with more than one statement`() {
        assertNoFindings(
            """
            fun bar(x: Int) = x
            fun foo(x: Int): Int {
                println(x)
                return bar(x)
            }
            """.trimIndent(),
        )
    }
}
