package com.alibaba.cloud.youxia.action.impl;

import com.alibaba.cloud.youxia.action.OrderTccAction;
import com.alibaba.cloud.youxia.mapper.OrderMapper;
import com.alibaba.cloud.youxia.mapper.TccFenceLogMapper;
import com.alibaba.cloud.youxia.pojo.OrderDO;
import com.alibaba.cloud.youxia.pojo.TccFenceLogDO;
import io.seata.rm.tcc.api.BusinessActionContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.Date;

@Slf4j
@Component
public class OrderTccActionImpl implements OrderTccAction {
    private static final String ACTION_NAME = "orderTccAction";
    private static final int STATUS_TRIED = 1;
    private static final int STATUS_COMMITTED = 2;
    private static final int STATUS_ROLLED_BACK = 3;

    @Resource
    private OrderMapper orderMapper;
    @Resource
    private TccFenceLogMapper tccFenceLogMapper;

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean prepareCreateOrder(BusinessActionContext businessActionContext,
                                      String orderNo,
                                      Long userId,
                                      Long productId,
                                      Integer amount,
                                      BigDecimal money) {
        String xid = businessActionContext.getXid();
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog != null) {
            if (STATUS_ROLLED_BACK == fenceLog.getStatus()) {
                throw new IllegalStateException("tcc hanging detected for xid " + xid);
            }
            return true;
        }

        insertFenceLog(xid, STATUS_TRIED);
        orderMapper.save(new OrderDO(orderNo, userId, productId, amount, money, 0));
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean commit(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            return true;
        }
        if (STATUS_COMMITTED == fenceLog.getStatus() || STATUS_ROLLED_BACK == fenceLog.getStatus()) {
            return true;
        }

        String orderNo = businessActionContext.getActionContext("orderNo").toString();
        orderMapper.updateStatusByOrderNo(orderNo, 1);
        tccFenceLogMapper.updateStatus(xid, ACTION_NAME, STATUS_TRIED, STATUS_COMMITTED);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean rollback(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            insertFenceLog(xid, STATUS_ROLLED_BACK);
            return true;
        }
        if (STATUS_ROLLED_BACK == fenceLog.getStatus() || STATUS_COMMITTED == fenceLog.getStatus()) {
            return true;
        }

        String orderNo = businessActionContext.getActionContext("orderNo").toString();
        orderMapper.deleteByOrderNo(orderNo);
        tccFenceLogMapper.updateStatus(xid, ACTION_NAME, STATUS_TRIED, STATUS_ROLLED_BACK);
        return true;
    }

    private void insertFenceLog(String xid, int status) {
        TccFenceLogDO log = new TccFenceLogDO();
        Date now = new Date();
        log.setXid(xid);
        log.setActionName(ACTION_NAME);
        log.setStatus(status);
        log.setGmtCreate(now);
        log.setGmtModified(now);
        tccFenceLogMapper.insert(log);
    }
}
