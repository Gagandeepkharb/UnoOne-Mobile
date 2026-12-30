package com.unoone.agent.skills

import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** An append-only authenticated record is successful only after directory metadata is durable.
 * A failure after rename may leave the exact record present: never delete/overwrite it on retry.
 * Fault seams are also used by the store tests; no special production success shortcut exists.
 */
class WorkflowPublication(
    private val syncFile: (FileOutputStream) -> Unit = { it.fd.sync() },
    private val publish: (File, File) -> Unit = { source, target ->
        check(!target.exists()) { "Workflow version already exists" }
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    },
    private val syncDirectory: (File) -> Unit = { directory ->
        FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }
) {
    fun write(target: File, bytes: ByteArray) {
        check(!target.exists()) { "Never overwrite a published workflow" }
        val directory = requireNotNull(target.parentFile)
        val temp = File.createTempFile(".workflow-", ".pending", directory)
        try {
            FileOutputStream(temp).use { it.write(bytes); syncFile(it) }
            publish(temp, target)
            syncDirectory(directory) // must propagate failures; rename alone is not durability
        } finally { temp.delete() }
    }
}
