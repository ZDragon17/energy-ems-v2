package com.energy.system.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.energy.system.entity.SysOperationLog;
import com.energy.system.mapper.SysOperationLogMapper;
import com.energy.system.service.ISysOperationLogService;
import org.springframework.stereotype.Service;

/**
 * 操作日志服务实现。
 */
@Service
public class SysOperationLogServiceImpl
        extends ServiceImpl<SysOperationLogMapper, SysOperationLog>
        implements ISysOperationLogService {
}
