package digital.anchorstudio.soundprint

import android.content.Context
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal enum class ImportCommand { RUN, PAUSE, CANCEL }

internal class ImportCancelled : CancellationException("Import cancelled by user")

/** Commands belong to WorkManager IDs, so a retried worker sees the same decision
 * and a stale notification cannot control a different request in the chain. */
internal object MusicImportControl {
    private val revision = MutableStateFlow(0L)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("music_import_commands", Context.MODE_PRIVATE)

    fun current(context: Context, workId: UUID): ImportCommand =
        when (prefs(context).getString(workId.toString(), null)) {
            ImportCommand.PAUSE.name -> ImportCommand.PAUSE
            ImportCommand.CANCEL.name -> ImportCommand.CANCEL
            else -> ImportCommand.RUN
        }

    fun observe(context: Context, workId: UUID): Flow<ImportCommand> =
        revision.map { current(context, workId) }.distinctUntilChanged()

    @Synchronized
    fun set(context: Context, workId: UUID, command: ImportCommand) {
        if (current(context, workId) == ImportCommand.CANCEL) return
        if (command == ImportCommand.RUN) {
            clear(context, workId)
        } else {
            prefs(context).edit().putString(workId.toString(), command.name).apply()
            revision.update { it + 1 }
        }
    }

    @Synchronized
    fun clear(context: Context, workId: UUID) {
        prefs(context).edit().remove(workId.toString()).apply()
        revision.update { it + 1 }
    }

    fun gate(
        context: Context,
        workId: UUID,
        paused: () -> Unit = {},
        resuming: () -> Unit = {}
    ) = ImportGate({ current(context, workId) }, observe(context, workId), paused, resuming)
}

/** Propagates across repository IO dispatches but never affects unrelated library work. */
internal class ImportGate(
    private val command: () -> ImportCommand,
    private val changes: Flow<ImportCommand>,
    private val paused: () -> Unit,
    private val resuming: () -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ImportGate>

    val pauseRequested: Boolean get() = command() == ImportCommand.PAUSE

    fun checkCancelled() {
        if (command() == ImportCommand.CANCEL) throw ImportCancelled()
    }

    suspend fun awaitNext() {
        var waiting = false
        while (true) {
            when (command()) {
                ImportCommand.CANCEL -> throw ImportCancelled()
                ImportCommand.RUN -> {
                    if (waiting) resuming()
                    return
                }
                ImportCommand.PAUSE -> {
                    if (!waiting) paused()
                    waiting = true
                    changes.first { it != ImportCommand.PAUSE }
                }
            }
        }
    }
}

internal suspend fun awaitImportBoundary() {
    coroutineContext.ensureActive()
    coroutineContext[ImportGate]?.awaitNext()
}
