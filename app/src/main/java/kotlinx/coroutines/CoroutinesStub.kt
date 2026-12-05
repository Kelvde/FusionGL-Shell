package kotlinx.coroutines

/**
 * 极简 coroutines stub：本壳的启动链是同步执行的（GameActivity 自己开线程），
 * 只需要让 withContext/Dispatchers 能编译通过，无需真正的协程调度。
 */
object Dispatchers {
    @JvmField val IO: Any = Any()
    @JvmField val Default: Any = Any()
    @JvmField val Main: Any = Any()
    @JvmField val Unconfined: Any = Any()
}

@Suppress("UNUSED_PARAMETER")
suspend fun <T> withContext(context: Any, block: suspend () -> T): T = block()

/** launch 的同步替身：立即执行 */
fun launch(block: () -> Unit) { block() }
