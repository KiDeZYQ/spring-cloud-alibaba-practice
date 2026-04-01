package com.alibaba.cloud.youxia.mapper;

import com.alibaba.cloud.youxia.pojo.TccFenceLogDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

@Repository
@Mapper
public interface TccFenceLogMapper {
    TccFenceLogDO findByXidAndActionName(@Param("xid") String xid, @Param("actionName") String actionName);

    int insert(@Param("log") TccFenceLogDO log);

    int updateStatus(@Param("xid") String xid,
                     @Param("actionName") String actionName,
                     @Param("fromStatus") Integer fromStatus,
                     @Param("toStatus") Integer toStatus);
}
