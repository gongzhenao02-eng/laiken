"""Compare manually verified orders and one service response, offline. Never print payloads."""
import argparse
import json
from decimal import Decimal, InvalidOperation
from itertools import zip_longest
from pathlib import Path

HEADER = ("orderNumber", "customerName", "phone", "address", "deliveryTime", "notes", "totalAmount")
LINE = ("name", "specification", "quantity", "unit", "unitPrice", "amount", "skuId")
REQUIRED = {"name", "quantity", "unit"}
NUMERIC = {"quantity", "unitPrice", "amount", "totalAmount"}
UNKNOWN = {"", "未知", "不详", "待确认", "?", "？", "null", "unknown", "n/a", "待核对"}


def known(value):
    return value is not None and not (isinstance(value, str) and value.strip().casefold() in UNKNOWN)


def equal(key, expected, actual):
    if not known(expected) or not known(actual):
        return False
    if key in NUMERIC:
        try:
            left, right = Decimal(str(expected)), Decimal(str(actual))
        except (InvalidOperation, ValueError):
            return False
        return left.is_finite() and right.is_finite() and left == right
    return isinstance(expected, str) and isinstance(actual, str) and expected.strip() == actual.strip()


def normalized(payload, *, verified=False):
    if isinstance(payload, dict) and "orders" not in payload and payload.get("status") == "SUCCEEDED":
        payload = payload["result"]
    if not isinstance(payload, dict) or (not verified and (payload.get("review") or {}).get("edited")):
        raise ValueError
    orders = payload.get("orders")
    if not isinstance(orders, list):
        raise ValueError
    matches = payload.get("matches")
    if matches is not None and (not isinstance(matches, list) or len(matches) != len(orders)):
        raise ValueError
    result = []
    for index, order in enumerate(orders):
        if not isinstance(order, dict) or not isinstance(order.get("items"), list):
            raise ValueError
        rows = order["items"]
        if matches is not None and (not isinstance(matches[index], list) or len(matches[index]) != len(rows)):
            raise ValueError
        items = []
        for offset, item in enumerate(rows):
            if not isinstance(item, dict):
                raise ValueError
            row = dict(item)
            if matches is not None:
                match = matches[index][offset]
                if not isinstance(match, dict):
                    raise ValueError
                if not (verified and "skuId" in item):
                    row["skuId"] = match.get("skuId") if match.get("status") == "MATCHED" else None
            items.append(row)
        result.append(dict(order, items=items))
    return result


def rate(hits, total):
    return round(hits / total, 6) if total else None


def score(gold, predicted):
    truth, observed = normalized(gold, verified=True), normalized(predicted)
    fields = {key: {"correct": 0, "assessed": 0, "unknownBoth": 0} for key in HEADER + LINE}
    sku = {"expected": 0, "suggested": 0, "correct": 0}
    orders = {"correct": 0, "assessed": 0, "missing": 0, "extra": 0}
    lines = dict(orders)

    def compare(keys, left, right):
        success = True
        for key in keys:
            expected, actual = left.get(key), right.get(key)
            if key == "skuId":
                sku["expected"] += int(known(expected))
                sku["suggested"] += int(known(actual))
            if not known(expected) and not known(actual):
                fields[key]["unknownBoth"] += 1
                if key not in REQUIRED:
                    continue
            hit = equal(key, expected, actual)
            fields[key]["assessed"] += 1
            fields[key]["correct"] += int(hit)
            if key == "skuId":
                sku["correct"] += int(hit)
            success = success and hit
        return success

    def count(slots, left, right):
        slots["assessed"] += 1
        slots["missing"] += int(right is None)
        slots["extra"] += int(left is None)
        return left is not None and right is not None

    for expected, actual in zip_longest(truth, observed):
        paired = count(orders, expected, actual)
        left, right = expected or {}, actual or {}
        header_ok = compare(HEADER, left, right)
        order_ok = paired and header_ok and bool(left["items"])
        for target, result in zip_longest(left.get("items", []), right.get("items", [])):
            paired_line = count(lines, target, result)
            fields_ok = compare(LINE, target or {}, result or {})
            item_ok = paired_line and fields_ok
            lines["correct"] += int(item_ok)
            order_ok = order_ok and item_ok
        orders["correct"] += int(order_ok)
    for metric in [orders, lines, *fields.values()]:
        metric["accuracy"] = rate(metric["correct"], metric["assessed"])
    sku["precision"] = rate(sku["correct"], sku["suggested"])
    sku["recall"] = rate(sku["correct"], sku["expected"])
    return {"alignment": "position", "orders": orders, "items": lines, "sku": sku, "fields": fields}


def read(path):
    def reject_constant(_):
        raise ValueError

    def unique_pairs(pairs):
        result = dict(pairs)
        if len(result) != len(pairs):
            raise ValueError
        return result

    return json.loads(path.read_text(encoding="utf-8-sig"), parse_float=Decimal,
                      parse_constant=reject_constant, object_pairs_hook=unique_pairs)


def main():
    parser = argparse.ArgumentParser(description="离线对照标注订单与识别结果，输出匿名统计。")
    parser.add_argument("gold", type=Path)
    parser.add_argument("prediction", type=Path)
    args = parser.parse_args()
    try:
        report = score(read(args.gold), read(args.prediction))
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RecursionError):
        parser.error("文件无法读取或 JSON 结构有误，请检查 orders、items、matches 和字段类型。")
    print(json.dumps(report, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
