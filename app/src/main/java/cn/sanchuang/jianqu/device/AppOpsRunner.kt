package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.JsonObject

/** One bounded network cycle; delegates execution only to the explicit scoped executor. */
internal class AppOpsRunner(
    private val journal: AppOpsJournal,
    private val stillCurrent: () -> Boolean,
    private val request: (AppOpsWire.Route, String?, JsonObject?) -> AppOpsWire.Result,
    private val pollBody: (List<String>) -> JsonObject,
    private val execute: (() -> AppOpsWire.Result?)? = null,
    private val retire: ((AppOpsRecord) -> Unit)? = null,
    private val continueQueue: () -> Unit = {}
) {
    private class Stopped(val result: AppOpsWire.Result): RuntimeException()
    private fun call(route: AppOpsWire.Route, id: String? = null, body: JsonObject? = null): JsonObject {
        if(!stillCurrent()) throw Stopped(AppOpsWire.Result.Rejected("identity_changed"))
        val result = request(route,id,body)
        if(!stillCurrent()) throw Stopped(AppOpsWire.Result.Rejected("identity_changed"))
        return (result as? AppOpsWire.Result.Success)?.body ?: throw Stopped(result)
    }

    private fun currentDistribution(): AppOpsWire.Distribution? = try {
        AppOpsWire.distribution(call(AppOpsWire.Route.DISTRIBUTION))
    } catch (e: Stopped) {
        if (e.result != AppOpsWire.Result.Rejected("distribution_unsupported") &&
            e.result != AppOpsWire.Result.Rejected("not_found")) throw e
        null
    }

    private fun poll(catalog: JsonObject, active: AppOpsRecord?): JsonObject {
        // Recovery and observation-only workers must never create a distribution task.
        val canClaim = active == null && execute != null
        for (attempt in 0..1) {
            val manifest = if (canClaim) currentDistribution() else null
            val names = (listOfNotNull(active?.task?.let(AppOpsWire::packageOf)) +
                manifest?.packages.orEmpty() + AppOpsWire.catalogNames(catalog)).distinct().take(100)
            val id = manifest?.takeIf { it.packages.isNotEmpty() }?.id
            try {
                return call(AppOpsWire.Route.POLL, id, pollBody(names))
            } catch (e: Stopped) {
                // A replacement invalidates both the ID and its allowed package observations.
                if (attempt != 0 || id == null || e.result != AppOpsWire.Result.Rejected("conflict")) throw e
            }
        }
        error("unreachable")
    }

    private fun advance(reply: JsonObject): AppOpsWire.Result {
        execute?.invoke()?.let { return it }
        val record = journal.load()
        if (record != null && record.pendingReceipt == null &&
            AppOpsWire.status(record.task) in AppOpsWire.terminal && stillCurrent()) {
            retire?.invoke(record)
            journal.retire()
            continueQueue()
        }
        return AppOpsWire.Result.Success(reply)
    }

    fun run(completionTask: String? = null): AppOpsWire.Result {
        return try {
            var record = journal.load()
            // A delayed callback is only a wake-up for its original task, never a new claim.
            if(completionTask != null && record?.task?.let(AppOpsWire::taskId) != completionTask)
                return AppOpsWire.Result.Rejected("stale_callback")
            if(record != null) {
                val id = AppOpsWire.taskId(record.task)
                val pending = record.pendingReceipt
                val reply: JsonObject
                if(pending != null) {
                    // Persisted event ID/body are reused exactly after process/network failure.
                    reply = call(AppOpsWire.Route.RECEIPT,id,pending)
                    record = journal.acknowledge(requireNotNull(AppOpsWire.task(reply)))
                } else {
                    reply = call(AppOpsWire.Route.TASK,id)
                    record = journal.accept(requireNotNull(AppOpsWire.task(reply)))
                }
                if(AppOpsWire.status(record.task) in AppOpsWire.terminal) {
                    retire?.invoke(record)
                    journal.retire()
                    record = null
                }
                if(completionTask != null) {
                    // The system has already returned a result. No catalog/poll round trip is needed
                    // to reconcile this exact durable task and acknowledge its remaining receipts.
                    if (record != null) return advance(reply)
                    if (pending != null && stillCurrent()) continueQueue()
                    return AppOpsWire.Result.Success(reply)
                }
            }
            val catalog = call(AppOpsWire.Route.CATALOG)
            val poll = poll(catalog, record)
            val task = AppOpsWire.task(poll)
            if(task != null) {
                journal.accept(task)
            }
            if(task!=null || journal.load()!=null) {
                return advance(poll)
            }
            AppOpsWire.Result.Success(poll)
        } catch(e: Stopped) { e.result }
          catch (_: Exception) { AppOpsWire.Result.InvalidResponse }
    }
}
