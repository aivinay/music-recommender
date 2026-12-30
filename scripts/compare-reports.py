"""Compare two JSON report objects without discarding duplicate fields."""
import json
import sys
from decimal import Decimal, InvalidOperation


def unique_fields(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError(f"duplicate field {key!r}")
        obj[key] = value
    return obj


def number(text):
    # JSON booleans must compare differently from 0 and 1.
    return ("number", Decimal(text))


def invalid_constant(text):
    raise ValueError(f"invalid JSON number {text}")


def load_report(path):
    try:
        with open(path, encoding="utf-8") as stream:
            report = json.load(stream, object_pairs_hook=unique_fields, parse_int=number,
                               parse_float=number, parse_constant=invalid_constant)
        if not isinstance(report, dict):
            raise ValueError("expected a JSON object")
        return report
    except RecursionError:
        sys.exit(f"Invalid report {path}: nesting is too deep")
    except (OSError, ValueError, InvalidOperation) as error:
        sys.exit(f"Invalid report {path}: {error}")


def difference_pointer(left, right):
    """Locate a difference in two values already known to differ."""
    if isinstance(left, dict) and isinstance(right, dict):
        for key in sorted(left.keys() | right.keys()):
            token = "/" + key.replace("~", "~0").replace("/", "~1")
            if key not in left or key not in right:
                return token
            if left[key] != right[key]:
                return token + difference_pointer(left[key], right[key])
    if isinstance(left, list) and isinstance(right, list):
        for index, (before, after) in enumerate(zip(left, right)):
            if before != after:
                return f"/{index}" + difference_pointer(before, after)
        return f"/{min(len(left), len(right))}"
    return ""


if len(sys.argv) != 3:
    sys.exit("Usage: python3 compare-reports.py REFERENCE ACTUAL")

reference, actual = sys.argv[1:]
left = load_report(reference)
right = load_report(actual)
try:
    if left != right:
        pointer = difference_pointer(left, right)
        sys.exit(f"{actual} differs from {reference} at {json.dumps(pointer)}")
except RecursionError:
    sys.exit(f"Cannot compare {reference} and {actual}: nesting is too deep")
print("true")
