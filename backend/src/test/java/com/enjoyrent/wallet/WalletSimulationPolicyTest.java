package com.enjoyrent.wallet;

import com.enjoyrent.wallet.controller.WalletDemoController;
import com.enjoyrent.wallet.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 演示充值隔离策略的独立测试，验证默认关闭、demo开放、prod强制关闭及固定金额。只构造普通Spring上下文，不启动Web服务。 */
class WalletSimulationPolicyTest {
    /** 所有环境组合使用相同开关，prod存在时不能通过同时添加demo绕过。 */
    @Test
    void environmentGateCannotBeBypassedWithMixedProfiles(){
        assertThat(policy().enabled()).isFalse();assertThat(policy("prod").enabled()).isFalse();
        assertThat(policy("demo","prod").enabled()).isFalse();assertThat(policy("demo").enabled()).isTrue();
        assertThat(policy().options().packages()).isEmpty();
    }

    /** 套餐金额固定来自服务器，未知编码与关闭环境不能充值。 */
    @Test
    void packageAmountsAreServerControlled(){
        var policy=policy("demo");assertThat(policy.require("SMALL").amountFen()).isEqualTo(10000);
        assertThat(policy.require("MEDIUM").amountFen()).isEqualTo(50000);assertThat(policy.require("LARGE").amountFen()).isEqualTo(100000);
        assertThatThrownBy(()->policy.require("CUSTOM")).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(400));
        assertThatThrownBy(()->policy("prod").require("SMALL")).isInstanceOfSatisfying(ResponseStatusException.class,e->assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    /** 不只检查能力标志，真正的HTTP控制器Bean也仅在demo且非prod时存在。 */
    @Test
    void demoControllerIsAbsentOutsideDemo(){
        for(String[] profiles:new String[][]{new String[0],{"demo"},{"prod"},{"demo","prod"}}){
            try(var context=new AnnotationConfigApplicationContext()){
                context.getEnvironment().setActiveProfiles(profiles);
                context.registerBean(WalletDemoService.class,()->mock(WalletDemoService.class));
                context.register(WalletDemoController.class);context.refresh();
                assertThat(context.getBeansOfType(WalletDemoController.class)).hasSize(profiles.length==1 && profiles[0].equals("demo")?1:0);
            }
        }
    }

    /** 构造指定运行环境的策略，不读取正式配置或连接任何中间件。 */
    private WalletSimulationPolicy policy(String... profiles){MockEnvironment environment=new MockEnvironment();environment.setActiveProfiles(profiles);return new WalletSimulationPolicy(environment);}
}
