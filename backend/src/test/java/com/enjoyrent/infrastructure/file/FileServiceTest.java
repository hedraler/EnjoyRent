package com.enjoyrent.infrastructure.file;

import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.*;
import com.enjoyrent.infrastructure.file.storage.FileStorage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 文件业务服务的单元测试，负责验证上传归属、公开与私有读取权限、非就绪状态拒绝和上传失败补偿。
 * 使用真实图片校验器以及模拟的元数据和存储组件，检查调用顺序和数据库状态不确定时的保留策略，不启动后端或中间件。
 */
@ExtendWith(MockitoExtension.class)
class FileServiceTest {
    @Mock FileMetadataService metadata;
    @Mock FileStorage storage;
    private FileService service;
    private final FileActor owner = new FileActor(42L, false);

    /** 使用真实图片校验器和模拟元数据、存储组件构建服务。 */
    @BeforeEach
    void setup() {
        var validator = new ImageUploadValidator(new FileStorageProperties(Path.of("unused"), 2048, 20, 20, 400));
        service = new FileService(validator, metadata, storage);
    }

    /** 验证上传者取自认证身份，用途强制私有，磁盘键使用随机UUID而非原始文件名。 */
    @Test
    void uploadDerivesOwnershipAndVisibilityOnServer() throws Exception {
        AtomicReference<String> initial = new AtomicReference<>();
        doAnswer(call -> { FileObject file = call.getArgument(0); initial.set(file.getStatus()); file.setId(7L); return null; })
                .when(metadata).createPending(any());
        var result = service.upload(image(), FilePurpose.OWNER_IDENTITY, owner);
        assertThat(initial.get()).isEqualTo("PENDING");
        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.visibility()).isEqualTo("PRIVATE");
        assertThat(result.contentUrl()).isEqualTo("/api/files/7/content");
        var record = ArgumentCaptor.forClass(FileObject.class);
        verify(metadata).createPending(record.capture());
        assertThat(record.getValue().getUploaderUserId()).isEqualTo(42L);
        assertThat(record.getValue().getStorageKey()).startsWith("private/").doesNotContain("proof");
        verify(metadata).ready(eq(7L), matches("[0-9a-f]{64}"));
    }

    /** 验证私有文件仅上传者或管理员可读取，其他用户及匿名请求均得到404。 */
    @Test
    void privateContentChecksOwnerAndAdmin() throws Exception {
        FileObject file = ready("PRIVATE");
        when(metadata.find(7L)).thenReturn(file);
        when(storage.load("key")).thenReturn(new ByteArrayResource(new byte[]{1, 2, 3}));
        assertThat(service.content(7L, owner).size()).isEqualTo(3);
        assertThat(service.content(7L, new FileActor(99L, true)).size()).isEqualTo(3);
        assertStatus(404, () -> service.content(7L, new FileActor(99L, false)));
        assertStatus(404, () -> service.content(7L, null));
    }

    /** 验证公开图片内容可以匿名读取，但上传记录元数据仍限定上传者或管理员。 */
    @Test
    void publicContentDoesNotExposeOtherUsersMetadata() throws Exception {
        when(metadata.find(7L)).thenReturn(ready("PUBLIC"));
        when(storage.load("key")).thenReturn(new ByteArrayResource(new byte[]{1, 2, 3}));
        assertThat(service.content(7L, null).publiclyReadable()).isTrue();
        assertStatus(404, () -> service.info(7L, new FileActor(99L, false)));
        assertThat(service.info(7L, owner).id()).isEqualTo(7L);
    }

    /** 验证PENDING、FAILED、DELETED以及不存在的文件均不能被引用或读取。 */
    @Test
    void nonReadyObjectsRemainUnreadable() {
        for (String status : new String[]{"PENDING", "FAILED", "DELETED"}) {
            FileObject file = ready("PRIVATE"); file.setStatus(status);
            when(metadata.find(7L)).thenReturn(file);
            assertStatus(404, () -> service.info(7L, owner));
            assertStatus(404, () -> service.content(7L, owner));
        }
        when(metadata.find(7L)).thenReturn(null);
        assertStatus(404, () -> service.info(7L, owner));
    }

    /** 验证READY提交失败时先提交FAILED，再删除本次实际写入的二进制文件。 */
    @Test
    void failedMetadataCompletionCompensatesStoredFile() throws Exception {
        pendingId();
        doThrow(new DataAccessResourceFailureException("commit uncertain")).when(metadata).ready(eq(7L), anyString());
        when(metadata.failed(7L)).thenReturn(true);
        assertStatus(503, () -> service.upload(image(), FilePurpose.OWNER_IDENTITY, owner));
        var ordered = inOrder(metadata, storage);
        ordered.verify(metadata).createPending(any());
        ordered.verify(storage).put(anyString(), any());
        ordered.verify(metadata).ready(eq(7L), anyString());
        ordered.verify(metadata).failed(7L);
        ordered.verify(storage).delete(anyString());
    }

    /** 验证失败状态也无法确认提交时保留磁盘内容，避免已提交的READY记录指向被删文件。 */
    @Test
    void uncertainDatabaseStateDoesNotDeletePossiblyCommittedContent() throws Exception {
        pendingId();
        doThrow(new DataAccessResourceFailureException("database down")).when(metadata).ready(eq(7L), anyString());
        when(metadata.failed(7L)).thenThrow(new DataAccessResourceFailureException("database down"));
        assertStatus(503, () -> service.upload(image(), FilePurpose.OWNER_IDENTITY, owner));
        verify(storage, never()).delete(anyString());
    }

    /** 验证写入失败且未确认创建对象时，服务不会删除可能原已存在的存储对象。 */
    @Test
    void storageFailureDoesNotDeleteUnownedObject() throws Exception {
        pendingId();
        doThrow(new IOException("create failed")).when(storage).put(anyString(), any());
        when(metadata.failed(7L)).thenReturn(true);
        assertStatus(503, () -> service.upload(image(), FilePurpose.OWNER_IDENTITY, owner));
        verify(storage, never()).delete(anyString());
    }

    /** 验证匿名上传及非法文件ID在访问存储前被拒绝。 */
    @Test
    void rejectsAnonymousUploadsAndInvalidIds() {
        assertStatus(401, () -> service.upload(null, FilePurpose.OWNER_IDENTITY, null));
        assertStatus(400, () -> service.info(0L, owner));
        verifyNoInteractions(storage, metadata);
    }

    /** 为上传测试模拟数据库自增ID回填。 */
    private void pendingId() {
        doAnswer(call -> { ((FileObject) call.getArgument(0)).setId(7L); return null; }).when(metadata).createPending(any());
    }

    /** 构造可读取元数据，不含任何真实个人材料。 */
    private FileObject ready(String visibility) {
        FileObject file = new FileObject();
        file.setId(7L); file.setUploaderUserId(42L); file.setStorageKey("key");
        file.setStatus("READY"); file.setVisibility(visibility); file.setPurpose("OWNER_IDENTITY");
        file.setOriginalFilename("proof.png"); file.setMediaType("image/png"); file.setSizeBytes(3L);
        return file;
    }

    /** 生成用于上传的虚构PNG。 */
    private MockMultipartFile image() throws Exception {
        return new MockMultipartFile("file", "proof.png", "image/png", FileTestImages.image("png", 2, 2));
    }

    /** 检查服务拒绝的HTTP状态。 */
    private void assertStatus(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(ResponseStatusException.class,
                exception -> assertThat(exception.getStatusCode().value()).isEqualTo(status));
    }
}
