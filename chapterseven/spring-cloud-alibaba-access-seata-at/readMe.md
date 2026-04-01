这个项目的 AT 模式实现，核心上是“三件套”：

1. 在发起方 `trade` 服务上用 `@GlobalTransactional` 开启全局事务
2. 三个服务都把业务数据源包装成 `Seata DataSourceProxy`
3. 远程调用走 Dubbo，XID 会随 RPC 上下文向下传播，让 `account`、`storage` 也加入同一个全局事务

**先看它是怎么实现 AT 模式的**

事务入口在 [OrderManager.java](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L51)：

- [OrderManager.java#L51](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L51) `@GlobalTransactional(name = "buy-good", rollbackFor = Exception.class)`
- [OrderManager.java#L52](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L52) 开始 `buy(...)`
- [OrderManager.java#L55](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L55) 本地插入订单
- [OrderManager.java#L56](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L56) 调账户服务扣款
- [OrderManager.java#L57](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L57) 调库存服务扣库存
- [OrderManager.java#L59](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L59) 成功后更新订单状态

Dubbo 远程引用也很明确，在 [OrderManager.java#L45](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L45) 和 [OrderManager.java#L48](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L48)：

- `AtAccountService`
- `AtStorageService`

对应提供者分别是：

- [AtAccountServiceImpl.java#L9](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-account-service/src/main/java/com/alibaba/cloud/youxia/service/impl/AtAccountServiceImpl.java#L9)
- [AtStorageServiceImpl.java#L9](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-storage-service/src/main/java/com/alibaba/cloud/youxia/service/impl/AtStorageServiceImpl.java#L9)

实际 SQL 是：

- 订单插入 [OrderMapper.xml#L18](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/mapper/OrderMapper.xml#L18)
- 订单状态更新 [OrderMapper.xml#L23](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/mapper/OrderMapper.xml#L23)
- 账户扣款 [AccountMapper.xml#L5](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-account-service/src/main/resources/mapper/AccountMapper.xml#L5)
- 库存扣减 [StorageMapper.xml#L5](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-storage-service/src/main/resources/mapper/StorageMapper.xml#L5)

**AT 模式最关键的接入点，是数据源代理**

三个服务都有同样的配置类，比如 [DataSourceProxyConfig.java](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java)：

- [DataSourceProxyConfig.java#L31](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L31) 先创建原始 `DruidDataSource`
- [DataSourceProxyConfig.java#L37](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L37) 再包装成 `DataSourceProxy`
- [DataSourceProxyConfig.java#L43](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L43) MyBatis `SqlSessionFactory` 绑定的是代理后的数据源
- [DataSourceProxyConfig.java#L45](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L45) `sqlSessionFactoryBean.setDataSource(dataSourceProxy)`

同时配置里关闭了 Seata 自动代理，改为手工代理：

- [bootstrap.yaml#L65](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L65)
- [at-account bootstrap.yaml#L59](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-account-service/src/main/resources/bootstrap.yaml#L59)
- [at-storage bootstrap.yaml#L65](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-storage-service/src/main/resources/bootstrap.yaml#L65)

也就是：

- `seata.enable-auto-data-source-proxy: false`

这说明作者是“显式 DataSourceProxy 接入”，不是靠 starter 自动包。

**Seata 相关配置是怎么串起来的**

三个服务都在 `bootstrap.yaml` 里声明了：

- Seata 注册中心是 Nacos
- Seata 配置中心也是 Nacos
- 每个服务有自己的 `tx-service-group`

例如 trade 服务：

- [bootstrap.yaml#L53](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L53) `seata.registry.type: nacos`
- [bootstrap.yaml#L63](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L63) `tx-service-group`
- [bootstrap.yaml#L66](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L66) `application-id`

三个组分别是：

- `at-trade-service-tx-group`
- `at-account-service-tx-group`
- `at-storage-service-tx-group`

这里有一个推断点我说明一下：代码里只声明了 `tx-service-group`，但没有本地写 `service.vgroupMapping.xxx=default`。因为它启用了 `seata.config.type: nacos`，所以这些事务组到 TC 集群的映射，大概率是放在 Nacos 配置中心里统一维护的，而不是写在本地文件里。

依赖方面，根工程版本也能确认：

- [pom.xml](/D:/project/java/spring-cloud-alibaba-practice-master/pom.xml) 里是 `spring-cloud-alibaba 2.2.5.RELEASE`
- 同一个文件里 `seata.version` 是 `1.4.1`

**这个项目里的完整执行链路**

用户请求从 [TradeController.java#L19](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/controller/TradeController.java#L19) 进入 `/order/buy`，然后：

1. `trade` 服务执行 `buy()`，`@GlobalTransactional` 先向 TC 申请一个全局事务 XID。
2. Seata 把这个 XID 绑定到当前线程上下文。
3. `trade` 本地执行 `insert at_order`，因为走的是 `DataSourceProxy`，Seata 会拦截 SQL。
4. 调 Dubbo 账户服务时，XID 通过 RPC 上下文透传到 `account` 服务。
5. `account` 服务执行 `update at_account ...`
6. 调 Dubbo 库存服务时，XID 继续透传到 `storage` 服务。
7. `storage` 服务执行 `update at_storage ...`
8. 回到 `trade` 服务再执行 `update at_order ... order_status=1`
9. 全部成功则 TM 通知 TC 全局提交；任一分支异常则通知全局回滚。

**AT 模式底层到底做了什么**

AT 的本质不是“业务代码补偿”，而是“代理数据源 + undo log + 全局锁”。

当某个服务在全局事务中执行一条更新 SQL 时，Seata 大致会做这些事：

1. 识别当前线程里有 XID，说明这条 SQL 属于某个全局事务。
2. 在执行真正更新前，先查出受影响行的“前镜像”。
3. 执行业务 SQL。
4. 再查一次更新后的“后镜像”。
5. 把前镜像、后镜像、SQL 元数据等写入 `undo_log`。
6. 向 TC 注册一个分支事务，记录这个分支属于哪个 XID。
7. 提交本地事务，但全局事务还没最终结束。

如果全局提交：

- TC 通知各 RM 分支提交
- AT 提交通常很轻，主要是异步删除 `undo_log`，不需要再做业务 SQL

如果全局回滚：

- TC 通知各 RM 回滚分支
- RM 从 `undo_log` 拿到 before image
- 生成反向补偿 SQL，把数据恢复回去
- 还会做脏写校验，避免把别人后来改过的数据强行覆盖回去

所以 AT 的关键优势是：

- 业务代码不用写补偿接口
- 不用 2PC 锁全程持有数据库连接
- 对传统关系型数据库侵入较小

代价是：

- 只适合基于本地 SQL 的场景
- 依赖 `undo_log`
- 大事务、高并发热点行会有全局锁竞争

**这个项目里和 AT 原理一一对应的代码点**

- TM：发起全局事务的是 [OrderManager.java#L51](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L51)
- RM：三个服务里凡是走 `DataSourceProxy` 的数据访问，都是 RM 参与者
- TC：不是项目代码的一部分，而是配置里的 `seata-server`
    - [bootstrap.yaml#L6](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L6)
- 分支事务注册依赖代理数据源：
    - [DataSourceProxyConfig.java#L38](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/config/DataSourceProxyConfig.java#L38)
- `undo_log` 表是外部前置条件，不在这个模块里建表，但仓库 SQL 里有：
    - [spring_cloud_alibaba_practice.sql#L346](/D:/project/java/spring-cloud-alibaba-practice-master/spring_cloud_alibaba_practice.sql#L346)

**这个示例里有两个很重要的实现注意点**

第一，这个示例里三个服务都连的是同一个库 `seata_server`：

- trade: [bootstrap.yaml#L37](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/resources/bootstrap.yaml#L37)
- account: [at-account bootstrap.yaml#L37](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-account-service/src/main/resources/bootstrap.yaml#L37)
- storage: [at-storage bootstrap.yaml#L37](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-storage-service/src/main/resources/bootstrap.yaml#L37)

这更像教学 demo。真实微服务里通常是不同服务各自独立库，每个业务库都需要自己的 `undo_log` 表。

第二，这个实现“只有抛异常才会触发全局回滚”，`false` 不会。

因为 [OrderManager.java#L51](/D:/project/java/spring-cloud-alibaba-practice-master/chapterseven/spring-cloud-alibaba-access-seata-at/at-trade-service/src/main/java/com/alibaba/cloud/youxia/manager/OrderManager.java#L51) 配的是 `rollbackFor = Exception.class`，但 `buy()` 里如果账户扣减失败、库存扣减失败，只是返回 `false`，没有抛异常。那结果可能是：

- 订单已插入
- 账户或库存某一步失败
- 全局事务仍然可能被正常提交，而不是回滚

也就是说，这个 demo 的“AT 能回滚”前提是失败路径得抛异常，而不是只返回布尔值。

如果你愿意，我下一步可以继续帮你做两件事中的一种：

1. 给你画一张这个项目的 Seata AT 时序图

```mermaid
sequenceDiagram
    participant Client as "Client"
    participant TM as "trade-service (TM/RM)"
    participant TC as "Seata TC"
    participant ACC as "account-service (RM)"
    participant STO as "storage-service (RM)"
    participant DB1 as "at_order + undo_log"
    participant DB2 as "at_account + undo_log"
    participant DB3 as "at_storage + undo_log"

    Client->>TM: GET /order/buy
    TM->>TC: begin global transaction
    TC-->>TM: XID

    TM->>DB1: insert at_order
    Note over TM,DB1: DataSourceProxy records before/after image<br/>and branch undo_log

    TM->>ACC: Dubbo deductAccountBalance(XID)
    ACC->>DB2: update at_account
    Note over ACC,DB2: register branch + write undo_log

    TM->>STO: Dubbo deductInventory(XID)
    STO->>DB3: update at_storage
    Note over STO,DB3: register branch + write undo_log

    TM->>DB1: update at_order status=1

    alt all steps succeed
        TM->>TC: commit global transaction
        TC-->>TM: commit branches
        Note over DB1,DB3: async delete undo_log / finish branch
    else any step throws exception
        TM->>TC: rollback global transaction
        TC-->>ACC: rollback branch
        TC-->>STO: rollback branch
        TC-->>TM: rollback branch
        Note over DB1,DB3: restore data from undo_log
    end

```