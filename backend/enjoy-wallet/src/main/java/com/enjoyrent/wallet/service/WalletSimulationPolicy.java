package com.enjoyrent.wallet.service;

import com.enjoyrent.wallet.dto.WalletContracts.*;
import com.enjoyrent.wallet.dto.WalletContracts.Package;
import org.springframework.core.env.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;

/** 演示充值策略，集中决定环境开关与固定套餐金额。只有demo且未同时启用prod时开放，客户端提交金额不参与实际入账计算。 */
@Component
public class WalletSimulationPolicy {
    private final Environment environment;
    private static final List<Package> PACKAGES=List.of(new Package("SMALL","模拟充值100元",10000),
            new Package("MEDIUM","模拟充值500元",50000),new Package("LARGE","模拟充值1000元",100000));

    /** 保存运行环境，用同一规则约束能力查询和充值业务。 */
    public WalletSimulationPolicy(Environment environment){this.environment=environment;}

    /** 返回是否明确启用演示环境，prod与demo同时存在也必须关闭。 */
    public boolean enabled(){return environment.acceptsProfiles(Profiles.of("demo & !prod"));}

    /** 向前端提供环境开关及服务器认可的套餐，关闭时不提供充值选项。 */
    public TopUpOptions options(){return new TopUpOptions(enabled(),enabled()?PACKAGES:List.of());}

    /** 取得服务器决定的充值套餐，演示关闭或编码无效时拒绝操作。 */
    public Package require(String code){
        if(!enabled())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"演示充值未启用");
        return PACKAGES.stream().filter(item->item.code().equals(code)).findFirst()
                .orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"充值套餐不存在"));
    }
}
