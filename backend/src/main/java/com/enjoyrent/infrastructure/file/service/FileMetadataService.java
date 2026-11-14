package com.enjoyrent.infrastructure.file.service;

import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.model.FileObject;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 文件元数据业务组件，负责查询文件记录，以及创建PENDING、更新READY和标记FAILED状态。
 * 通过FileObjectMapper访问数据库，为状态写入建立REQUIRES_NEW独立短事务，供FileService在磁盘操作前后调用，避免文件写入占用数据库事务。
 * 本类不承担内容存储或访问权限判断。
 */
@Service
@RequiredArgsConstructor
public class FileMetadataService {
    private final FileObjectMapper mapper;

    /** 提交PENDING元数据并回填ID，只有成功提交后上传服务才写入二进制文件。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void createPending(FileObject file) {
        if (mapper.insert(file) != 1 || file.getId() == null) throw new IllegalStateException("文件记录创建失败");
    }

    /** 只有仍处于PENDING状态的文件可提交为READY，提交完成后才允许读取。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void ready(Long id, String sha256) {
        if (mapper.markReady(id, sha256) != 1) throw new IllegalStateException("文件状态已变化！请检查文件状态有误！");
    }

    /** 将本次上传设为不可读状态；返回是否确实完成了状态更新。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failed(Long id) {
        return mapper.markFailed(id) == 1;
    }

    /** 查询元数据，具体读取权限由FileService判断。 */
    public FileObject find(Long id) { return mapper.selectById(id); }
}
