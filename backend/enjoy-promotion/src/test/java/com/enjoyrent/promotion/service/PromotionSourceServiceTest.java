package com.enjoyrent.promotion.service;

import com.enjoyrent.common.security.BusinessActor;
import com.enjoyrent.promotion.dto.PromotionContracts.Post;
import com.enjoyrent.promotion.mapper.CommunityPostMapper;
import com.enjoyrent.promotion.mapper.PromotionSourceMapper;
import com.enjoyrent.promotion.model.CooperationRecord;
import com.enjoyrent.promotion.model.RentalUnitContext;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 检查点击重试、竞争和归属校验，确保用户查看详情时不会重复记录同一次推广来源。 */
class PromotionSourceServiceTest {
    private final PromotionSourceMapper mapper = mock(PromotionSourceMapper.class);
    private final CommunityPostMapper postMapper = mock(CommunityPostMapper.class);
    private final CommunityPostService posts = mock(CommunityPostService.class);
    private final CooperationService cooperations = mock(CooperationService.class);
    private final PromotionContextService context = mock(PromotionContextService.class);
    private final PromotionSourceService sources =
            new PromotionSourceService(mapper, postMapper, posts, cooperations, context);
    private final BusinessActor tenant = new BusinessActor(12, Set.of("ROLE_TENANT"));
    private final UUID click = UUID.randomUUID();

    /** 模拟有效合作、公开帖子和可租房源。 */
    private void activePost() {
        var post = mock(Post.class);
        when(post.cooperationId()).thenReturn(7L);
        when(posts.detail(5L)).thenReturn(post);
        when(posts.publicCooperation(5L)).thenReturn(7L);
        when(postMapper.publicId(5L)).thenReturn(5L);
        var cooperation = new CooperationRecord();
        cooperation.setId(7L);
        cooperation.setUnitId(4L);
        cooperation.setCreatorUserId(11L);
        when(cooperations.require(7L)).thenReturn(cooperation);
        var unit = new RentalUnitContext();
        when(context.lockUnit(4L)).thenReturn(unit);
        when(context.valid(cooperation, unit)).thenReturn(true);
    }

    /** 发生超时时以相同点击号查询，已有记录不产生第二次写入。 */
    @Test
    void retriesReuseOriginalClick() {
        activePost();
        when(mapper.recordedPost(12, click.toString())).thenReturn(null, null, 5L);
        assertThat(sources.touch(5, tenant, click)).isTrue();
        assertThat(sources.touch(5, tenant, click)).isTrue();
        verify(mapper).insert(12, 5, 7, 4, click.toString());
        verify(posts).publicCooperation(5);
        verify(posts, never()).detail(anyLong());
    }

    /** 并发重试在等待房源锁时已有提交，持锁请求复核后应直接返回。 */
    @Test
    void doubleCheckUnderLock() {
        activePost();
        when(mapper.recordedPost(12, click.toString())).thenReturn(null, 5L);
        assertThat(sources.touch(5, tenant, click)).isTrue();
        verify(context).lockUnit(4L);
        verify(mapper, never()).insert(anyLong(), anyLong(), anyLong(), anyLong(), any());
    }

    /** 点击号不能跨帖子复用，亦不能接受由客户端指定的推广受益人。 */
    @Test
    void rejectsDifferentPost() {
        when(mapper.recordedPost(12, click.toString())).thenReturn(5L);
        assertThatThrownBy(() -> sources.touch(6, tenant, click))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        verifyNoInteractions(posts);
    }

    /** 仅在收到明确的不可归因判断时开放预约，不能吞掉可见性服务故障。 */
    @Test
    void rejectsUnavailableVerification() {
        when(mapper.recordedPost(12, click.toString())).thenReturn(null);
        when(posts.publicCooperation(5L)).thenReturn(null).thenThrow(new IllegalStateException("核验失败"));
        assertThat(sources.touch(5, tenant, click)).isFalse();
        assertThatThrownBy(() -> sources.touch(5, tenant, click))
                .isInstanceOf(IllegalStateException.class).hasMessage("核验失败");
        verify(mapper, never()).insert(anyLong(), anyLong(), anyLong(), anyLong(), any());
    }

    /** 老客户端可不传点击号，自我推广仍不写入。 */
    @Test
    void legacyAndSelfPromotion() {
        activePost();
        when(mapper.recordedPost(11, click.toString())).thenReturn(null);
        assertThat(sources.touch(5, tenant, null)).isTrue();
        assertThat(sources.touch(5, new BusinessActor(11, Set.of()), click)).isFalse();
        verify(mapper).insert(12, 5, 7, 4, null);
        verify(mapper, never()).insert(eq(11L), anyLong(), anyLong(), anyLong(), any());
    }
}
