package com.alibaba.cloud.youxia.manager;

import com.alibaba.cloud.youxia.entity.OrderEntity;
import com.alibaba.cloud.youxia.mapper.OrderMapper;
import com.alibaba.cloud.youxia.service.AtAccountService;
import com.alibaba.cloud.youxia.service.AtStorageService;
import io.seata.spring.annotation.GlobalTransactional;
import org.apache.commons.lang3.RandomUtils;
import org.apache.dubbo.config.annotation.DubboReference;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.Date;

@Service
public class OrderManager {
    @Resource
    private OrderMapper orderMapper;

    @DubboReference(version = "1.0.0", group = "SEATA_GROUP")
    private AtAccountService atAccountService;

    @DubboReference(version = "1.0.0", group = "SEATA_GROUP")
    private AtStorageService atStorageService;

    public Result createOrder(Long userId, BigDecimal amount, Long goodId) {
        OrderEntity orderEntity = new OrderEntity();
        orderEntity.setOrderId(RandomUtils.nextLong());
        orderEntity.setId(RandomUtils.nextLong());
        orderEntity.setOrderAmount(amount);
        orderEntity.setOrderName("测试订单" + RandomUtils.nextInt());
        orderEntity.setGoodId(goodId);
        orderEntity.setUserId(userId);
        orderEntity.setIsDeleted(0);
        orderEntity.setGmtCreate(new Date());
        orderEntity.setGmtModified(new Date());
        Long result = orderMapper.createOrder(orderEntity);

        Result createResult = new Result();
        createResult.setResult(result > 0);
        createResult.setId(orderEntity.getId());
        return createResult;
    }

    public boolean updataOrderStatus(Long id, Integer orderStatus) {
        OrderEntity orderEntity = new OrderEntity();
        orderEntity.setId(id);
        orderEntity.setOrderStatus(orderStatus);
        orderEntity.setGmtModified(new Date());
        Integer result = orderMapper.updataOrderStatus(orderEntity);
        return result > 0;
    }

    @GlobalTransactional(name = "buy-good", rollbackFor = Exception.class)
    public boolean buy(Long userId, Long goodId, Long accountId, Integer num) {
        Result orderResult = createOrder(userId, new BigDecimal(100), goodId);
        if (!orderResult.isResult()) {
            throw new IllegalStateException("create order failed");
        }

        boolean accountResult = atAccountService.deductAccountBalance(userId, new BigDecimal(100), accountId);
        if (!accountResult) {
            throw new IllegalStateException("deduct account balance failed");
        }

        boolean storageResult = atStorageService.deductInventory(goodId, num);
        if (!storageResult) {
            throw new IllegalStateException("deduct inventory failed");
        }

        boolean updataOrderStatusResult = updataOrderStatus(orderResult.getId(), 1);
        if (!updataOrderStatusResult) {
            throw new IllegalStateException("update order status failed");
        }

        return true;
    }

    class Result {
        private Long id;
        private boolean result;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public boolean isResult() {
            return result;
        }

        public void setResult(boolean result) {
            this.result = result;
        }
    }
}
