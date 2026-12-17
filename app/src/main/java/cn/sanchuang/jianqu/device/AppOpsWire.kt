package cn.sanchuang.jianqu.device

import kotlinx.serialization.json.*

/** Client projection of BCM contracts/src/app-ops-task.ts including BCM #64; not a second protocol. */
internal object AppOpsWire {
    private const val MAX_SAFE = 9007199254740991L
    private val json = Json { isLenient = false }
    private val pkg = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val hash = Regex("[a-f0-9]{64}")
    private val abi = Regex("[A-Za-z0-9_-]{1,32}")
    val terminal = setOf("SUCCEEDED","FAILED","CANCELLED","ABANDONED")
    private val statuses = terminal + setOf("QUEUED","CLAIMED","DOWNLOADING","READY","AUTHORIZED","AWAITING_USER","SUBMITTED","VERIFYING","UNKNOWN")
    private val reasons = setOf("NO_CHANGE","INVALID_APK","HASH_MISMATCH","SIGNATURE_MISMATCH","VERSION_CONFLICT","INCOMPATIBLE","INSUFFICIENT_STORAGE","PERMISSION_REQUIRED","USER_CANCELLED","NOT_MANAGED","NETWORK","STOP_REQUESTED","AUTH_REVOKED","SYSTEM_FAILURE","STATE_UNKNOWN")
    enum class Route { CATALOG, CLASSIFIED_CATALOG, DISTRIBUTION, POLL, TASK, AUTHORIZE, RECEIPT }
    sealed interface Result {
        data class Success(val body: JsonObject): Result
        data class IdentityRejected(val reason: AdmissionRejection): Result
        data class Rejected(val code: String, val retrySeconds: Long = 0): Result
        data object InvalidResponse: Result
        data object Network: Result
    }

    private fun JsonObject.exact(vararg fields: String) = require(keys == fields.toSet())
    private fun JsonElement.obj() = this as? JsonObject ?: error("Expected object")
    private fun JsonElement.arr() = this as? JsonArray ?: error("Expected array")
    private fun JsonObject.field(k: String) = getValue(k)
    private fun JsonElement.text(): String = (this as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Expected string")
    private fun JsonObject.str(k: String) = field(k).text()
    private fun JsonObject.string(k: String, min: Int = 0, max: Int = Int.MAX_VALUE) = str(k).also { require(it.length in min..max) }
    private fun JsonObject.uuid(k: String) = str(k).also { require(parseDeviceUuid(it) != null) }
    private fun JsonObject.number(k: String, min: Long = 0, max: Long = MAX_SAFE): Long {
        val v = field(k) as? JsonPrimitive ?: error("Expected integer")
        require(!v.isString && v.content.matches(Regex("-?(0|[1-9][0-9]*)")))
        return v.content.toLong().also { require(it in min..max) }
    }
    private fun JsonObject.bool(k: String): Boolean {
        val v = field(k) as? JsonPrimitive ?: error("Expected boolean")
        require(!v.isString)
        return v.boolean
    }
    private fun JsonObject.choice(k: String, choices: Set<String>) = str(k).also { require(it in choices) }
    private fun JsonObject.packageName(k: String) = string(k,1,255).also { require(pkg.matches(it)) }
    private fun JsonObject.digest(k: String) = str(k).also { require(hash.matches(it)) }
    private inline fun <T> JsonObject.nullable(k: String, read: JsonObject.(String)->T): T? =
        if (field(k) == JsonNull) null else read(k)
    private fun JsonObject.abis() {
        val a = field("abis").arr()
        require(a.size <= 16 && a.all { abi.matches(it.text()) } && a.toSet().size == a.size)
    }
    fun parseObject(body: String): JsonObject = json.parseToJsonElement(body).obj()
    fun validateTask(t: JsonObject): JsonObject = t.apply {
        exact("taskId","action","appId","packageName","versionId","target","expectedInstalledVersionCode","expectedSignerSha256","status","stopRequested","lastEventSeq","createdAt","updatedAt")
        uuid("taskId"); uuid("appId"); val name=packageName("packageName")
        val action = choice("action",setOf("INSTALL","UPDATE","UNINSTALL","SELF_UPDATE"))
        if(action=="SELF_UPDATE") require(name in setOf("cn.sanchuang.jianqu","cn.sanchuang.jianqu.test"))
        choice("status",statuses); bool("stopRequested"); number("lastEventSeq"); number("createdAt"); number("updatedAt")
        val version = nullable("versionId"){ uuid(it) }
        val v = nullable("target"){ field(it).obj() }
        val installed = nullable("expectedInstalledVersionCode"){ number(it,1) }
        val signer = nullable("expectedSignerSha256"){ digest(it) }
        if (action == "UNINSTALL") require(version == null && v == null && installed != null && signer != null)
        else {
            require(version != null && v != null && installed == null && signer == null)
            if("forcePrompt" in v) {
                require(action=="SELF_UPDATE" && v.bool("forcePrompt"))
                v.exact("versionCode","versionName","sizeBytes","sha256","signerSha256","minSdk","abis","forcePrompt")
            } else v.exact("versionCode","versionName","sizeBytes","sha256","signerSha256","minSdk","abis")
            v.number("versionCode",1,2100000000); v.string("versionName",1,160)
            v.number("sizeBytes",1,268435456); v.digest("sha256"); v.digest("signerSha256"); v.number("minSdk",1); v.abis()
        }
    }
    fun validateObservation(o: JsonObject): JsonObject = o.apply {
        exact("packageName","state","versionCode","signerSha256","observedAt")
        packageName("packageName"); number("observedAt")
        val state = choice("state",setOf("INSTALLED","ABSENT","UNKNOWN"))
        val version = nullable("versionCode"){ number(it,1) }; val signer = nullable("signerSha256"){ digest(it) }
        require(if (state == "INSTALLED") version != null && signer != null else version == null && signer == null)
    }
    fun validateReceipt(r: JsonObject): JsonObject = r.apply {
        exact("eventId","eventSeq","status","observation","sessionId","systemStatus","reason","health")
        uuid("eventId"); number("eventSeq",1)
        val status = choice("status",statuses - setOf("QUEUED","CLAIMED","AUTHORIZED","ABANDONED"))
        val reason = nullable("reason"){ choice(it,reasons) }
        require(when(status) {
            "FAILED","CANCELLED","UNKNOWN" -> reason != null && reason != "NO_CHANGE"
            "SUCCEEDED" -> reason == null || reason == "NO_CHANGE"
            else -> reason == null
        })
        nullable("observation"){ validateObservation(field(it).obj()) }
        nullable("sessionId"){ number(it,0,2147483647) }
        nullable("systemStatus"){ number(it,-2147483648,2147483647) }
        nullable("health"){ field(it).obj().apply {
            exact("launcherVersionCode","owner","home","credentialUsable","recoveredTaskId")
            number("launcherVersionCode",1); bool("owner"); bool("home"); bool("credentialUsable"); uuid("recoveredTaskId")
        } }
    }
    fun validatePoll(p: JsonObject): JsonObject = p.apply {
        exact("launcherVersionCode","androidApi","abis","owner","home","observations")
        number("launcherVersionCode",1); number("androidApi",1); abis(); bool("owner"); bool("home")
        val observations = field("observations").arr().map { validateObservation(it.obj()) }
        require(observations.size <= 100 && observations.map{ it.str("packageName") }.distinct().size == observations.size)
    }
    fun taskId(t: JsonObject) = t.uuid("taskId")
    fun status(t: JsonObject) = t.choice("status",statuses)
    fun seq(t: JsonObject) = t.number("lastEventSeq")
    fun receiptSeq(r: JsonObject) = r.number("eventSeq",1)
    fun packageOf(t: JsonObject) = t.packageName("packageName")
    fun task(envelope: JsonObject): JsonObject? = envelope.nullable("task"){ validateTask(field(it).obj()) }
    data class Distribution(val id: String, val packages: List<String>)

    fun distribution(envelope: JsonObject): Distribution? = envelope.nullable("distribution") { key ->
        val manifest = field(key).obj()
        manifest.exact("distributionId", "items")
        val items = manifest.field("items").arr()
        require(items.size <= 50)
        val apps = mutableSetOf<String>()
        val packages = items.map { item ->
            val row = item.obj()
            row.exact("appId", "versionId", "packageName")
            require(apps.add(row.uuid("appId")))
            row.uuid("versionId")
            row.packageName("packageName")
        }
        require(packages.distinct().size == packages.size)
        Distribution(manifest.uuid("distributionId"), packages)
    }

    fun catalogNames(envelope: JsonObject): List<String> = envelope.field("apps").arr().filter { it.obj()["category"]==JsonPrimitive("LIFE_BENEFITS") }.map { it.obj().packageName("packageName") }
    fun validateCatalog(c:DeviceCredential,body:JsonObject):JsonObject = body.also { validateEnvelope(c,Route.CLASSIFIED_CATALOG,it,null,null) }
    private fun validateEnvelope(c: DeviceCredential, route: Route, o: JsonObject, expectedTask: String?, expectedEvent: String?) {
        require(o.uuid("deviceId").equals(c.deviceId.toString(),true) && o.str("environment") == c.binding.environment.name)
        val serverTime = o.number("serverTime")
        val fields = arrayOf("deviceId","environment","serverTime")
        when(route) {
            Route.CATALOG,Route.CLASSIFIED_CATALOG -> {
                o.exact(*fields,"apps")
                val apps=o.field("apps").arr()
                val classified=route==Route.CLASSIFIED_CATALOG && apps.any { "functionalCategory" in it.obj() }
                require(apps.map { it.obj().packageName("packageName") }.distinct().size==apps.size)
                apps.forEach { e -> e.obj().apply {
                    val common=arrayOf("appId","packageName","displayName","iconUrl","description","category","sortOrder","versionId","versionCode")
                    if(classified) exact(*common,"functionalCategory") else exact(*common)
                    uuid("appId"); packageName("packageName"); string("displayName",1,160); string("description",0,1000)
                    // V1 never follows an arbitrary icon URL.
                    nullable("iconUrl"){ string(it,1,500).also { s -> require(s.startsWith("/") && !s.startsWith("//")) } }
                    val benefits=nullable("category"){choice(it,setOf("LIFE_BENEFITS"))}=="LIFE_BENEFITS"
                    if(classified) {
                        val category=nullable("functionalCategory"){field(it).obj()}
                        val column=category?.let { c ->
                            c.exact("categoryId","name","column","sortOrder");c.uuid("categoryId");c.string("name",1,80);c.number("sortOrder")
                            c.nullable("column"){choice(it,setOf("CONTENT_AV","CONTENT_NEWS","STOREFRONT","SERVICES","CONTENT_HEALTH"))}
                        }
                        require(benefits||column!=null)
                    } else require(benefits)
                    number("sortOrder"); uuid("versionId"); number("versionCode",1)
                } }
            }
            Route.DISTRIBUTION -> { o.exact(*fields, "distribution"); distribution(o) }
            Route.POLL -> { o.exact(*fields,"appOpsEnabled","task"); o.bool("appOpsEnabled"); task(o) }
            Route.TASK,Route.RECEIPT -> {
                o.exact(*fields,"task")
                require(task(o)?.let(::taskId) == expectedTask)
            }
            Route.AUTHORIZE -> {
                o.exact(*fields,"taskId","eventId","expiresAt")
                require(o.uuid("taskId") == expectedTask && o.uuid("eventId") == expectedEvent)
                val expires = o.number("expiresAt")
                require(expires > serverTime && expires - serverTime <= 60000)
            }
        }
    }
    fun decode(c: DeviceCredential, route: Route, status: Int, requestId: String?, noStore: Boolean,
               isJson: Boolean, retryAfter: String?, body: String, expectedTask: String? = null, expectedEvent: String? = null): Result {
        // Pre-#64 TEST ingress returns a bare 404 for the optional endpoint.
        if (route == Route.DISTRIBUTION && status == 404 && body.isEmpty())
            return Result.Rejected("distribution_unsupported")
        if (status in 500..599) return Result.Rejected("server")
        return try {
            require(noStore && isJson && requestId != null && parseDeviceUuid(requestId) != null)
            val o = parseObject(body)
            if (status == 200) {
                validateEnvelope(c,route,o,expectedTask,expectedEvent)
                Result.Success(o)
            } else {
                val e = o.field("error").obj()
                require(e.str("requestId") == requestId && e.string("message",1).isNotBlank())
                when(status to e.str("code")) {
                    401 to "device_credential_invalid" -> Result.IdentityRejected(AdmissionRejection.INVALID_CREDENTIAL)
                    403 to "device_credential_revoked" -> Result.IdentityRejected(AdmissionRejection.REVOKED)
                    403 to "device_disabled" -> Result.IdentityRejected(AdmissionRejection.DISABLED)
                    403 to "forbidden" -> Result.Rejected("forbidden")
                    404 to "not_found" -> Result.Rejected("not_found")
                    409 to "conflict" -> Result.Rejected("conflict")
                    409 to "environment_mismatch" -> Result.Rejected("environment_mismatch")
                    400 to "invalid_input" -> Result.Rejected("invalid_input")
                    429 to "rate_limited" -> Result.Rejected("rate_limited",retryAfter?.toLongOrNull()?.takeIf{it in 0..31536000} ?: error("Invalid retry"))
                    else -> Result.InvalidResponse
                }
            }
        } catch (_: Exception) { Result.InvalidResponse }
    }
}
