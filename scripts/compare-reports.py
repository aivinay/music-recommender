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
    except (OSError, ValueError, InvalidOperation) as error:
        sys.exit(f"Invalid report {path}: {error}")


if len(sys.argv) != 3:
    sys.exit("Usage: python3 compare-reports.py REFERENCE ACTUAL")

reference, actual = sys.argv[1:]
if load_report(reference) != load_report(actual):
    sys.exit(f"{actual} differs from {reference}")
print("true")
