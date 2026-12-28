# 来肯 · 订单识别微服务

将文字、手写单照片、微信截图或 Excel 转成可编辑的订单草稿。Java 21、Spring Boot、Apache POI，内置中文复核页和 HTTP API。示例均为虚构数据。项目独立运行，无需数据库，不会写入 ERP 或自动下单。

**默认离线演示。** 首次启动可以直接试文字和示例 Excel。自由文本、手写单和微信截图需要配置支持视觉输入的外部模型。测试使用本地模拟上游，不代表真实订单的识别准确率。

## 启动

在仓库根目录使用 JDK 21 和 Maven 3.9 运行。

```bash
mvn -B clean verify
java -jar target/order-recognition.jar
```

也可以使用已安装 Docker Compose 的环境。

```bash
docker compose up --build
```

打开 [本机复核页](http://127.0.0.1:8080/)，点击「填入示例」→「开始识别」。检查两行商品，修改数量，导出 JSON。清空后下载并单独上传 [Excel 示例](src/main/resources/static/example.xlsx)，应得到两张订单、共三行商品。导出会包含所有订单，手改后仍标记为待复核。重新识别前请导出需要保留的草稿。

### 两种模式

| 输入 | demo 本地演示 | live 在线模型 |
| --- | --- | --- |
| 文字 | 单笔订单，每行 `商品 数量 单位 [单价]` | 聊天记录、自然语言、商品清单 |
| Excel | 每张表按客户分单，表头见下文 | 可见单元格按工作表、行、列提取后发送 |
| JPG / PNG | 明确提示需启用模型 | 一次最多四张，按上传顺序，可附一段文字 |
| 复核 | 可编辑、增删商品、导出 JSON | 同左，可预览原图 |

演示文字允许“客户、地址、电话、订单号、送货时间、备注”各出现一次，用冒号分隔。商品名和单位中不能有空格。演示表格首行必须有“商品、数量、单位”，可加“客户、规格、单价”。若使用客户列，每行都要填写。不同表分别处理。演示模式不混合表格与文字。

## 配置外部模型

请选择公司允许处理订单数据的服务。适配的协议为兼容 Chat Completions 的非流式 HTTP 接口，需要同时支持 Bearer 鉴权、system 消息、图片 data URL、`response_format={"type":"json_object"}`，并以 `choices[0].message.content` 返回 JSON 字符串，正常结束标记为 `stop`。接口协议不同的供应商需调整 [ModelClient.java](src/main/java/com/laiken/orders/ModelClient.java)。

1. 将 `.env.example` 复制为本机私有的 `.env`，填好下列变量。不要将密钥、内部地址或真实订单提交至仓库。
2. Docker Compose 会读取根目录的 `.env`。直接执行 Java 时请在进程环境或 IDE 运行配置中设置各项，Spring Boot 不会自动读取该文件。
3. 重启服务并检查 [健康状态](http://127.0.0.1:8080/health)。`mode=live` 仅表示配置通过本地检查。先用合成样本发起识别，验证模型、额度与网络。网页只填服务访问令牌。

| 变量 | 用途 |
| --- | --- |
| `ORDER_MODE` | 默认 `demo`，真实调用设为 `live` |
| `ORDER_API_TOKEN` | 独立生成的服务令牌。live 必填，demo 设置后也需鉴权 |
| `MODEL_ENDPOINT` | 完整的 HTTPS POST 地址，含例如 `/v1/chat/completions` 的路径，不带查询参数。仅本机回环可使用 HTTP |
| `MODEL_NAME` | 供应商提供的多模态模型标识 |
| `MODEL_API_KEY` | 仅供后端调用模型，必须与服务令牌不同 |
| `MODEL_TIMEOUT_SECONDS` | 上游超时 1–180 秒，默认 60 |
| `ORDER_CONCURRENCY` | 每实例并发上限 1–16，默认 2 |
| `BIND_ADDRESS`、`PORT` | 直接运行默认监听 `127.0.0.1:8080`。Compose 仅向宿主机回环地址发布端口 |

配置不完整时 `mode=unconfigured`，识别返回 503。模型失败不会回退到演示数据，不自动重试计费请求。

## API 联调

[OpenAPI 3.0 文档](src/main/resources/static/openapi.yaml) 可导入 Apifox 或 Postman。运行后也可访问 [/openapi.yaml](http://127.0.0.1:8080/openapi.yaml)。统一入口为 `POST /api/v1/orders/recognize`。订单放在请求体内，不接受 URL 查询参数。

**本地文字和表格**

```bash
url=http://127.0.0.1:8080/api/v1/orders/recognize
curl -sS "$url" -H 'Content-Type: application/json' \
  -d '{"text":"客户：示例门店\n苹果 2 箱 35\n香蕉 3 斤 4.5"}'
curl -sS "$url" -F 'files=@src/main/resources/static/example.xlsx'
```

**在线图片** 以重复的 `files` 字段提交，先为客户端设置 `ORDER_API_TOKEN`。仅提交获授权的材料。在线纯文字、表格请求同样要带 Authorization 头。

```bash
curl -sS "$url" -H "Authorization: Bearer $ORDER_API_TOKEN" \
  -F 'text=两张截图属于同一段对话' \
  -F 'files=@chat-1.png' -F 'files=@chat-2.jpg'
```

**响应示例** 仅展示一条商品的演示结果。

```json
{
  "requestId": "ddbc0a4a-6ccd-4fe1-a738-f47c6dd80337",
  "mode": "demo",
  "requiresReview": true,
  "warnings": ["本地演示使用固定格式解析，未调用 AI。"],
  "orders": [{
    "customerName": "示例门店", "phone": null, "address": null,
    "deliveryTime": null, "notes": null, "orderNumber": null,
    "items": [{
      "name": "苹果", "specification": null, "quantity": 2, "unit": "箱",
      "unitPrice": 35, "amount": null, "evidence": "苹果 2 箱 35"
    }],
    "totalAmount": null
  }]
}
```

- 区分 `null` 和 0。单价、行金额、总额按元处理，缺失金额不自动补算。数量、币种、单位、客户归属与商品规格需对照原件。
- 未识别到有效订单可以返回 200 和空数组。模型被要求核对改量、追加、取消、历史引用和截图重叠。原文证据可能有误，图片证据和表格位置需人工核对。
- 服务端用 BigDecimal 核对行金额与明细合计。警告针对初次识别，编辑后不会自动重算。所有草稿固定 `requiresReview=true`。无 SKU 主数据匹配、自动落库、订单去重或履约操作。
- 应用错误体含 `requestId`、`code`、`message`。400 输入有误，401 服务令牌无效，413 超限，415 不支持的格式，422 无法解析，429 并发已满，502 上游失败或结果异常，503 配置缺失或模型繁忙，504 上游超时。

## 限制与数据处理

- 单次文字最多 10,000 个 UTF-16 代码单元，JSON 请求体最多 64 KiB。单文件 8 MiB、总文件 16 MiB。图片每张最多 1600 万像素，按实际编码检查，校正常见 JPEG 方向并重新编码去除元数据。重编码每张最多 12 MiB，全部图片的 data URL 合计最多 32 MiB。
- 一次只能传一份 XLS/XLSX 或一组图片。跳过隐藏工作表、隐藏行列，不提取嵌入图片。可见公式或错误值会返回位置，确认后请粘贴为值。压缩包最多 512 项，解压总量 24 MiB，提取文本含坐标最多 20,000 个字符。超限请拆单。
- 最多返回 50 张订单、共 500 条商品。上游 HTTP 响应最多 1 MiB。模型上下文和图片限制可能更小。服务端限制并发，未实现按用户计费或租户隔离。
- live 会向配置的供应商发送文字、处理后的图片、工作表名和可见数据。上传前请移除无关对话、个人信息及不相关工作表。服务不保存订单历史。导出文件、剪贴板和上游保留策略需单独管理。
- 对外开放前应接入公司网关、TLS、人员权限、配额与脱敏日志。以获准的脱敏样本按文字、手写、截图和 Excel 分组验收，单独统计漏单、误下单、改量及撤单错误、品名规格与数量单位准确率、延时和单次成本。现有测试不提供这些业务指标。

## 测试

`mvn clean verify` 构建可运行 JAR，覆盖 XLS/XLSX、图片解码和方向、接口校验、鉴权、金额冲突、上游异常与超时。模型集成测试只访问临时回环服务器，不需要外部模型密钥。
