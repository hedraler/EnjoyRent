package com.enjoyrent.fixture;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class LocalRedisTest {
    @Test
    void requiresAgreementWithBothSpringInputs() {
        assertThat(LocalRedis.checked("45678", "45678", "45678", "127.0.0.1")).isEqualTo(45678);
        for (String invalid : new String[] {null, "", "16379", "18379", "28379", "99999"}) {
            assertThatIllegalStateException().isThrownBy(() -> LocalRedis.checked(invalid, invalid, invalid, "127.0.0.1"));
        }
        assertThatIllegalStateException().isThrownBy(() -> LocalRedis.checked("45678", null, "45678", "127.0.0.1"));
        assertThatIllegalStateException().isThrownBy(() -> LocalRedis.checked("45678", "45678", "45679", "127.0.0.1"));
        assertThatIllegalStateException().isThrownBy(() -> LocalRedis.checked("45678", "45678", "45678", "192.0.2.1"));
    }
}
