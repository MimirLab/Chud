package app.chud.android

import androidx.compose.runtime.*
import app.chud.core.provider.*
import java.util.UUID
import kotlinx.coroutines.*

/** Writes originate only in explicit Save/Restore. Recovered uncertain intents never dispatch. */
internal class WritingSaveSession(
    private val workspace: NativeWorkspaceState, private val jobs: CoroutineScope, private val journal: WritingSaveJournal,
) {
    var pending by mutableStateOf<PendingWritingSave?>(null); private set
    var ready by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var notice by mutableStateOf<String?>(null); private set
    var completion by mutableStateOf<PendingWritingSave?>(null); private set
    private var checkedDifferent: PendingWritingSave? = null
    val canReview get() = checkedDifferent != null && checkedDifferent == pending && !busy
    private var scope: String? = null
    private var generation = -1L
    private var epoch = 0L
    private var job: Job? = null
    private fun current() = scope != null && scope == workspace.accountScope && generation == workspace.workspaceGeneration

    fun bind(account: String?, sessionGeneration: Long) {
        if (scope == account && generation == sessionGeneration) return
        epoch++; job?.cancel(); scope = account; generation = sessionGeneration
        pending = null; completion = null; ready = false; busy = false; notice = null; checkedDifferent = null
        if (current()) restore()
    }
    fun restore() = launch {
        pending = journal.read(requireNotNull(scope)); ready = true
        if (pending?.phase == WritingSavePhase.SAVED) finish(requireNotNull(pending))
    }
    fun save(target: WritingSaveTarget, base: WritingSaveBase, content: String, firstEmailHeaders: app.chud.core.WritingEmailHeaders? = null) = change(target,
        { base to writingBodyDigest(content) }, null, firstEmailHeaders) { intent, grant -> workspace.saveWriting(intent, content, firstEmailHeaders, grant) }

    fun restoreVersion(target: WritingSaveTarget, current: WritingLibraryObservation, historical: WritingLibraryHistorical, cursor: String?) {
        val body = current.content ?: return
        if (historical.version.number == current.version.number) return
        change(target, { WritingSaveBase(writingBodyDigest(body), current.version) to writingBodyDigest(historical.content) }, historical.version) {
            intent, grant -> workspace.restoreWriting(intent, cursor, grant)
        }
    }
    private fun change(target: WritingSaveTarget, prepare: () -> Pair<WritingSaveBase, String>, restoreVersion: WritingLibraryVersion?,
        firstEmailHeaders: app.chud.core.WritingEmailHeaders? = null,
        send: suspend (WritingSaveIntent, suspend () -> Boolean) -> WritingSaveResult) {
        if (!ready || pending != null || busy || !current()) return
        val token = epoch
        val action = if (restoreVersion == null) "Save" else "Restore"
        launch {
            completion = null; checkedDifferent = null
            val (base, digest, headersDigest) = withContext(Dispatchers.Default) {
                if (!target.recordPresent && target.variant == "email") require(firstEmailHeaders != null)
                val (base, digest) = prepare()
                Triple(base, digest, firstEmailHeaders?.let(::writingEmailDigest))
            }
            val qualified = workspace.writingSaveTarget(requireNotNull(scope), generation, target, base)
            val fresh = if (restoreVersion != null) qualified.copy(title = null, variant = null) else qualified
            val intent = WritingSaveIntent(requireNotNull(scope), generation, UUID.randomUUID().toString(), fresh, base, digest, restoreVersion, headersDigest)
            pending = journal.stage(intent)
            val result = send(intent) {
                val claimed = current() && journal.claim(intent)
                if (claimed && token == epoch) pending = PendingWritingSave(intent, WritingSavePhase.UNKNOWN)
                claimed && token == epoch && current()
            }
            if (result.acknowledged) {
                // Commit the provider receipt before refreshing or interpreting the current document.
                withContext(NonCancellable) { check(journal.acknowledge(intent, result.receipt, result.restoredNumber)) }
                if (token != epoch || !current()) return@launch
                pending = PendingWritingSave(intent, WritingSavePhase.SAVED, result.receipt, result.restoredNumber)
                finish(requireNotNull(pending))
                if (current() && workspace.thread?.id == fresh.conversation) workspace.reloadThread()
            } else if (result.refused && token == epoch && current()) {
                val old = requireNotNull(pending)
                check(journal.clear(old)); pending = null
                notice = if (result.code == 409) "The document changed. Refresh its current version before trying again."
                    else "ChatGPT declined this $action. Your draft is still open."
            } else if (token == epoch && current()) { notice = "$action needs checking. It won’t be sent again automatically." }
        }
    }
    fun check() {
        val old = pending ?: return
        if (old.phase != WritingSavePhase.UNKNOWN) return
        launch {
            checkedDifferent = null
            val observation = workspace.writingSaveObservation(old.intent.scope, generation, old.intent.target, old.intent.emailHeadersDigest != null)
            val restoring = old.intent.restoreVersion != null
            if (observation.digest == old.intent.submittedDigest &&
                (old.intent.emailHeadersDigest == null || observation.emailHeadersDigest == old.intent.emailHeadersDigest) &&
                (!restoring || observation.version != null && observation.version != old.intent.base.version)) {
                val number = observation.version?.number.takeIf { restoring }
                check(journal.acknowledge(old.intent, observation.version, number))
                pending = old.copy(phase = WritingSavePhase.SAVED, receipt = observation.version, restoredNumber = number)
                finish(requireNotNull(pending))
                if (workspace.thread?.id == old.intent.target.conversation) workspace.reloadThread()
            } else {
                checkedDifferent = old
                notice = if (restoring && observation.version == old.intent.base.version && observation.digest == old.intent.base.digest)
                    "The current document is unchanged from before Restore. Review it before trying again."
                    else if (restoring) "The requested restoration isn’t confirmed in the current version. Review the document before trying again."
                    else "The current document differs from the submitted draft. Review it before making another Save."
            }
        }
    }
    fun cancelUnsent() {
        val old = pending?.takeIf { it.phase == WritingSavePhase.READY } ?: return
        launch { check(journal.clear(old)); pending = null; notice = "Unsent document change cancelled." }
    }
    fun reviewCurrent() {
        val old = checkedDifferent?.takeIf { it == pending && canReview } ?: return
        launch {
            check(journal.clear(old)); pending = null; checkedDifferent = null
            notice = "Previous document change reviewed. Refresh the document and choose which changes to keep."
        }
    }
    fun dismissNotice() { if (pending == null && !busy) notice = null }
    private suspend fun finish(saved: PendingWritingSave) {
        check(saved.phase == WritingSavePhase.SAVED)
        completion = saved
        check(journal.clear(saved)); pending = null; checkedDifferent = null; notice = if (saved.intent.restoreVersion != null) "Version restore acknowledged." else "Document saved."
    }
    fun dispose() { epoch++; job?.cancel(); busy = false }
    private fun launch(block: suspend () -> Unit) {
        if (!current() || busy) return
        val token = epoch; val owner = requireNotNull(scope)
        busy = true; notice = null
        job = jobs.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (token == epoch && current()) {
                    try { pending = journal.read(owner); ready = true }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { ready = false }
                    notice = if (!ready) "Couldn’t read the document change state. Load it again before trying again."
                        else if (pending?.phase == WritingSavePhase.UNKNOWN) "${if (pending?.intent?.restoreVersion != null) "Restore" else "Save"} needs checking. It won’t be sent again automatically."
                        else if (pending?.phase == WritingSavePhase.SAVED) "Document change acknowledged. Finish checking its local state."
                        else if (failure is ProviderReadFailure && failure.code == 409) "The document changed. Refresh its current version before trying again."
                        else "Couldn’t change the document. Your draft is still open."
                }
            } finally { if (token == epoch) busy = false }
        }
    }
}
