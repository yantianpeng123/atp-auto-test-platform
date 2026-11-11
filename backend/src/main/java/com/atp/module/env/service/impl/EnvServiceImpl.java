package com.atp.module.env.service.impl;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.common.util.DbPasswordCrypto;
import com.atp.module.env.dto.DbConnectionTestRequest;
import com.atp.module.env.dto.EnvCreateRequest;
import com.atp.module.env.dto.EnvUpdateRequest;
import com.atp.module.env.entity.TestEnv;
import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.mapper.TestEnvMapper;
import com.atp.module.env.service.EnvService;
import com.atp.module.env.service.TestEnvDbService;
import com.atp.module.env.vo.DbConfigInfo;
import com.atp.module.env.vo.EnvVO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.sql.DriverManager;
import java.util.List;

/**
 * 测试环境服务实现
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EnvServiceImpl extends ServiceImpl<TestEnvMapper, TestEnv> implements EnvService {

    private final ObjectMapper objectMapper;

    private final TestEnvDbService testEnvDbService;

    private final DbPasswordCrypto dbPasswordCrypto;

    @Override
    public IPage<EnvVO> selectEnvPage(long page, long size, Long projectId, String name) {
        LambdaQueryWrapper<TestEnv> wrapper = new LambdaQueryWrapper<TestEnv>()
                .eq(projectId != null, TestEnv::getProjectId, projectId)
                .like(StringUtils.hasText(name), TestEnv::getName, name)
                .orderByDesc(TestEnv::getUpdateTime);

        IPage<TestEnv> entityPage = baseMapper.selectPage(new Page<>(page, size), wrapper);

        Page<EnvVO> voPage = new Page<>(entityPage.getCurrent(), entityPage.getSize(), entityPage.getTotal());
        List<EnvVO> records = entityPage.getRecords().stream().map(this::toVO).toList();
        voPage.setRecords(records);
        return voPage;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void createEnv(EnvCreateRequest request) {
        checkNameUnique(request.getProjectId(), request.getName(), null);

        TestEnv env = new TestEnv();
        env.setProjectId(request.getProjectId());
        env.setName(request.getName().trim());
        env.setBaseUrl(trimToNull(request.getBaseUrl()));
        env.setHeaders(normalizeJson(request.getHeaders(), "全局请求头"));
        save(env);
        // 数据库配置落到独立表 tb_test_env_db（先删后插，沿用前端 id 保证步骤引用不断）
        testEnvDbService.saveForEnv(env.getId(), request.getDatabases());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateEnv(EnvUpdateRequest request) {
        TestEnv env = getById(request.getId());
        if (env == null) {
            throw new BizException(ResultCode.ENV_NOT_FOUND);
        }
        checkNameUnique(env.getProjectId(), request.getName(), request.getId());

        env.setName(request.getName().trim());
        env.setBaseUrl(trimToNull(request.getBaseUrl()));
        env.setHeaders(normalizeJson(request.getHeaders(), "全局请求头"));
        updateById(env);
        // databases 为 null 表示本次不调整库配置（保留原值）；传空数组则表示清空
        if (request.getDatabases() != null) {
            testEnvDbService.saveForEnv(env.getId(), request.getDatabases());
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteEnv(Long id) {
        TestEnv env = getById(id);
        if (env == null) {
            throw new BizException(ResultCode.ENV_NOT_FOUND);
        }
        testEnvDbService.removeByEnvId(id);
        removeById(id);
    }

    @Override
    public boolean testDbConnection(DbConnectionTestRequest request) {
        String password = request.getPassword();
        // 列表接口不返回密码，编辑时前端密码框为空 → 按配置 id 取回已存密文并解密
        if (!StringUtils.hasText(password) && StringUtils.hasText(request.getId())) {
            TestEnvDb saved = testEnvDbService.getById(request.getId());
            if (saved != null) {
                password = dbPasswordCrypto.decrypt(saved.getPassword());
            }
        }
        if (!StringUtils.hasText(password)) {
            throw new BizException(ResultCode.BAD_REQUEST, "请填写数据库密码");
        }

        // 仅支持 MySQL；超时 5s，避免测试时长时间阻塞
        String url = String.format(
                "jdbc:mysql://%s:%d/%s?useSSL=false&serverTimezone=Asia/Shanghai"
                        + "&connectTimeout=5000&socketTimeout=5000&allowPublicKeyRetrieval=true",
                request.getHost(), request.getPort(), request.getDbName());
        try (java.sql.Connection conn = DriverManager.getConnection(url, request.getUsername(), password)) {
            return conn != null && conn.isValid(3);
        } catch (Exception e) {
            log.warn("数据库连接测试失败 host={} port={} db={} : {}",
                    request.getHost(), request.getPort(), request.getDbName(), e.getMessage());
            return false;
        }
    }

    /** 同一项目下环境名称不可重复 */
    private void checkNameUnique(Long projectId, String name, Long excludeId) {
        long count = lambdaQuery()
                .eq(TestEnv::getProjectId, projectId)
                .eq(TestEnv::getName, name.trim())
                .ne(excludeId != null, TestEnv::getId, excludeId)
                .count();
        if (count > 0) {
            throw new BizException(ResultCode.ENV_NAME_EXISTS);
        }
    }

    /**
     * JSON 字段落库前校验，非法 JSON 直接拒绝，避免执行引擎读取时才炸
     */
    private String normalizeJson(String json, String fieldName) {
        if (!StringUtils.hasText(json)) {
            return null;
        }
        try {
            objectMapper.readTree(json);
        } catch (Exception e) {
            throw new BizException(ResultCode.BAD_REQUEST, fieldName + "不是合法的 JSON");
        }
        return json.trim();
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    @Override
    public List<DbConfigInfo> listDbConfigs(Long projectId, Long envId) {
        return testEnvDbService.listByProject(projectId, envId);
    }

    private EnvVO toVO(TestEnv env) {
        return EnvVO.builder()
                .id(env.getId())
                .projectId(env.getProjectId())
                .name(env.getName())
                .baseUrl(env.getBaseUrl())
                .headers(env.getHeaders())
                .createTime(env.getCreateTime())
                .updateTime(env.getUpdateTime())
                .build();
    }
}
