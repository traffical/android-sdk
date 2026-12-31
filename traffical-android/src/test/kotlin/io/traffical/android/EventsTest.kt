package io.traffical.android

import io.traffical.spec.EventSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.ref.WeakReference
import kotlin.random.Random

class EventsTest {
    @Test
    fun `a typed read sends one decision and one exposure, however often it is repeated`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            repeat(100) {
                client.getString("checkout.label", "")
                client.getInt("checkout.columns", 0)
            }
            client.flushEvents()
            val decision = server.events("decision").single()
            val exposure = server.events("exposure").single()
            assertEquals(decision["id"], exposure["decisionId"])
            assertEquals(TestBundle.USER_IN_TREATMENT, decision["unitKey"])
            EventSpec.assertValid(decision)
            EventSpec.assertValid(exposure)
        }

    @Test
    fun `a typed read only takes part in the experiments of its own layer`() =
        clientTest {
            val client = client()
            client.initialize()
            client.setContext(mapOf("plan" to "pro"))
            client.getString("checkout.label", "")
            client.flushEvents()
            val layers = layersOf(server.events("decision").single())
            assertEquals(listOf("layer_checkout"), layers.filter { it["attributionOnly"] != true }.map { it["layerId"] })
        }

    @Test
    fun `decide tracks a decision and no exposure`() =
        clientTest {
            val client = client()
            client.initialize()
            val decision = client.decide(mapOf("checkout.label" to ""))
            client.flushEvents()
            assertEquals(listOf(decision.decisionId), server.events.map { it["id"] })
            repeat(3) { client.trackExposure(decision) }
            client.flushEvents()
            assertEquals(decision.decisionId, server.events("exposure").single()["decisionId"])
        }

    @Test
    fun `exposures and decisions can be turned off`() =
        clientTest {
            val client =
                client {
                    exposureOnEvaluate = false
                    trackDecisions = false
                }
            client.initialize()
            val details = client.getStringDetails("checkout.label", "")
            client.flushEvents()
            assertEquals(emptyList<Any>(), server.events)
            client.trackExposure(details.decision!!)
            client.flushEvents()
            assertEquals(listOf("exposure"), server.events.map { it["type"] })
        }

    @Test
    fun `an unknown parameter causes no events`() =
        clientTest {
            val client = client()
            client.initialize()
            client.getString("no.such", "")
            client.flushEvents()
            assertEquals(0, server.eventRequests.size)
        }

    @Test
    fun `an exposure is tracked again in the next session, and not before, restarts included`() =
        clientTest {
            val first = client()
            first.initialize()
            first.identify(TestBundle.USER_IN_TREATMENT)
            first.getString("checkout.label", "")
            first.closeAndFlush()
            assertEquals(1, server.events("exposure").size)

            passTime(600_000)
            val second = client()
            second.initialize()
            second.getString("checkout.label", "")
            second.flushEvents()
            assertEquals(1, server.events("exposure").size)

            passTime(1_300_000)
            second.getString("checkout.label", "")
            second.flushEvents()
            assertEquals(2, server.events("exposure").size)
        }

    @Test
    fun `every change of the user starts a new session`() =
        clientTest {
            val client = client()
            client.initialize()
            for (user in listOf("a", "a", "b", "a")) {
                client.identify(user)
                client.getString("checkout.label", "")
            }
            client.flushEvents()
            assertEquals(listOf("a", "b", "a"), server.events("exposure").map { it["unitKey"] })
        }

    @Test
    fun `a new experiment in the same layer is exposed again`() =
        clientTest {
            val client = client()
            client.initialize()
            client.getString("checkout.label", "")
            server.config = TestBundle.json(version = "2", policyId = "pol_new")
            client.refreshConfig()
            client.getString("checkout.label", "")
            client.flushEvents()
            assertEquals(2, server.events("exposure").size)
        }

    @Test
    fun `track carries the value and what the unit takes part in`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            client.track("before")
            client.getString("checkout.label", "")
            client.track("purchase", mapOf("value" to 12.5, "sku" to "A1"))
            client.flushEvents()
            val (before, purchase) = server.events("track")
            assertNull(before["attribution"])
            EventSpec.assertValid(purchase)
            assertEquals("purchase", purchase["event"])
            assertEquals(12.5, purchase["value"])
            assertEquals(TestBundle.USER_IN_TREATMENT, purchase["unitKey"])
            val attribution = (purchase["attribution"] as List<*>).single() as Map<*, *>
            assertEquals("pol_label", attribution["policyId"])
            assertEquals("Treatment", attribution["allocationName"])
        }

    @Test
    fun `track options`() =
        clientTest {
            val client = client { attributionMode = AttributionMode.DECISION }
            client.initialize()
            val decision = client.decide(mapOf("userId" to "other"), mapOf("checkout.label" to ""))
            client.track("a", options = TrackOptions(decisionId = decision.decisionId, eventTimeMs = 0))
            client.track("b", options = TrackOptions(unitKey = "someone", value = 3.0))
            client.flushEvents()
            val (a, b) = server.events("track")
            assertEquals("other", a["unitKey"])
            assertEquals(decision.decisionId, a["decisionId"])
            assertEquals(1, (a["attribution"] as List<*>).size)
            assertEquals("1970-01-01T00:00:00.000Z", a["eventTimestamp"])
            assertEquals("someone", b["unitKey"])
            assertEquals(3.0, b["value"])
            assertNull(b["attribution"])
        }

    @Test
    fun `events tracked before anything is loaded get the anonymous ID`() =
        clientTest {
            val client = client()
            client.track("app_open")
            client.initialize()
            client.flushEvents()
            val event = server.events("track").single()
            assertEquals(client.getStableId(), event["unitKey"])
            assertNotEquals(null, client.getStableId())
        }

    @Test
    fun `cloud events can be disabled`() =
        clientTest {
            val entries = ArrayList<AssignmentLogEntry>()
            val client =
                client {
                    disableCloudEvents = true
                    assignmentLogger = AssignmentLogger { entries += it }
                }
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            repeat(2) { client.getString("checkout.label", "") }
            client.track("purchase")
            client.flushEvents()
            assertEquals(0, server.eventRequests.size)
            assertEquals(listOf(AssignmentType.DECISION, AssignmentType.EXPOSURE), entries.map { it.type })
            val entry = entries.first()
            assertEquals(TestBundle.USER_IN_TREATMENT, entry.unitKey)
            assertEquals("Treatment", entry.allocationName)
            assertEquals("label-test", entry.policyKey)
            assertEquals(client.getStableId(), entry.anonymousId)
        }

    @Test
    fun `an assignment logger that reads parameters does not loop`() =
        clientTest {
            var calls = 0
            lateinit var client: TrafficalClient
            client =
                client {
                    deduplicateAssignmentLogger = false
                    deduplicateExposures = false
                    assignmentLogger =
                        AssignmentLogger {
                            calls++
                            client.getString("checkout.label", "", mapOf("call" to calls))
                        }
                }
            client.initialize()
            client.getString("checkout.label", "")
            passTime(1_000)
            assertEquals(2, calls)
        }

    @Test
    fun `callbacks that throw do no harm`() =
        clientTest {
            val client =
                client {
                    assignmentLogger = AssignmentLogger { error("logger") }
                    onError = ErrorListener { _, _ -> error("listener") }
                    logger = TrafficalLogger { _, _, _ -> error("log") }
                    deviceInfoProvider = DeviceInfoProvider { error("device") }
                }
            client.initialize()
            assertEquals("Get it now", client.getString("checkout.label", "", mapOf("userId" to TestBundle.USER_IN_TREATMENT)))
            client.flushEvents()
            assertEquals(2, server.events.size)
            assertTrue(client.getDiagnostics().sideEffectErrors > 0)
        }

    private fun layersOf(event: Map<String, Any?>): List<Map<*, *>> = (event["layers"] as List<*>).map { it as Map<*, *> }

    @Test
    fun `a context that changes all the time does not repeat a decision`() =
        clientTest {
            val client = startedClient()
            val ids =
                List(500) {
                    client.updateContext(mapOf("seconds" to it))
                    passTime(100)
                    client.getString("checkout.label", "")
                    client.getStringDetails("checkout.label", "", mapOf("scroll" to it)).decision!!.decisionId
                }
            client.flushEvents()
            assertEquals(1, ids.toSet().size)
            assertEquals(1, server.events("decision").size)
        }

    @Test
    fun `a decision is made again after an hour, however it was read in between`() =
        clientTest {
            val client = startedClient()

            fun id(scroll: Int) = client.getStringDetails("checkout.label", "", mapOf("scroll" to scroll)).decision!!.decisionId
            val first = id(1)
            passTime(50 * 60_000)
            assertEquals(first, id(2))
            passTime(9 * 60_000)
            assertEquals(listOf(first, first), listOf(id(1), id(2)))
            passTime(2 * 60_000)
            val second = id(2)
            assertNotEquals(first, second)
            assertEquals(second, id(1))
            client.flushEvents()
            assertEquals(listOf(first, second), server.events("decision").map { it["id"] })
        }

    @Test
    fun `the control group gets a decision, although nothing changes for it`() =
        clientTest {
            val condition = "{\"field\": \"plan\", \"op\": \"eq\", \"value\": \"pro\"}"
            server.config = TestBundle.json().replaceFirst("\"conditions\": []", "\"conditions\": [$condition]")
            val client = startedClient()
            client.identify(TestBundle.USER_IN_CONTROL)
            assertEquals("Buy", client.getString("checkout.label", ""))
            // Now the user is part of the experiment.
            client.updateContext(mapOf("plan" to "pro"))
            assertEquals("Buy", client.getString("checkout.label", ""))
            // A new config is a reason of its own.
            server.config = TestBundle.json(version = "2")
            client.refreshConfig()
            assertEquals("Buy", client.getString("checkout.label", ""))
            client.flushEvents()
            val allocations = server.events("decision").map { event ->
                (event["layers"] as List<*>).map { (it as Map<*, *>)["allocationName"] }.first()
            }
            assertEquals(listOf(null, "Control", "Control"), allocations)
        }

    @Test
    fun `every user of a layer with its own unit is exposed`() =
        clientTest {
            server.config =
                TestBundle.json().replace("\"id\": \"layer_checkout\", ", "\"id\": \"layer_checkout\", \"unitKey\": \"storeId\", ")
            val entries = ArrayList<String>()
            val client = startedClient { assignmentLogger = AssignmentLogger { entries += "${it.type}=${it.unitKey}" } }
            client.setContext(mapOf("storeId" to "store"))
            for (user in listOf("alice", "bob")) {
                client.identify(user)
                client.getString("checkout.label", "")
            }
            client.flushEvents()
            assertEquals(listOf("alice", "bob"), server.events("exposure").map { it["unitKey"] })
            assertEquals(listOf("DECISION=alice", "EXPOSURE=alice", "DECISION=bob", "EXPOSURE=bob"), entries)
        }

    @Test
    fun `the wrong getter is no exposure, a number that does not fit is one`() =
        clientTest {
            server.config = TestBundle.json().replace("\"checkout.columns\": 3", "\"checkout.columns\": 3.5")
            val client = startedClient()
            client.identify(TestBundle.USER_IN_TREATMENT)
            assertEquals(7, client.getInt("checkout.label", 7))
            client.flushEvents()
            assertEquals(0, server.events("exposure").size)
            // Users in control get a value, so leaving out these would skew the experiment.
            assertEquals(7, client.getInt("checkout.columns", 7))
            client.flushEvents()
            assertEquals(1, server.events("exposure").size)
        }

    @Test
    fun `an event is credited to the allocation that was used last`() =
        clientTest {
            server.config = TestBundle
                .json()
                .replace("\"unitKey\": \"userId\"", "\"unitKey\": \"account\"")
                .replace("\"id\": \"layer_checkout\", ", "\"id\": \"layer_checkout\", \"unitKey\": \"userId\", ")
            val client = startedClient()
            client.identify("account")
            for (user in listOf(TestBundle.USER_IN_TREATMENT, TestBundle.USER_IN_CONTROL, TestBundle.USER_IN_TREATMENT)) {
                client.getString("checkout.label", "", mapOf("userId" to user))
                client.track("e")
            }
            client.flushEvents()
            val credited = server.events("track").map { event ->
                (event["attribution"] as List<*>).map { (it as Map<*, *>)["allocationName"] }
            }
            assertEquals(listOf(listOf("Treatment"), listOf("Control"), listOf("Treatment")), credited)
        }

    @Test
    fun `an event is credited to every experiment the unit was in, but once to each`() =
        clientTest {
            val client = startedClient { trackDecisions = false }
            client.identify(TestBundle.USER_IN_TREATMENT)
            client.getString("checkout.label", "")
            server.config = TestBundle.json(version = "2").replace("[0, 499]", "[0, 899]").replace("[500, 999]", "[900, 999]")
            client.refreshConfig()
            client.getString("checkout.label", "")
            server.config = TestBundle.json(version = "3", policyId = "pol_next")
            client.refreshConfig()
            client.getString("checkout.label", "")
            client.track("e")
            client.flushEvents()
            val credited = (server.events("track").single()["attribution"] as List<*>).map {
                (it as Map<*, *>).let { row ->
                    row["policyId"] to
                        row["allocationName"]
                }
            }
            assertEquals(listOf("pol_label" to "Control", "pol_next" to "Treatment"), credited)
        }

    @Test
    fun `decision attribution needs a decision, however long ago it was made`() =
        clientTest {
            val client = startedClient { attributionMode = AttributionMode.DECISION }
            val decisions = List(200) { client.decide(mapOf("userId" to "user-$it"), mapOf("checkout.label" to "")) }
            client.track("without")
            client.decide(mapOf("userId" to "user-0"), mapOf("checkout.label" to ""))
            client.track("with", options = TrackOptions(decisionId = decisions.first().decisionId))
            client.flushEvents()
            val tracked = server.events("track").associateBy { it["event"] }
            assertNull(tracked.getValue("without")["attribution"])
            assertEquals(1, (tracked.getValue("with")["attribution"] as List<*>).size)
            assertEquals("user-0", tracked.getValue("with")["unitKey"])
        }

    @Test
    fun `exposures have a time of their own, and survive a clock that is set back`() =
        clientTest {
            val client = startedClient()
            val decision = client.decide(mapOf("checkout.label" to ""))
            passTime(5_000)
            client.trackExposure(decision)
            wallClockOffsetMs = -86_400_000
            client.trackExposure(decision)
            client.flushEvents()
            assertEquals(
                listOf("2026-01-01T00:00:05.000Z", "2025-12-31T00:00:05.000Z"),
                server.events("exposure").map { it["timestamp"] },
            )
        }

    @Test
    fun `decisions and exposures carry the context that the policy asks for`() =
        clientTest {
            val logging = "\"contextLogging\": {\"allowedFields\": [\"country\"]}"
            server.config = TestBundle.json().replace("\"key\": \"label-test\"", "\"key\": \"label-test\", $logging")
            val client = startedClient()
            client.setContext(mapOf("country" to "SE", "email" to "someone"))
            client.getString("checkout.label", "")
            client.flushEvents()
            assertEquals(List(2) { mapOf("country" to "SE") }, server.events.map { it["context"] })
        }

    @Test
    fun `track uses the values as they are at the time of the call`() =
        clientTest {
            val client = client()
            val values = hashMapOf("revenue" to 10.0)
            val properties = hashMapOf<String, Any?>("sku" to "a")
            client.track("e", properties, TrackOptions(values = values))
            values["revenue"] = 99.0
            properties["sku"] = "b"
            client.flushEvents()
            assertEquals(mapOf("revenue" to 10.0), server.events.single()["values"])
            assertEquals(mapOf("sku" to "a"), server.events.single()["properties"])
        }

    @Test
    fun `an error listener that always fails is not told about that`() =
        clientTest {
            var calls = 0
            val client = client { onError = ErrorListener { _, _ -> error("failure ${calls++}") } }
            client.track("")
            passTime(1_000)
            assertEquals(1, calls)
        }

    @Test
    fun `errors in callbacks do no harm either`() =
        clientTest {
            val client = client { logger = TrafficalLogger { _, _, _ -> TODO() } }
            val broken =
                object : AbstractMap<String, Any?>() {
                    override val entries get() = throw object : RuntimeException() {
                        override val message get() = TODO()
                    }
                }
            assertEquals("d", client.getString("checkout.label", "d"))
            assertEquals("d", client.getString("checkout.label", "d", broken))
        }

    /** Its probabilities depend on the price. */
    private val bandit =
        """
        {"version": "1", "orgId": "org_test", "projectId": "proj_test", "env": "production",
         "hashing": {"unitKey": "userId", "bucketCount": 1000},
         "parameters": [
           {"key": "banner", "type": "string", "default": "a", "layerId": "layer_banner", "namespace": "n"},
           {"key": "other", "type": "string", "default": "a", "layerId": "layer_other", "namespace": "n"}],
         "layers": [{"id": "layer_other", "policies": []}, {"id": "layer_banner", "policies": [{
           "id": "pol_banner", "key": "banner", "state": "running", "kind": "adaptive", "conditions": [],
           "contextLogging": {"allowedFields": ["price", "country"]},
           "contextualModel": {"gamma": 1.0, "actionProbabilityFloor": 0.05, "defaultAllocationScore": 0.0, "generatedAt": "${TestBundle.VERSION}",
             "coefficients": {
               "x": {"intercept": 0.0, "numeric": [{"key": "price", "coef": 0.03, "missing": 0}], "categorical": []},
               "y": {"intercept": 0.0, "numeric": [], "categorical": []}}},
           "allocations": [
             {"id": "all_x", "key": "x", "name": "x", "bucketRange": [0, 499], "overrides": {"banner": "x"}},
             {"id": "all_y", "key": "y", "name": "y", "bucketRange": [500, 999], "overrides": {"banner": "y"}}]}]}]}
        """

    private fun probabilityOf(event: Map<String, Any?>): Any? = ((event["layers"] as List<*>).single() as Map<*, *>)["probability"]

    @Test
    fun `a policy that learns from the context gets the one its decision was made in`() =
        clientTest {
            server.config = bandit
            val client = startedClient()
            client.identify("user-1")
            val decisions = List(3) { client.decide(mapOf("price" to 40 + 30 * (it % 2), "scroll" to it), mapOf("banner" to "")) }
            assertEquals(1, decisions.map { it.assignments }.toSet().size)
            // The first price again, and nothing else that the policy looks at.
            assertEquals(decisions[0].decisionId, decisions[2].decisionId)
            client.track("purchase", options = TrackOptions(decisionId = decisions[1].decisionId))
            // The policy logs that, but its probabilities do not depend on it.
            val abroad = client.decide(mapOf("price" to 40, "country" to "FR"), mapOf("banner" to ""))
            assertEquals("FR", abroad.metadata.filteredContext?.get("country"))
            // Nothing there to learn from.
            repeat(5) { client.decide(mapOf("price" to it), mapOf("other" to "")) }
            client.flushEvents()
            val (cheap, expensive, foreign, other) = server.events("decision")
            assertEquals(4, server.events("decision").size)
            assertEquals(probabilityOf(cheap), probabilityOf(foreign))
            assertEquals(listOf("other"), other["requestedParameters"])
            assertEquals(listOf(mapOf("price" to 40.0), mapOf("price" to 70.0)), listOf(cheap["context"], expensive["context"]))
            assertNotEquals(probabilityOf(cheap), probabilityOf(expensive))
            assertEquals(expensive["id"], server.events("track").single()["decisionId"])
        }

    @Test
    fun `what is reported of a policy that learns does not depend on what it chose`() =
        clientTest {
            server.config = bandit
            val client = startedClient()
            val random = Random(1)
            repeat(500) { user ->
                client.identify("user-$user")
                repeat(10) { client.decide(mapOf("price" to random.nextInt(100)), mapOf("banner" to "")) }
                client.flushEvents()
            }
            val decisions = server.events("decision")
            val ofX = decisions.filter { event -> (event["assignments"] as Map<*, *>)["banner"] == "x" }
            // The mean of the inverse probabilities is 1, unless some decisions were more likely to be reported than others.
            assertEquals(1.0, ofX.sumOf { 1 / (probabilityOf(it) as Double) } / decisions.size, 0.05)
        }

    @Test
    fun `with hundreds of experiments, an event is credited to those that the app has read`() =
        clientTest {
            server.config = TestBundle.withLayers(300)
            val client = startedClient()
            for (i in listOf(1, 150, 299, 1)) client.getString("parameter-$i", "")
            client.track("purchase")
            client.flushEvents()
            val credited = (server.events("track").single()["attribution"] as List<*>).map { (it as Map<*, *>)["policyId"] }
            assertEquals(200, credited.toSet().size)
            assertTrue(credited.containsAll(listOf("policy-1", "policy-150", "policy-299")))
        }

    @Test
    fun `a policy that does not look at the context is not reported again because another one does`() =
        clientTest {
            // It has probabilities as well, but they do not depend on the price.
            val adaptive =
                """{"id": "pol_other", "key": "other", "state": "running", "kind": "adaptive", "conditions": [],
                    "allocations": [{"id": "all", "key": "all", "name": "all", "bucketRange": [0, 999], "overrides": {}}]}"""
            server.config = bandit.replace("\"policies\": []", "\"policies\": [$adaptive]")
            val client = startedClient()
            client.identify("user-1")
            repeat(20) { client.getString("other", "", mapOf("price" to it)) }
            client.flushEvents()
            val decision = server.events("decision").single()
            assertEquals(1.0, probabilityOf(decision))
        }

    @Test
    fun `a long list of products does not stay in memory`() =
        clientTest {
            server.config = bandit
            val client = startedClient { trackDecisions = false }
            val first = client.decide(mapOf("price" to 0), mapOf("banner" to ""))
            val decisions =
                List(1_900) {
                    WeakReference(client.getStringDetails("banner", "", mapOf("price" to it)).decision!!)
                }
            settle()
            // What is left of the first one is enough to recognize it.
            assertEquals(first.decisionId, client.decide(mapOf("price" to 0), mapOf("banner" to "")).decisionId)
            var alive = 0
            repeat(20) {
                System.gc()
                Thread.sleep(10)
                alive = decisions.count { it.get() != null }
                if (alive <= 260) return@clientTest
            }
            fail("$alive decisions are still there")
        }
}
