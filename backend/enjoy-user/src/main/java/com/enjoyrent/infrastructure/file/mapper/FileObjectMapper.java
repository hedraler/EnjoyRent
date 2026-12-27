package com.enjoyrent.infrastructure.file.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.enjoyrent.infrastructure.file.model.FileObject;
import org.apache.ibatis.annotations.*;

/**
 * 文件元数据表file_object的数据访问接口，负责插入和查询FileObject记录，并执行上传状态的条件更新。
 * 为FileMetadataService提供PENDING转READY及失败标记等数据库操作，文件访问权限由FileService判断。
 */
@Mapper
public interface FileObjectMapper extends BaseMapper<FileObject> {
    /** 仅将仍在处理中的文件改为READY，并保存实际内容哈希；返回更新行数。 */
    @Update("UPDATE file_object SET status='READY', sha256=#{sha256} WHERE id=#{id} AND status='PENDING'")
    int markReady(@Param("id") Long id, @Param("sha256") String sha256);

    /** 上传流程失败时阻止对应记录继续被读取；允许修正提交结果不确定的READY状态。 */
    @Update("UPDATE file_object SET status='FAILED' WHERE id=#{id} AND status IN ('PENDING','READY')")
    int markFailed(@Param("id") Long id);
}
