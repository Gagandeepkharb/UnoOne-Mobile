package com.unoone.agent.conversation

/** Lossless foreground edits up to a memory bound, otherwise reject the entire edit visibly.
 * Effect-specific limits remain stricter and are enforced independently before review. */
internal object EditableTextPolicy {
    const val MAX_BYTES = 65536
    const val ERROR = "Edit rejected in full: foreground field limit is 65536 UTF-8 bytes. Previous text retained; nothing was shortened."
    fun fits(value: String)=value.toByteArray(Charsets.UTF_8).size<=MAX_BYTES
    inline fun accept(value: String, accepted: (String)->Unit, rejected: (String)->Unit) {
        if(fits(value)) accepted(value) else rejected(ERROR)
    }
}
