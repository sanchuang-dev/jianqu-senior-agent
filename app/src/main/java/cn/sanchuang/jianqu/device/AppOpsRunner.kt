package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** One bounded network cycle; delegates execution only to the explicit scoped executor. */
internal class AppOpsRunner(
    private val journal: AppOpsJournal,
    private val stillCurrent: () -> Boolean,
    private val request: (AppOpsWire.Route, String?, JsonObject?) -> AppOpsWire.Result,
    private val pollBody: (List<String>) -> JsonObject,
    private val execute: (() -> AppOpsWire.Result?)? = null,
    private val retire: ((AppOpsRecord) -> Unit)? = null
) {
    private class Stopped(val result: AppOpsWire.Result): RuntimeException()
    private fun call(route: AppOpsWire.Route, id: String? = null, body: JsonObject? = null): JsonObject {
        if(!stillCurrent()) throw Stopped(AppOpsWire.Result.Rejected("identity_changed"))
        val result = request(route,id,body)
        if(!stillCurrent()) throw Stopped(AppOpsWire.Result.Rejected("identity_changed"))
        return (result as? AppOpsWire.Result.Success)?.body ?: throw Stopped(result)
    }

    fun run(): AppOpsWire.Result {
        return try {
            var record = journal.load()
            if(record != null) {
                val id = AppOpsWire.taskId(record.task)
                val pending = record.pendingReceipt
                if(pending != null) {
                    // Persisted event ID/body are reused exactly after process/network failure.
                    val reply = call(AppOpsWire.Route.RECEIPT,id,pending)
                    record = journal.acknowledge(requireNotNull(AppOpsWire.task(reply)))
                } else {
                    record = journal.accept(requireNotNull(AppOpsWire.task(call(AppOpsWire.Route.TASK,id))))
                }
                if(AppOpsWire.status(record.task) in AppOpsWire.terminal) {
                    retire?.invoke(record)
                    journal.retire()
                    record = null
                }
            }
            val catalog = call(AppOpsWire.Route.CATALOG)
            // Only server catalog and the already claimed task; no installed package inventory.
            val names = (listOfNotNull(record?.task?.let(AppOpsWire::packageOf)) +
                AppOpsWire.catalogNames(catalog)).distinct().take(100)
            val poll = call(AppOpsWire.Route.POLL,body=pollBody(names))
            val task = AppOpsWire.task(poll)
            if(task != null) {
                journal.accept(task)
            }
            if(task!=null || journal.load()!=null) {
                val outcome=execute?.invoke()
                if(outcome!=null) return outcome
            }
            AppOpsWire.Result.Success(poll)
        } catch(e: Stopped) { e.result }
          catch (_: Exception) { AppOpsWire.Result.InvalidResponse }
    }
}
