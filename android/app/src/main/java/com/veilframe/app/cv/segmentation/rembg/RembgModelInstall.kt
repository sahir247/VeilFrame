package com.veilframe.app.cv.segmentation.rembg

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * The network and pin checks finish before publication. Keep the live model
 * readable while preparing backups and restore every replaced file if the
 * second move, cancellation checkpoint or final verification fails.
 */
internal fun installRembgArtifacts(
    artifacts: List<Pair<File, File>>,
    checkpoint: () -> Unit,
    verify: () -> Unit,
) {
    val replaced = mutableListOf<Pair<File, File?>>()
    val backups = mutableListOf<File>()
    try {
        for ((part, destination) in artifacts) {
            checkpoint()
            val backup = if (destination.exists()) {
                check(destination.isFile) { "Invalid model destination" }
                File.createTempFile("rembg_", ".backup", destination.parentFile).also {
                    backups.add(it)
                    Files.copy(destination.toPath(), it.toPath(), REPLACE_EXISTING)
                }
            } else null
            checkpoint()
            Files.move(part.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            replaced.add(destination to backup)
        }
        checkpoint()
        verify()
    } catch (failure: Throwable) {
        for ((destination, backup) in replaced.asReversed()) {
            try {
                if (backup == null) Files.deleteIfExists(destination.toPath())
                else Files.move(backup.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (rollback: Exception) {
                // Retain the old bytes if the filesystem also rejects rollback.
                if (backup != null) backups.remove(backup)
                failure.addSuppressed(rollback)
            }
        }
        throw failure
    } finally {
        backups.forEach { it.delete() }
    }
}
