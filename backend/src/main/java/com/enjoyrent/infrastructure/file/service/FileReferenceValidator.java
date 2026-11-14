package com.enjoyrent.infrastructure.file.service;

import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.model.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** 业务材料引用校验器，负责确认文件归属、用途、可见性及就绪状态。供房东申请与房源审核复用，管理员审核也不能绕过材料归属检查。 */
@Component
@RequiredArgsConstructor
public class FileReferenceValidator {
    private final FileObjectMapper files;

    /** 检查文件归属于指定申请人且符合业务用途，错误时不暴露其他用户材料信息。 */
    public void require(Long id, long ownerId, FilePurpose purpose) {
        FileObject file = id == null || id <= 0 ? null : files.selectById(id);
        if (file == null || !Long.valueOf(ownerId).equals(file.getUploaderUserId())
                || !purpose.name().equals(file.getPurpose())
                || !purpose.visibility().name().equals(file.getVisibility())
                || !FileStatus.READY.name().equals(file.getStatus())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "材料不存在、用途不符或不可使用");
        }
    }
}
