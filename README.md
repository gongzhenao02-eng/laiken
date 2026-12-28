# 来肯订单识别服务 · 0.2.0

服务读取订货文字、聊天截图、手写单照片和 Excel，输出可复核的订单草稿。它不会向 ERP 创建订单、扣库存或承诺价格。独立服务使用 Java 21 和 Spring Boot 3.5.16。

第一次阅读源码，可以跟着[单笔订单调试指南](LEARN.md)在 IDEA 里打断点。

## 启动与试用

- 从源码构建时，在本目录用 JDK 21 和 Maven 3.9 运行 `mvn -B clean verify`，再运行 `bash scripts/start.command`。打开 http://127.0.0.1:8080/ ，可用 PORT 指定其他端口。
- 打开示例，选一个苹果 SKU，再修改规格，观察旧编码被清空。下载示例 Excel，清空输入后上传，应有两单三行。导出 JSON 会保留人工修改和每单待核对项。
- 快速检查可运行 `python3 scripts/smoke.py`。它只向本机无令牌的 demo 服务提交虚构数据。Python 3.9 以上，无第三方包。

## 输入范围

| 输入 | demo | live |
|---|---|---|
| 文字 | 单笔清单及有限的订货短句 | 由模型解释自由文本、聊天记录、改量、追加和取消 |
| Excel | 结构化表头，按工作表和客户拆分 | 把可见单元格、行列坐标与工作表名传给模型 |
| PNG / JPEG | 返回需要启用视觉模型的提示 | 最多四张图片，可附文字。按选择顺序处理，支持拍照单和微信截图 |

固定格式为每行 `商品 数量 单位 [单价]`。客户、地址、电话、送货时间、备注和订单号各可单独占一行，用中文或英文冒号分隔。也可粘贴下面这段短句。

```text
客户：春山店
农夫山泉550ml来20箱，苹果2箱，苹果不要了，农夫山泉改成30箱，明天下午送
```

短句规则只支持有限品名、数字、常见单位、完整品名的改量和撤销。不会把“水”自动指代为特定品牌。遇到不能解释的句子，建议改用分行清单。复杂语义、连贯会话、手写和截图都要使用 live。无论哪种模式均需人工核对。

演示表格首个非空行必须有“商品、数量、单位”，可加“客户、规格、单价”。以上列名不得重复，不要有其他列。客户列存在时每行都须填写。同表同客户只产生一单。一个 Excel 文件单独提交，不和图片混合。demo 不能把文字附在 Excel 上。

## 外部服务

构建完成后，在仓库根目录运行 `bash scripts/start-live.command`，按提示输入完整 HTTPS 地址、模型名、供应商密钥和自定网页口令。网页口令与供应商密钥必须不同。只把自设口令填入网页。脚本不把密钥写到文件，停止进程后需重新提供。以下是服务进程可读的配置。

| 变量 | 含义 |
|---|---|
| ORDER_MODE | 默认 demo，真实调用设为 live |
| ORDER_API_TOKEN | 网页和同步 API 的访问口令，live 必填。演示模式配置后也要认证 |
| MODEL_ENDPOINT | 完整 HTTPS POST 地址，含路径，例如 /v1/chat/completions，不含查询参数。HTTP 仅供回环测试 |
| MODEL_NAME、MODEL_API_KEY | 公司获准的视觉模型 ID 和后端专用密钥 |
| MODEL_TIMEOUT_SECONDS | 1–180 秒，默认 60 秒 |
| ORDER_CONCURRENCY | 1–16，默认 2，前台与后台共享推理名额 |
| BIND_ADDRESS、PORT | 默认 127.0.0.1 和 8080。两个快捷启动脚本固定仅监听本机 |
| ORDER_CATALOG_DIR | 服务端专用目录。每个账套对应一个 JSON 快照，见 catalog/README.md |
| ORDER_BRIDGE_TOKEN、ORDER_JOB_DIR | 两者一起提供才启用服务间异步 API。快捷启动脚本关闭这两项 |

协议为兼容 Chat Completions 的非流式 POST，需要 Bearer 鉴权、system 消息、image_url 内的 Base64 data URL、response_format 为 json_object。成功响应需包含 choices[0].message.content 中的 JSON 字符串和 finish_reason=stop。模型适配集中在 ModelClient。不会把供应商原始错误正文回显给浏览器。超时及失败不自动重试、不回落到 demo。GET /health 的 mode=live 仅说明本地配置通过检查。

使用 Docker Compose 时 `docker compose up --build`，本机端口为 8080。Compose 会读取根目录本地 .env。Java 直接启动则使用进程环境变量。Compose 默认挂载随包的虚构目录作为演示，只适合本地测试。在线使用前将 CATALOG_HOST_DIR 指向本机授权目录或空目录。私有任务使用持久盘和独立的服务器配置，见后文。

## 同步 HTTP 接口

在本目录下试用。可将 src/main/resources/static/openapi.yaml 导入 Apifox，服务也提供 /openapi.yaml。

```bash
url=http://127.0.0.1:8080/api/v1/orders/recognize
curl -sS "$url" -H 'Content-Type: application/json' \
  -d '{"text":"客户：示例门店\n苹果 2 箱 35\n香蕉 3 斤 4.5"}'
curl -sS "$url" -F 'files=@src/main/resources/static/example.xlsx'
```

live 或 demo 设置了令牌时，附加请求头 Authorization，使用 Bearer 加空格再加 ORDER_API_TOKEN。图片使用同名 files 字段多次提交，例如以下命令。需要先在 shell 中准备本地口令变量。只允许使用公司批准的数据。

```bash
curl -sS "$url" -H "Authorization: Bearer $ORDER_API_TOKEN" \
  -F 'text=两张图属于同一段对话，核对最后一次更正' -F 'files=@chat-1.png' -F 'files=@chat-2.jpg'
```

- 结果包含 requestId、mode、requiresReview、warnings、orders 和 matches。orders[i].items[j] 对应 matches[i][j]，只有 MATCHED 返回唯一候选编码。金额单位为元，缺失保留 null。无订单时可返回 200 和空数组。模型不能直接返回 SKU 编码。前端导出会附每行当前 skuId、skuSource 和 review.checks。原始推荐保留在 matches，选择以导出明细为准。
- 服务端以 BigDecimal 校验行金额与合计，检查疑似重复、编号与证据位置。证据能定位不保证内容正确。复核页用定点数显示估算合计，不回填未经确认的金额。JSON 固定 requiresReview=true。同步接口不保存历史。
- 默认错误体含 requestId、code、message。400 输入格式，401 令牌，413 大小，415 类型，422 无法解析，429 并发上限，502 上游错误，503 配置、目录或服务不可用，504 超时。

## 异步任务与账套

仅在受信后端直连的网络使用。把 ORDER_JOB_DIR 设为本机持久化的私有目录，将 ORDER_BRIDGE_TOKEN 设为独立随机令牌，至少 32 个不含空格的可打印 ASCII 字符。不要把凭据交给浏览器。以环境变量方式使用 `java -jar target/order-recognition.jar`，快捷启动脚本只供单机工作台使用。服务端仅应将 /api/v1/jobs 提供给公司接入层。不要向公司用户开放共享令牌的独立工作台。

| 路径 | 行为 |
|---|---|
| POST /api/v1/jobs | 返回 202 和任务视图。需额外提供 Idempotency-Key，8–100 位英文、数字、连字符、点、下划线 |
| GET /api/v1/jobs/{id} | 查询任务，完成后读取 result。失败读 error.code 与 error.message |
| DELETE /api/v1/jobs/{id} | 仅取消排队任务。重复取消已取消任务返回原状态 |

三个请求均需后端专用 Bearer 令牌和 X-Profile-Id、X-Operator-Id 两个正整数头。调用方应从已认证的会话读取身份，禁止直接信任用户提交的身份。请求 JSON 为 text 和 files 两个字段。files 为列表，每项含 name 和 base64，标准 Base64 不含 data URL 前缀。完整请求体上限 23 MiB。文字和附件至少一项非空。

同账套、同操作员、相同幂等键和请求内容得到同一任务 ID。键相同但内容不同返回 409。状态包括 QUEUED、RUNNING、SUCCEEDED、FAILED、CANCELLED。一旦开始执行，取消返回 409。超时后先用同一个键查询原作业，避免重复付费。此规则只覆盖异步接口，不覆盖重复点击同步识别或 ERP 写入。

任务目录仅支持单实例，本地文件系统须支持独占锁和原子替换。总上限 16 个未结束作业及 2000 条保留记录。排队期间保存原始输入，领取任务时原子替换为不含原件的记录。终态记录可能含客户、电话、地址、订单原文及结果，默认从结束起保留 24 小时，运行中每分钟清理，停机期间须等重启清理。请用受控的加密磁盘，不要将目录放入网页目录、源码或共享网盘。

重启时恢复未过期、模式/端点/模型未改变的 QUEUED 任务。RUNNING 中断、目标变更或过期的待执行任务标为 FAILED / INTERRUPTED，避免重复调用模型。需人工判断原调用是否计费。不要多实例共享同一目录或轮转到多个不共享状态的服务。多副本部署需改用公司批准的共享任务存储和原子领取协议。

## 限制和验收

文字最多一万 UTF-16 代码单元，纯同步 JSON 64 KiB。单文件 8 MiB、总文件 16 MiB。每张图最多 1600 万像素，检查文件编码，校正常见 JPEG 方向并重编码，移除原文件元数据。重编码每张最多 12 MiB，图片 data URL 合计最多 32 MiB。Excel 跳过隐藏表、行列及内嵌图。可见公式、错误格拒绝处理。压缩包最多 512 项，解压总量 24 MiB，带坐标文本最多两万字符。最多 50 张草稿和 500 行商品。模型响应最多 1 MiB，外部供应商限制可能更低。

live 会将文字、处理后的图片和可见表格单元格发送给配置的第三方。请先移除无关信息，用获准的脱敏样本验证。目录快照不会发给模型。单机工作台适合开发联调，生产环境还需落实网关鉴权、传输保护、日志脱敏、留存政策与调用配额。使用 eval/README.md 的离线工具按输入类型评测。不得将模拟服务测试通过率当作真实识别准确率。
