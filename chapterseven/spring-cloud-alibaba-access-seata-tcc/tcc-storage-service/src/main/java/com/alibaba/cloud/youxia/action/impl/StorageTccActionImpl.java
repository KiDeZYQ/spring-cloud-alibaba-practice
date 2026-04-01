package com.alibaba.cloud.youxia.action.impl;

import com.alibaba.cloud.youxia.action.StorageTccAction;
import com.alibaba.cloud.youxia.mapper.StorageMapper;
import com.alibaba.cloud.youxia.mapper.TccFenceLogMapper;
import com.alibaba.cloud.youxia.pojo.StorageDO;
import com.alibaba.cloud.youxia.pojo.TccFenceLogDO;
import io.seata.rm.tcc.api.BusinessActionContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.Date;

@Slf4j
@Component
public class StorageTccActionImpl implements StorageTccAction {
    private static final String ACTION_NAME = "storageTccAction";
    private static final int STATUS_TRIED = 1;
    private static final int STATUS_COMMITTED = 2;
    private static final int STATUS_ROLLED_BACK = 3;

    @Resource
    private StorageMapper storageMapper;
    @Resource
    private TccFenceLogMapper tccFenceLogMapper;

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean prepareDecreaseStorage(BusinessActionContext businessActionContext, Long productId, Integer count) {
        String xid = businessActionContext.getXid();
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog != null) {
            if (STATUS_ROLLED_BACK == fenceLog.getStatus()) {
                throw new IllegalStateException("tcc hanging detected for xid " + xid);
            }
            return true;
        }

        log.info("lock storage in try phase, productId={}, count={}", productId, count);
        StorageDO storage = storageMapper.findOneByProductId(productId);
        if (storage.getResidue() - count < 0) {
            throw new RuntimeException("storage is not enough");
        }

        insertFenceLog(xid, STATUS_TRIED);
        storageMapper.updateFrozen(productId, storage.getResidue() - count, storage.getFrozen() + count);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean commit(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        long productId = Long.parseLong(businessActionContext.getActionContext("productId").toString());
        int count = Integer.parseInt(businessActionContext.getActionContext("count").toString());
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            return true;
        }
        if (STATUS_COMMITTED == fenceLog.getStatus() || STATUS_ROLLED_BACK == fenceLog.getStatus()) {
            return true;
        }

        log.info("commit storage, productId={}, count={}", productId, count);
        storageMapper.updateFrozenToUsed(productId, count);
        tccFenceLogMapper.updateStatus(xid, ACTION_NAME, STATUS_TRIED, STATUS_COMMITTED);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean rollback(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        long productId = Long.parseLong(businessActionContext.getActionContext("productId").toString());
        int count = Integer.parseInt(businessActionContext.getActionContext("count").toString());
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            insertFenceLog(xid, STATUS_ROLLED_BACK);
            return true;
        }
        if (STATUS_ROLLED_BACK == fenceLog.getStatus() || STATUS_COMMITTED == fenceLog.getStatus()) {
            return true;
        }

        log.info("rollback storage, productId={}, count={}", productId, count);
        storageMapper.updateFrozenToResidue(productId, count);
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
