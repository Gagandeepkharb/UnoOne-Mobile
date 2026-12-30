package com.unoone.agent.core.util

/** Unstructured messages may contain private content or exception payloads.
 * Intentionally disabled in every build; use the separate opt-in metadata diagnostics.
 */
@Suppress("UNUSED_PARAMETER")
object Logger {
    fun d(msg: String): Int = 0
    fun i(msg: String): Int = 0
    fun w(msg: String): Int = 0
    fun e(msg: String, t: Throwable? = null): Int = 0
}
