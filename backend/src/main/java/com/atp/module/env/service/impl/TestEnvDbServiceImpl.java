package com.atp.module.env.service.impl;

import com.atp.common.util.DbPasswordCrypto;
import com.atp.module.env.dto.DbConfigItem;
import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.mapper.TestEnvDbMapper;
import com.atp.module.env.service.TestEnvDbService;
import com.atp.module.env.vo.DbConfigInfo;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 环境数据库配置服务实现
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TestEnvDbServiceImpl extends ServiceImpl<TestEnvDbMapper, TestEnvDb> implements TestEnvDbService {

    private final DbPasswordCrypto dbPasswordCrypto;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void saveForEnv(Long envId, List<DbConfigItem> items) {
        // 先缓存旧密文：列表接口已脱敏，前端编辑回填时 password 为空表示「不修改密码」
        Map<String, String> oldPasswords = new HashMap<>();
        for (TestEnvDb old : lambdaQuery().eq(TestEnvDb::getEnvId, envId).list()) {
            oldPasswords.put(old.getId(), old.getPassword() == null ? "" : old.getPassword());
        }

        // 物理删除该环境旧配置（本表以 id 为主键、按 id 全量替换），再插入最新一批，
        // 沿用前端 id 保证用例/组件步骤里的 dbConfigId 引用不断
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
            // 密码 AES 加密落库；留空则沿用旧密文（新配置留空即不设密码）
            db.setPassword(StringUtils.hasText(it.getPassword())
                    ? dbPasswordCrypto.encrypt(it.getPassword())
                    : oldPasswords.getOrDefault(id, ""));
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
        // selectByProject 已不返回密码明文，仅返回 hasPassword 标记
        return baseMapper.selectByProject(projectId, envId);
    }

    private String genId() {
        return "db_" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
