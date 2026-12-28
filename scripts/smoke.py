"""Run against a local *demo* JAR only. Python 3.9+, standard library."""
from pathlib import Path
import os, json, uuid, urllib.request, urllib.error

port = int(os.getenv("PORT", "8080"))
origin = f"http://127.0.0.1:{port}"
endpoint = "/api/v1/orders/recognize"


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())


def send(path, payload=None, content_type="application/json", expect=200):
    if isinstance(payload, dict):
        payload = json.dumps(payload, ensure_ascii=False).encode("utf8")
    req = urllib.request.Request(origin + path, data=payload, headers={"Content-Type": content_type})
    try:
        with opener.open(req, timeout=20) as res:
            assert res.status == expect
            return json.load(res)
    except urllib.error.HTTPError as exc:
        if exc.code != expect:
            raise
        return json.load(exc)


if __name__ == "__main__":
    health = send("/health")
    if health["mode"] != "demo" or health["authRequired"]:
        raise SystemExit("仅在无令牌的本机 demo 测试。本次没有提交订单。")
    result = send(endpoint, {"text": "客户：春山店\n农夫山泉550ml来20箱，苹果2箱，苹果不要了，农夫山泉改成30箱，明天下午送"})
    order = result["orders"][0]
    assert result["requiresReview"] and len(order["items"]) == 1
    assert order["items"][0]["quantity"] == 30 and order["deliveryTime"] == "明天下午"
    assert result["matches"][0][0]["skuId"] is None
    print("PASS   改量、撤单、相对日期及规格歧义")
    sample = Path(__file__).resolve().parent / "example.xlsx"
    if not sample.is_file():
        sample = sample.parent.parent / "src/main/resources/static/example.xlsx"
    boundary = str(uuid.uuid4())
    parts = ('--' + boundary + '\r\nContent-Disposition: form-data; name="files"; filename="sample.xlsx"'
             + '\r\nContent-Type: application/octet-stream\r\n\r\n').encode() + sample.read_bytes()
    sheet = send(endpoint, parts + ('\r\n--' + boundary + '--\r\n').encode(), "multipart/form-data; boundary=" + boundary)
    assert [len(order["items"]) for order in sheet["orders"]] == [2, 1]
    assert [m["status"] for group in sheet["matches"] for m in group] == ["MATCHED","AMBIGUOUS","MATCHED"]
    print("PASS   Excel 分出 2 单 3 行，唯一匹配 2 行，待选 1 行")
    assert send(endpoint, {"text":"苹果2箱，跟上次一样"}, expect=422)["code"]=="DEMO_FORMAT"
    assert send(endpoint, {"text":"苹果2箱","profileId":1}, expect=400)["code"]=="BAD_JSON"
    print("PASS   无法解释的语句与额外身份字段均未进入结果")
