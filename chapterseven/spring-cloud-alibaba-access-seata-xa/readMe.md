`spring-cloud-alibaba-access-seata-xa` 这个项目，整体思路和前面的 AT 示例很像，也是一个“订单服务发起全局事务，远程调用仓储和物流服务”的三服务示例；但底层不再靠 `undo_log` 回滚，而是改成了真正的 XA 两阶段提交。

**它是怎么接入 XA 模式的**

最关键的两处是配置和数据源代理。

第一处，三个服务都把 Seata 模式切成了 XA：

- [xa-order bootstrap.yaml](/xa-order-service/src/main/resources/bootstrap.yaml#L69)
- [xa-warehouse bootstrap.yaml](/xa-warehouse-service/src/main/resources/bootstrap.yaml#L69)
- [xa-logistics bootstrap.yaml](/xa-logistics-service/src/main/resources/bootstrap.yaml#L69)

这里都是：

- `seata.data-source-proxy-mode: XA`
- `seata.enable-auto-data-source-proxy: false`

第二处，三个服务都不是用 AT 的 `DataSourceProxy`，而是用了 `DataSourceProxyXA`：

- [xa-order DataSourceProxyConfig.java#L39](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L39)
- [xa-warehouse DataSourceProxyConfig.java#L35](/xa-warehouse-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L35)
- [xa-logistics DataSourceProxyConfig.java#L39](/xa-logistics-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L39)

同时 MyBatis 实际绑定的也是 XA 代理数据源：

- [xa-order DataSourceProxyConfig.java#L44](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L44)
- [xa-warehouse DataSourceProxyConfig.java#L40](/xa-warehouse-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L40)
- [xa-logistics DataSourceProxyConfig.java#L44](/xa-logistics-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L44)

这意味着所有 SQL 都会走 Seata 的 XA 分支资源管理逻辑。

**这个项目的业务流程**

发起方是订单服务：

- 入口接口在 [TradeController.java#L16](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/controller/TradeController.java#L16)
- 全局事务入口在 [OrderManager.java#L78](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L78)

主链路是：

1. 订单服务创建订单
    - [OrderManager.java#L80](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L80)
    - SQL 在 [OrderMapper.xml#L17](/xa-order-service/src/main/resources/mapper/OrderMapper.xml#L17)

2. 调仓储服务写仓储记录
    - Dubbo 引用在 [OrderManager.java#L46](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L46)
    - 调用在 [OrderManager.java#L81](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L81)
    - 仓储落库在 [WarehouseManager.java#L17](/xa-warehouse-service/src/main/java/com/alibaba/cloud/youxia/manager/WarehouseManager.java#L17)
    - SQL 在 [WarehouseMapper.xml#L16](/xa-warehouse-service/src/main/resources/mapper/WarehouseMapper.xml#L16)

3. 调物流服务写物流记录
    - Dubbo 引用在 [OrderManager.java#L49](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L49)
    - 调用在 [OrderManager.java#L86](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L86)
    - 物流落库在 [LogisticsManager.java#L16](/xa-logistics-service/src/main/java/com/alibaba/cloud/youxia/manager/LogisticsManager.java#L16)
    - SQL 在 [LogisticsMapper.xml#L14](/xa-logistics-service/src/main/resources/mapper/LogisticsMapper.xml#L14)

4. 如果都成功，再更新订单状态
    - [OrderManager.java#L89](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L89)
    - SQL 在 [OrderMapper.xml#L22](/xa-order-service/src/main/resources/mapper/OrderMapper.xml#L22)

涉及的表是：

- [spring_cloud_alibaba_practice.sql#L301](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L301) `at_order`
- [spring_cloud_alibaba_practice.sql#L327](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L327) `at_warehouse`
- [spring_cloud_alibaba_practice.sql#L287](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L287) `at_logistics`

**XA 模式在这个项目里是怎么跑起来的**

你可以把它理解成：

- `order-service` 是 TM，也是一个 RM
- `warehouse-service` 和 `logistics-service` 是 RM
- `seata-server` 是 TC

执行到 [OrderManager.java#L78](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L78) 的 `@GlobalTransactional` 时，Seata 会先向 TC 申请一个全局事务 XID。

接着这个 XID 会通过 Dubbo 调用透传到仓储和物流服务。因为三个服务里的数据库访问都走 `DataSourceProxyXA`，所以每个服务在执行本地 SQL 时，都会把自己作为一个 XA 分支事务注册到 TC。

和 AT 最大的不同在这里：

- AT：本地事务先提交，靠 `undo_log` 做补偿回滚
- XA：本地事务不会立刻真正提交，而是先进入 prepare 状态，等 TC 最终通知 commit 或 rollback

**XA 两阶段提交流程**

可以拆成两个阶段。

**第一阶段：Prepare**

订单服务开始全局事务后：

1. `order-service` 执行订单插入
2. `warehouse-service` 执行仓储插入
3. `logistics-service` 执行物流插入
4. `order-service` 再执行订单状态更新

每个分支在本地并不是“直接提交完成”，而是进入 XA prepare。底层上，数据库会把事务改动持久化到可恢复状态，但还不对外算最终提交，并且通常会继续持有相关锁，等待第二阶段决定。

也就是说，一阶段结束后，三个分支都处于：

- 已执行本地 SQL
- 已准备好提交
- 但还没最终提交
- 正在等 TC 发最终指令

**第二阶段：Commit / Rollback**

如果所有分支一阶段都成功：

- TM 通知 TC 全局提交
- TC 再通知每个 RM 执行 XA commit
- 三个库真正提交完成

如果任一分支失败，或者 TM 抛异常：

- TM 通知 TC 全局回滚
- TC 通知每个 RM 执行 XA rollback
- 各数据库撤销本地未决事务

所以 XA 的回滚不依赖 `undo_log`，而是依赖数据库原生 XA 事务能力。仓库里的 [spring_cloud_alibaba_practice.sql#L346](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L346) `undo_log` 表是给 AT 模式准备的，不是 XA 的核心依赖。

**为什么说 XA 更“原生”**

AT 的回滚是“补偿式”的：

- 先记 before image / after image
- 再用反向 SQL 恢复

XA 的回滚是“数据库自己撤销未提交事务”的：

- prepare 之前本地事务没有真正完成最终提交
- rollback 时数据库直接撤销这个 XA 分支

所以 XA 的一致性通常更强、更接近传统 2PC，但代价也更明显：

- 一阶段到二阶段之间要持有数据库资源和锁
- 性能比 AT 更重
- 高并发下更容易锁等待、阻塞
- 对数据库 XA 能力依赖更强

**这个项目的完整时序**

```mermaid
sequenceDiagram
    participant Client as "Client"
    participant TM as "xa-order-service (TM/RM)"
    participant TC as "Seata TC"
    participant WH as "xa-warehouse-service (RM)"
    participant LG as "xa-logistics-service (RM)"
    participant DB1 as "DB at_order"
    participant DB2 as "DB at_warehouse"
    participant DB3 as "DB at_logistics"

    Client->>TM: /order/placeOrder
    TM->>TC: begin global transaction
    TC-->>TM: XID

    TM->>DB1: branch 1 execute SQL
    Note over TM,DB1: XA branch start/end/prepare

    TM->>WH: Dubbo notifyWarehouse(XID)
    WH->>DB2: branch 2 execute SQL
    Note over WH,DB2: XA branch start/end/prepare

    TM->>LG: Dubbo notifyLogistics(XID)
    LG->>DB3: branch 3 execute SQL
    Note over LG,DB3: XA branch start/end/prepare

    TM->>DB1: update order status
    Note over TM,DB1: prepare final local branch state

    alt all branches prepared successfully
        TM->>TC: global commit
        TC-->>TM: commit branch 1
        TC-->>WH: commit branch 2
        TC-->>LG: commit branch 3
    else any branch fails or exception thrown
        TM->>TC: global rollback
        TC-->>TM: rollback branch 1
        TC-->>WH: rollback branch 2
        TC-->>LG: rollback branch 3
    end
```

**这个 XA 示例里要特别注意的两个实现问题**

第一，它和前面的 AT 示例一样，也有“失败不一定回滚”的问题。

[OrderManager.java#L96](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L96) 这里在条件不满足时直接 `return true;`，这很明显不合理。并且整个 `placeOrder()` 过程如果仓储或物流返回失败码，也没有抛异常。

所以按现在代码，XA 全局回滚也同样依赖“抛异常”触发；只返回状态码，不会自动让 `@GlobalTransactional` 回滚。

第二，`updataOrderStatus()` 里和 AT 示例一样，没有设置 `gmtModified`，但 SQL 更新了这个字段：

- 代码：[OrderManager.java#L70](/xa-order-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L70)
- SQL：[OrderMapper.xml#L22](/xa-order-service/src/main/resources/mapper/OrderMapper.xml#L22)

这会把更新时间写成空。

**和 AT 的核心差别，你可以这样记**

- AT：适合普通关系型数据库 SQL 场景，性能更轻，靠 `undo_log` 补偿回滚
- XA：强一致性更直观，靠数据库原生两阶段提交，但锁更重、吞吐更差
- AT：一阶段本地事务就提交了
- XA：一阶段只是 prepare，还没最终 commit
- AT：需要 `undo_log`
- XA：通常不依赖 `undo_log` 完成回滚
