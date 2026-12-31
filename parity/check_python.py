"""Replays the cases of generate.mjs against the Python engine.

    pip install traffical && python check_python.py build/cases.jsonl
"""

import json
import math
import sys

from traffical.engine import resolution
from traffical.engine.types import ConfigBundle
from traffical.engine.validation import BundleValidationError

FIELDS = {
    "layerId": "layer_id",
    "bucket": "bucket",
    "policyId": "policy_id",
    "policyKey": "policy_key",
    "allocationId": "allocation_id",
    "allocationName": "allocation_name",
    "allocationKey": "allocation_key",
    "unitKey": "unit_key",
    "unitKeyValue": "unit_key_value",
    "probability": "probability",
    "modelVersion": "model_version",
}


def row(layer):
    result = {name: getattr(layer, attribute) for name, attribute in FIELDS.items()}
    result = {name: value for name, value in result.items() if value is not None}
    if layer.attribution_only:
        result["attributionOnly"] = True
    return result


def resolve(case):
    decision = resolution.decide(
        ConfigBundle.from_dict(case["bundle"]),
        case["context"],
        case["defaults"],
        decision_id="dec_1",
        timestamp="2026-01-01T00:00:00Z",
        edge_results={
            policy: resolution.EdgeResult(allocation_index=edge["allocationIndex"], entity_id=edge["entityId"])
            for policy, edge in case["edgeResults"].items()
        },
    )
    return {
        "assignments": dict(decision.assignments),
        "unitKeyValue": decision.metadata.unit_key_value,
        "layers": [row(layer) for layer in decision.metadata.layers],
        "filteredContext": decision.metadata.filtered_context,
        "configVersion": decision.metadata.config_version,
    }


def is_supported(case):
    """The Python engine cannot encode a lone surrogate, which is not valid Unicode text."""
    try:
        json.dumps(case, ensure_ascii=False).encode("utf-8")
    except UnicodeEncodeError:
        return False
    return True


def is_same(expected, actual):
    """Exact, except for probabilities: `exp` differs in the last bit between platforms."""
    if isinstance(expected, dict) and isinstance(actual, dict) and expected.keys() == actual.keys():
        return all(
            math.isclose(expected[key], actual[key], rel_tol=1e-12) if key == "probability" else is_same(expected[key], actual[key])
            for key in expected
        )
    if isinstance(expected, list) and isinstance(actual, list) and len(expected) == len(actual):
        return all(map(is_same, expected, actual))
    return type(expected) is type(actual) and expected == actual


count = 0
rejected = 0
differences = 0
with open(sys.argv[1], encoding="utf-8") as cases:
    for line in cases:
        case = json.loads(line)
        if not is_supported(case):
            continue
        try:
            actual = resolve(case)
        except BundleValidationError as error:
            # Python refuses a bundle whose eligible range lacks a bound. The specification does not
            # say what it means, and the other engines take it as "no limit".
            if "eligibleBucketRange" not in str(error):
                raise
            rejected += 1
            continue
        count += 1
        if not is_same(case["expected"], actual):
            differences += 1
            if differences <= 5:
                print(f"case {count}\n  expected {json.dumps(case['expected'])}\n  actual   {json.dumps(actual)}")
print(f"{count} cases, {differences} differ, {rejected} bundles were refused")
sys.exit(1 if differences or not count else 0)
