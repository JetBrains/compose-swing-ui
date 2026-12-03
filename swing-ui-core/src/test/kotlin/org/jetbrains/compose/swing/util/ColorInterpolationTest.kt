/*
 * Copyright 2024 The Android Open Source Project
 * Copyright 2026 JetBrains s.r.o. and contributors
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

package org.jetbrains.compose.swing.util

import java.awt.Color
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ColorInterpolationTest {
    @Test
    fun `a color returns the original endpoint at and beyond each limit`() {
        val start = Color(10, 20, 30, 40)
        val stop = Color(200, 150, 100, 250)

        assertSame(start, lerp(start, stop, 0f))
        assertSame(stop, lerp(start, stop, 1f))
        assertSame(start, lerp(start, stop, -1f))
        assertSame(stop, lerp(start, stop, 3f))
    }

    @Test
    fun `a color result equal to its stop is the stop itself`() {
        assertSame(Color.WHITE, lerp(Color.BLACK, Color.WHITE, 0.999f))
    }

    @Test
    fun `a color halfway is interpolated in Oklab`() {
        assertEquals(Color(99, 99, 99), lerp(Color.BLACK, Color.WHITE, 0.5f))
    }

    @Test
    fun `a color interpolates alpha separately`() {
        assertEquals(Color(0, 0, 0, 150), lerp(Color(0, 0, 0, 100), Color(0, 0, 0, 200), 0.5f))

        val transparentRed = Color(255, 0, 0, 0)
        for (alpha in 255 downTo 0) {
            val fraction = (255 - alpha) / 255f
            assertEquals(Color(255, 0, 0, alpha), lerp(Color.RED, transparentRed, fraction), "fraction $fraction")
        }
    }

    @Test
    fun `red to green interpolates in Oklab`() {
        assertRgbRamp(Color.GREEN, RED_TO_GREEN_RGB, lastStep = 255, tolerance = 0)
    }

    @Test
    fun lerpValues() {
        assertRgbRamp(Color.BLUE, RED_TO_BLUE_RGB, lastStep = 1000, tolerance = 1)
    }

    @Test
    fun `Oklab conversion gives the factory alpha lightness and chroma in order`() {
        val color = Color(255, 0, 0, 128)
        val converted =
            Oklab.fromColor(color) { alpha, lightness, a, b ->
                assertEquals(0.5019608f, alpha)
                assertEquals(0.6279554f, lightness, 0.000001f)
                assertEquals(0.2248631f, a, 0.000001f)
                assertEquals(0.1258463f, b, 0.000001f)
                Oklab.toColor(alpha, lightness, a, b)
            }

        assertEquals(color, converted)
    }

    private fun assertRgbRamp(
        stop: Color,
        rgbSamples: String,
        lastStep: Int,
        tolerance: Int,
    ) {
        val samples = rgbSamples.trim().split(Regex("\\s+"))
        assertEquals(lastStep + 1, samples.size)
        samples.forEachIndexed { step, rgb ->
            val expected = Color(rgb.hexToInt())
            val fraction = step.toFloat() / lastStep
            val actual = lerp(Color.RED, stop, fraction)

            assertTrue(abs(expected.red - actual.red) <= tolerance, "red at $fraction: $expected, got $actual")
            assertTrue(abs(expected.green - actual.green) <= tolerance, "green at $fraction: $expected, got $actual")
            assertTrue(abs(expected.blue - actual.blue) <= tolerance, "blue at $fraction: $expected, got $actual")
            assertEquals(255, actual.alpha, "alpha at $fraction")
        }
    }

    private companion object {
        private const val RED_TO_GREEN_RGB = """
            ff0000 ff0800 ff0f00 fe1400 fe1900 fe1c00 fe2000 fd2300 fd2600 fd2800 fd2b00 fc2d00 fc3000 fc3200 fc3400
            fb3600 fb3800 fb3a00 fb3b00 fa3d00 fa3f00 fa4000 fa4200 f94400 f94500 f94700 f94800 f84a00 f84b00 f84c00
            f74e00 f74f00 f75000 f75200 f65300 f65400 f65600 f55700 f55800 f55900 f55a00 f45c00 f45d00 f45e00 f35f00
            f36000 f36100 f26200 f26300 f26400 f16600 f16700 f16800 f16900 f06a00 f06b00 f06c00 ef6d00 ef6e00 ee6f00
            ee7000 ee7100 ed7200 ed7300 ed7400 ec7500 ec7600 ec7700 eb7700 eb7800 eb7900 ea7a00 ea7b00 e97c00 e97d00
            e97e00 e87f00 e88000 e88100 e78100 e78200 e68300 e68400 e68500 e58600 e58700 e48700 e48800 e38900 e38a00
            e38b00 e28c00 e28d00 e18d00 e18e00 e08f00 e09000 e09100 df9100 df9200 de9300 de9400 dd9500 dd9500 dc9600
            dc9700 db9800 db9900 da9900 da9a00 d99b00 d99c00 d89d00 d89d00 d79e00 d79f00 d6a000 d6a000 d5a100 d5a200
            d4a300 d4a400 d3a400 d3a500 d2a600 d2a700 d1a700 d0a800 d0a900 cfaa00 cfaa00 ceab00 ceac00 cdac00 ccad00
            ccae00 cbaf00 cbaf00 cab000 c9b100 c9b200 c8b200 c7b300 c7b400 c6b400 c6b500 c5b600 c4b700 c4b700 c3b800
            c2b900 c2ba00 c1ba00 c0bb00 bfbc00 bfbc00 bebd00 bdbe00 bdbe00 bcbf00 bbc000 bac100 bac100 b9c200 b8c300
            b7c300 b7c400 b6c500 b5c500 b4c600 b3c700 b3c800 b2c800 b1c900 b0ca00 afca00 aecb00 aecc00 adcc00 accd00
            abce00 aace00 a9cf00 a8d000 a7d000 a6d100 a5d200 a4d200 a3d300 a2d400 a1d400 a0d500 9fd600 9ed600 9dd700
            9cd800 9bd800 9ad900 99da00 98db00 97db00 96dc00 94dd00 93dd00 92de00 91de00 90df00 8ee000 8de000 8ce100
            8be200 89e200 88e300 87e400 85e400 84e500 82e600 81e600 7fe700 7ee800 7ce800 7be900 79ea00 78ea00 76eb00
            74ec00 72ec00 71ed00 6fee00 6dee00 6bef00 69f000 67f000 65f100 63f100 61f200 5ef300 5cf300 5af400 57f500
            55f500 52f600 4ff700 4cf700 49f800 45f900 42f900 3efa00 3afb00 36fb00 31fc00 2bfc00 25fd00 1dfe00 12fe00
            00ff00
            """

        // AndroidX ColorTest.lerpValues stores these RGB values with an opaque alpha channel.
        private const val RED_TO_BLUE_RGB = """
            ff0000 ff0102 fe0203 fe0305 fe0507 fe0609 fe070a fd080c fd090d fd0b0f fd0b10 fc0d11 fc0e13 fc0e13 fc1015
            fc1116 fb1117 fb1218 fb1319 fb1319 fa141a fa151b fa151c fa161d f9171d f9181e f9181f f91920 f91920 f81a21
            f81a22 f81b22 f81b23 f71c24 f71d24 f71d25 f71d26 f71e26 f61e27 f61f27 f61f28 f62028 f52029 f5212a f5212a
            f5222b f4222b f4222c f4232c f4232d f4232d f3242e f3242e f3252f f3252f f22530 f22630 f22631 f22631 f22732
            f12732 f12833 f12833 f12833 f02934 f02935 f02935 f02935 ef2a36 ef2a36 ef2b37 ef2b37 ef2b37 ee2b38 ee2c38
            ee2c39 ee2c39 ed2c3a ed2d3a ed2d3a ed2d3b ed2e3b ec2e3b ec2e3c ec2f3c ec2f3d eb2f3d eb2f3e eb2f3e eb303e
            ea303f ea303f ea313f ea3140 ea3140 e93141 e93141 e93241 e93242 e83242 e83342 e83343 e83343 e73343 e73344
            e73444 e73444 e63445 e63445 e63546 e63546 e63546 e53547 e53547 e53647 e53648 e43648 e43648 e43648 e43749
            e43749 e33749 e3374a e3384a e3384a e2384b e2384b e2384b e2384c e1394c e1394c e1394d e1394d e1394d e03a4e
            e03a4e e03a4e e03a4f df3a4f df3b4f df3b50 df3b50 df3b50 de3b50 de3b51 de3c51 de3c51 dd3c52 dd3c52 dd3c52
            dd3c53 dd3d53 dc3d53 dc3d53 dc3d54 dc3d54 db3d54 db3d55 db3e55 db3e55 da3e55 da3e56 da3e56 da3e56 da3f57
            d93f57 d93f57 d93f57 d93f58 d83f58 d84058 d84059 d84059 d84059 d74059 d7405a d7405a d7415a d6415b d6415b
            d6415b d6415b d5415c d5415c d5425c d5425c d5425d d4425d d4425d d4425e d4425e d3425e d3435e d3435f d3435f
            d2435f d2435f d24360 d24360 d24360 d14460 d14461 d14461 d14461 d04461 d04462 d04462 d04462 cf4562 cf4563
            cf4563 cf4563 cf4564 ce4564 ce4564 ce4564 ce4565 cd4665 cd4665 cd4665 cd4666 cc4666 cc4666 cc4666 cc4667
            cc4767 cb4767 cb4767 cb4768 cb4768 ca4768 ca4768 ca4769 ca4769 ca4769 c94769 c9486a c9486a c9486a c8486a
            c8486a c8486b c8486b c7486b c7486c c7496c c7496c c7496c c6496d c6496d c6496d c6496d c5496d c5496e c5496e
            c5496e c54a6e c44a6f c44a6f c44a6f c44a6f c34a70 c34a70 c34a70 c34a70 c24a70 c24a71 c24b71 c24b71 c24b71
            c14b72 c14b72 c14b72 c14b72 c04b73 c04b73 c04b73 c04b73 c04b74 bf4b74 bf4c74 bf4c74 bf4c74 be4c75 be4c75
            be4c75 be4c75 bd4c76 bd4c76 bd4c76 bd4c76 bc4c77 bc4c77 bc4c77 bc4d77 bc4d78 bb4d78 bb4d78 bb4d78 bb4d78
            ba4d79 ba4d79 ba4d79 ba4d79 b94d79 b94d7a b94d7a b94d7a b94e7a b84e7b b84e7b b84e7b b84e7b b74e7b b74e7c
            b74e7c b74e7c b74e7c b64e7d b64e7d b64e7d b64e7d b54e7e b54f7e b54e7e b54f7e b44f7e b44f7f b44f7f b44f7f
            b44f7f b34f80 b34f80 b34f80 b34f80 b24f80 b24f81 b24f81 b24f81 b24f81 b14f81 b14f82 b15082 b15082 b05082
            b05083 b05083 b05083 b05083 af5083 af5084 af5084 ae5084 ae5084 ae5084 ae5085 ae5085 ad5085 ad5085 ad5086
            ad5086 ac5086 ac5086 ac5086 ac5187 ab5087 ab5187 ab5187 ab5187 ab5188 aa5188 aa5188 aa5188 aa5189 a95189
            a95189 a95189 a95189 a9518a a8518a a8518a a8518a a8518a a7518b a7518b a7518b a7518b a6518b a6518c a6518c
            a6518c a6528c a5528d a5528d a5528d a5528d a4528d a4528e a4528e a4528e a4528e a3528e a3528f a3528f a2528f
            a2528f a2528f a25290 a25290 a15290 a15290 a15290 a15291 a05291 a05291 a05291 a05291 a05292 9f5292 9f5292
            9f5292 9f5292 9e5293 9e5293 9e5293 9e5293 9d5293 9d5294 9d5394 9d5294 9d5394 9c5395 9c5395 9c5395 9c5395
            9b5395 9b5396 9b5396 9b5396 9b5396 9a5396 9a5397 9a5397 9a5397 995397 995397 995398 995398 985398 985398
            985398 985398 975399 975399 975399 975399 97539a 96539a 96539a 96539a 96539a 95539b 95539b 95539b 95539b
            94539b 94539c 94539c 94539c 94539c 93539c 93539d 93539d 93539d 92539d 92539d 92539d 92539e 92539e 91539e
            91539e 91539f 90539f 90539f 90539f 90539f 9053a0 8f53a0 8f53a0 8f53a0 8f53a0 8e53a1 8e53a1 8e53a1 8e53a1
            8e53a1 8d53a1 8d53a2 8d53a2 8d53a2 8c53a2 8c53a2 8c53a3 8c53a3 8b53a3 8b53a3 8b53a4 8b53a4 8b53a4 8a53a4
            8a53a4 8a53a4 8a53a5 8953a5 8953a5 8953a5 8953a5 8853a6 8853a6 8853a6 8853a6 8753a6 8753a7 8753a7 8753a7
            8753a7 8653a7 8653a8 8653a8 8653a8 8553a8 8553a8 8553a8 8553a9 8453a9 8453a9 8453a9 8453a9 8353aa 8353aa
            8353aa 8353aa 8353ab 8252ab 8253ab 8253ab 8252ab 8152ab 8152ac 8152ac 8152ac 8052ac 8052ac 8052ad 8052ad
            8052ad 7f52ad 7f52ad 7f52ae 7f52ae 7e52ae 7e52ae 7e52ae 7e52ae 7d52af 7d52af 7d52af 7d52af 7c52af 7c52b0
            7c52b0 7c52b0 7c52b0 7b52b0 7b52b1 7b52b1 7b52b1 7a52b1 7a52b1 7a52b2 7a52b2 7952b2 7952b2 7952b2 7951b2
            7851b3 7851b3 7851b3 7851b3 7851b4 7751b4 7751b4 7751b4 7751b4 7651b4 7651b5 7651b5 7651b5 7551b5 7551b5
            7551b6 7551b6 7451b6 7451b6 7451b6 7451b7 7451b7 7351b7 7351b7 7351b7 7351b7 7251b8 7250b8 7250b8 7250b8
            7150b8 7150b9 7150b9 7150b9 7050b9 7050b9 7050b9 7050ba 6f50ba 6f50ba 6f50ba 6f50ba 6f50bb 6e50bb 6e50bb
            6e50bb 6e50bb 6d50bc 6d50bc 6d4fbc 6d4fbc 6c4fbc 6c4fbc 6c4fbd 6c4fbd 6b4fbd 6b4fbd 6b4fbe 6b4fbe 6a4fbe
            6a4fbe 6a4fbe 6a4fbe 694fbf 694fbf 694fbf 694fbf 694fbf 684fc0 684ec0 684ec0 684ec0 674ec0 674ec1 674ec1
            674ec1 664ec1 664ec1 664ec1 664ec2 654ec2 654ec2 654ec2 654ec2 654ec3 644dc3 644dc3 644dc3 634dc3 634dc3
            634dc4 634dc4 634dc4 624dc4 624dc4 624dc5 624dc5 614dc5 614dc5 614cc5 614cc6 604cc6 604cc6 604cc6 604cc6
            5f4cc6 5f4cc7 5f4cc7 5f4cc7 5e4cc7 5e4cc7 5e4cc8 5e4cc8 5d4cc8 5d4bc8 5d4bc8 5d4bc8 5c4bc9 5c4bc9 5c4bc9
            5c4bc9 5b4bc9 5b4bca 5b4bca 5b4bca 5b4bca 5a4bca 5a4aca 5a4acb 5a4acb 594acb 594acb 594acb 594acc 584acc
            584acc 584acc 584acc 574acc 5749cd 5749cd 5749cd 5649cd 5649cd 5649ce 5649ce 5549ce 5549ce 5549ce 5549cf
            5449cf 5448cf 5448cf 5448cf 5348cf 5348d0 5348d0 5348d0 5248d0 5248d0 5248d1 5247d1 5147d1 5147d1 5147d1
            5147d1 5047d2 5047d2 5047d2 5047d2 4f47d2 4f46d3 4f46d3 4f46d3 4e46d3 4e46d3 4e46d4 4e46d4 4d46d4 4d46d4
            4d46d4 4d45d4 4c45d5 4c45d5 4c45d5 4c45d5 4b45d5 4b45d5 4b45d6 4b45d6 4a44d6 4a44d6 4a44d6 4a44d7 4944d7
            4944d7 4944d7 4944d7 4843d8 4843d8 4843d8 4843d8 4743d8 4743d9 4743d9 4743d9 4643d9 4642d9 4642d9 4642da
            4542da 4542da 4542da 4542da 4442da 4441db 4441db 4341db 4341db 4341db 4341dc 4241dc 4241dc 4240dc 4240dc
            4140dc 4140dd 4140dd 4140dd 4040dd 403fdd 403fde 403fde 3f3fde 3f3fde 3f3fde 3f3fdf 3e3edf 3e3edf 3e3edf
            3d3edf 3d3edf 3d3ee0 3d3ee0 3c3de0 3c3de0 3c3de0 3c3de0 3b3de1 3b3de1 3b3de1 3b3ce1 3a3ce1 3a3ce2 3a3ce2
            393ce2 393ce2 393be2 393be3 383be3 383be3 383be3 383be3 373ae3 373ae4 373ae4 363ae4 363ae4 363ae4 3639e4
            3539e5 3539e5 3539e5 3539e5 3439e5 3438e6 3438e6 3338e6 3338e6 3338e6 3337e6 3237e7 3237e7 3237e7 3137e7
            3137e7 3136e8 3136e8 3036e8 3036e8 3036e8 3035e8 2f35e9 2f35e9 2f35e9 2e35e9 2e34e9 2e34ea 2e34ea 2d34ea
            2d34ea 2d33ea 2c33eb 2c33eb 2c33eb 2b32eb 2b32eb 2b32eb 2b32ec 2a32ec 2a31ec 2a31ec 2931ec 2931ec 2931ed
            2930ed 2830ed 2830ed 2830ed 272fee 272fee 272fee 262fee 262eee 262eef 252eef 252def 252def 252def 242def
            242cf0 242cf0 232cf0 232cf0 232bf0 222bf1 222bf1 222bf1 212af1 212af1 212af1 202af1 2029f2 2029f2 1f29f2
            1f28f2 1f28f2 1e28f3 1e27f3 1e27f3 1d27f3 1d27f3 1d26f3 1c26f4 1c25f4 1c25f4 1b25f4 1b25f4 1b24f5 1a24f5
            1a24f5 1923f5 1923f5 1922f6 1822f6 1822f6 1821f6 1721f6 1720f6 1620f7 1620f7 161ff7 151ff7 151ef7 141ef8
            141ef8 141df8 131df8 131cf8 121cf8 121bf9 111bf9 111af9 111af9 1019f9 1019fa 0f18fa 0f18fa 0e17fa 0e17fa
            0d16fa 0d15fb 0c15fb 0c14fb 0b14fb 0b13fb 0a12fc 0a11fc 0911fc 0810fc 080ffc 070efc 070dfd 060dfd 060cfd
            050bfd 0509fd 0409fe 0308fe 0307fe 0206fe 0204fe 0103fe 0102fe 0001ff 0000ff
            """
    }
}
