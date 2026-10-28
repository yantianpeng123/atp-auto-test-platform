package com.atp.module.env.service;

import com.atp.module.env.dto.DbConfigItem;
import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.vo.DbConfigInfo;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.List;

/**
 * 环境数据库配置服务
 */
public interface TestEnvDbService extends IService<TestEnvDb> {

    /**
     * 保存某环境的全部数据库配置：先逻辑删除旧配置，再插入最新一批。
     * 沿用前端传入的 id，保证步骤里存储的 dbConfigId 引用不被破坏。
     */
    void saveForEnv(Long envId, List<DbConfigItem> items);

    /** 删除某环境的全部数据库配置（逻辑删除，随环境删除时级联调用） */
    void removeByEnvId(Long envId);

    /** 按项目（可选过滤到某环境）查询数据库配置列表，含环境名称 */
    List<DbConfigInfo> listByProject(Long projectId, Long envId);
}
