# JVuln OptChat

`jvuln-optchat` 是 [pi-optchat 0.11.12](https://github.com/jonaslsaa/pi-optchat) 长上下文核心的 Java 8 移植模块。参考上游 `src/core/memory.ts`、`src/core/messages.ts`、`src/core/store.ts` 和 `src/core/compactor.ts`，保留完整日志、二叉摘要树、按历史区间生成视图、后台压缩、搜索和逐层展开。实现使用平台现有的 LLM 协议适配器和公共工具，不需要 Pi 或 Node.js 运行时。

## 接入方式

`jvuln-utils` 提供可选的 `LlmContextHook`，`OpenAiCompatClient` 在每次逻辑请求前调用钩子，在响应返回后更新记录。模块通过 Spring 配置注册 `OptChatHook`。没有钩子时，客户端继续沿用原来的请求内容。业务阶段继续使用 `LlmClient.chat` / `chatStream`，无需修改调用方式。

Pipeline 在普通分析和人工上传验证两条执行路径中绑定 CVE 作用域。模块只使用作用域中的 CVE，不从提示词推测归属；连通性诊断和没有 CVE 作用域的请求保持独立。流式调用在订阅时读取视图，并使用调用创建时捕获的 CVE，每个订阅单独记录。错误和取消会保存状态及已接收的部分文本。

每个成功响应返回前都会追加一条原始交换记录；流式响应完成后保存合并文本。原始请求快照包含全局提示词、阶段提示词、业务提示词、消息、工具定义、图片数据和请求选项；响应包含文本、内容块、模型、结束原因和 token 用量。流式接口仅暴露文本增量，因此其归档用量记为 0，不会估造 token 数。派生的历史提示词不反复写回原始消息；实际发送的完整非流式 HTTP 请求仍由现有 `llm-audit` 记录。

摘要模型在独立线程池中运行，通过 `LlmCallerFactory` 直接调用当前协议，避免递归触发上下文钩子。短消息直接成为叶子；长消息和相邻摘要由 LLM 压缩。相同层级的相邻节点形成父节点，`id+n` 标记覆盖的原始消息范围。视图超过预算后优先合并较早的兄弟节点，向预算的一半收敛。摘要尚未完成时使用明确标注的临时摘录，新增提示词仍受 UTF-8 字节预算约束。

每次请求前自动携带该 CVE 的历史视图，并根据当前任务中的关键词从摘要树逐层取回相关原始摘录。原来的全局/阶段提示词、业务消息、JSON 输出选项、工具定义和响应对象保持不变。摘要被标为历史资料，模型先前的猜测不会被提升为已确认事实。

## 本地存储

目录沿用 `jvuln.workspace.root`，每个 CVE 使用自己的存储和内存实例：

```text
workspace/CVE-2026-1001/optchat/
├── log.jsonl       # 完整原始交换 + 新增消息，单条交换一起持久化
├── tree.jsonl      # 叶子及各层摘要，按 id+n 索引
└── view.json       # 可重建的历史视图检查点
```

原始交换和摘要采用追加写入、文件锁和 fsync。原始文本不会因摘要或提示词预算被删除。打开存储时只建立位置索引，文本按需读取，并限制读取缓存和空闲 CVE 实例数。agent 传入不断增长的历史时只向摘要树增加新的消息，完整原始交换仍全部保留；该去重游标可在重启后恢复。

若最后一条 JSONL 写入被中断，未完成的尾部会保存在 `*.partial-*` 文件后从有效日志中移除。中间的损坏记录和连续性错误会拒绝写入，不会静默修改原始数据；模块错误由可选钩子隔离，业务仍获得原 LLM 结果或错误。视图检查点损坏可从日志和摘要树重建。另一个写入者修改日志后，已有实例会拒绝过期追加。删除 CVE 工作目录时，上下文一起删除，后台保存不会重新创建已删除的日志。

此模块使用适合 Java 主机的交换日志格式，并非 Pi profile 文件的直接读写接口。上游终端 UI、子 agent 管理和外部会话导入属于 Pi 主机层，不参与平台 Pipeline。

## 配置

平台默认关闭，设置 `OPTCHAT_ENABLED=true` 可启用。后端 `application.yml` 已包含配置：

| 配置 | 默认值 | 作用 |
| --- | --- | --- |
| `jvuln.optchat.enabled` / `OPTCHAT_ENABLED` | `false` | 关闭后不注册任何上下文钩子，也不创建上下文目录 |
| `jvuln.optchat.view-bytes` / `OPTCHAT_VIEW_BYTES` | `32768` | 每个请求新增历史提示词的总 UTF-8 字节预算，含说明和相关摘录 |
| `jvuln.optchat.node-bytes` | `512` | 每个摘要的字节预算 |
| `jvuln.optchat.source-bytes` | `100000` | 单次压缩发送的原始片段预算；完整原文仍在日志中 |
| `jvuln.optchat.recall-bytes` | `4096` | 自动取回原始摘录的预算，包含在总预算内 |
| `jvuln.optchat.workers` | `2` | 全局后台压缩线程数，每个 CVE 内按依赖顺序生成摘要 |
| `jvuln.optchat.max-loaded-cves` | `16` | 空闲实例缓存限制，正在进行的交换不会被淘汰 |
| `jvuln.optchat.retry-ms` | `10000` | 临时压缩失败后的后台重试间隔 |
| `jvuln.optchat.compactor-model` / `OPTCHAT_COMPACTOR_MODEL` | 空 | 空时使用当前激活模型；设置后仅替换后台压缩模型，沿用当前连接配置 |

后台摘要会产生额外 LLM 调用。模型配置的变更会在下一次摘要请求生效。压缩提示词位于 `src/main/resources/optchat/compact.md`，由本项目编写。

整个模块可以从 `jvuln-app` 的依赖中移除；公共客户端与业务阶段不依赖它的实现类。

## 查询原始上下文

Java 主机可通过 `OptChatService` 借用对应 CVE 的实例：

```java
try (OptChatService.Lease lease = optChatService.borrow("CVE-2026-1001")) {
    OptChatMemory memory = lease.getMemory();
    String history = memory.render();
    String expanded = memory.zoom(0, 8, 0, 25000); // 展开 0+8 的两个子摘要
    String originalPage = memory.zoom(1, 1, 0, 25000); // 原始消息的第一页
    List<OptChatMemory.SearchHit> hits = memory.search("Fix.java", memory.size(), 10);
    JsonNode fullExchange = memory.exchangeForMessage(1);
}
```

`zoom` 的区间必须存在，且长度为 2 的幂、起点是长度的整数倍；原始消息使用字符偏移分页，返回下一页偏移，不拆分 Unicode 字符。`search` 搜索完整原文，按最新优先返回有限条摘录。查询不改写业务流程或原始记录。

## 验证

```bash
cd backend
mvn -pl jvuln-optchat -am test
mvn -pl jvuln-app -am test
```

测试覆盖完整长文本存储、摘要树区间覆盖和字节预算、重启和损坏视图恢复、工具/图片、增长历史去重、后台失败、CVE 并发隔离、可选模块开关、三种 HTTP 协议、流式订阅/错误/取消以及两条 Pipeline 作用域路径。

上游代码许可和设计出处见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
