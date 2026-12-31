package io.traffical.android;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import androidx.test.core.app.ApplicationProvider;
import io.traffical.core.DecisionResult;
import java.io.Closeable;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Fails to compile if the API is awkward to use from Java. */
@RunWith(RobolectricTestRunner.class)
public class JavaCallerTest {
    private static final Executor DIRECT = Runnable::run;

    /** Kotlin does not let callers do this. Java does, and an app must not crash for it. */
    @Test
    public void nullsAreReportedAndDoNotThrow() {
        TrafficalClientOptions options = new TrafficalClientOptions.Builder(null, null, null, null).build();
        Application context = ApplicationProvider.getApplicationContext();
        try (TrafficalClient client = new TrafficalClient(context, options)) {
            assertTrue(client.getDiagnostics().getLastError().contains("orgId, projectId, env, apiKey"));
            client.identify(null);
            client.setContext(null);
            client.updateContext(null);
            client.applyOverrides(null);
            client.track(null);
            client.track("click", null, new TrackOptions(null));
            client.trackExposure(null);
            client.addStateListener(null);
            client.waitForReadyAsync(10, null, null);
            assertEquals(Collections.emptyMap(), client.decide(null).getAssignments());
            assertEquals("x", client.decide(null, Collections.singletonMap("a", "x")).getString("a", ""));
            assertEquals("Buy", client.getString(null, "Buy"));
            assertEquals("Buy", client.getString("a", "Buy", null));
            assertNull(client.getString("a", null));
            assertEquals("Buy", client.decide(null).getString(null, "Buy"));
        }
    }

    @Test
    public void everythingIsUsableFromJava() throws Exception {
        TrafficalClientOptions.Builder builder =
                new TrafficalClientOptions.Builder("org_test", "proj_test", "production", "traffical_pk_test");
        builder.setBaseUrl("http://127.0.0.1:1");
        builder.setLocalConfig(TestBundle.INSTANCE.json("v1", "Get it now", "pol_label"));
        builder.setOnError((tag, error) -> { });
        builder.setAssignmentLogger(entry -> { });
        builder.setLogLevel(LogLevel.NONE);
        Application context = ApplicationProvider.getApplicationContext();

        try (TrafficalClient client = new TrafficalClient(context, builder.build())) {
            BlockingQueue<Object> results = new ArrayBlockingQueue<>(10);
            client.waitForReadyAsync(10_000, results::add, DIRECT);
            assertEquals(true, results.poll(20, TimeUnit.SECONDS));

            client.identify("user-2");
            assertEquals("Get it now", client.getString("checkout.label", "Buy"));
            assertEquals(3, client.getInt("checkout.columns", 1));
            assertTrue(client.getBoolean("search.enabled", false, Collections.singletonMap("plan", "pro")));
            List<Object> fields = client.getJsonArray("search.fields", Collections.emptyList());
            assertEquals(Collections.singletonList("title"), fields);
            ParameterDetails<Double> details = client.getDoubleDetails("home.ratio", 0.0);
            assertEquals(0.5, details.getValue(), 0);

            Map<String, Object> defaults = new HashMap<>();
            defaults.put("checkout.label", "Buy");
            DecisionResult decision = client.decide(defaults);
            assertEquals("Get it now", decision.getString("checkout.label", ""));
            client.trackExposure(decision);
            client.track("click");
            client.track("purchase", Collections.singletonMap("value", 9.99));
            client.track("purchase", null, new TrackOptions(decision.getDecisionId()));
            Closeable listening = client.addStateListener(state -> results.add(state.getStatus()), DIRECT);
            assertNotNull(results.poll(20, TimeUnit.SECONDS));
            listening.close();
            client.initializeAsync();
            client.refreshConfigAsync();
            client.flushEventsAsync(() -> results.add("flushed"), DIRECT);
            assertEquals("flushed", results.poll(20, TimeUnit.SECONDS));
            assertEquals("v1", client.getConfigVersion().getValue());
        }
    }
}
