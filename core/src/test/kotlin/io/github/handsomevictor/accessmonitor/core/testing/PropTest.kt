package io.github.handsomevictor.accessmonitor.core.testing

import io.kotest.property.Arb
import io.kotest.property.PropertyContext
import io.kotest.property.checkAll
import kotlinx.coroutines.runBlocking

/**
 * property test 的公共入口。
 *
 * 每条性质跑多少次由系统属性 `prop.iterations` 决定:
 * quick 档 100 次，extensive 档 10000 次（见 docs/TESTING.md）。
 * 失败时 Kotest 会把随机种子打印在错误信息里，用它可以重现。
 */
object PropTest {

    private const val DEFAULT_ITERATIONS = 100

    val iterations: Int
        get() = System.getProperty("prop.iterations")?.toIntOrNull() ?: DEFAULT_ITERATIONS

    fun <A> forAll(arb: Arb<A>, property: suspend PropertyContext.(A) -> Unit) {
        runBlocking { checkAll(iterations, arb, property) }
    }

    fun <A, B> forAll(arbA: Arb<A>, arbB: Arb<B>, property: suspend PropertyContext.(A, B) -> Unit) {
        runBlocking { checkAll(iterations, arbA, arbB, property) }
    }

    fun <A, B, C> forAll(
        arbA: Arb<A>,
        arbB: Arb<B>,
        arbC: Arb<C>,
        property: suspend PropertyContext.(A, B, C) -> Unit,
    ) {
        runBlocking { checkAll(iterations, arbA, arbB, arbC, property) }
    }
}
