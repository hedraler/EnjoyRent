package com.enjoyrent.wallet.mapper;

import com.enjoyrent.wallet.model.WalletAccount;
import org.apache.ibatis.annotations.*;

/** 资金账户投影的数据访问接口，提供按用户查询、行锁和版本保护的余额更新。账户余额只由账本服务修改，不提供直接覆盖余额的业务接口。 */
@Mapper
public interface WalletAccountMapper {
    /** 锁定预先安装的平台服务费账户，结算统一先系统账户后按用户ID升序锁用户。 */
    @Select("SELECT * FROM wallet_account WHERE account_code='SYSTEM:PLATFORM_FEE' FOR UPDATE")
    WalletAccount lockPlatform();
    /** 读取本人账户，尚未发生资金业务的用户可以没有账户。 */
    @Select("SELECT * FROM wallet_account WHERE owner_user_id=#{userId}")
    WalletAccount findUser(long userId);

    /** 获取用户账户行锁，同账户资金操作须在该锁下串行执行。 */
    @Select("SELECT * FROM wallet_account WHERE owner_user_id=#{userId} FOR UPDATE")
    WalletAccount lockUser(long userId);

    /** 锁定模拟充值对手账户，充值固定先锁系统账户再锁用户账户。 */
    @Select("SELECT * FROM wallet_account WHERE account_code='SYSTEM:SIMULATION_CLEARING' FOR UPDATE")
    WalletAccount lockClearing();

    /** 为存在的账号幂等创建零余额推广资金账户，不重置已有余额。 */
    @Insert("INSERT INTO wallet_account(account_code,owner_user_id,account_type) VALUES(CONCAT('USER:',#{userId}),#{userId},'USER') ON DUPLICATE KEY UPDATE account_code=account_code")
    @Insert(databaseId="postgresql",value="INSERT INTO wallet_account(account_code,owner_user_id,account_type) VALUES(CONCAT('USER:',CAST(#{userId} AS bigint)),#{userId},'USER') ON CONFLICT(owner_user_id) DO NOTHING")
    int ensureUser(long userId);

    /** 检查用户是否存在，管理员可核对停用账号的历史资金。 */
    @Select("SELECT COUNT(*) FROM wallet_member WHERE user_id=#{userId}")
    long userExists(long userId);

    /** 检查账号是否启用，新增资金与预留不能为停用账号创建。 */
    @Select("SELECT COUNT(*) FROM wallet_member WHERE user_id=#{userId} AND enabled=TRUE")
    long userEnabled(long userId);

    /** 在已持行锁和已核对版本的基础上更新余额及版本，返回实际更新行数。 */
    @Update("UPDATE wallet_account SET available_fen=#{availableFen}, frozen_fen=#{frozenFen}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int update(WalletAccount account);

    /** 计算全部账户余额净额，用于核对模拟资金对手与用户账户之间的守恒。 */
    @Select("SELECT COALESCE(SUM(available_fen+frozen_fen),0) FROM wallet_account")
    long globalNet();
}
