package io.github.rhythmcache.dioxamine.dsh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * One worker processes jobs in submission order. Flash operations must never
 * overlap; serial execution also makes DSH Go's polling model predictable.
 */
class DshJobQueue(
    private val ops: DioxOps,
    scope: CoroutineScope,
) {
    private data class Pending(
        val id: String,
        val op: String,
        val args: JsonObject,
    )

    private val jobs = ConcurrentHashMap<String, DshJob>()
    private val channel = Channel<Pending>(Channel.UNLIMITED)

    init {
        scope.launch(Dispatchers.IO) {
            for (pending in channel) {
                execute(pending)
            }
        }
    }

    fun submit(body: String): String {
        val root =
            try {
                Json.parseToJsonElement(body).jsonObject
            } catch (e: Exception) {
                throw DioxException("INVALID_ARGUMENT", "Request body must be a JSON object: ${e.message}")
            }
        val op = root["op"]?.jsonPrimitive?.contentOrNullValue()
            ?: throw DioxException("INVALID_ARGUMENT", "Missing op")
        if (op.isBlank()) throw DioxException("INVALID_ARGUMENT", "op cannot be blank")
        val id = UUID.randomUUID().toString()
        jobs[id] = DshJob(id, op)
        channel.trySend(Pending(id, op, root))
        return id
    }

    fun get(id: String): DshJob? = jobs[id]

    fun hasActiveJobs(): Boolean = jobs.values.any { it.status == "running" }

    private suspend fun execute(pending: Pending) {
        val job = jobs[pending.id] ?: return
        val args = pending.args
        try {
            val data: JsonElement =
                when (pending.op) {
                    "getvar" -> JsonPrimitive(ops.getVar(required(args, "name")))
                    "flashFile" -> {
                        val partition = required(args, "partition")
                        val file = ops.resolve(required(args, "path"))
                        val options =
                            DioxFlashOptions(
                                slot = optional(args, "slot"),
                                disableVerity = bool(args, "disableVerity"),
                                disableVerification = bool(args, "disableVerification"),
                                maxChunkSize = long(args, "maxChunkSize"),
                                force = bool(args, "force"),
                            )
                        ops.flashFile(file, partition, options, onProgress = { p -> setProgress(job, p) })
                    }
                    "bootFile" -> {
                        val file = ops.resolve(required(args, "path"))
                        ops.bootFile(file, onProgress = { p -> setProgress(job, p) })
                    }
                    "erase" -> ops.erase(required(args, "partition"))
                    "setActiveSlot" -> ops.setActiveSlot(required(args, "slot"))
                    "reboot" -> ops.reboot(optional(args, "target"))
                    "raw" -> ops.rawCommand(required(args, "cmd"))
                    "wipe" -> ops.rawCommand("-w")
                    "inspect" -> ops.inspect(ops.resolve(required(args, "path")))
                    "extract" -> {
                        val entries =
                            args["entries"]?.jsonArray?.mapNotNull {
                                runCatching { it.jsonPrimitive.contentOrNullValue() }.getOrNull()
                            }?.filter { it.isNotBlank() }?.toSet()
                        ops.extract(
                            file = ops.resolve(required(args, "path")),
                            destDir = ops.resolve(required(args, "dest")),
                            entries = entries,
                            overwrite = args["overwrite"]?.jsonPrimitive?.booleanOrNull ?: true,
                            onProgress = { p ->
                                job.progress =
                                    DshProgress(
                                        percentage = if (p.entriesTotal > 0) (p.filesDone * 100 / p.entriesTotal).coerceIn(0, 100) else 0,
                                        current = p.filesDone.toLong(),
                                        total = p.entriesTotal.toLong(),
                                    )
                            },
                        )
                    }
                    "readText" -> {
                        val maxBytes = args["maxBytes"]?.jsonPrimitive?.intOrNull ?: 1_048_576
                        ops.readText(ops.resolve(required(args, "path")), maxBytes)
                    }
                    "bootCheck" -> {
                        val timeout = args["timeoutMs"]?.jsonPrimitive?.intOrNull ?: 60_000
                        ops.bootCheck(timeout)
                    }
                    else -> throw DioxException("INVALID_ARGUMENT", "Unknown op: ${pending.op}")
                }
            if (job.status == "running") {
                job.data = data
                job.status = "done"
                job.progress = job.progress.copy(percentage = 100)
            }
        } catch (e: DioxException) {
            job.errorCode = e.code
            job.errorRaw = e.raw
            job.status = "error"
        } catch (e: Exception) {
            job.errorCode = "INTERNAL_ERROR"
            job.errorRaw = e.message ?: e.toString()
            job.status = "error"
        }
    }

    private fun setProgress(
        job: DshJob,
        progress: DioxProgress,
    ) {
        job.progress =
            DshProgress(
                percentage = progress.percentage,
                current = progress.current,
                total = progress.total,
            )
    }

    private fun required(
        args: JsonObject,
        key: String,
    ): String =
        optional(args, key)?.takeIf { it.isNotBlank() }
            ?: throw DioxException("INVALID_ARGUMENT", "Missing $key")

    private fun optional(
        args: JsonObject,
        key: String,
    ): String? = args[key]?.jsonPrimitive?.contentOrNullValue()?.trim()

    private fun bool(
        args: JsonObject,
        key: String,
    ): Boolean = args[key]?.jsonPrimitive?.booleanOrNull ?: false

    private fun long(
        args: JsonObject,
        key: String,
    ): Long? = args[key]?.jsonPrimitive?.longOrNull
}

private fun JsonPrimitive.contentOrNullValue(): String? = if (this is JsonNull) null else content

fun DshJob.toJson(): JsonObject =
    buildJsonObject {
        put("status", status)
        when (status) {
            "done" -> {
                put(
                    "result",
                    buildJsonObject {
                        put("data", data ?: JsonNull)
                    },
                )
            }
            "error" -> {
                put(
                    "result",
                    buildJsonObject {
                        put("raw", errorRaw)
                        put("code", errorCode)
                    },
                )
            }
            else -> {
                put(
                    "progress",
                    buildJsonObject {
                        put("percentage", progress.percentage)
                        put("current", progress.current)
                        put("total", progress.total)
                    },
                )
            }
        }
    }
