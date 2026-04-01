package com.alibaba.cloud.youxia.action.impl;

import com.alibaba.cloud.youxia.action.AccountTccAction;
import com.alibaba.cloud.youxia.mapper.AccountMapper;
import com.alibaba.cloud.youxia.mapper.TccFenceLogMapper;
import com.alibaba.cloud.youxia.pojo.AccountDO;
import com.alibaba.cloud.youxia.pojo.TccFenceLogDO;
import io.seata.rm.tcc.api.BusinessActionContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.Date;

@Service
@Slf4j
public class AccountTccActionImpl implements AccountTccAction {
    private static final String ACTION_NAME = "accountTccAction";
    private static final int STATUS_TRIED = 1;
    private static final int STATUS_COMMITTED = 2;
    private static final int STATUS_ROLLED_BACK = 3;

    @Resource
    private AccountMapper accountMapper;
    @Resource
    private TccFenceLogMapper tccFenceLogMapper;

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean prepareDecreaseMoney(BusinessActionContext businessActionContext, Long userId, BigDecimal money) {
        String xid = businessActionContext.getXid();
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog != null) {
            if (STATUS_ROLLED_BACK == fenceLog.getStatus()) {
                throw new IllegalStateException("tcc hanging detected for xid " + xid);
            }
            return true;
        }

        log.info("lock account amount in try phase, userId={}, money={}", userId, money);
        AccountDO account = accountMapper.findOneByUserId(userId);
        if (account.getResidue().compareTo(money) < 0) {
            throw new RuntimeException("account residue is not enough");
        }

        insertFenceLog(xid, STATUS_TRIED);
        accountMapper.updateFrozen(userId, account.getResidue().subtract(money), account.getFrozen().add(money));
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean commit(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        long userId = Long.parseLong(businessActionContext.getActionContext("userId").toString());
        BigDecimal money = new BigDecimal(businessActionContext.getActionContext("money").toString());
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            return true;
        }
        if (STATUS_COMMITTED == fenceLog.getStatus() || STATUS_ROLLED_BACK == fenceLog.getStatus()) {
            return true;
        }

        log.info("commit account amount, userId={}, money={}", userId, money);
        accountMapper.updateFrozenToUsed(userId, money);
        tccFenceLogMapper.updateStatus(xid, ACTION_NAME, STATUS_TRIED, STATUS_COMMITTED);
        return true;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean rollback(BusinessActionContext businessActionContext) {
        String xid = businessActionContext.getXid();
        long userId = Long.parseLong(businessActionContext.getActionContext("userId").toString());
        BigDecimal money = new BigDecimal(businessActionContext.getActionContext("money").toString());
        TccFenceLogDO fenceLog = tccFenceLogMapper.findByXidAndActionName(xid, ACTION_NAME);
        if (fenceLog == null) {
            insertFenceLog(xid, STATUS_ROLLED_BACK);
            return true;
        }
        if (STATUS_ROLLED_BACK == fenceLog.getStatus() || STATUS_COMMITTED == fenceLog.getStatus()) {
            return true;
        }

        log.info("rollback account amount, userId={}, money={}", userId, money);
        accountMapper.updateFrozenToResidue(userId, money);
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
