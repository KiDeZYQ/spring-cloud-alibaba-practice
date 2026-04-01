这个 `spring-cloud-alibaba-access-seata-saga` 示例，本质上是在演示 Seata Saga 状态机模式：

- 不是像 AT/XA 那样围绕数据库事务
- 也不是像 TCC 那样每个参与者都显式写 Try/Confirm/Cancel
- 而是把整个业务流程定义成一个“状态机”，每个状态对应一个业务动作，失败时按状态机里预先定义的补偿链回退

这个模块里有两个服务：

- `dubbo-saga-consumer-service`
- `dubbo-saga-provider-service`

**先说它是怎么实现的**

核心不是注解，而是这两部分：

1. `StateMachineEngine`
2. `statelang/*.json` 状态机定义文件

状态机引擎配置在：

- consumer: [SagaConfig.java#L39](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L39)
- provider: [SagaConfig.java#L39](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L39)

这里都做了几件事：

- 用 H2 内存库做 Saga 元数据存储
    - [SagaConfig.java#L22](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L22)
- 创建 `DbStateMachineConfig`
    - [SagaConfig.java#L40](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L40)
- 加载状态机 JSON 资源
    - consumer 加载 [reduce_inventory_and_balance.json](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json)
    - provider 加载 [saga-spring-cloud-alibaba.json](/dubbo-saga-provider-service/src/main/resources/statelang/saga-spring-cloud-alibaba.json)
- 构造 `ProcessCtrlStateMachineEngine`
    - [SagaConfig.java#L57](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L57)

真正启动状态机的代码在：

- consumer: [SagaStarter.java#L57](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L57)
- provider: [SagaStarter.java#L61](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L61)

调用的是：

- `stateMachineEngine.startWithBusinessKey(...)`
- `stateMachineEngine.startWithBusinessKeyAsync(...)`

**状态机长什么样**

状态机定义在：

- [reduce_inventory_and_balance.json](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json)

它定义了一条流程：

1. `ReduceInventory`
2. `ChoiceState`
3. `ReduceBalance`
4. 成功走 `Succeed`
5. 失败走 `CompensationTrigger`
6. 然后触发补偿状态
    - `CompensateReduceBalance`
    - `CompensateReduceInventory`

关键状态可以这么看：

- 库存扣减状态
    - [json#L7](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L7)
- 余额扣减状态
    - [json#L36](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L36)
- 库存补偿状态
    - [json#L66](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L66)
- 余额补偿状态
    - [json#L74](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L74)
- 触发补偿
    - [json#L82](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L82)

**状态机是怎么调用业务方法的**

每个 `ServiceTask` 都靠这几个字段绑定业务方法：

- `ServiceName`
- `ServiceMethod`
- `Input`
- `CompensateState`

比如库存扣减：

- `ServiceName: inventoryAction`
- `ServiceMethod: reduce`

余额扣减：

- `ServiceName: balanceAction`
- `ServiceMethod: reduce`

补偿也是同理：

- `inventoryAction.compensateReduce`
- `balanceAction.compensateReduce`

对应业务接口和实现是：

- [InventoryAction.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/InventoryAction.java)
- [BalanceAction.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/BalanceAction.java)
- [InventoryActionImpl.java#L16](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L16)
- [InventoryActionImpl.java#L22](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L22)
- [BalanceActionImpl.java#L18](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L18)
- [BalanceActionImpl.java#L28](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L28)

**正常执行流程**

以成功场景为例，`SagaStarter` 先准备参数：

- `businessKey`
- `count`
- `amount`

见 [SagaStarter.java#L50](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L50)

然后执行：

- [SagaStarter.java#L57](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L57)

接下来状态机会这样跑：

1. 进入 `ReduceInventory`
2. 调 `inventoryAction.reduce(businessKey, count)`
3. 返回 `true` 后，状态机把结果放到 `reduceInventoryResult`
4. 进入 `ChoiceState`
5. 判断 `reduceInventoryResult == true`
6. 进入 `ReduceBalance`
7. 调 `balanceAction.reduce(businessKey, amount, params)`
8. 成功后进入 `Succeed`
9. 整个 Saga 状态机状态变成 `SU`

这里的成功判断在代码里就是：

- [SagaStarter.java#L59](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L59)

**补偿流程**

补偿场景靠这个参数触发：

- [SagaStarter.java#L78](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L78)
- `mockReduceBalanceFail = "true"`

这个值通过状态机传给 `ReduceBalance` 的第三个参数：

- [json#L41](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L41)

然后余额动作里会故意抛异常：

- [BalanceActionImpl.java#L19](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L19)

状态机里给 `ReduceBalance` 配了 `Catch`：

- [json#L56](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L56)

所以异常后不会直接把 JVM 打崩，而是跳到：

- `CompensationTrigger`

然后 Seata Saga 会按照已经成功执行过的状态，逆序触发补偿状态。

在这个例子里，执行顺序是：

1. `ReduceInventory` 成功
2. `ReduceBalance` 失败
3. 触发补偿
4. 调 `inventoryAction.compensateReduce(businessKey)`

如果余额动作已经完成成功后才失败别的步骤，那么也会连带执行 `CompensateReduceBalance`。

补偿成功的断言在：

- [SagaStarter.java#L89](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L89)

它检查的是：

- `inst.getCompensationStatus() == SU`

**Saga 和 TCC/AT/XA 的根本区别**

可以直接这样记：

- AT：数据库自动回滚，靠 `undo_log`
- XA：数据库两阶段提交，靠数据库事务
- TCC：业务方自己写 Try/Confirm/Cancel
- Saga：业务方自己写 正向动作 + 补偿动作，由状态机编排执行顺序

Saga 最适合：

- 流程长
- 服务多
- 本地事务很难统一包住
- 接受“最终一致性”，不要求强一致瞬时完成

它的思想不是“别失败”，而是：

- 每一步都尽量完成
- 如果后面失败，就把前面已完成的步骤一一补偿回去

**这个示例的几个实现细节和注意点**

第一，这个示例不是典型的 Web 请求入口，而是启动后自动跑 demo。  
因为 consumer/provider 里都有：

- [SagaStarter.java#L37](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L37)
- `@PostConstruct`

所以应用一启动就会自动执行成功案例和补偿案例。

第二，consumer 和 provider 都各自初始化了一套 `StateMachineEngine`。  
而且更值得注意的是 consumer 里 `DbStateMachineConfig` 填的竟然是：

- [SagaConfig.java#L52](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L52)
- `applicationId("dubbo-saga-provider-service")`
- [SagaConfig.java#L53](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L53)
- `txServiceGroup("dubbo-saga-provider-service-tx-group")`

这和它自己的 `bootstrap.yaml` 里：

- [bootstrap.yaml#L60](/dubbo-saga-consumer-service/src/main/resources/bootstrap.yaml#L60)
- [bootstrap.yaml#L63](/dubbo-saga-consumer-service/src/main/resources/bootstrap.yaml#L63)

并不一致。

这里我明确说一下：  
我推断这是示例代码里的简化/混搭写法，不是一个非常干净的生产级拆分。更像是在演示“Saga 状态机 + 本地/远程动作”本身，而不是一个严格的 consumer/provider 职责边界设计。

第三，provider 里的动作暴露方式有点不统一：

- `InventoryActionImpl` 用的是 `@DubboService`
    - [InventoryActionImpl.java#L9](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L9)
- `BalanceActionImpl` 却注释掉了 `@DubboService`，改成了 Spring `@Service("balanceAction")`
    - [BalanceActionImpl.java#L11](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L11)

这说明这个例子既演示了通过 Dubbo 引用动作，也演示了直接从 Spring 容器里按 Bean 名称找动作。  
换句话说，这个 demo 更像“Seata Saga 能调用哪些服务组件”的综合试验，而不是一个特别纯粹的远程 Saga 工程。

第四，这里用的是 H2 内存库。  
也就是每次应用重启，Saga 元数据都会重新初始化：

- [SagaConfig.java#L27](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L27)

所以它适合 demo，不适合生产。生产里 Saga 日志、状态机定义、执行实例都应该放持久化存储。

**一句话总结这个模块**

这个 Saga 示例展示的是：

- 用 JSON 状态机定义“先扣库存，再扣余额”的流程
- 每个步骤声明对应的补偿动作
- Seata 的 `StateMachineEngine` 按状态机执行正向流程
- 某一步异常时，按状态机反向触发补偿，最终达到一致性

如果你愿意，我下一步可以继续帮你做两件事里的任意一个：

1. 顺着这个例子，详细对比一下 Saga 和 TCC 在工程实现上的区别
   Saga 和 TCC 的核心区别，不在“都能补偿”，而在“补偿由谁来组织、业务动作怎么拆”。


先给你一个最短结论：

- TCC：你自己把每个参与者拆成 `Try / Confirm / Cancel`
- Saga：你只要提供“正向动作 + 补偿动作”，流程编排交给状态机

放到你这两个项目里看，会特别直观。

**1. 编排方式不同**

TCC 里，编排主要写在业务代码里。

例如订单服务：

- [OrderServiceImpl.java#L32](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/service/impl/OrderServiceImpl.java#L32)

它自己顺序调用：

- 订单 Try
- 账户 Try
- 库存 Try

然后 Seata 根据全局事务结果，再去回调各参与者的 `commit` 或 `rollback`。

Saga 里，编排主要写在状态机 JSON 里，不在 Java 主流程里。

例如：

- [reduce_inventory_and_balance.json#L7](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L7)
- [reduce_inventory_and_balance.json#L36](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L36)
- [reduce_inventory_and_balance.json#L82](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L82)

Java 代码只负责：

- 启动状态机
- 传入参数

见：

- [SagaStarter.java#L57](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L57)

所以：

- TCC 更像“代码式编排”
- Saga 更像“状态机式编排”

**2. 每个参与者暴露的能力不同**

TCC 参与者必须暴露三阶段接口。

比如账户服务：

- Try: [AccountTccAction.java#L29](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/AccountTccAction.java#L29)
- Confirm: [AccountTccAction.java#L39](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/AccountTccAction.java#L39)
- Cancel: [AccountTccAction.java#L46](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/AccountTccAction.java#L46)

Saga 参与者只要暴露：

- 正向方法
- 补偿方法

例如余额服务：

- 正向扣减: [BalanceActionImpl.java#L18](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L18)
- 补偿扣减: [BalanceActionImpl.java#L28](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L28)

所以：

- TCC 要求参与者理解事务三阶段语义
- Saga 只要求参与者提供“做这件事”和“撤销这件事”

**3. Try 和正向动作不是一回事**

这是最容易混的地方。

TCC 的 Try 不是正式业务完成，而是“预留资源”。

你这个 TCC 项目里：

- 账户 Try 只是把钱从 `residue` 挪到 `frozen`
    - [AccountTccActionImpl.java#L48](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L48)
- 库存 Try 只是把库存从 `residue` 挪到 `frozen`
    - [StorageTccActionImpl.java#L47](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-tcc/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L47)

也就是说 Try 不是最终生效。

Saga 的正向动作，通常就是“真的把业务做掉”。

比如：

- `inventoryAction.reduce(...)`
- `balanceAction.reduce(...)`

状态机失败后，再靠补偿动作把之前做掉的动作反向撤回。

所以：

- TCC：先冻结，后确认
- Saga：先执行，后补偿

**4. 一致性模型不同**

TCC 更偏“强约束下的业务预留”。

因为 Try 阶段通常已经锁住了业务资源：

- 钱冻结了
- 库存冻结了

所以它更强调：

- 资源预占
- 二阶段确认
- 不让别人抢走资源

Saga 更偏“最终一致性”。

它接受这种情况：

- 第一步已经真成功了
- 第二步失败了
- 那就再调用补偿把第一步撤回

所以 Saga 更像：

- 长流程
- 松耦合
- 失败靠补偿恢复

**5. 对业务模型的要求不同**

TCC 非常依赖业务表能支持“冻结态”。

你这个项目就是典型例子：

- `tcc_account` 有 `residue` 和 `frozen`
    - [spring_cloud_alibaba_practice.sql#L362](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L362)
- `tcc_storage` 有 `residue` 和 `frozen`
    - [spring_cloud_alibaba_practice.sql#L384](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L384)

如果业务对象天然不适合“冻结”，TCC 就会很难写。

Saga 不一定需要冻结字段，它更看重：

- 正向动作能否定义
- 补偿动作能否定义
- 补偿动作是否可接受

例如：

- 创建订单 -> 删除订单
- 扣积分 -> 加回积分
- 发起流程 -> 撤销流程

**6. 失败处理方式不同**

TCC 的失败处理是：

- 全局事务失败
- Seata 调每个参与者的 `rollback`

Saga 的失败处理是：

- 状态机执行到某一步失败
- 进入 `CompensationTrigger`
- 再按状态机定义回调补偿状态

见：

- [reduce_inventory_and_balance.json#L82](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json#L82)

所以：

- TCC 的回滚入口固定是 Cancel
- Saga 的回滚入口是状态机补偿链

**7. 工程复杂度侧重点不同**

TCC 的难点在参与者实现：

- 幂等
- 空回滚
- 防悬挂
- 冻结字段设计

你刚刚那个 TCC demo 我们已经补过这部分。

Saga 的难点在流程编排：

- 状态机定义对不对
- 输入输出映射对不对
- 哪些步骤要补偿
- 补偿顺序对不对
- 异常捕获取消路径对不对

也就是说：

- TCC 难在“单个动作怎么做三阶段”
- Saga 难在“多个动作怎么编排和补偿”

**8. 什么时候更适合用哪一个**

更适合 TCC 的场景：

- 账户、库存、额度这类天然支持冻结
- 你很在意资源预留
- 你能接受实现成本更高

更适合 Saga 的场景：

- 流程长、步骤多
- 不容易设计冻结模型
- 可以接受最终一致性
- 更想把流程显式画出来/配出来

**9. 用你这两个 demo 做一句话类比**

TCC 项目是在做：

- “先把钱和库存锁住，确认成功再正式扣掉，不成功就释放掉”

Saga 项目是在做：

- “先执行扣库存，再执行扣余额，如果后者失败，就回过头补偿前者”

**怎么saga模式下consumer和provider的代码基本一致啊 两者的区别在哪**

因为这个示例本身就写得比较“演示化”，不是一个严格分层的生产项目，所以你会看到 consumer 和 provider 里有很多几乎一样的 Saga 配置代码。

先说结论：

- 真正的“业务角色区别”其实很小
- 这个 demo 里最大的区别不在 `SagaConfig/SagaStarter`，而在“动作实现和暴露方式”
- 两边代码相似，主要是作者把“状态机引擎初始化 + 自动跑 demo”同时放到了两个服务里

**真正的角色区别**

按名字理解，本来应该是：

- consumer：负责启动状态机
- provider：负责提供状态机里要调用的业务动作

对应到代码：

consumer 这边更像“发起方”：

- [SagaStarter.java#L57](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L57)
- 它调用 `stateMachineEngine.startWithBusinessKey(...)`

provider 这边更像“动作提供方”：

- [InventoryActionImpl.java#L16](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L16)
- [BalanceActionImpl.java#L18](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L18)

所以从职责上说：

- consumer 负责“启动 Saga”
- provider 负责“执行 Saga 里的具体步骤和补偿步骤”

**为什么看起来几乎一样**

因为这两个模块里都放了：

- 一套 `SagaConfig`
- 一套 `SagaStarter`
- 一套状态机 JSON
- 一套 H2 状态机元数据初始化

比如：

- consumer: [SagaConfig.java](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java)
- provider: [SagaConfig.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java)

- consumer: [SagaStarter.java](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java)
- provider: [SagaStarter.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java)

这说明作者不是在做“consumer 调 provider”的干净拆分，而是在两个模块里都各自塞了一套可独立运行的 Saga demo。

也就是说，这更像：

- consumer 模块可跑一套 Saga demo
- provider 模块也可跑一套 Saga demo

而不是传统意义上的：

- consumer 只负责发起
- provider 只负责提供能力

**最明显的区别其实在动作 Bean 的来源**

consumer 里动作是 Dubbo 引用：

- [SagaStarter.java#L30](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L30)
- `@DubboReference BalanceAction`
- [SagaStarter.java#L33](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L33)
- `@DubboReference InventoryAction`

provider 里动作是本地注入：

- [SagaStarter.java#L37](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L37)
- [SagaStarter.java#L41](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L41)

这里说明：

- consumer 版本演示“通过 Dubbo 调 Saga 动作”
- provider 版本演示“直接本地调用 Saga 动作 Bean”

**还有一个更怪的地方**

consumer 的状态机配置里写的是 provider 的应用名和事务组：

- [consumer SagaConfig.java#L52](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L52)
- [consumer SagaConfig.java#L53](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java#L53)

但它自己的 `bootstrap.yaml` 又是 consumer 自己的：

- [consumer bootstrap.yaml#L60](/dubbo-saga-consumer-service/src/main/resources/bootstrap.yaml#L60)
- [consumer bootstrap.yaml#L63](/dubbo-saga-consumer-service/src/main/resources/bootstrap.yaml#L63)

这更能说明：这个例子不是为了展示“consumer/provider 边界”，而是为了展示“Saga 状态机能跑起来”。

**如果按更合理的工程划分，应该怎么拆**

更像样的拆法通常是：

1. consumer 只保留：
- `StateMachineEngine`
- 状态机 JSON
- 启动接口/Controller
- Dubbo/Feign 引用

2. provider 只保留：
- `BalanceActionImpl`
- `InventoryActionImpl`
- 这些动作依赖的数据库或业务逻辑

3. provider 不应该自己再 `@PostConstruct` 启动状态机

也就是说，在更清晰的设计里：

- consumer = 编排者
- provider = 执行者
- 不会两边都各跑一套 `SagaStarter`

**一句话总结**

你看到“代码基本一致”，不是因为 Saga 天生要求 consumer/provider 一样，而是因为这个仓库里的 Saga 示例把“发起方 demo”和“提供方 demo”都各自写成了能单独运行的一套，导致职责边界被弱化了。

如果你愿意，我可以下一步直接帮你做一版“这个 Saga 项目正确分层后应该长什么样”的结构图。

更合理的 Saga 分层，建议这样看：

```text
saga-orchestrator
- StateMachineEngine 配置
- statelang/*.json
- 对外入口 Controller / ApplicationService
- DubboReference / FeignClient
- 只负责 startWithBusinessKey(...)
- 不写具体业务扣减逻辑

inventory-service
- InventoryAction 接口实现
- reduce(...)
- compensateReduce(...)
- 库存库表和 DAO

balance-service
- BalanceAction 接口实现
- reduce(...)
- compensateReduce(...)
- 余额库表和 DAO
```

也就是说，应该把现在这个项目里的职责拆成：

**1. Orchestrator 层**
职责是“编排，不做业务”。

它应该保留这些东西：
- [reduce_inventory_and_balance.json](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json)
- [SagaConfig.java](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java)
- 启动状态机的服务类，但不该用 `@PostConstruct` 自动跑 demo，而应该改成 API 或应用服务入口
    - 当前对应 [SagaStarter.java](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java)

这里应该做的事只有：
- 收请求
- 组装 `startParams`
- 调 `stateMachineEngine.startWithBusinessKey(...)`
- 返回执行结果或查询结果

**2. Action Provider 层**
职责是“执行业务动作和补偿动作”。

比如库存服务只做：
- [InventoryActionImpl.java#L16](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L16)
- [InventoryActionImpl.java#L22](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/InventoryActionImpl.java#L22)

余额服务只做：
- [BalanceActionImpl.java#L18](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L18)
- [BalanceActionImpl.java#L28](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/service/impl/BalanceActionImpl.java#L28)

它们不应该再自己初始化 `StateMachineEngine`，也不应该自己跑 `SagaStarter`。

所以 provider 里这两块理论上都应该删掉：
- [provider SagaConfig.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaConfig.java)
- [provider SagaStarter.java](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java)

**3. 状态机文件只保留一份**
现在 consumer/provider 各有一份几乎相同的 JSON：

- [consumer reduce_inventory_and_balance.json](/dubbo-saga-consumer-service/src/main/resources/statelang/reduce_inventory_and_balance.json)
- [provider saga-spring-cloud-alibaba.json](/dubbo-saga-provider-service/src/main/resources/statelang/saga-spring-cloud-alibaba.json)

合理做法是只在 orchestrator 保留一份，避免双份配置漂移。

**4. 启动方式应该从“自动跑 demo”改成“显式触发”**
现在最大的问题之一是两边都在：

- [consumer SagaStarter.java#L37](/dubbo-saga-consumer-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L37)
- [provider SagaStarter.java#L44](/dubbo-saga-provider-service/src/main/java/com/alibaba/cloud/youxia/config/SagaStarter.java#L44)

用 `@PostConstruct` 自动触发。

更合理的是提供一个接口，比如：

- `POST /saga/purchase`
- `POST /saga/purchase/mock-fail`

由 orchestrator 显式调用状态机。

**5. 更推荐的模块结构**
如果让我按工程实践重组，我会建议：

```text
spring-cloud-alibaba-access-seata-saga
- saga-orchestrator-service
- inventory-action-service
- balance-action-service
- saga-api-common
```

或者更简单一点：

```text
- saga-orchestrator-service
- saga-provider-service
```

其中：

- `saga-orchestrator-service` 只有状态机和启动逻辑
- `saga-provider-service` 只有动作实现
- provider 不再持有状态机引擎

**一句话判断标准**

你可以用这个问题判断一个模块是不是分层合理：

- “这个服务如果把状态机引擎删掉，还能不能作为业务动作提供者独立存在？”

如果答案是能，那它更像 provider。  
如果答案是不能，因为它的核心就是编排流程，那它更像 orchestrator。

当前这个示例之所以看着乱，就是因为 consumer 和 provider 都同时承担了一部分 orchestrator 职责。
