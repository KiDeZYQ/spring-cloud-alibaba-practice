这个 `spring-cloud-alibaba-access-seata-tcc` 的实现，和 AT/XA 最大的区别是：

- AT/XA 主要靠 Seata 接管数据库事务
- TCC 则是“业务自己写三套逻辑”：Try、Confirm、Cancel

也就是说，Seata 在这里更像一个“全局事务编排器”，而不是自动帮你生成回滚 SQL 的代理。

**项目结构**

这个模块有 3 个服务：

- `tcc-order-service`
- `tcc-account-service`
- `tcc-storage-service`

其中：

- `order-service` 发起全局事务
- `account-service` 负责金额冻结/提交/回滚
- `storage-service` 负责库存冻结/提交/回滚

配置层和前面一样，都是通过 Nacos 找 Seata TC：

- [tcc-order bootstrap.yaml](/tcc-order-service/src/main/resources/bootstrap.yaml#L46)
- [tcc-account bootstrap.yaml](/tcc-account-service/src/main/resources/bootstrap.yaml#L46)
- [tcc-storage bootstrap.yaml](/tcc-storage-service/src/main/resources/bootstrap.yaml#L46)

**全局事务入口**

入口在订单服务：

- Controller: [OrderController.java#L27](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/controller/OrderController.java#L27)
- 全局事务方法: [OrderServiceImpl.java#L32](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/service/impl/OrderServiceImpl.java#L32)

这里的主流程很清楚：

1. 生成订单号
2. 调订单自己的 TCC Try
    - [OrderServiceImpl.java#L36](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/service/impl/OrderServiceImpl.java#L36)
3. 调账户 TCC Try
    - [OrderServiceImpl.java#L43](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/service/impl/OrderServiceImpl.java#L43)
4. 调库存 TCC Try
    - [OrderServiceImpl.java#L44](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/service/impl/OrderServiceImpl.java#L44)

只要三步 Try 都成功，Seata 第二阶段就会统一调用 Confirm；如果任一步异常，就统一调用 Cancel。

**TCC 的定义方式**

每个参与者都定义了一个 `@LocalTCC` 接口，比如：

- 订单: [OrderTccAction.java](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/OrderTccAction.java)
- 账户: [AccountTccAction.java](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/AccountTccAction.java)
- 库存: [StorageTccAction.java](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/StorageTccAction.java)

核心注解是：

- `@LocalTCC`
- `@TwoPhaseBusinessAction(name = "...")`
- `@BusinessActionContextParameter(...)`

它们的作用分别是：

- `@LocalTCC`：告诉 Seata 这是一个 TCC 分支
- `@TwoPhaseBusinessAction`：标识哪个方法是 Try
- `@BusinessActionContextParameter`：把一阶段参数保存到 `BusinessActionContext`，供二阶段 Confirm/Cancel 使用

比如订单侧：

- [OrderTccAction.java#L29](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/OrderTccAction.java#L29) `prepareCreateOrder(...)` 是 Try
- [OrderTccAction.java#L42](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/OrderTccAction.java#L42) `commit(...)` 是 Confirm
- [OrderTccAction.java#L49](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/OrderTccAction.java#L49) `rollback(...)` 是 Cancel

**三个参与者分别做了什么**

**1. 订单服务**

Try 阶段：

- [OrderTccActionImpl.java#L35](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L35)
- 直接插入一条状态为 `0` 的订单
- SQL: [OrderMapper.xml#L5](/tcc-order-service/src/main/resources/mapper/OrderMapper.xml#L5)

Confirm 阶段：

- [OrderTccActionImpl.java#L56](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L56)
- 把订单状态改成 `1`
- SQL: [OrderMapper.xml#L10](/tcc-order-service/src/main/resources/mapper/OrderMapper.xml#L10)

Cancel 阶段：

- [OrderTccActionImpl.java#L83](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L83)
- 按订单号删掉 Try 插入的订单
- SQL: [OrderMapper.xml#L14](/tcc-order-service/src/main/resources/mapper/OrderMapper.xml#L14)

这就是典型的 TCC 思路：

- Try：创建一个“待确认”的业务记录
- Confirm：把它正式生效
- Cancel：把它删掉

**2. 账户服务**

账户表结构是：

- [spring_cloud_alibaba_practice.sql#L362](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L362)

它有两个关键字段：

- `residue`：可用余额
- `frozen`：冻结余额

Try 阶段：

- [AccountTccActionImpl.java#L29](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L29)
- 先查余额
- 不足就抛异常
- 足够就把 `residue` 减少，把 `frozen` 增加
- SQL: [AccountMapper.xml#L11](/tcc-account-service/src/main/resources/mapper/AccountMapper.xml#L11)

Confirm 阶段：

- [AccountTccActionImpl.java#L49](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L49)
- 把 `frozen` 扣掉，表示冻结金额正式消费
- SQL: [AccountMapper.xml#L15](/tcc-account-service/src/main/resources/mapper/AccountMapper.xml#L15)

Cancel 阶段：

- [AccountTccActionImpl.java#L71](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L71)
- 把 `frozen` 减掉，再把金额加回 `residue`
- SQL: [AccountMapper.xml#L19](/tcc-account-service/src/main/resources/mapper/AccountMapper.xml#L19)

这就是标准的“冻结资金”模型。

**3. 库存服务**

库存表结构是：

- [spring_cloud_alibaba_practice.sql#L384](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L384)

也有两个关键字段：

- `residue`：可用库存
- `frozen`：冻结库存

Try 阶段：

- [StorageTccActionImpl.java#L31](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L31)
- 检查库存够不够
- 然后减少 `residue`，增加 `frozen`
- SQL: [StorageMapper.xml#L11](/tcc-storage-service/src/main/resources/mapper/StorageMapper.xml#L11)

Confirm 阶段：

- [StorageTccActionImpl.java#L56](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L56)
- 把 `frozen` 减掉，表示库存正式卖出
- SQL: [StorageMapper.xml#L15](/tcc-storage-service/src/main/resources/mapper/StorageMapper.xml#L15)

Cancel 阶段：

- [StorageTccActionImpl.java#L76](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L76)
- 把 `frozen` 回退回 `residue`
- SQL: [StorageMapper.xml#L19](/tcc-storage-service/src/main/resources/mapper/StorageMapper.xml#L19)

**BusinessActionContext 是怎么用的**

Try 方法的参数如果加了 `@BusinessActionContextParameter`，Seata 会在一阶段成功后把这些参数保存下来。

比如订单侧保存了：

- `orderNo`
- `userId`
- `productId`
- `amount`
- `money`

所以在 Confirm/Cancel 里可以这样取：

- [OrderTccActionImpl.java#L68](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L68)
- [AccountTccActionImpl.java#L52](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L52)
- [StorageTccActionImpl.java#L59](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L59)

这就是 TCC 第二阶段知道“要提交哪个订单、哪笔钱、哪批库存”的原因。

**ResultHolder 是干什么的**

三个服务都各自有一个 `ResultHolder`：

- [order ResultHolder.java](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/ResultHolder.java)
- [account ResultHolder.java](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/ResultHolder.java)
- [storage ResultHolder.java](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/ResultHolder.java)

它本质上是一个内存 Map，按 `xid` 记录 Try 是否成功执行过。

用途是做“简单幂等”：

- Try 成功时 `setResult(xid, "p")`
- Confirm/Cancel 时先检查标记
- 如果标记不存在，直接返回 `true`
- 如果存在，就执行二阶段逻辑，再把标记删掉

对应代码：

- 订单 Try: [OrderTccActionImpl.java#L45](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L45)
- 订单 Confirm 幂等判断: [OrderTccActionImpl.java#L59](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L59)
- 订单 Cancel 幂等判断: [OrderTccActionImpl.java#L91](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L91)

账户和库存同理。

**完整流程**

可以直接按这个时序理解：

```mermaid
sequenceDiagram
    participant Client as "Client"
    participant TM as "tcc-order-service"
    participant TC as "Seata TC"
    participant OA as "orderTccAction"
    participant AA as "accountTccAction"
    participant SA as "storageTccAction"
    participant ODB as "tcc_order"
    participant ADB as "tcc_account"
    participant SDB as "tcc_storage"

    Client->>TM: POST /order/create
    TM->>TC: begin global transaction
    TC-->>TM: XID

    TM->>OA: Try prepareCreateOrder(...)
    OA->>ODB: insert status=0 order

    TM->>AA: Try prepareDecreaseMoney(...)
    AA->>ADB: residue -= money, frozen += money

    TM->>SA: Try prepareDecreaseStorage(...)
    SA->>SDB: residue -= count, frozen += count

    alt all Try succeed
        TC-->>OA: Confirm commit(...)
        OA->>ODB: update order status=1

        TC-->>AA: Confirm commit(...)
        AA->>ADB: frozen -= money

        TC-->>SA: Confirm commit(...)
        SA->>SDB: frozen -= count
    else any Try fails
        TC-->>OA: Cancel rollback(...)
        OA->>ODB: delete order

        TC-->>AA: Cancel rollback(...)
        AA->>ADB: frozen -= money, residue += money

        TC-->>SA: Cancel rollback(...)
        SA->>SDB: frozen -= count, residue += count
    end
```

**TCC 的本质**

这个项目非常典型地体现了 TCC 的思想：

- Try：预留资源，不真正完成业务
- Confirm：正式提交预留资源
- Cancel：释放预留资源

对应到本项目：

- 订单：插入“创建中”订单
- 账户：冻结余额
- 库存：冻结库存

所以 TCC 不是“数据库自动回滚”，而是“你自己定义业务补偿动作”。

**这个示例里的几个重要细节**

第一，TCC 这里没有依赖 `undo_log`。  
因为补偿逻辑是你自己写的，不靠 Seata 自动生成。

第二，它已经做了“重复 Confirm / 重复 Cancel”的基础幂等。  
靠的是 `ResultHolder`。

第三，它没有完整处理“空回滚”和“防悬挂”。  
当前实现里：

- 如果 Cancel 先于 Try 到达，`ResultHolder` 没有标记，就直接返回 `true`
- 但它没有把“空回滚发生过”持久化
- 如果随后 Try 又执行成功，就会出现悬挂风险

也就是说，这个 demo 只做了最基础的“二阶段重复调用幂等”，还没有做到生产级 TCC 常见的三件套：

- 幂等
- 空回滚
- 防悬挂

生产里通常会用一张事务控制表来记录每个分支的状态，而不是只用 JVM 内存 Map。因为现在这个 `ResultHolder` 一旦服务重启，状态就丢了。

第四，订单服务里全局事务方法没有显式检查返回值，但 Try 阶段真正失败会直接抛异常。  
比如：

- 余额不足在 [AccountTccActionImpl.java#L34](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L34)
- 库存不足在 [StorageTccActionImpl.java#L37](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L37)

这点比前面的 AT/XA demo 稍微靠谱一些，因为异常会触发 Seata 回滚。

**和 AT / XA 的根本差别**

- AT：Seata自动记录镜像并补偿 SQL
- XA：数据库原生两阶段提交
- TCC：业务代码自己定义 Try/Confirm/Cancel

所以 TCC 最适合：

- 外部资源不止数据库
- 业务动作本身很清晰
- 你能明确写出“预留资源 / 正式提交 / 撤销预留”

如果你愿意，我下一步可以继续帮你做两件事之一：

1. 专门讲一下这个 TCC 示例里的“空回滚、幂等、防悬挂”为什么没做完整
2. 直接把这个 TCC demo 改成更接近生产可用的版本，给它补一张事务状态表

我把这件事分成了两部分一起处理：先把原实现里“空回滚、幂等、防悬挂”为什么不完整讲清楚，再把 demo 改成了一个更接近生产思路的版本。

原实现的问题在于，它只靠内存里的 `ResultHolder` 做标记，比如 [OrderTccActionImpl.java](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java) 旧版那种思路。这样只能解决“同一进程内重复 Confirm/Cancel”的一部分幂等问题，但有三个明显缺口。第一，服务一重启，内存标记就没了，幂等状态也跟着丢。第二，空回滚时没有持久化回滚标记，所以如果 `Cancel` 先到、`Try` 后到，就挡不住后续 Try 继续执行业务，这就是悬挂。第三，状态判断不在数据库里，遇到重试、并发或跨进程场景时不可靠。

我已经把它改成“数据库持久化状态机”了。核心是新增了一张 `tcc_fence_log` 表，见 [spring_cloud_alibaba_practice.sql#L391](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L391)，并在三个服务里各加了对应的 Mapper 和对象：
- [TccFenceLogDO.java](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/pojo/TccFenceLogDO.java)
- [TccFenceLogMapper.java](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/mapper/TccFenceLogMapper.java)
- [TccFenceLogMapper.xml](/tcc-order-service/src/main/resources/mapper/TccFenceLogMapper.xml)

现在三个 `TccActionImpl` 都按同一套规则运行了：
- Try 时先查 `tcc_fence_log`。如果发现已经是 `ROLLED_BACK`，直接抛异常阻止 Try，防悬挂。
- 如果第一次 Try，先插入 `TRIED` 状态，再执行业务冻结。
- Confirm 时只接受 `TRIED -> COMMITTED`，重复 Confirm 直接返回，做到幂等。
- Cancel 时如果压根没有 Try 记录，就先插入 `ROLLED_BACK` 标记再返回，这就是空回滚保护；如果已有 `TRIED`，再执行补偿并改成 `ROLLED_BACK`。

对应代码在：
- 订单：[OrderTccActionImpl.java#L32](/tcc-order-service/src/main/java/com/alibaba/cloud/youxia/action/impl/OrderTccActionImpl.java#L32)
- 账户：[AccountTccActionImpl.java#L32](/tcc-account-service/src/main/java/com/alibaba/cloud/youxia/action/impl/AccountTccActionImpl.java#L32)
- 库存：[StorageTccActionImpl.java#L31](/tcc-storage-service/src/main/java/com/alibaba/cloud/youxia/action/impl/StorageTccActionImpl.java#L31)

你可以把新逻辑简单理解成：
- 空回滚：`Cancel` 先到时，数据库先记一条“这个分支已经回滚过”的记录
- 防悬挂：后面的 `Try` 看到这条记录，就不再执行业务冻结
- 幂等：`Confirm`/`Cancel` 重试时，只要状态已经推进过，就直接返回

这次我没有跑完整联调或编译验证，所以还需要你本地补两步：一是把 `tcc_fence_log` 建表 SQL 执行到库里，二是实际压一遍成功、失败、重复回调这几种场景。还有一个小尾巴是原来的 `ResultHolder` 类我没删除，它现在已经不再被核心流程使用了，只是留在项目里不影响运行。

如果你愿意，我下一步可以继续帮你把这套 TCC 再升级一步：把状态流转提炼成一个公共组件，避免订单、账户、库存三边各写一份重复逻辑。