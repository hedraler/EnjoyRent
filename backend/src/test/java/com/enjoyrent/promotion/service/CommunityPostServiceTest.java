package com.enjoyrent.promotion.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.infrastructure.file.service.FileReferenceValidator;
import com.enjoyrent.promotion.dto.PromotionContracts.PostInput;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.model.CommunityPostRecord;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;

/** 仅使用服务替身验证推广发布准入和展示图片顺序，不启动服务器或访问数据库。 */
class CommunityPostServiceTest {
    private final CommunityPostMapper mapper = mock(CommunityPostMapper.class);
    private final CooperationService cooperations = mock(CooperationService.class);
    private final PromotionContextService context = mock(PromotionContextService.class);
    private final PromotionEventService events = mock(PromotionEventService.class);
    private final FileReferenceValidator files = mock(FileReferenceValidator.class);
    private final CommunityPostService service = new CommunityPostService(
            mapper, cooperations, context, events, files, new ObjectMapper());
    private final BusinessActor creator = new BusinessActor(42, Set.of("ROLE_CREATOR"));

    /** 本人上传的图片优先，不混入房源图片且不覆盖原始JSON。 */
    @Test
    void prefersPostPhotosToPropertyPhotos() {
        var record = fixture("[11,12]");
        assertThat(service.detail(10).photoFileIds()).containsExactly(11L, 12L);
        assertThat(record.getPhotoIdsJson()).isEqualTo("[11,12]");
        verify(mapper, never()).insert(any());
    }

    /** 无图推广读取当前房源照片，返回所有照片供首页和详情共用。 */
    @Test
    void fallsBackToPropertyPhotosWithoutChangingOriginal() {
        var record = fixture("[]");
        assertThat(service.detail(10).photoFileIds()).containsExactly(21L, 22L);
        assertThat(record.getPhotoIdsJson()).isEqualTo("[]");
    }

    /** 同房多间按合作指定的单元取面积与租金，合并阅读状态后仍保留同一组数据。 */
    @Test
    void readsOnlyThePromotedUnitFromThePublicRevision() {
        fixture("[]");
        var unit = context.findUnit(30);
        unit.setSnapshotJson("""
                {"input":{"community":"春江里"},"units":[
                    {"id":29,"name":"朝北次卧","area":12,"monthlyRentFen":150000},
                    {"id":30,"name":"南向主卧","area":23.75,"monthlyRentFen":285050}]}
                """);
        var post = service.detail(10).withViews(true, true);
        assertThat(post.community()).isEqualTo("春江里");
        assertThat(post.unitName()).isEqualTo("南向主卧");
        assertThat(post.unitArea()).isEqualByComparingTo("23.75");
        assertThat(post.monthlyRentFen()).isEqualTo(285050L);
        unit.setPublished(false);
        var unpublished = service.detail(10);
        assertThat(unpublished.community()).isEmpty();
        assertThat(unpublished.unitName()).isEmpty();
        assertThat(unpublished.unitArea()).isNull();
    }

    /** 历史房源没有照片或出租对象缺失时，正常退化为文字帖。 */
    @Test
    void returnsTextPostWhenBothSourcesHaveNoPhotos() {
        fixture("[]");
        var unit = context.findUnit(30);
        unit.setSnapshotJson("{\"input\":{},\"units\":[]}");
        assertThat(service.detail(10).photoFileIds()).isEmpty();
        unit.setSnapshotJson("{\"input\":{\"photoFileIds\":[]},\"units\":[]}");
        assertThat(service.detail(10).photoFileIds()).isEmpty();
        when(context.findUnit(30)).thenReturn(null);
        assertThat(service.detail(10).photoFileIds()).isEmpty();
    }

    /** 不通过公开帖子展示待审核或已下架房源的兜底图片。 */
    @Test
    void doesNotBorrowUnpublishedOrUnapprovedPropertyPhotos() {
        fixture("[]");
        var unit = context.findUnit(30);
        unit.setPublished(false);
        assertThat(service.detail(10).photoFileIds()).isEmpty();
        unit.setPublished(true);
        unit.setStatus("PENDING");
        assertThat(service.detail(10).photoFileIds()).isEmpty();
    }

    /** 普通文字帖没有房源来源，不错误借用其他图片。 */
    @Test
    void ordinaryTextPostDoesNotQueryCooperation() {
        var record = fixture("[]");
        record.setCooperationId(null);
        clearInvocations(cooperations, context);
        assertThat(service.detail(10).photoFileIds()).isEmpty();
        verifyNoInteractions(cooperations, context);
    }

    /** 创作者入口要求角色和合作，不让调用方绕过前端选择限制。 */
    @Test
    void creatorPublishingRequiresRoleAndCooperation() {
        var input = new PostInput("推广标题", "正文", List.of(), null);
        assertStatus(403, () -> service.publishPromotion(input, new BusinessActor(42, Set.of("ROLE_TENANT"))));
        assertStatus(400, () -> service.publishPromotion(input, creator));
        verifyNoInteractions(mapper, cooperations, files, events);
    }

    /** 他人合作和已经失效的授权均不能用于创作者发布。 */
    @Test
    void rejectsForeignOrInactiveCooperation() {
        fixture("[]");
        var input = new PostInput("推广标题", "正文", List.of(), 20L);
        var cooperation = cooperations.require(20);
        cooperation.setCreatorUserId(99L);
        assertStatus(404, () -> service.publishPromotion(input, creator));
        cooperation.setCreatorUserId(42L);
        when(context.valid(eq(cooperation), any())).thenReturn(false);
        assertStatus(409, () -> service.publishPromotion(input, creator));
        verify(mapper, never()).insert(any());
    }

    /** 允许无图发布，原帖保存空图片列表，读取时才取房东照片。 */
    @Test
    void publishesWithoutImagesAndKeepsEmptyOriginal() {
        fixture("[]");
        when(mapper.insert(any())).thenAnswer(invocation -> {
            CommunityPostRecord record = invocation.getArgument(0);
            assertThat(record.getPhotoIdsJson()).isEqualTo("[]");
            record.setId(10L);
            return 1;
        });
        var result = service.publishPromotion(new PostInput("推广标题", "正文", List.of(), 20L), creator);
        assertThat(result.photoFileIds()).containsExactly(21L, 22L);
        verifyNoInteractions(files);
        verify(events).event(creator, "POST", 10L, "PUBLISH", "发布内容");
    }

    /** 构造本人有效合作与公开房源快照。 */
    private CommunityPostRecord fixture(String photos) {
        var record = new CommunityPostRecord();
        record.setId(10L);
        record.setAuthorUserId(42L);
        record.setTitle("推广标题");
        record.setBody("正文");
        record.setPhotoIdsJson(photos);
        record.setCooperationId(20L);
        record.setStatus("PUBLIC");
        record.setVersion(0L);
        when(mapper.find(10)).thenReturn(record);
        var cooperation = new CooperationRecord();
        cooperation.setId(20L);
        cooperation.setCreatorUserId(42L);
        cooperation.setUnitId(30L);
        when(cooperations.require(20)).thenReturn(cooperation);
        var unit = new RentalUnitContext();
        unit.setId(40L);
        unit.setUnitId(30L);
        unit.setStatus("APPROVED");
        unit.setPublished(true);
        unit.setSnapshotJson("{\"input\":{\"photoFileIds\":[21,22]},\"units\":[]}");
        when(context.findUnit(30)).thenReturn(unit);
        when(context.lockUnit(30)).thenReturn(unit);
        when(context.valid(cooperation, unit)).thenReturn(true);
        return record;
    }

    /** 验证明确的业务错误状态，避免把任意异常当作权限拦截。 */
    private void assertStatus(int status, org.assertj.core.api.ThrowableAssert.ThrowingCallable work) {
        assertThatThrownBy(work).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode().value()).isEqualTo(status));
    }
}
