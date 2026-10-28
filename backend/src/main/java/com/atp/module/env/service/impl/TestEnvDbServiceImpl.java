package com.atp.module.env.service.impl;

import com.atp.module.env.dto.DbConfigItem;
import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.mapper.TestEnvDbMapper;
import com.atp.module.env.service.TestEnvDbService;
import com.atp.module.env.vo.DbConfigInfo;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 环境数据库配置服务实现
 */
@Service
@Slf4j
public class TestEnvDbServiceImpl extends ServiceImpl<TestEnvDbMapper, TestEnvDb> implements TestEnvDbService {

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveForEnv(Long envId, List<DbConfigItem> items) {
        // 先物理删除该环境旧配置（本表以 id 为主键、按 id 全量替换），再插入最新一批（沿用前端 id 保证步骤引用不断）
        lambdaUpdate().eq(TestEnvDb::getEnvId, envId).remove();
        if (items == null || items.isEmpty()) {
            return;
        }
        for (DbConfigItem it : items) {
            TestEnvDb db = new TestEnvDb();
            String id = StringUtils.hasText(it.getId()) ? it.getId() : genId();
            db.setId(id);
            db.setEnvId(envId);
            db.setName(it.getName());
            db.setDbType(it.getDbType() == null ? "mysql" : it.getDbType());
            db.setHost(it.getHost());
            db.setPort(it.getPort());
            db.setDbName(it.getDbName());
            db.setUsername(it.getUsername());
            db.setPassword(it.getPassword());
            save(db);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void removeByEnvId(Long envId) {
        lambdaUpdate().eq(TestEnvDb::getEnvId, envId).remove();
    }

    @Override
    public List<DbConfigInfo> listByProject(Long projectId, Long envId) {
        return baseMapper.selectByProject(projectId, envId);
    }

    private String genId() {
        return "db_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
