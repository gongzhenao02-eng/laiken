# 跟一张订单读懂后端

用 IDEA 打开 仓库根目录的 `pom.xml`。选择 JDK 21，在 OrderApplication.main 旁点击 Debug。默认是 demo，想用虚构商品时在运行配置里把 ORDER_CATALOG_DIR 设为 仓库中 `catalog` 目录 的绝对路径。开始前先关掉其他占用 8080 的进程。

## 第一遍，从 HTTP 到 Java

启动后在另一个终端运行这条本地命令。

```bash
curl -sS http://127.0.0.1:8080/api/v1/orders/recognize \
  -H 'Content-Type: application/json' \
  -d '{"text":"客户：春山店\n苹果2箱，香蕉3斤，苹果改成5箱"}'
```

你应该看见两行，苹果 5 箱、香蕉 3 斤。重新提交时请求编号会变。这一同步入口每次都独立运行。浏览器工作台用 FormData，因此在网页里即使只输文字，也会进 upload 方法。命令中的 JSON 进入 text 方法。

在 IDEA 里用两次 Shift 搜类名，点方法第一条可执行语句的左侧设置断点。先看业务对象，暂时不用跟进框架源码。

| 顺序 | 类和方法 | 暂停时观察 |
|---|---|---|
| 1 | OrderApplication.main | SpringApplication.run 如何启动应用 |
| 2 | RecognitionController 构造器 | 参数为什么是现成的 Service、配置对象和 JSON 工具 |
| 3 | ApiFilter.doFilterInternal | URL、请求编号、并发限制。不要在日志里打印口令 |
| 4 | RecognitionController.text 或 upload | 请求如何变为 RecognitionInput |
| 5 | RecognitionService.prepare | 原始文件如何变为 Source。工作簿变为文本坐标，图片变为清理后的数据 URL |
| 6 | ShortOrderParser.accept | 观察 lines 中苹果的数量从 2 改为 5，旧依据进入警告 |
| 7 | Review.validate | 观察商品数量、单价、小计和证据检查 |
| 8 | CatalogIndex.find | 比较 exact 与 compatible，理解缺规格时保留候选的原因 |
| 9 | RecognitionService.execute | 看 result 中 orders、warnings 与 matches 的关系 |

## 第二遍，改变输入并验证结果

1. 删掉“苹果改成5箱”，再运行一次。比较数量和 warnings。
2. 改成“苹果2箱，水改成5箱”。缺少可以指代的商品，demo 应返回 422，避免悄悄丢一行。
3. 清空工作台文字并上传 [example.xlsx](src/main/resources/static/example.xlsx)。在 ExcelReader.extract 看工作表名和原行号，在 DemoExtractor.sheet 看客户的分组。
4. 在测试目录运行 ModelIntegrationTest。它用本地 HTTP 服务器模拟上游，观察两张图片的顺序、错误响应和模型超时。测试图片不是手写订单，不能由此得出识别准确率。
5. 运行 JobRecoveryTest。观察 QUEUED 与 RUNNING 的差异。如果请求已经送到计费模型，进程崩溃时本地可能还没有收到响应。此时自动重发有重复付费风险，所以只恢复可确认尚未执行的作业。

## 第三遍，跟踪异步任务

在 IDEA 中打开 [JobApiTest](src/test/java/com/laiken/orders/JobApiTest.java)，运行测试类。它会在本机启动测试服务，无需外部模型密钥。

1. 在 `JobController.submit` 和 `JobService.submit` 观察任务的归属、幂等键和任务编号。看看同一个请求重复提交时会发生什么。
2. 在 `JobService.run` 观察后台线程怎样调用 `RecognitionService`。对照第一遍的断点，找出同步识别和异步识别共用的逻辑。
3. 对照 [JobRecoveryTest](src/test/java/com/laiken/orders/JobRecoveryTest.java) 查看重启时的任务恢复规则。检查哪些任务会再次排队，哪些需要人工核实。

工作台走同步接口。异步接口只供受信任的后端使用，配置和请求示例见 [README](README.md#异步任务与账套)。
