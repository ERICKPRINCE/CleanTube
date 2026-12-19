package com.example.cleantube.diag

import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-shot faults that a debug build can arm from Logs > Debug tools, to prove that a recovery path works. Nothing arms them in a
 * release build (the tools are registered in debug builds only, and the code that consumes a fault also checks for one).
 * Plain Kotlin, no Android classes.
 */
object DiagFaults {
    private val workerFault = AtomicBoolean(false)

    /** The next download throws inside the download service, outside the download function's own error handling. */
    fun armWorkerFault() {
        workerFault.set(true)
    }

    fun workerFaultArmed(): Boolean = workerFault.get()

    /** True exactly once after [armWorkerFault]; false every other time. */
    fun consumeWorkerFault(): Boolean = workerFault.compareAndSet(true, false)
}
