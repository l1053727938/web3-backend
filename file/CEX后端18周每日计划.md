# CEX 后端 18 周每日学习计划

> 依据：v5.0 路线口径（U1–U12）+ `补充全部路线.md`（12 周补充版 v2）
> 覆盖核对：v5.0 十二个单元主线全部有对应周次。
> 时间口径：每周 14h 可用，只排 12h（周日留 2h 机动还债）
> 每周节奏：Day 1-2（3h 概念+设计）→ Day 3-4（3h 主链路编码）→ Day 5-6（4h 边界+测试）→ Day 7（2h 复盘+口述+提交）
> 基线：web3-backend 已有链上出入金闭环（4 模块 + 77 单测 + 主网对账），链上"读"的部分不再重学
> 唯一目标：CEX 后端核心链路——订单 / 账户资产 / 钱包账本
> **范围约束（2026-11-05）**：只保留 CEX 后端职责（交易 / 账务 / 资产网关 / 风控 / 工程）。公链协议与智能合约开发类条目（Layer2、ERC-4337 账户抽象、Intent、Foundry 重入复现、Solana、AMM/SWAP）已从正文删除，不属于 CEX 后端开发职责。
> 已编码的**链上读写不属于"排除项"**：它是资产网关的上游入口，已按周并入整体流程（见下方「链上底座在流程中的位置」），**不重学但必须跑过、必须出现在图与口述里**。
>
> **代码盘点（2026-11-16 更新）**：链上读写 + 提币网关、复式账本 W2（三表 / post / 四场景 / 冲正 / 独立数据源 / HTTP 入口 + 20 单测）与 W3 的 Outbox/Kafka 消费者（outbox_message + 投递器 + 手动 ack + consumer_biz 幂等 + 26 个相关单测/H2 回滚测试）已交付；W3 端到端实跑待本机 MySQL 凭据。详见 README 5.15 / 5.16 与 `file/第三阶段/Day5-6消费者与本地跑通.md`。

### 各周完成度速览（✅ 已完成 / 🟡 部分 / ⬜ 未开始）

| 周 | 单元 | 状态 | 说明 |
|---|---|---|---|
| W1 | U1-a 分户模型 + 三表 | ✅ 100% | 三表 DDL + CHECK、MoneyUtils + 4 单测已交付（2026-11-09）；账本服务已在 W2 完成 |
| W2 | U1-b 四类分录 + 重建 | ✅ 100% | `post()` 五步、四场景分录、冲正、重建 SQL、独立数据源、HTTP 入口、20 个账本单测、联调脚本；并发/重建 diff 待实跑 |
| W3 | U2-a outbox + Kafka | ✅ 100% | outbox_message + 投递器 + Redis/Kafka 通道 + consumer_biz 消费者 + 26 个相关单测/H2 回滚测试；Kafka 容器验证 healthy，应用端到端待本机 MySQL 凭据实跑 |
| W4 | U2-b 重试 + 对账起头 | 🟡 95% | 已有 RetryPolicy + Outbox DLQ、FAILED/REPLACED 自动解冻、lag 指标、三方关联 SQL/差异查询、RPC 主备容灾、提币冻结→SUCCESS 结算（第5周补）；杀消费者演练已执行（5 笔全入账、重复 0），演练发现并修复懒开户快照/消费端丢消息两处缺陷；缺消费端 DLQ、投递器事务外发送、完整 ReconcileJob（第5周） |
| W5 | U3 对账与差错处置 | 🟡 15% | 已有 decimals 快照与单号体系；`INIT` 三态规则已设计、代码未写 |
| W6 | U3.5-a 水位 + 归集 | ✅ 100% | 水位/EIP-1559、补充 Job + 独立 nonce、归集 `sweep_batch/item` + 独立 `sweep_nonce`、10 QPS 限流；本地 Anvil 补充与 10 地址归集实测完成；Day 7 自测完成 |
| W7 | U3.5-b 手续费 + M1 | 🟡 30% | `fee`/`gas_cost` 列与迁移、手续费 `FEE` 分录、三件事分离编排、失败退净额+冲正手续费、`gas_cost` 回填均已完成；缺 type-2 重载（Day 3-4）与 M1 大图/口述（Day 5-7） |
| W8 | U4-a 委托语义 + 状态机 | ⬜ 0% | 无订单域；提币状态机可作设计参照 |
| W9 | U4-b 竞态 + 幂等 + 订单簿 | ⬜ 5% | 条件更新习惯已有；差额退回/幂等/订单簿全缺 |
| W10 | U5-b + U6-a 撮合/清算 | ⬜ 0% | 订单簿、`MatchResult`、`clearMatchResult` 全缺 |
| W11 | U6-b 部分失败 + M2 | ⬜ 5% | 「失败不回拨、不改库」思路可迁移；挂账链路全缺 |
| W12 | U7 合约与策略 | ⬜ 0% | 全部未开始 |
| W13 | U8 行情与背压 | 🟡 40% | 限流原语 + 对照实验 + 四道闸已完成；缺推送/降级/K 线 |
| W14 | U9 风控与合规 | 🟡 35% | JWT scope、HMAC 设计、内部交易追溯、RPC 熔断已有；缺 KYC/业务熔断/HMAC 代码/HD |
| W15 | U10-1 分库分表 | ⬜ 0% | 现有单号 `WD+时间戳+随机` 正是本单元的冲突案例 |
| W16 | U10-2 集成测试 + CI | ⬜ 10% | 78 个离线 `@Test` 已有；缺 Testcontainers/端到端/CI |
| W17 | U10-3 JVM + 压测 + K8s | 🟡 15% | Dockerfile、Prometheus、Redisson 单副本锁已有；缺排查记录/压测/K8s 清单 |
| W18 | U11/U12 收口 | ⬜ 0% | 素材可用：16027 条对账、78 单测、RBF 链路 |

> 结论：可抵扣约 **19h**，原 178h → **约 159h**；18 周可压到 **15 周**（含 1.5 周缓冲）。
> 提醒：U3.5 整体虽有 50% 已完成，但那 50%（nonce/签名/广播/追踪/加速/撤销/Revert 取因）属**第一阶段 W3 已交付**，不在 W6–W7 范围内；W6–W7 这四周内容是纯新增。
> 正文标记含义：条目前的 ✅ = 代码里已有，跳过或只复盘；🟡 = 部分已有，只补缺口；➕ = 2026-11-05 覆盖核对后补入的遗漏项（工时从每周 2h 余量出，不挤占 12h 主计划）；无标记 = 全新。
> 理论优先级标记：Day 标题内的 [🔴 P1 死磕] / [🟡 P2 理解] / [🟢 P3 可略过] 对应「理论三档优先级」一节——与表示完成度的 🟡 不同，优先级标签必带 P1/P2/P3 字样且只出现在 Day 标题里。
> 详细证据见 `CEX后端完成度对照.md`。

---

## 目录

- [第一阶段 W1–W7：资产 / 账务 / 钱包运维](#第一阶段-w1w7资产--账务--钱包运维)
- [第二阶段 W8–W11：交易域](#第二阶段-w8w11交易域)
- [第三阶段 W12–W14：合约 / 行情 / 合规](#第三阶段-w12w14合约--行情--合规)
- [第四阶段 W15–W18：工程深水区与面试收口](#第四阶段-w15w18工程深水区与面试收口)
- [理论三档优先级与赶进度策略](#理论三档优先级与赶进度策略)

---

## 理论三档优先级与赶进度策略

> **本节定位**：计划里所有「理论」都服务于后面的**编码**与**面试**，不是为学而学。但理论权重有高有低——赶进度时，本节的分档就是你的取舍依据。
> 各周 Day 标题上的 🔴/🟡/🟢 标签即对应这三档，与正文编码/演练槽位交叉标注，方便临场砍。

**🔴 第一档｜必须死磕（不可砍）**——不懂代码就写错、写出资损级漏洞，面试深挖一层就露馅。

| 编号 | 主题 | 落点 | 为什么不能砍 |
|---|---|---|---|
| 🔴-1 | 复式记账与会计恒等式 | W1 Day 1-2 | 不懂借贷必相等，账本表设计必错 |
| 🔴-2 | 金额双轨制与舍入逻辑 | W1 Day 5-6 | 不懂 DECIMAL/BigDecimal + RoundingMode，对账永远不平 |
| 🔴-3 | Outbox 与幂等原理 | W3 Day 1-2 | 不懂「业务与消息同事务」，消费者必丢消息或重复消费 |
| 🔴-4 | 重试风暴与抖动（Jitter） | W4 Day 1-2 | 不懂指数退避，下游一挂重试就把 DB 打穿 |
| 🔴-5 | 对账差错六类 / 三类 | W5 Day 1-2 | 不懂长款/短款/在途，写的对账就是一堆废 SQL |
| 🔴-6 | 差额退回的账务逻辑 | W9 Day 3-4 | CEX 标志性问题（Taker 100 / Maker 99 那 1 块怎么记），必须能背两条分录 |
| 🔴-7 | 跨服务部分失败的收敛思路 | W11 Day 1-2 | 必须懂为什么不用 Seata/2PC、什么叫「挂账 + 对账兜底」 |
| 🔴-8 | 分片键决策 | W15 Day 1-2 | 不懂 `user_id` 与 `order_no` 分片差异，分库分表就是灾难 |

**🟡 第二档｜理解即可，重在「画图表达」**——偏架构与业务模型，主要应付面试白板题和系统设计题，不必深究源码。

| 编号 | 主题 | 落点 | 掌握到什么程度 |
|---|---|---|---|
| 🟡-1 | Kafka 原理 | W3 Day 1-2 | 懂「分区内有序、消费组、Rebalance 会导致重复消费」即可，不看源码 |
| 🟡-2 | 幂等机制 | W8–W10 | 懂「状态机单向流转 + 唯一索引」如何配合实现幂等即可，不啃 Paxos/Raft |
| 🟡-3 | 撮合引擎单写者与边界 | W10 Day 1-2 | 明白「为什么单线程最快」「引擎为什么不碰余额」即可，不写 LMAX 级无锁队列 |
| 🟡-4 | 保证金体系与强平公式 | W12 Day 1-2、Day 3-4 | 能推导公式、手算 10x 杠杆跌 9.5% 爆仓即可，**别写强平引擎代码** |
| 🟡-5 | 资金费率代收代付 | W12 Day 5-6 | 明白「多空对赌、平台代收」并写出分录即可 |
| 🟡-6 | 委托语义 | W8 Day 1-2 | 四种委托的冻结/剩余处理列成表，是后续编码的地基 |

**🟢 第三档｜可快速略过（时间紧时知道名词即可）**——边缘理论，日常开发极少碰到；有专门的行情/钱包/量化/运维团队兜底。

| 编号 | 主题 | 落点 | 略过理由 |
|---|---|---|---|
| 🟢-1 | Netty 底层机制 | W13 Day 1-2、Day 3-4 | CEX 通常有行情网关团队；只要懂「慢消费者不能一直排队，踢掉后走 REST 恢复」的业务逻辑即可，别啃 `ByteBuf` 内存泄漏 |
| 🟢-2 | HD 钱包派生细节 | W14 Day 5-6 | BIP32/BIP44 数学推导不需要会；懂「主私钥在 KMS、子地址用 xpub 派生、主私钥绝不下发」即可 |
| 🟢-3 | KYT 资金链路画像 | W14 Day 1-2 | 纯合规/风控；核心交易岗面试官不会深究图算法，钱包岗懂「调第三方 API 查地址标签」即可 |
| 🟢-4 | 网格与跟单的复杂业务模型 | W12 Day 5-6 | 偏运营，量化团队维护；能画「策略单 → 子单」映射、讲「策略停止要撤子单」就算过关 |
| 🟢-5 | K8s 底层网络/存储原理 | W17 Day 5-6 | 开发岗能写正确的 Dockerfile、健康探针，讲清「有状态扫块任务不能多副本」即可；Calico/CSI 不学 |

**执行策略（赶进度时的取舍口诀）**

1. **🔴 档绝不偷懒**：W1、W2、W5、W9、W11、W15 的理论部分是护城河，砍了就是资损级返工。允许压缩阅读页数，但**必须能口述核心逻辑并写出对应代码**才算过。
2. **🟡 档以能画能讲为准**：不追源码细节，把时间留给「白板图 + 一句话结论」。到 W18 复盘时能对着图讲 2 分钟即可。
3. **🟢 档跳过 + 按需回读**：时间紧就直接跳到当天的编码/演练槽位，遇报错再回查特定概念。**不要为 🟢 档理论单独排整块时间**。
4. **红线**：任何「砍」都是砍理论阅读、不砍产出——🟢 档对应的编码/演练成果（W13 推送服务、W14 HMAC 代码、W17 压测报告与 K8s 清单）仍在当周交付。

---

## 链上底座在流程中的位置（已编码 · 不重学 · 按周检验）

> 为什么要有这张表：原路线把「第 1–3 周链上读写」整块归为基线不重学，于是分页拉取、WS 订阅、Input Data 解码、`debug_traceTransaction`
> 在 18 周正文里**完整消失了**。但这些是充值链路的**入口**、是对账的**链上事实来源**、是 KYT 的**取数手段**——
> 不画进图里，M1 口述从"链上事件"那一步就断档，面试官追问"事件怎么进来的"只能答"已经有了"。
> **工时影响：0h**——全部复用现有槽位，不新增排期，只把"检验动作"写明。

| 链上能力（已有代码） | 落在哪一周的哪一步 | 怎么检验（不重学，但必须跑过） |
|---|---|---|
| Anvil 本地链环境（chain-id `31337`） | W5 Day 5-6 Reorg 演练 · W6 Day 5-6 归集 gas 实测 · W7 type-2 单测 | 每次演练留"注入 → 现象"记录，不接受口头复现 |
| `eth_getLogs` 分页 + 区间自适应降级 + 游标断点续拉 | W4 Day 5-6 三方对账的链上事实源 · W5 Day 3-4 `ReconcileJob` 按日切窗口 | 差异报告里链上侧条数与 `saved-count` 独立直查对齐 |
| WS 实时订阅（`newHeads` 心跳判僵尸态 + 指数退避重建连接） | W3 Day 5-6 端到端充值的**入口** · W6 Day 3-4 补充交易追踪的双通道 | 手动断开 WS，能自动重建且不重复入账、不漏入账 |
| Input Data / Transfer 事件解码 | W1 Day 5-6 金额双轨的 `raw_value` + `decimals` 快照来源 · W5 Day 3-4 精度差构造 | 空 data / 非 Transfer 日志不抛异常（已踩过这个坑） |
| `debug_traceTransaction` + `callTracer` 内部转账追溯（逐笔交易，非逐块） | W14 Day 1-2 KYT 资金链路画像（唯一使用场景，别处不重复投入） | 用真实交易画出一条多跳路径并标注可疑点；**注意量级**：一次 trace 只跟一笔交易，N 跳链路就是 N 次 RPC——得配合 W4 的 `RpcProviderManager` 主备切换与 W6 的批量令牌桶一起讲 |
| 离线签名 + `wallet_nonce` 行锁分配 + `eth_estimateGas` + 广播 | W6 Day 3-4 水位补充与归集 · W7 Day 3-4 type-2 改造 | 三类交易 nonce 独立互不抢；type-2 重载后旧调用方零改动 |
| 回执追踪 + 终态门槛对称 + RBF / 撤销 / Revert 取因 | W5 Day 5-6 `INIT` 三态接管 · W7 Day 7 卡单九层口述 | 三态判定表与九层表能脱稿，这是 M1 最出彩的十分钟 |

**三条约束**（防止这张表被理解成"要重做链上部分"）：

1. **不重学 ≠ 不出现**：M1 大图必须把上表前 4 行画成链路入口，口述时能从"事件如何进入系统"讲起。
2. 已交付代码只作为**流程输入与检验对象**，不安排新功能开发；想不起怎么用就回读现有实现，不重新写一遍。
3. 全计划只允许两处改动链上代码：`GasRepriceUtils:13` 的"第 8 周"注释改为 `U3.5`（W7）、`withdraw:submit` scope 把 `test` 改对（W14）。其余一律不改。

---

# 第一阶段 W1–W7：资产 / 账务 / 钱包运维

## 【第 1 周：账户体系与复式账本基座（一）】  ✅

核心目标：把"钱在系统里怎么表示"定死——三账户隔离、三张表、金额双轨制。本周不写业务，只建地基。

> **状态：✅ 已完成 · 100%（2026-11-09）**
> **已交付**：
> - 三表 DDL：`account` / `account_transfer` / `perp_position`，落在 `sql/schema.sql`，含 `uk_user_type_currency`、生成列 `total`、`version` 乐观锁与 `CHECK (total = available + frozen)`
> - `MoneyUtils`：`toDisplay` / `toRaw` / `normalize`，舍入全局 `DOWN`，并拦截超出 `DECIMAL(38,18)` 容量的金额
> - `MoneyUtilsTest`：4 个单测全绿（USDT 6 位、ETH 1 wei、双向可逆、超精度截断）
> - 提交：`b64e8bb`（三表）→ `852f163`（CHECK）→ `62efff9`（MoneyUtils + 单测）
> **与计划的偏差**：
> - DDL 未拆成独立 `V1__account.sql`，统一维护在 `sql/schema.sql`
> - `CHECK` 加在生成列 `total` 上属恒真约束（`total` 由 `available + frozen` 自动生成），无法用「插入不平数据」验证；不平数据实际由生成列本身 + 应用层只改 `available/frozen` 拦截
> **纸笔产出（不在仓库）**：4 组分录、账户流转图 v1
> **下一周（已完成）**：W2 四类分录、`post()`、余额重建与冲正（见 README 5.15）

- **Day 1-2（3h）：[🔴 P1 死磕] 复式记账与分户模型（理论，只读 30 页）**
  - 会计恒等式：`资产 = 负债 + 所有者权益`；在 CEX 里落成"用户可用 + 用户冻结 = 用户总额"，平台侧对应"应付用户"。
  - 借贷必相等：一笔业务 = 一组分录（≥2 条 posting），`sum(debit) == sum(credit)`。**不是"一加一减"，是"有借必有贷"**。
  - 用 T 型账户手写 4 组分录，纸笔写，别用电脑：
    - 用户充值 100 USDT
    - 资金账户划 100 USDT 到现货账户
    - 下买单冻结 50 USDT
    - 成交后扣 1 USDT 手续费
  - 三大账户隔离：`FUND`（出入金）、`SPOT`（现货）、`PERP`（合约）。为什么合约账户不能和现货共用一张余额表——保证金率计算会把现货余额算进可用保证金，风控直接算错。
  - `perp_position` 为什么必须独立表：持仓有方向、杠杆、开仓价、保证金模式，塞进余额表就变成"余额带方向"，所有聚合查询全废。
  - 划转是账务动作：写一张 `account_transfer` + 一组分录（`FUND.available↓ / SPOT.available↑`），**不是** `update account set available = available - 100`。
  - 输出：账户流转图 v1（三个方框 + 双向箭头 + 划转单标注）。

- **Day 3-4（3h）：三张表 DDL**
  - `account`：`id / user_id / account_type / currency / available DECIMAL(38,18) / frozen DECIMAL(38,18) / total DECIMAL(38,18) GENERATED ALWAYS AS (available+frozen) STORED / version BIGINT / created_at / updated_at`。
  - 唯一键：`uk_user_type_currency (user_id, account_type, currency)`——一个用户一个币种一个账户类型只有一行，这是后续所有 CAS 的前提。
  - `account_transfer`：`transfer_no / from_account_id / to_account_id / currency / amount / status(INIT/SUCCESS/FAILED) / created_at`，`uk_transfer_no`。
  - `perp_position`：`id / user_id / symbol / side / qty / entry_price / margin / margin_mode(CROSS/ISOLATED) / leverage / version`，`uk_user_symbol_side_mode`。
  - 加 `CHECK (total = available + frozen)`。**注意版本**：MySQL 8.0.16 之前 `CHECK` 被解析但忽略，要真插一条 `available=1, frozen=1, total=999` 验证它到底拦不拦。
  - `version` 字段不是装饰：所有扣减走 `UPDATE ... WHERE id=? AND version=?`，影响行数为 0 就重试。
  - 输出：`V1__account.sql` 可执行，`SHOW CREATE TABLE` 截图。

- **Day 5-6（4h）：[🔴 P1 死磕] 金额双轨制与舍入**
  - 链上侧继续用 `VARCHAR` 存 `uint256`（现有代码不动）：链上金额是整数最小单位，天然无损，转成 DECIMAL 反而引入精度风险。
  - 账本侧一律 `DECIMAL(38,18)` + `BigDecimal`，禁用 `double` / `float`（一次都不行）。
  - 换算公式固定为 `display = raw / 10^decimals`，`decimals` 从 `token_metadata` 表读，**不实时调合约**（一次 RPC 换一个精度，对账会疯）。
  - 舍入方向全局唯一：建议 `RoundingMode.DOWN`（平台不吃用户零头，资损方向安全），在 `MoneyUtils` 类注释里写死"全系统只允许 DOWN，改之前先改对账规则"。
  - 写 `MoneyUtils`：`toDisplay(BigInteger raw, int decimals)` / `toRaw(BigDecimal display, int decimals)` / `normalize(BigDecimal)`。
  - 单测四个：USDT(6) 的 `1000000` → `1.000000`；ETH(18) 的 `1 wei` → `0.000000000000000001`；`toRaw` 反向可逆；`1.2345678901234567891` 经 DOWN 后 scale=18 不抛异常（检查是否该抛）。
  - 输出：`MoneyUtils` + 4 个单测绿。

- **Day 7（2h）：复盘与提交**
  - 口述 5 分钟：为什么冻结不改 `total`？为什么划转要写单据？
  - 提交：`feat(ledger): account schema + money utils`。

> **阶段产出**：三表 DDL（可执行）+ `MoneyUtils`（含舍入规则注释）+ 账户流转图 + 4 个精度单测。
> **验收**：拿 USDT 和 ETH 各一笔手算，和代码结果一致；`CHECK` 恒真（生成列），不平数据由生成列 + 应用层写入纪律拦截。
> **避坑**：别在这一周就写 `LedgerService`——表没定死就写服务，第三周一定返工。

---

## 【第 2 周：账户体系与复式账本基座（二）】  ✅

核心目标：`post()` 能拦住不平的分录；四个业务场景各写出一组平衡分录；**删掉余额表能重建**。

> **状态：✅ 已完成 · 100%（2026-11-12 交付，2026-11-16 复核）**
> **已交付**：
> - 两表 DDL：`ledger_entry`（`uk_biz`、`uk_reverse_of`）+ `ledger_posting`（`balance_type`），落在 `sql/schema.sql`
> - `LedgerService.post()` 五步（平衡校验 → 升序加锁 → 落分录 → CAS 回写 → 整组回滚）+ 幂等
> - `LedgerGroupFactory` 四场景分录（充值/冻结/清算/解冻）+ `reverse()` 冲正（`reverse_of`、方向对调、只冲一次）
> - 账本独立连接池：`ledgerDataSource` / `ledgerTransactionManager`，账本 Mapper 按包路由
> - 账本 Mapper 不继承 `BaseMapper`（接口上无 update/delete），DB 授权示例写入 `schema.sql`
> - HTTP 入口：`LedgerController` 六端点 + DTO Bean Validation
> - 单测：`LedgerGroupFactoryTest` 6 个 + `LedgerServiceImplTest` 8 个 + `LedgerScenarioRequestValidationTest` 6 个，共 20 个全绿
> - 联调：`sql/ledger_test_data.sql` + `scripts/ledger-api-demo.sh/.http`
> - 提交：`c89eac2` → `caff8d6` → `6f48509` → `bd3bee9`；文档见 `file/第二阶段/`
> **与计划的偏差**：
> - `post()` 返回 `LedgerEntry` 而非 `void`，让调用方能看到幂等命中
> - “`LedgerEntry` 无 setter”未采用：MyBatis 结果映射需要 setter，改为 Mapper 不暴露写改方法 + DB 权限约束
> - 新增 `UNFREEZE` 业务类型（解冻不复用 `FREEZE`，避免同单号撞 `uk_biz`）与 `account_type='PLATFORM'`（平台负债允许为负）
> **遗留验证**：50 线程并发扣同一账户、删表重建 diff 两项已设计，尚未在库上实跑
> **下一周**：W3 outbox、消费幂等、对账 Job

- ✅ **Day 1-2（3h）：[🔴 P1 死磕] 分录模型与"删表可重建"**（🔴-1 复式记账的落地延伸，"W1、W2 理论绝不偷懒"同此档）
  - 两张表：`ledger_entry`（分录组：`entry_no / biz_type / biz_no / status / created_at`，`uk_biz(biz_type,biz_no)`）+ `ledger_posting`（明细：`entry_id / account_id / direction(DEBIT/CREDIT) / amount / currency / balance_after`）。
  - 为什么分两张：一组分录是一个原子业务，`uk_biz` 放在组上才能做幂等；明细只管金额，条数不定。
  - `balance_after` 是可审计性来源：事后能回答"这笔操作之后余额是多少"，对账出差异时靠它定位。
  - 重建逻辑：`TRUNCATE account` → `SELECT account_id, SUM(CASE direction WHEN 'CREDIT' THEN amount ELSE -amount END) FROM ledger_posting GROUP BY account_id` → 与备份逐行 diff。
  - 这一步的意义：**证明你写的是账本，不是流水**。面试官问"删表能重建吗"，能当场说"能，我做过"。
  - 输出：两表 DDL + 重建 SQL。

- ✅ **Day 3-4（3h）：`post()` 实现**
  - 签名：`void post(LedgerGroup group)`，`LedgerGroup` 包含 `bizType / bizNo / List<Posting>`。
  - 五步，顺序不能换：
    1. 校验 `sum(DEBIT) == sum(CREDIT)`，不等直接抛 `UnbalancedLedgerException` + 资损告警（**不落库，不自动修正**）。
    2. 按 `(accountId)` 升序排序 posting（防死锁，两个事务交叉更新同一组账户必须同序）。
    3. 同事务内 `INSERT ledger_entry` → `INSERT ledger_posting`。
    4. 逐账户 `UPDATE account SET available=?, frozen=?, version=version+1 WHERE id=? AND version=?`，影响行数 0 则抛异常回滚整个事务。
    5. `@Transactional(rollbackFor = Exception.class)`，任何一步失败全组回滚。
  - 幂等：`INSERT ledger_entry` 命中 `uk_biz` 说明重复，直接返回原 entry，不再动余额。（机制本身属 🟡 P2：懂"唯一索引拦重复"即可，不追分布式一致性协议）
  - ➕ 连接池隔离（1h，本周余量）：账本 DB 用独立数据源（`ledgerDataSource` + `ledgerTransactionManager`，Hikari `maximumPoolSize=10` 独立于业务池）。理由：业务侧一条慢 SQL 把共享池占满时，`post()` 拿不到连接 → 充值/提币的余额变动全部卡死。`LedgerService` 显式绑定 ledger 事务管理器，别依赖默认的 `@Transactional`。
  - 输出：`LedgerService.post()` + 不平衡用例（断言抛异常且库中无记录）。

- ✅ **Day 5-6（4h）：四场景分录 + 冲正**
  - ① 充值落账：`USER.SPOT.available↑` / `PLATFORM_DEPOSIT_LIABILITY↓`（或对挂"平台待结算"），金额 = 链上到账额。
  - ② 下单冻结：`USER.SPOT.available↓` / `USER.SPOT.frozen↑`，`total` 不变。
  - ③ 成交清算：Taker `frozen↓`、Maker `available↑`，手续费单独一组 `USER.available↓ / PLATFORM_FEE↑`。
  - ④ 提币失败解冻：`frozen↓` / `available↑`，与②方向相反，`biz_no` 用原提币单号（天然幂等）。
  - 冲正：新增 `reverse_of` 指向原 entry，写一组方向相反的分录；**原分录永远不动**。
  - 禁止 UPDATE/DELETE：代码层拦截（`LedgerEntry` 无 setter）+ DB 账号只给 INSERT/SELECT（`ledger_posting` 不给 UPDATE 权限）。
  - 输出：4 组单测 + 冲正单测。

- ✅ **Day 7（2h）：自测 7 题 + 提交**
  - ① 充值 100 USDT 的分录？确认数不足能不能落账？（不能，`CREDITED` 之前分录不写）
  - ② 冻结与清算怎么衔接？撤单释放记什么？
  - ③ 同一 `withdraw_no` 重复落账靠哪层挡？
  - ④ scale 取 8 会出什么事？
  - ⑤ 删掉 `account` 能否重建？
  - ⑥ 平台手续费与链上 gas 为什么分两笔？
  - ⑦ 什么场景可以 Redis 预扣减？（限额类；账本侧绝对不行）

> **阶段产出**：`ledger_entry` / `ledger_posting` DDL + `LedgerService.post()` + 独立数据源 + 四场景分录 + 重建脚本 + 冲正流程。
> **验收（不过不进 U2）**：四场景分录全平；借贷不平能阻断落库；删表重建后 `diff` 为空；并发 50 线程扣同一账户不丢更新。
> **避坑**：别用触发器做平衡校验（错误码回不到业务层）；别把 `total` 做成可写字段（必须生成列）。

---

## 【第 3 周：消息可靠性与 outbox】  🟢

核心目标：把现有"先落库再 `PUBLISH`"改成"业务 + outbox 同事务"；订阅端按 `biz_no` 幂等。这是"充值确认后通知账务"的可靠性基座。

> **状态：🟢 完成（2026-11-18）**
> **已有**：`outbox_message` 表、`DepositRoutingServiceImpl` 同事务写 Outbox、`OutboxDispatcher`（`SKIP LOCKED` + 指数退避）、Redis/Kafka 双通道、Kafka 消费者（手动 ack + `consumer_biz` 幂等 + 账本入账）、`partition_key=userId` 的分区键与 6 分区 topic、26 个相关单测/H2 事务回滚测试；本地 MySQL 端到端 5 笔充值落账（outbox SENT=5 / consumer_biz=5 / ledger_entry=5，账户 900001 与 900101 余额一致）
> **Day 7 校验**：风险表、三项自测、两项验收与避坑核对见 `file/第三阶段/Day7风险表与自测.md`
> **实现总结**：实现清单、配置、可靠性语义、本地验证与避坑见 `file/第三阶段/第3周消息可靠性与Outbox实现总结.md`
> **待补/可选**：WS 断线重连实跑记录

- ✅ **Day 1-2（3h）：[🔴 P1 死磕：Outbox 原理 · 🟡 P2 理解：Kafka 概念] Kafka 概念 + outbox 表**
  - Kafka 四件事（🟡 P2）只取结论，不碰源码；Outbox 同事务与"至少一次必重复"的推理（🔴 P1）必须能脱稿讲。
  - 只搞清四件事：分区（同一 key 有序）、offset（消费者自己维护进度）、消费者组（同组内一条消息只被一个实例消费）、rebalance（会短暂停消费）。
  - "至少一次"意味着**一定会重复**，所以幂等不是优化，是前提。
  - 为什么不能"先发消息再落库"：消息发出去了、库回滚了，下游照着实不存在的订单结算 → 资损。
  - 为什么不能"先落库再发消息"（现有写法）：落库成功、进程在 `PUBLISH` 前挂掉 → 消息永久丢失，用户的充值永远不到账。
  - `outbox_message` 表：`id / biz_type / biz_no / payload JSON / status(NEW/SENT/FAILED) / retry_count / next_retry_at / created_at`，索引 `idx_status_next(status, next_retry_at)`。
  - 输出：DDL + 一页概念卡（分区/offset/组/rebalance 各一行）。

- ✅ **Day 3-4（3h）：改造充值链路**
  - 打开 `DepositRoutingServiceImpl`，把 `stringRedisTemplate.convertAndSend(...)`（现状是 Redis 发布，不是 Kafka）换成同事务 `outboxMapper.insert(...)`，`notify_status` 继续作为投递结果字段保留。
  - 关键：`@Transactional` 必须包住"业务表写入 + outbox 插入"，两者同生共死。写个单测：让业务抛异常，断言 outbox 里也没有记录。
  - 投递器：`SELECT * FROM outbox_message WHERE status='NEW' AND next_retry_at <= NOW() LIMIT 200 FOR UPDATE SKIP LOCKED`（防多实例抢同一条）。
  - 投递成功后 `status='SENT'`；失败 `retry_count+1`，按退避算 `next_retry_at`。
  - 输出：改造 commit + 单测（业务回滚则 outbox 为空）。

- ✅ **Day 5-6（4h）：消费者与本地跑通**
  - `docker compose` 起 Kafka（KRaft 单节点即可，别折腾 ZK）。
  - 消费者：`enable.auto.commit=false`，处理成功才 `ack.acknowledge()`。
  - 幂等表：`consumer_biz (biz_no VARCHAR PK, consumed_at)`，处理前 `INSERT` 命中主键冲突 → 直接 ack 跳过。
  - 端到端跑一次充值：**链上事件（WS 实时订阅与分页补拉两条入口，现成代码，见前置表）→ 落库 → outbox → Kafka → 消费者 → 账本分录**。本单元只验证链上入口与 outbox 的衔接，不改拉取逻辑。
  - 断一次 WS 再重连（现成 `TransferStreamEngine` 会自动退避重建），校验：不重复入账、不漏入账、`newHeads` 心跳能判出僵尸连接。
  - 输出：一条完整链路日志（截图关键三行）。

- ✅ **Day 7（2h）：风险表 + 自测**
  - 画一张表：消息丢了会怎样 / 重复会怎样 / 乱序会怎样，各自的兜底在哪。
  - 自测：为什么不能先发消息？消费成功但 commit 失败怎么办？分区键为什么选 `user_id`？
  - 输出：`file/第三阶段/Day7风险表与自测.md`（含两项验收的自动化证据与本地库数据）

> **阶段产出**：`outbox_message` 表 + 投递器 + 幂等消费者 + 端到端跑通记录。
> **验收**：停掉投递器，业务照常落库（证明解耦）；手插两条同 `biz_no`，只落一次账。
> **避坑**：投递器 `SELECT *` 无索引全表扫；消费端 catch 住异常还 commit（消息永久丢且无感知）。

---

## 【第 4 周：重试防御 + 对账起头】  🟡

核心目标：`FAILED` 能自动解冻退款；杀消费者 5 分钟不丢不重；对账的三方数据源能按 `biz_no` 打通。

> **状态：🟡 部分完成 · 约 90%（2026-11-23）**
> **已有**：`RetryPolicy`（指数退避 + jitter）、Outbox DLQ（`dlq_message` + 原消息保留 FAILED）、`FAILED`/`REPLACED` 提币自动解冻（`refund_status` + 扫描器）、提币冻结链路（`WithdrawApplyService`：INIT → FREEZE → 广播；SUCCESS 结算 `WITHDRAW` 分录）、`kafka_consumer_lag` 指标、`saved-count` 条数对账、三方关联 SQL/差异查询（`sql/reconcile_three_way.sql`）、RPC 主备容灾（`RpcProviderManager`）
> **演练（2026-11-23）**：停 Kafka ~90s、期间注入 5 笔充值 → 重启后 5 笔全部入账、重复 0、余额一致、lag 归零。演练发现并修复：① 懒开户在 REPEATABLE READ 快照下误判“开户失败”；② Spring Kafka 默认错误处理器重试 10 次后静默丢弃消息（改为指数退避无限重试 + `ackAfterHandle=false`）。详见 `file/第四阶段/Day3-4失败补偿与杀消费者演练.md`
> **缺**：消费端 DLQ（毒消息隔离）、投递器“事务外发送”（broker 停机时 send 阻塞持有行锁）、Day7 自测、完整 `ReconcileJob`/`reconcile_diff`（第 5 周）

- ✅ **Day 1-2（3h）：[🔴 P1 死磕] 退避重试与 DLQ**
  - 公式：`delay = min(base * 2^retry, cap) * (0.5 + random())`，`base=1s, cap=5min`。
  - 为什么不立即 requeue：1000 条消息同时失败会瞬间重投 1000 条，把刚缓过来的 DB 再打挂——这就是重试风暴。
  - 为什么要 jitter：所有实例的重试时间对齐，等于制造一次定时脉冲。
  - 超最大次数（建议 8 次）→ 写 `dlq_message` 表 + 告警，**不删原消息**。
  - 输出：`RetryPolicy` + 单测（断言 jitter 落在 `[0.5d, 1.5d]` 区间，跑 100 次不全相同）。
  - 📄 实现说明：[file/第四阶段/Day1-2退避重试与DLQ.md](第四阶段/Day1-2退避重试与DLQ.md)（`RetryPolicy`、失败状态机、`dlq_message`、34 个相关单测）

- ✅ **Day 3-4（3h）：失败补偿 + 杀消费者演练**
  - ✅ `FAILED` 提币自动解冻（注意区分：现有 `notify_status=FAILED` 是通知失败，与提币失败无关）：复用 U1 第四场景，`biz_no = withdraw_no + '_REFUND'`，天然幂等。
  - 📄 演练记录：[file/第四阶段/Day3-4失败补偿与杀消费者演练.md](第四阶段/Day3-4失败补偿与杀消费者演练.md)（停 Kafka ~90s，5 笔全入账、重复 0；发现并修复懒开户快照与消费端丢消息两处缺陷）
  - 演练：`docker stop kafka`（或停消费者）5 分钟 → 期间继续产生充值 → 重启 → 校验：总条数一致、余额一致、重复落账数 = 0。
  - lag 指标：`kafka_consumer_lag` 或自算 `endOffset - currentOffset`，暴露到 Actuator。
  - 输出：演练记录（处理前 N 条 / 重启后总数 / 重复数）。

- ✅ **Day 5-6（4h）：对账三方模型**
  - 三方：`transfer_event_log`（链上事实，由分页拉取 + 补拉兜底产出，现成代码）、`ledger_entry + ledger_posting`（账本）、`account`（余额）。
  - 关联键不是单一 `biz_no`：实际为 `chain_key=(chain_id, tx_hash, log_index)` → `deposit_record.deposit_no` → `ledger_entry(biz_type='DEPOSIT', biz_no=deposit_no)`；`ledger_posting` 需 join `ledger_entry`，只取用户侧 `AVAILABLE/CREDIT` 一条腿。
  - 链上侧完整性自检（不写新代码，只用现有端点）：条数与 `saved-count` 独立直查对齐，发现漏扫就靠补拉自然补齐——这是"充值漏扫怎么发现"这个问题的真实答案。
  - 三条核对线：链上 vs 账本（漏账/重复）、账本 vs 余额（账本自身一致性）、总额 vs 平台负债（资损）。
  - 乱序处理：`user_id` 分区保序 + 业务版本号（`biz_version`），收到比当前小的版本直接丢弃（`biz_version` 当前未实现，见文档）。
  - ✅ RPC 供应商容灾（2h，本周余量）：封装 `RpcProviderManager`——主备节点列表 + 连续失败计数，遇 429 限频或超时自动切备用供应商；切换后对主节点半开探活（每 30s 试一笔 `eth_blockNumber`），恢复再切回。与 Day 1-2 的退避互补：**退避管"同一节点的重试节奏"，failover 管"这个节点不行了"**——只做退避，429 会把整批请求拖到 cap 上限；只做 failover，主节点抖动时来回切换。
  - 输出：关联 SQL + 一条能查出"链上有、账本无"的查询。
  - 📄 已交付：[sql/reconcile_three_way.sql](../sql/reconcile_three_way.sql) + [file/第四阶段/Day5-6对账三方模型.md](第四阶段/Day5-6对账三方模型.md)（含 RPC 主备章节与 `RpcProviderManagerTest` 5 用例）

- **Day 7（2h）：自测 + 提交**
  - 重试为什么必须带 jitter？消费第 3 次失败该做什么？同一用户两条充值乱序怎么收敛？

> **阶段产出**：`RetryPolicy` + `FAILED` 自动退款 + `RpcProviderManager` 主备切换 + 演练记录 + 三方关联 SQL + lag 指标。
> **验收**：杀消费者 5 分钟不丢不重；退款分录平；lag 能在监控上看到。
> **避坑**：把 DLQ 做成"直接丢弃"；退款用新的 `biz_no` 导致重复退款。

---

## 【第 5 周：三方对账与差错处置】  🟡

核心目标：真跑出一份差异报告（**必须含一条"精度差"**）；`INIT` 悬挂有状态转换表和接管 Job；对账走从库 + 分片并发。

> **状态：🟡 部分完成 · 约 15%**
> **已有**：金额全链路字符串口径 + `decimals` 快照（精度差识别的地基）、业务单号体系；`INIT` 三态判定规则已在 `docs/技术选型.md` 待做 #4 写好（设计完成、代码未写）
> **缺**：六类判定、三类报表、`ReconcileJob`、从库 + 分片并发

- **Day 1-2（3h）：[🔴 P1 死磕] 差错六类与三类报表**
  - 六类：时间差（未到确认数）、遗漏（链上有账本无）、重复（账本两笔链上一笔）、重组回滚（曾确认后被回滚）、未知代币（合约不在白名单）、精度差（decimals 或舍入不一致）。
  - 三类报表：**在途**（时间差、重组回滚）、**长短款**（遗漏、重复、精度差）、**待定性**（未知代币）。
  - 方向定义要写死：账上比链上多 = 长款；账上比链上少 = 短款。符号统一，报表才不会一正一负互相抵消。
  - 为什么时间差不算短款：用户的钱还在路上，不是平台欠钱；报成短款会触发熔断，第二天全平台停止提币。
  - 输出：六类 → 三类的映射表（可直接当日报模板）。

- **Day 3-4（3h）：对账核心 + 精度差构造**
  - `ReconcileJob`：按日切窗口 → 拉链上流水 → 拉账本 posting → 按 `biz_no` 关联 → 输出 `reconcile_diff`（`diff_type / biz_no / chain_amount / ledger_amount / delta`）。
  - 精度差专项：落账时把 `decimals` 和 `raw_amount` 存快照，重算用快照而不是当前值。构造一例：某代币 decimals 从 6 改 8，历史订单按 8 重算 → delta 出现 → 被识别为精度差而非遗漏。
  - 输出：`ReconcileJob` + 差异明细表 + 一条真实精度差记录（截图）。

- **Day 5-6（4h）：INIT 锚点与分片并发**
  - `INIT` 三态判定（沿用现有 `WithdrawTrackingServiceImpl` 的 `INIT` 兜底逻辑（现状：tracker 只扫 `BROADCAST`，`INIT` 从未接管；三态规则见 `docs/技术选型.md` 待做 #4），改成"扫链真相"）：
    - 本笔 hash 已上链 → 补 SUCCESS；
    - `(from, nonce)` 被别的 hash 占用 → 原交易被顶替 → FAILED + 解冻；
    - 池内未见 → 保持 INIT，等下一轮（**不能立即判失败**）。
  - 关键红线：**回拨 nonce 是最后手段**，且只能回拨到"确认无人使用"的位置，否则会覆盖在途交易。
  - 分片并发：按 `user_id` 哈希分 N 片（N=8），每片独立线程池（core=2），全局限流（令牌桶 50 QPS），**数据源指向只读从库**（✅ `reconcileDataSource`；生产用 `MYSQL_RECONCILE_*` 切从库，写差异表仍在业务池）。
  - ➕ Reorg 回滚演练（1.5h，本周余量）：Anvil 人为造一次浅块重组——新版用 `anvil_reorg`；版本不支持就 `evm_snapshot` + `evm_revert` 回到确认前，再从分叉点重放一条不同交易。验证四件事：① 已按确认数入账的充值被回滚后转 `INVALID`（充值侧状态已预留）；② 对账差异归"重组回滚/在途"，**不是短款**（报错短款会触发熔断、全平台停提币）；③ 下一轮对账自动匹配收敛；④ **区分两条路径**——实时链路已按 `isRemoved()` 丢弃撤销日志（现成代码），但已入库行尚无回退机制，本项要补的正是后者。
  - 输出：状态转换表（三种结果 × 处置动作 × 是否回拨 nonce）+ 并发骨架 + Reorg 演练记录。

- **Day 7（2h）：差异报告 + 自测**
  - 真跑一份日报，贴进 `docs/`。
  - 自测：时间差为何归在途？账上多 10 USDT 是长款还是短款？重组期间能不能判短款？`INIT` 被同 nonce 顶替怎么处理？单线程扫表为何打挂主库？

> **阶段产出**：`ReconcileJob` + 差异报告（含精度差）+ `INIT` 状态转换表 + 分片并发骨架 + Reorg 演练记录。
> **验收**：六类中至少命中三类（人为构造）；报表只有三类口径且能解释每类来源。
> **避坑**：把六类直接当报表口径（面试一问"日报长什么样"就卡）；对账跑主库。

---

## 【第 6 周：资产网关纵深（一）Gas 水位与归集】  ✅

核心目标：热钱包 gas 低于阈值能自动补充并追踪到终态；归集批次表落地，有"逐笔 vs 攒批"的 gas 实测对比。

> **状态：✅ 完成 · 100%（2026-12-23）**
> **已有**：Gas 水位/EIP-1559 计算与查询、补充 Job + `gas_refill_tx`/独立 nonce、补充追踪、10 QPS 发送限流、归集 `sweep_batch/sweep_item` + 独立 `sweep_nonce`、逐笔 ERC-20 归集与追踪；本地 Anvil 已跑出真实补充记录与 10 地址归集 gas 实测；Day 7 三题自测完成（见 [Day1-2](第六阶段/Day1-2EIP1559与Gas水位.md)、[Day3-4](第六阶段/Day3-4Gas水位Job与补充交易.md)、[Day5-6](第六阶段/Day5-6归集与实测.md)、[Day7](第六阶段/Day7自测与提交.md)）
> **下一步**：type-2 签名改造与 `fee`/`gas_cost` 分离属第 7 周

- ✅ **Day 1-2（3h）：EIP-1559 + 现有代码盘点**
  - `baseFee` 被销毁、`priorityFee` 给验证者、`maxFee = 2*baseFee + priorityFee` 是常用估算；**`maxFee < baseFee` 直接进不了块**。
  - ✅ 读三处代码并列出改造点（1h 可完成，即前置表的链上底座盘点）：`ChainServiceImpl.getBalance`（余额查询）、`GasRepriceUtils`（提价）、`Erc20WithdrawServiceImpl`（发交易）。同时确认 `TransferStreamEngine`（WS 重连）、`TransferEventDecoder`（Input Data 解码）、`DebugTraceService`（trace）三者**本单元不动**，只作为事件入口与取数手段使用。
  - 水位阈值怎么定：不写"0.1 ETH"，写"可支撑 N 笔提币"——`阈值 = N × 单笔平均 gas × 当前 gasPrice`。N 取 50。
  - 输出：改造点清单（3 条）+ 阈值公式。
  - 📄 已交付：[file/第六阶段/Day1-2EIP1559与Gas水位.md](第六阶段/Day1-2EIP1559与Gas水位.md)（含 `Eip1559FeeCalculatorTest` / `GasWaterLevelCalculatorTest` / `GasInsightServiceImplTest`）

- ✅ **Day 3-4（3h）：水位 Job 与补充交易**
  - `GasWaterLevelJob`：每 5 分钟查热钱包余额 → 低于阈值 → 查归集账户余额 → 发补充交易 → 落 `gas_refill_tx` 表（`refill_no / tx_hash / amount / status / nonce`）。
  - **nonce 必须独立**：补充交易用独立 nonce 序列（独立表 + 行锁），绝不与提币共用计数器，否则提币和补充互抢 nonce，两边都卡。
  - 补充交易的 hash **绝不写入** `withdraw_record.transaction_hash`（写进去，追踪会拿补充交易的收据判提币 SUCCESS，资损级）。
  - 追踪：复用 `WithdrawStatusTracker` 的双通道（WS 订阅 + HTTP 轮询），但用独立的任务表。
  - ➕ 批量任务限频（1h，本周余量）：归集、补充、提币这类**批量发送统一过本地令牌桶**（复用现成的 `BoundedQueueRateLimiter` / `LeakyBucketRateLimiter`，或 Guava `RateLimiter`，建议 10 QPS）。理由：节点按 IP 限频，一次 50 笔连发触发 429，封的是热钱包整个出口——单笔重试救不了，只能等解封。桶要放在"发交易之前"而不是"任务调度层"，保证任何入口进来的发送都被平滑。
  - 输出：Job + 补充链路 + 一条真实补充交易记录。
  - 📄 已交付：[file/第六阶段/Day3-4Gas水位Job与补充交易.md](第六阶段/Day3-4Gas水位Job与补充交易.md)（`GasRefillServiceImplTest` 10 / `GasRefillTrackingServiceImplTest` 5 / `GasRefillNonceServiceImplTest` 3；已在本地 Anvil + MySQL 跑出一条真实补充记录并校验 nonce/withdraw_record 隔离）

- ✅ **Day 5-6（4h）：归集与实测**
  - `sweep_batch`（批次：`batch_no / currency / total_amount / item_count / status`）+ `sweep_item`（`batch_no / from_address / amount / tx_hash / status`）。
  - dust 三条件同时满足才归集：`amount >= 归集下限`、`token 在白名单`、`该地址待归集币种数 < 上限`（否则一笔多币种归集 gas 反而更高）。
  - ERC-20 归集用 `transfer`（私钥在平台手上），不要用 `transferFrom`（那是给第三方授权场景用的）。
  - Anvil 实测：部署 10 个地址各打 100 USDT → 逐笔归集（10 笔）vs 攒批（若原生币可一笔多输出）→ 记录 gas 总量与单笔均值。
  - 输出：归集表 + 逐笔归集跑通 + 一张对比表。
  - 📄 已交付：[file/第六阶段/Day5-6归集与实测.md](第六阶段/Day5-6归集与实测.md)（实测 10 地址 × 100 SWT，批次 SUCCESS；总 gas 321,960 / 平均 32,196；攒批需 disperse 合约，未实现）

- ✅ **Day 7（2h）：自测 + 提交**
  - 水位阈值为何按笔数不按绝对值？补充交易抢用提币 nonce 会怎样？归集 gas 能否转嫁用户？
  - 📄 已交付：[file/第六阶段/Day7自测与提交.md](第六阶段/Day7自测与提交.md)（三题详解 + 第 6 周交付核对）

> **阶段产出**：`GasWaterLevelJob` + `gas_refill_tx` 独立 nonce 链路 + `sweep_batch/item` + gas 对比表。
> **验收**：把余额调到阈值下能自动补充并追踪到 SUCCESS；查库确认补充 hash 与提币记录完全隔离。
> **避坑**：补充交易复用提币 nonce；把 gas 成本混进用户手续费。

---

## 【第 7 周：资产网关纵深（二）手续费与 M1 收口】  🟡

核心目标：`withdraw_record` 有 `fee` 列且手续费分录平；type-2 交易价格策略单测全绿；M1 三个域能串成一条资金流讲 10 分钟。

> **状态：🟡 部分完成 · 约 30%（2026-12-23）**
> **可复用**：`GasRepriceUtils` 的 bump / candidate / cap 三段纯函数（可原样平移到 type-2）、`withdraw_record` 的单向状态机
> **已有**：`withdraw_record.fee` / `gas_cost` 列与可回滚迁移、手续费 `FEE` 分录（与本金分录分开）、申请时净额冻结+扣费+失败补偿、FAILED/REPLACED 退净额并冲正手续费、收据回填 `gas_cost`（见 [Day1-2](第七阶段/Day1-2三件事分离与手续费分录.md)）
> **缺**：type-2 重载与提价策略、M1 大图、M1 口述 20 题

- ✅ **Day 1-2（3h）：三件事分离 + 手续费分录**
  - 三个数字必须分开：用户提 100 USDT、手续费 1 USDT、链上实际转 99 USDT。
  - `withdraw_record` 加两列：`fee`（平台收的，收入）、`gas_cost`（链上真实消耗，支出），迁移脚本老数据默认 0。
  - 分录：`USER.available↓ 1 / PLATFORM_FEE↑ 1`，与提币本金那组分录分开写（不同 `biz_type`）。
  - 为什么必须分：手续费是平台内部权益转移，**不发生链上交易**；gas 是真实支出且随拥堵浮动。混在一起，毛利永远算不清。
  - 输出：迁移 SQL（可回滚）+ 手续费分录 + 单测。
  - 📄 已交付：[file/第七阶段/Day1-2三件事分离与手续费分录.md](第七阶段/Day1-2三件事分离与手续费分录.md)（`20261223_withdraw_fee_gas_cost.sql`、`LedgerGroupFactory.withdrawFee` / `LedgerService.chargeWithdrawFee/refundWithdrawFee`、`GasCostUtils`；新增 17 个用例，全量 255 tests / 0 failures / 1 skipped）

- **Day 3-4（3h）：EIP-1559 交易改造**
  - `TransactionSigner.buildErc20Transfer` 加重载（`maxPriorityFeePerGas` / `maxFeePerGas`），旧签名方法保留 → 调用方零改动，这是验收条件。
  - 提价逻辑改用 `maxPriorityFeePerGas`（不再套用 legacy 的 "+12.5% gasPrice"）。参考系数：`新 priority = 原 priority × 1.25`，且 `maxFee` 同步上调。
  - 单测四条：`maxFee < baseFee` 拒绝发送；提价后 priority 单调递增；同一 nonce 重签不换 nonce；金额 = 申请额 − fee。
  - 输出：重载 + 4 个用例。

- **Day 5-6（4h）：M1 收口**
  - 画一张大图，双流向：**资金流**（充值 → 冻结 → 成交 → 提币）+ **gas 流**（归集账户 → 补充 → 热钱包 → 提币消耗）。两条流在同一张图上，标注哪里是链上交易、哪里是纯账务。
  - **起点必须是链上侧入口**（分页拉取 / WS 实时 / 事件解码 / trace 四条，见前置表），**不许从"落库"开始画**——从落库画起的图讲不出"事件怎么进来的"，正好漏掉面试官最爱追的第一环。
  - 把 `GasRepriceUtils:13` 那条"The 8th week"注释改成 `U3.5`——欠的注释也是账。
  - 回写 `docs/技术选型.md`：账本精度、outbox、对账六类、gas 水位，四条取舍各一段。
  - 输出：M1 大图 + 文档。

- **Day 7（2h）：M1 口述 20 题**
  - 覆盖：充值链路（**含链上入口：分页拉取与 WS 实时两条通道、事件解码、游标断点续拉**）、冻结语义、重建、outbox、六类差异、`INIT`、水位、归集、手续费、EIP-1559。
  - ➕ 卡单处置九层表（1h，并入本日口述）：对着代码把九层讲一遍——① 发现（扫描心跳轮换 `touchBroadcast` 防饿死）→ ② 分类（`diagnoseStuck` 三分：QUEUED/DROPPED/REPLACED）→ ③ 自愈（同 nonce 提价重播，字段逐字节复现）→ ④ 替换不二次作恶（加速失败不回拨 nonce、不改库）→ ⑤ REPLACED 只标注不作废（留给人工或 T+1 对账落定）→ ⑥ Revert 取因（前块 `eth_call` 重放）→ ⑦ 终态门槛对称（SUCCESS/FAILED 共用确认数门槛）→ ⑧ 广播结果不确定（`INIT` 锚点，W5 已接）→ ⑨ 人工兜底 + T+1 对账最终裁判。全部已实现，这 1h 只补"能脱稿讲"——这是 M1 面试最出彩的十分钟素材。
  - 录音回听，卡住的记进弱项清单。

> **阶段产出**：`fee`/`gas_cost` 列 + 手续费分录 + type-2 重载 + M1 大图 + 20 题录音。
> **验收（M1 门槛）**：手续费分录平；type-2 单测全绿且旧调用方未改；能对着大图讲 10 分钟。
> **避坑**：手续费在上链金额里扣了却不记账（平台收入凭空消失）；type-2 改造静默改变旧调用方行为。

---

# 第二阶段 W8–W11：交易域

## 【第 8 周：委托语义与订单状态机】  ⬜

核心目标：四种委托的冻结口径能列表；状态机画出终态与每个跃迁的 WHERE 条件；下单冻结链路跑通。

> **状态：⬜ 未开始 · 0%**
> **可复用**：`WithdrawConsts` 的「单向流转 + 显式状态而非改写历史」，与订单状态机同构
> **缺**：订单表、TIF 冻结口径、状态机、下单冻结链路

- **Day 1-2（3h）：[🟡 P2 理解] 委托语义**
  - 限价 GTC：挂簿等待，未成交部分一直冻结。
  - 限价 IOC：立即成交可成交部分，剩余**立即撤销**并解冻。
  - 限价 FOK：要么全部成交，要么整单撤销——**永不进入部分成交状态**。
  - 市价：无报价，按"对手盘深度累加 + 滑点上限"冻结，深度不足直接拒单。
  - 做一张四行表：委托类型 / 冻结金额算法 / 是否可部分成交 / 剩余处理。
  - 输出：四行对照表。

- **Day 3-4（3h）：状态机与订单表**
  - 状态：`PENDING_SUBMIT → NEW → PARTIALLY_FILLED → FILLED / CANCELED / REJECTED / EXPIRED`。终态四个，终态不可再跃迁。
  - `order` 表：`order_no / user_id / client_order_id / symbol / side / type / tif / price / qty / filled_qty / frozen_amount / status / version`，`uk_user_client(user_id, client_order_id)`、`uk_order_no`。
  - 为什么 `client_order_id` 的唯一键必须带 `user_id`：不同用户可能用同一个客户端单号，全局唯一会误伤。
  - 输出：状态机图 + DDL + 跃迁条件表（每个跃迁写 `WHERE status IN (...) AND version=?`）。

- **Day 5-6（4h）：下单链路**
  - 顺序：参数校验 → 冻结（调 `LedgerService.post`）→ 落单（`status=NEW`）→ 返回。
  - 冻结失败（余额不足）→ 直接拒单，不落库（或落 `REJECTED` 用于审计，二者选一并写进文档）。
  - 注意：冻结与落单必须同事务，否则"冻结成功、落单失败"会留下孤儿冻结，只能靠对账捞。
  - 输出：可跑的下单接口 + 余额不足用例。

- **Day 7（2h）：自测 + 提交**
  - FOK 会不会有部分成交？IOC 过期与 GTC 撤单是同一跃迁吗？市价单冻结怎么算？

> **阶段产出**：委托四行表 + 状态机图 + `order` DDL + 下单冻结链路。
> **验收**：FOK 分支代码里不存在 `PARTIALLY_FILLED` 赋值路径；余额不足拒单且无孤儿冻结。
> **避坑**：状态机用枚举但跃迁散落在各处（必须收进一个 `transition()` 方法）。

---

## 【第 9 周：竞态、差额退回与客户端幂等】  ⬜

核心目标：并发撤单与成交不重复释放冻结；差额退回两条分录正确；`client_order_id` 重放返回原单；订单簿能入簿与部分成交。

> **状态：⬜ 未开始 · 约 5%**
> **可复用**：条件更新判影响行数的习惯（`uk_chain_wallet_nonce` 下原地换 hash 就是同一手法）
> **缺**：撤单/成交 CAS 压测、差额退回、`client_order_id` 幂等、订单簿

- **Day 1-2（3h）：竞态 CAS**
  - 撤单：`UPDATE orders SET status='CANCELED', version=version+1 WHERE order_no=? AND status IN ('NEW','PARTIALLY_FILLED') AND version=?`，影响行数 0 → 说明已被成交抢先，放弃撤单。
  - 成交：同样条件更新到 `PARTIALLY_FILLED` / `FILLED`，影响行数 0 → 说明已被撤单，回滚清算。
  - **为什么不引入全局序列号**：撮合是单写者，已经给出了全序；账户侧再加一个序列号是重复定序，还多一个单点。
  - 压测：100 线程同时撤单 + 成交，校验冻结释放次数 = 1。
  - 输出：压测脚本 + 结果。

- **Day 3-4（3h）：[🔴 P1 死磕] 差额退回 + 幂等**
  - 差额退回的账务逻辑是 🔴 P1（必须能背两条分录）；`client_order_id` 幂等机制本身属 🟡 P2（懂"唯一索引 + 命中返回原单"即可）。
  - Taker 按报价冻结 100，实际按 Maker 价 99 成交 → 差额 1 必须回补 `available`，写两条 posting（`frozen↓1` / `available↑1`）。
  - 为什么两条而不是一条 `UPDATE`：差额必须可审计，对账要能解释"为什么冻结了 100 只花了 99"。
  - `client_order_id` 幂等：入口先查 `uk_user_client`，命中直接返回原单（HTTP 200 + 原 `order_no`），**不报错**。连点、网关重试都是合法重放。
  - 输出：退回分录 + 单测 + 幂等重放单测。

- **Day 5-6（4h）：订单簿**
  - 数据结构：`TreeMap<BigDecimal, ArrayDeque<Order>>`（买盘 `descendingMap`），价格档 + FIFO 队列。
  - 限价入簿：与对手最优价撮合，成交价取 **Maker 价**（被动方定价），剩余入簿。
  - 部分成交：`MatchResult(takerOrderId, makerOrderId, price, qty, ts)`，一个 taker 可能产出多条。
  - 200 行以内写完，别引入任何框架。
  - 输出：订单簿核心 + 3 个用例（全成 / 部分成 / 不成交入簿）。

- **Day 7（2h）：自测 + 提交**
  - 挂 100 成交 99，剩下 1 去哪了？同一 `client_order_id` 两次提交返回什么？撤单与成交同时到达靠什么保证只有一方生效？

> **阶段产出**：竞态 CAS 代码 + 压测结果 + 差额退回 + 幂等单测 + 订单簿。
> **验收**：100 轮压测无重复冻结释放；`available + frozen == total` 恒成立。
> **避坑**：用 `select` 再 `if` 判断状态（读-判-写，必然有窗口）。

---

## 【第 10 周：撮合边界与清算幂等】  ⬜

核心目标：订单簿能跑出部分成交与撤单；能讲清"引擎不碰余额"；`clearMatchResult` 幂等。

> **状态：⬜ 未开始 · 0%**
> **可复用**：业务唯一键做幂等的思路（可套到 `match_id`）
> **缺**：订单簿、`MatchResult`、`clearMatchResult`、快照恢复设计

- **Day 1-2（3h）：[🟡 P2 理解] 订单簿收尾 + 职责边界**
  - 本日理论（单写者论证、恢复边界）属 🟡 P2：明白"为什么单线程最快""引擎为什么不碰余额"即可，不必真写 LMAX 级无锁队列；撤单补齐与代码产出仍是本周硬任务。
  - 补撤单（从队列中移除，注意 `ArrayDeque.remove` 是 O(n)，200 行版本可接受）。
  - `MatchResult` **不含任何余额字段**——这是职责边界，也是恢复边界：引擎崩了只需重建订单簿，不用回滚账。
  - 快照 + 事件日志重放：每 N 笔成交流一次快照，重启 = 加载快照 + 重放增量。只做设计不实现，但要能讲"恢复边界在哪"。
  - 单写者论证：同交易对多线程撮合会产生"同一价格两个线程同时吃同一档"的定序问题，加锁不如单线程。
  - 输出：完成代码 + 一页设计。

- **Day 3-4（3h）：清算主体**
  - `clearMatchResult(MatchResult)`：Taker 的 `frozen` 扣减 → Maker 的 `available` 增加 → 手续费从成交所得扣。
  - 买卖双向都要覆盖：Taker 买 / Maker 卖、Taker 卖 / Maker 买，四条路径。
  - 手续费：从买方所得或卖方所得扣，取决于币种（现货通常是扣所得币种）。
  - 输出：核心实现 + 双向用例。

- **Day 5-6（4h）：幂等与单测**
  - 幂等键：`uk_biz('MATCH', match_id)`，`match_id` 由 `taker_order_id + maker_order_id + seq` 组成。
  - 重复清算必须平账：第二次进来直接返回，不产生任何 posting。
  - 四类单测：全成交 / 部分成交 / 重复清算 / 手续费余额不足。
  - 输出：4 个用例绿。

- **Day 7（2h）：单写者论证 + 自测**
  - 撮合为什么单线程？崩溃重启怎么与库对平？同一 `match_id` 重复清算靠哪层挡？

> **阶段产出**：订单簿（含撤单）+ `MatchResult` 契约 + `clearMatchResult` + 4 个单测。
> **验收**：同一 `match_id` 清算两次余额不变；能指着代码说"引擎到这里结束"。
> **避坑**：把余额更新写进撮合循环（引擎一旦碰账，恢复就不可能）。

---

## 【第 11 周：部分失败与 M2 收口】  ⬜

核心目标：同库同事务整体回滚；跨服务失败用"挂账 + 对账 + 重试收敛"，**不用分布式事务**；M2 三个单元能串讲。

> **状态：⬜ 未开始 · 约 5%**
> **可复用**：「替换失败不回拨 nonce、不改库」的收敛思路（失败必须落到确定态，不能靠回滚猜）
> **缺**：`SETTLE_PENDING` 挂账、收敛 Job、部分失败四类单测

- **Day 1-2（3h）：[🔴 P1 死磕] 跨服务部分失败**
  - 场景：订单已置 `FILLED`、账本分录失败 → 不能回滚订单（用户已看到成交），只能挂账。
  - 方案：订单进入 `SETTLE_PENDING`，写一条 `settle_task`（`match_id / retry_count / next_retry_at / status`），收敛 Job 重试直到成功。
  - 对账兜底：所有 `SETTLE_PENDING` 超过 5 分钟必须出现在差异报表里，不能静默。
  - 为什么不用 2PC / Seata：跨库跨服务持有锁、协调者单点、性能差；而且账本侧本来就能靠"分录 + 重放"自愈。代价是最终一致，所以要兜底 Job。
  - 输出：挂账链路 + 收敛 Job。

- **Day 3-4（3h）：同库事务与扣费不足**
  - 同库多账户更新：`@Transactional(rollbackFor = Exception.class)` 整体回滚，重试后仍平账。
  - 扣费余额不足：三种策略选一（部分扣 + 欠费挂账 / 拒单 / 允许负余额），写进文档并给理由。生产常用"欠费挂账 + 下次入金抵扣"。
  - 输出：单测（第 4 个账户失败 → 前 3 个也回滚）+ 决策记录。

- **Day 5-6（4h）：M2 收口**
  - 大图：下单 → 撮合 → `MatchResult` → 清算 → 账本分录 → 对账。标出哪一步可能失败、失败后谁兜底。
  - 15 题口述：委托语义、状态机、竞态、幂等、差额、单写者、清算、挂账。
  - 输出：图 + 录音。

- **Day 7（2h）：伪代码文档 + 提交**
  - 写一页 `clearMatchResult` 伪代码，要求"不看代码能照着实现"。

> **阶段产出**：`SETTLE_PENDING` + 收敛 Job + 伪代码文档 + M2 大图。
> **验收（M2 门槛）**：挂账单能自动收敛；能讲清不用分布式事务的代价。
> **避坑**：挂账单没有收敛 Job（人工对账永远有残单）；用 Seata 硬上但讲不出代价。

---

# 第三阶段 W12–W14：合约 / 行情 / 合规

## 【第 12 周：保证金、强平与策略产品】  ⬜

核心目标：强平价能手算并核对直觉；保证金变化图能画；资金费率分录（代收代付）写对；网格/跟单只做建模。

> **状态：⬜ 未开始 · 0%**
> **缺**：保证金/强平/资金费率/网格跟单全部

- **Day 1-2（3h）：[🟡 P2 理解] 保证金体系**
  - 五个概念分清：标记价格（多源加权，防插针）、`IMR = 1/杠杆`、`MMR`（分级，随仓位规模上升）、保证金率、未实现盈亏。
  - 为什么不用最新成交价：一笔大单能把价格瞬间打穿，触发不公平强平。
  - 逐仓 vs 全仓：逐仓亏损以该仓位保证金为限；全仓共享账户余额，风险跨仓位传染。
  - 输出：概念卡（5 行）+ 一张保证金变化示意图。

- **Day 3-4（3h）：[🟡 P2 理解] 强平公式与链路**
  - 🟡 P2 边界：推导出公式、能手算即可，**不要在本周写强平引擎代码**（那不是 18 周能搞定的，链路只画状态流转图）。
  - 多头：`P_liq = P_entry × (1 − 1/L + MMR)`；空头：`P_liq = P_entry × (1 + 1/L − MMR)`。
  - 手算校验：`P_entry=100, L=10, MMR=0.5%` → `100 × (1 − 0.1 + 0.005) = 90.5`，即跌 9.5% 强平。能用直觉解释"为什么不是跌 10%"（因为还剩 0.5% 维持保证金）。
  - 分级保证金：仓位越大 MMR 越高 → 强平越近 → 这是"大仓更脆弱"的数学来源。
  - 强平链路：预警（保证金率 < 阈值）→ 部分减仓 → 全平 → 保险基金兜底 → ADL（自动减仓，按盈利与杠杆排序）。
  - 输出：计算器（10 行）+ 状态流转图。

- **Day 5-6（4h）：[🟡 P2 理解：资金费率 · 🟢 P3 可略过：网格/跟单] 资金费率 + 策略产品**
  - 资金费率分录是 🟡 P2，必须写对；网格/跟单的复杂业务模型是 🟢 P3——赶进度时只画"策略单 → 子单"映射、讲出"策略停止要撤子单"即算过关，量化引擎实现不碰。
  - 资金费率是**多空之间**的代收代付，平台不赚（可抽成）：多头 `available↓`、空头 `available↑`、平台抽成入 `PLATFORM_FEE`。
  - 为什么不能混同手续费：手续费是平台收入，资金费率是用户间转移；混了以后"平台收入"永远对不上。
  - 结算周期（8h）、正负号（正费率多付空）、结算时点快照（持仓量、标记价）。
  - 策略产品只做建模：网格（`strategy → grid_config → 子单 → 成交 → 再平衡`）、跟单（跟随者资金独立、停止时分润结算）。
  - 边界：**策略引擎只下订单，不碰账本**；跟单不能让主理人代持资金（合规红线）。
  - 输出：一组资金费分录 + 两张表设计 + 调用关系图。

- **Day 7（2h）：自测 + 提交**
  - 10x/MMR 0.5%/入场 100 强平价？全仓与逐仓判定差异？资金费率平台赚不赚？跟单为何不能代持？

> **阶段产出**：强平计算器 + 保证金变化图 + 资金费分录 + 网格/跟单表设计。
> **验收**：手算与代码一致；资金费分录平且与手续费分列。
> **避坑**：把资金费率记成"平台手续费收入"；强平用最新成交价。

---

## 【第 13 周：行情推送、背压与 K 线】  🟡

核心目标：推送服务能跑；慢消费者降级三档可观测；万级连接有数据。

> **状态：🟡 部分完成 · 约 40%**
> **已有**：`BoundedQueueRateLimiter`、`LeakyBucketRateLimiter`、`RateLimiterComparisonTest`（对照实验本单元已产出）、四道闸入口限流 + Redis 分布式版、RPC 侧漏桶
> **缺**：Netty 推送服务、慢消费者三档降级、K 线聚合（现有原语用在入口限流，未接推送链路）

- **Day 1-2（3h）：[🟢 P3 可略过] Netty 与协议设计**
  - 🟢 P3：CEX 一般另有行情网关团队，别啃 Netty 源码（`ByteBuf` 内存泄漏检测等不学）；四个概念知道是什么、订阅协议能定义出来即可，时间紧直接进 Day 3-4 编码。
  - 只学四样：`EventLoop`（一个线程管多连接）、`ChannelPipeline`（入站/出站处理器链）、编解码（长度字段 + JSON/Protobuf）、心跳与空闲检测（`IdleStateHandler`）。
  - 订阅协议：`{"op":"sub","channel":"depth","symbol":"BTCUSDT"}`，服务端按 `channel+symbol` 维护订阅集合。
  - 输出：协议定义 + Pipeline 草图。

- **Day 3-4（3h）：[🟢 P3 略过理论·服务照写] 推送服务**
  - 🟢 P3：理论按上节略过，但服务本身仍要跑通（背压降级是 Day 5-6 的前提）；真正必须掌握的是业务结论——"慢消费者不能一直排队，踢掉后走 REST 全量恢复"。
  - 连接管理：`ChannelGroup` 按 topic 分组；连接数、订阅数两个指标。
  - 盘口增量：只推变化档位（`price/qty`），首次订阅推全量快照。
  - 输出：可跑服务 + 两个指标。

- **Day 5-6（4h）：背压与降级**
  - 每连接一个有界队列（容量 1000）；水位 > 70% → 降采样（丢弃增量，改推快照）；连续 3 次越阈 → 踢出，要求走 REST 全量恢复。
  - 为什么踢出而不是无限排队：慢消费者会拖垮整个 EventLoop 线程，一个连接卡住所有人。
  - 为什么推快照而不是继续丢增量：增量丢了永远补不回来，快照能自愈。
  - K 线：由成交事件增量维护 1m/5m/1h（`open/high/low/close/volume`），收盘时落库。
  - ✅ 对照实验已有 `RateLimiterComparisonTest`，复盘结论即可：有界队列 vs 漏桶，同一压力下的丢包率与延迟。
  - 输出：三档降级 + 3 个指标 + 对照表。

- **Day 7（2h）：压测 + 自测**
  - 本地模拟 1 万连接，记录内存与 GC。
  - 自测：慢消费者为什么不能一直排队？为何推快照？为何踢出后走 REST？

> **阶段产出**：推送服务 + 三档降级 + K 线聚合 + 压测数据。
> **验收**：人为压慢一个消费者，能看到水位上涨 → 降采样 → 踢出 → REST 恢复。
> **避坑**：用无界队列（OOM 前没有任何征兆）。

---

## 【第 14 周：KYC / KYT / 提币风控与熔断】  🟡

核心目标：风控决策点插进 `submitWithdraw` 且不阻塞主链路；熔断分级表落地（含 gas 告警）；HD 派生与主私钥分层讲得清。

> **状态：🟡 部分完成 · 约 35%**
> **已有**：JWT + 路径级 scope 强制（含 `withdraw:submit`）、HMAC 方案设计（`docs/HMAC签名方案设计.md`，仅设计）、`DebugTraceService` 内部交易追溯、RPC 级熔断
> **缺**：KYC 分级、异步 KYT、业务级熔断（出金异常/短款/gas 告警）、双人复位、HD/KMS、HMAC Filter 代码

- **Day 1-2（3h）：[🟡 P2 理解：决策点与异步化 · 🟢 P3 可略过：KYT 细节] KYC 分级与异步风控**
  - 🟢 P3：KYT 多跳图算法不深究（核心交易岗不会问）；🟡 P2：但"第三方超时绝不阻塞主链路、按金额分级兜底"这个异步化设计必须懂——它是 🔴-4 重试隔离思想在风控场景的延伸。
  - KYC 分级限额：未认证不可提币、L1 日 1 万、L2 日 10 万，接 U1 账户体系。
  - ✅ KYT 取数用现成 `DebugTraceServiceImpl`（已核对：实际发起的是 **`debug_traceTransaction` + `callTracer`**，逐笔交易跟内部转账，**不是 `trace_block`**）；由 `CallTraceDecoder` 从嵌套 `calls` 里取 `value > 0` 的 CALL。不新写链上追溯代码；地址标签与可疑模式才是本周要新增的部分。因为一次 trace 只覆盖一笔交易，多跳画像要按跳数逐笔调用——这正好把 W4 的 RPC 主备切换与 W6 的批量令牌桶拉到风控场景里复用。
  - 决策点顺序：限额校验 → 新地址冷静期（24h）→ 大额人工 → KYT 异步。
  - 异步化：落库 `PENDING_RISK_CHECK` 立即返回 202；Worker 调 KYT；超时按金额分级兜底（小额放行、大额挂人工）。**绝不阻塞主链路**——第三方接口挂了不能让全站提币停摆。
  - 输出：决策点代码 + 异步链路。

- **Day 3-4（3h）：熔断分级**
  - 四级：单用户超限（拒绝该用户）、大额（转人工）、高频（限流）、平台级（全局熔断）。
  - 平台级触发条件必须包含：全平台出金异常率超阈、对账短款超阈、**热钱包 gas 低于安全线**（这条是 U3.5 的产出，没它熔断表就是空话）。
  - 恢复必须双人手工复核，**禁止自动恢复**——自动恢复等于给攻击者一个"等 30 分钟再来"的提示。
  - 输出：四级表 + 双人复位流程（谁批、留什么痕）。

- **Day 5-6（4h）：[🟢 P3 可略过：HD 派生细节 · 🟡 P2 理解：HMAC] HD 钱包与接口安全**
  - 🟢 P3：BIP32/BIP44 数学推导不学，demo 跑通即止，结论记住"主私钥在 KMS、子地址用 xpub 派生、主私钥永不下发"；🟡 P2：HMAC 时间窗 + nonce 防重放要能讲，代码必须落地。
  - BIP32/BIP44：`m/44'/60'/0'/0/i`，主私钥只在 KMS/HSM/MPC，派生子地址只需 xpub。**主私钥永不下发**。
  - 签名前二次核验：地址白名单、金额与申请一致、nonce 未占用。
  - 🟡 HMAC 落地（方案见 `docs/HMAC签名方案设计.md`，含时间窗 + nonce + 常量时间比较）：`sign = HMAC-SHA256(secret, method + path + timestamp + body)`，时间窗 5 分钟防重放。
  - 修 `withdraw:submit` scope：javadoc、controller 注解、scope 配置三处必须一致（现有代码里写的是 `test`）。
  - 输出：派生 demo（同一助记词派 3 个地址）+ HMAC 代码 + scope 修正。

- **Day 7（2h）：自测 + 一致性检查**
  - 人工审核与熔断的区别？为何禁止自动恢复？KYT 超时怎么办？主私钥为何不下发？

> **阶段产出**：风控决策点 + 异步 KYT + 四级熔断表 + HD 派生 demo + HMAC/scope。
> **验收**：KYT 超时主链路照常返回；平台级熔断拦得住且不能自动恢复；三处文档一致。
> **避坑**：把 KYT 做同步调用（第三方一抖，全站提币卡住）。

---

# 第四阶段 W15–W18：工程深水区与面试收口

## 【第 15 周：分库分表与扩容】  ⬜

核心目标：分片键决策文档成文；单号能被路由到分片；2→4 扩容双写不重不漏。

> **状态：⬜ 未开始 · 0%**
> **可复用**：现有单号 `WD + 时间戳 + 随机` 正是本单元点名的「不含用户基因」冲突点，可直接当反面案例写进决策文档
> **缺**：分片键决策、基因单号、2→4 双写与一致性校验

- **Day 1-2（3h）：[🔴 P1 死磕] 分片键决策**
  - 账本/流水按 `user_id`（同一用户的余额与流水必须同片，否则跨片事务）；订单按 `order_no`（按单查询为主）；链上单据按 `(chain_id, tx_hash)`。
  - ✅ 冲突点已在代码里：现有单号 `WD + 时间戳 + 随机` 不含用户基因 → 扩容后无法按 `user_id` 路由。
  - 两条路：基因嵌入（把 `user_id` 哈希位拼进单号尾部，零查询路由，但单号变长且暴露用户特征）vs 路由表（多一次查询，但单号不变）。
  - 输出：决策文档（选哪个 + 代价 + 回滚方案）。

- **Day 3-4（3h）：基因改造**
  - 单号格式：`WD + yyyyMMddHHmmss + 6位序列 + 2位分片基因`，解析器能从单号直接算分片。
  - ShardingSphere 配置：`account` 按 `user_id % 4`，`orders` 按 `order_no` 解析基因。
  - 验证：任取 1000 条单号，路由结果与 `user_id` 哈希一致，无跨片。
  - 输出：改造代码 + 路由验证报告。

- **Day 5-6（4h）：2→4 双写**
  - 双写：写旧 2 片 + 新 4 片（映射关系 `oldShard = newShard % 2`）。
  - 校验：逐条比对 + 总量比对，双跑 24h。
  - 回滚预案：双写开关 + 旧片仍可读，任一步失败 5 分钟内切回。
  - 注意 `uk_user_client` 必须与 `order_no` 同域，否则幂等键退化为全局唯一索引（跨片无法保证）。
  - 输出：双写脚本 + 一致性报告 + 回滚手册。

- **Day 7（2h）：跨分片查询 + 自测**
  - 哪些查询必须带 `user_id`（账户、流水）；哪些走 ES / 汇总表（运营报表、全局对账）。
  - 自测：为何账本按 `user_id` 而订单按 `order_no`？基因法代价？幂等键跨片会怎样？

> **阶段产出**：决策文档 + 基因单号 + 双写一致性报告 + 跨片查询方案。
> **验收**：1000 条单号无跨片；双写期间新旧片逐条一致。
> **避坑**：分片后还在写跨片 `JOIN`；幂等键与分片键不同域。

---

## 【第 16 周：集成测试与 CI 门禁】  ⬜

核心目标：没有本机中间件也能跑集成测试；PR 必过门禁；U1–U6 抽题自测。

> **状态：⬜ 未开始 · 约 10%**
> **可复用**：16 个测试类 / 78 个 `@Test` 全离线 Mockito（测试习惯已在）
> **缺**：Testcontainers、端到端集成测试、CI 门禁（无 `.github/workflows`）

- **Day 1-2（3h）：Testcontainers 起中间件**
  - 依赖：`testcontainers:mysql`、`kafka`、`junit-jupiter`。
  - 用 `@Container` + `@DynamicPropertySource` 把容器地址注入 Spring 配置；`@ServiceConnection` 可省掉手写。
  - 注意：容器启动顺序（Kafka 要先于消费者）、时区（`TZ=Asia/Shanghai`）、端口冲突（用随机端口）。
  - 输出：能起 MySQL + Redis + Kafka 的测试基类。

- **Day 3-4（3h）：充值链路集成测试**
  - 一条端到端：插 `transfer_event_log` → 触发路由 → 校验 `ledger_entry` + `account` 余额 + outbox 状态。
  - 断言三层：金额、分录平衡、`available + frozen == total`。
  - 输出：集成测试绿 + 执行耗时记录。

- **Day 5-6（4h）：CI 门禁**
  - GitHub Actions：`mvn -B verify`，缓存 `~/.m2`，集成测试单 job（容器在 runner 里起）。
  - 门禁规则：单测 + 集成测试全绿才允许 merge；失败自动附日志。
  - 修坑：无网环境拉镜像、时区不一致导致时间断言失败。
  - 输出：CI 文件 + 绿灯截图。

- **Day 7（2h）：弱项清单 v1**
  - 从 U1–U6 抽 12 题口述，记录卡点（≥5 条），W18 用它补漏。

> **阶段产出**：Testcontainers 基类 + 端到端集成测试 + CI 门禁 + 弱项清单 v1。
> **验收**：干净机器上一条命令跑通；PR 不绿不能合。
> **避坑**：用 H2 代替 MySQL（`CHECK`、生成列、锁行为全不一样，测了等于没测）。

---

## 【第 17 周：JVM 排查、压测与容器编排】  🟡

核心目标：两份排查记录（现象 → 工具 → 根因 → 修复 → 指标对比）；一份压测报告；K8s 部署能讲清单副本 + 锁。

> **状态：🟡 部分完成 · 约 15%**
> **已有**：`Dockerfile`、Actuator/Prometheus、Redisson 单副本锁语义（扫块/补拉/追踪三处都用 tryLock）
> **缺**：两份 JVM 排查记录、压测报告、K8s 清单与探针

- **Day 1-2（3h）：事故①慢 SQL**
  - 人为制造：充值补拉区间放大到 10 万块 + 批量落账无索引 → 接口 P99 飙到 8s。
  - 工具链：慢查询日志（`long_query_time=1`）→ `EXPLAIN` 看 `type=ALL` → 加联合索引 → Arthas `trace` 定位方法耗时分布。
  - 记录格式：现象 / 复现步骤 / 工具输出 / 根因 / 修复 / 前后指标（P99、QPS）。
  - 输出：排查记录 1。

- **Day 3-4（3h）：事故②线程池打满**
  - 人为制造：路由线程池 core=8，内部同步调 RPC 超时 30s → 线程全阻塞。
  - 工具链：`jstack` 看 `WAITING` 线程堆栈 → 找到同一 RPC 调用点 → 改异步 + 超时 3s + 熔断。
  - 输出：排查记录 2（含 jstack 关键片段）。

- **Day 5-6（4h）：[🟡 P2 理解：压测 · 🟢 P3 可略过：K8s 底层] 压测与 K8s**
  - 🟢 P3：K8s 底层网络（Calico）/存储（CSI）不学；开发岗只需：清单能部署、探针写对（readiness 查 DB 连通）、能讲"有状态扫块进程为什么必须单副本 + 分布式锁"。压测找拐点与调参对比是 🟡 P2，报告必须产出。
  - Gatling：下单链路 200 并发爬坡，找拐点（QPS 不再涨而 P99 起飞）；调 Hikari `maximumPoolSize` 与 Tomcat `maxThreads`，记录对比。
  - 🟡 K8s（`Dockerfile` 已有，缺清单）：Deployment + ConfigMap/Secret + liveness/readiness（readiness 要检查 DB 连通，别只查 `/health`）。
  - **有状态扫块进程必须单副本 + 分布式锁**（Redis 锁或 K8s Lease），否则多副本重复消费、重复落账。
  - ➕ 外部依赖容灾演练（1.5h，本周余量）：Toxiproxy 挂在主 RPC 节点前，注入 `timeout` 和 `connection_reset`，验证：① `RpcProviderManager`（W4）切备用节点的耗时；② 切换期间在途提币**无一笔误判 FAILED**（结果不确定保持原状态）；③ 主节点恢复后自动切回。产出"注入 → 切换 → 恢复"时间线截图，这和 W4 的单测互为印证：单测证明逻辑对，演练证明业务无感。
  - 输出：压测报告（拐点数字）+ 部署清单 + 单副本论证 + 容灾演练时间线。

- **Day 7（2h）：M3 串讲**
  - 三份材料（两份排查 + 一份压测）串成 8 分钟，录音。

> **阶段产出**：排查记录 ×2 + 压测报告 + K8s 清单 + Toxiproxy 容灾演练时间线。
> **验收（M3 门槛）**：现象可复现；有拐点数字；能讲清为何不能多副本分片消费。
> **避坑**：排查记录写成"我改了配置就好了"（没有工具输出与指标对比，等于没做）。

---

## 【第 18 周：八股收口、简历与方案稿】  ⬜

核心目标：弱项清零；每条简历指标有出处；A4 一页稿不看稿能讲 8 分钟。

> **状态：⬜ 未开始 · 0%**
> **可复用**：现成素材：主网 16027 条对账、78 个单测、RBF 加速与撤销链路
> **缺**：弱项清单、简历量化出处、A4 一致性方案稿

- **Day 1-2（3h）：弱项补漏**
  - 打开弱项清单 v1，逐条补：概念类回读 1h，代码类缩范围跑一个最小分支。
  - 只补真卡住的，不重学整个单元。
  - ➕ Java 护城河八股清点（0.5h）：线程池参数与场景选择、锁与 CAS、Kafka 防丢/防重/乱序/积压四连、Redis 缓存一致性与分布式锁、MySQL 事务隔离级别与索引优化——每条都对着自己项目回答（例："线程池我用 core=8 那次事故就是同步 RPC 打满的"），答不上或只会背定义的进弱项清单。
  - 注：原列入本日的"趋势概念（Layer2 / ERC-4337 / Intent，1h）"已于 2026-11-05 删除——属公链协议方向，不是 CEX 后端开发职责；面试被问趋势题时按项目实际回答"我们跑 EVM 主网，未上 L2"比背概念更有说服力。
  - 输出：清单清零。

- **Day 3-4（3h）：简历量化**
  - 每条指标找出处：`mvn test` 条数、压测 QPS/P99、对账差异报告条数、gas 对比百分比。
  - 没有出处的指标删掉或降级为"参与设计、明确取舍"。
  - 输出：简历 v1（每句可追溯）。

- **Day 5-6（4h）：A4 方案 + 模拟面试**
  - 一页稿结构：问题（跨服务一致性）→ 方案（本地消息表 + 挂账 + 对账 + 重试收敛）→ 代价（最终一致、需要兜底 Job）→ 数据（收敛率、平均收敛时长）。
  - 模拟面试 30 分钟，录音；回听找"讲了但没讲透"的点。
  - 输出：一页稿 + 录音复盘。

- **Day 7（2h）：终检**
  - 40 题里能 2 分钟答完的 ≥ 32 题；三张图（M1 资金流 / M2 交易域 / 一致性方案）都能脱稿讲。

> **阶段产出**：弱项清零 + 简历 v1 + A4 一页稿 + 模拟面试复盘。
> **验收（M4 门槛）**：40 题过 32；简历每句有出处；一页稿脱稿 8 分钟。
> **避坑**：最后两周才开始背八股（前面每单元的自测就是八股，W18 只补残量）。
