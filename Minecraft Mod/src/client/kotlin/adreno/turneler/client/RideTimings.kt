package adreno.turneler.client

import java.util.function.ObjLongConsumer

/** Local test probe. Production does not start timers or keep frame history. */
object RideTimings {
    @JvmField @Volatile var sample: ObjLongConsumer<String>? = null

    inline fun <T> measure(label: String, block: () -> T): T {
        val probe = sample ?: return block()
        val start = System.nanoTime()
        return try { block() } finally { probe.accept(label, System.nanoTime() - start) }
    }
}
