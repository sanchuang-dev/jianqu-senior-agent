package cn.sanchuang.jianqu.device

import cn.sanchuang.jianqu.environment.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.security.SecureRandom
import java.util.Base64

/** Captured from the actual isolated SQLite/HTTP APP-OPS-04 test on merged backend 339c2ba.
 * Only response bodies and safe HTTP metadata; no tokens/cookies/real device identifiers. */
class AppOpsBcmContractTest {
    @Test fun actualBackendResponsesDecodeAndCrossEnvironmentIsRejected() {
        val source = javaClass.getResourceAsStream("/appops-contract-339c2ba.json")!!.bufferedReader().use { it.readText() }
        val fixture=AppOpsWire.parseObject(source)
        assertEquals("339c2ba1af797a18b8571cb19e35b580ae7c8618",fixture.getValue("backendCommit").jsonPrimitive.content)
        val responses=fixture.getValue("responses").jsonArray
        val routes=mutableSetOf<AppOpsWire.Route>()
        val policy=EnvironmentPolicy(BuildIdentity.DEV,"https://test.example.invalid","https://prod.example.invalid")
        val binding=DeviceBinding.from(policy,RuntimeEnvironment.TEST)!!
        val other=DeviceBinding.from(policy,RuntimeEnvironment.PROD)!!
        val token=Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also{SecureRandom().nextBytes(it)})
        for(entry in responses) {
            val o=entry.jsonObject
            val body=o.getValue("body").jsonObject
            val id=body.getValue("deviceId").jsonPrimitive.content
            val credential=DeviceCredential.parse(binding,id,token)!!
            val wrong=DeviceCredential.parse(other,id,token)!!
            val route=AppOpsWire.Route.valueOf(o.getValue("route").jsonPrimitive.content)
            routes.add(route)
            fun nullable(key:String)=o.getValue(key).jsonPrimitive.contentOrNull
            fun decode(c:DeviceCredential)=AppOpsWire.decode(c,route,o.getValue("status").jsonPrimitive.int,
                nullable("requestId"),o.getValue("noStore").jsonPrimitive.boolean,o.getValue("isJson").jsonPrimitive.boolean,
                null,body.toString(),nullable("taskId"),nullable("eventId"))
            assertTrue("actual backend response "+route,decode(credential) is AppOpsWire.Result.Success)
            assertSame(AppOpsWire.Result.InvalidResponse,decode(wrong))
        }
        // Historical 339c2ba capture predates the classified view and distribution; new projection has its own tests.
        assertEquals(setOf(AppOpsWire.Route.CATALOG, AppOpsWire.Route.POLL, AppOpsWire.Route.TASK,
            AppOpsWire.Route.AUTHORIZE, AppOpsWire.Route.RECEIPT),routes)
        assertEquals(17,responses.size)
    }
}
