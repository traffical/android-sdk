package io.traffical.android

/** A config with one experiment, one rollout that everyone gets, and one layer without policies. */
internal object TestBundle {
    const val VERSION = "2026-01-01T00:00:00.000Z"

    fun json(
        version: String = VERSION,
        treatmentLabel: String = "Get it now",
        policyId: String = "pol_label",
    ): String =
        """
        {
          "version": "$version", "orgId": "org_test", "projectId": "proj_test", "env": "production",
          "hashing": {"unitKey": "userId", "bucketCount": 1000},
          "parameters": [
            {"key": "checkout.label", "type": "string", "default": "Buy", "layerId": "layer_checkout", "namespace": "checkout"},
            {"key": "checkout.columns", "type": "number", "default": 2, "layerId": "layer_checkout", "namespace": "checkout"},
            {"key": "search.enabled", "type": "boolean", "default": false, "layerId": "layer_search", "namespace": "search"},
            {"key": "search.limits", "type": "json", "default": {"max": 10}, "layerId": "layer_search", "namespace": "search"},
            {"key": "search.fields", "type": "json", "default": ["title"], "layerId": "layer_search", "namespace": "search"},
            {"key": "home.ratio", "type": "number", "default": 0.5, "layerId": "layer_home", "namespace": "home"}
          ],
          "layers": [
            {"id": "layer_checkout", "policies": [{
              "id": "$policyId", "key": "label-test", "state": "running", "kind": "static", "conditions": [],
              "allocations": [
                {"id": "all_c", "key": "control", "name": "Control", "bucketRange": [0, 499], "overrides": {}},
                {"id": "all_t", "key": "treatment", "name": "Treatment", "bucketRange": [500, 999],
                 "overrides": {"checkout.label": "$treatmentLabel", "checkout.columns": 3}}
              ]}]},
            {"id": "layer_search", "policies": [{
              "id": "pol_search", "key": "search-rollout", "state": "running", "kind": "static",
              "conditions": [{"field": "plan", "op": "eq", "value": "pro"}],
              "allocations": [{"id": "all_on", "key": "on", "name": "On", "bucketRange": [0, 999], "overrides": {"search.enabled": true}}]
            }]},
            {"id": "layer_home", "policies": []}
          ]
        }
        """.trimIndent()

    /** Many layers, each with a parameter and an experiment of its own. */
    fun withLayers(count: Int): String {
        val parameters =
            List(count) { """{"key": "parameter-$it", "type": "string", "default": "a", "layerId": "layer-$it", "namespace": "n"}""" }
        val allocation = """{"id": "all", "key": "all", "name": "All", "bucketRange": [0, 999], "overrides": {}}"""
        val layers =
            List(count) {
                """{"id": "layer-$it", "policies": [{"id": "policy-$it", "key": "experiment-$it", "state": "running",
                "kind": "static", "conditions": [], "allocations": [$allocation]}]}"""
            }
        return """
            {"version": "1", "orgId": "org_test", "projectId": "proj_test", "env": "production",
            "hashing": {"unitKey": "userId", "bucketCount": 1000}, "parameters": $parameters, "layers": $layers}
            """
    }

    /** Units with a known allocation in the experiment. */
    const val USER_IN_CONTROL = "user-1"
    const val USER_IN_TREATMENT = "user-2"
}
