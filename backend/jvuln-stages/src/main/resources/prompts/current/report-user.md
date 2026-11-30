为下面这个 CVE 生成漏洞分析报告。目标 CVE：**{{cve_id}}**。

严格按照系统提示中的固定中文结构（六个一级章节，顺序与标题不可改）输出，只输出报告 Markdown 本身。

下面是这个 CVE 的输入材料。CVE 身份与根因以 Stage 2/3 源码证据为准；复现结论以 Stage 4 的实际执行证据和独立审查为准。

## 实际执行与验证结果（Stage 4）

```json
{{execution_evidence}}
```

只描述上面记录的请求、响应、日志与效果。退出码为 0、文件存在或脚本中写有命令，都不能单独证明命令已经执行或漏洞已经复现。仅当最终 `pocVerified=true` 且独立审查判定 verified 时，才可写复现成功；未验证或证据缺失时，明确写出剩余缺口。不得补写未观测到的 POST 请求、服务端日志或 marker 文件效果，不得把预期步骤写成已经执行的事实。

## demo / PoC 源码（Stage 4，作为实现材料与执行证据交叉核对）

{{generated_files}}

## 触发链（Stage 3）

```json
{{trigger_chain}}
```

## 根因分析（Stage 3）

```json
{{root_cause}}
```

## 漏洞事实（Stage 2）

```json
{{vulnerability_facts}}
```

## 补丁 diff（Stage 2）

```diff
{{patch_diff}}
```

## 情报（Stage 1，可信度最低：来源原始声明，可能不准确甚至有争议）

```json
{{intelligence}}
```

## 受影响组件（artifact，来自 Stage 1）

```json
{{artifact}}
```
