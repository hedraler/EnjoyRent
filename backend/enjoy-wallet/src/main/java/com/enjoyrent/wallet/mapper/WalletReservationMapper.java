package com.enjoyrent.wallet.mapper;

import com.enjoyrent.wallet.model.WalletReservation;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 业务预留记录的数据访问接口，按账户与业务标识唯一保存冻结关系。状态变更在账户锁内执行，已释放的业务不会被重新冻结。 */
@Mapper
public interface WalletReservationMapper {
    /** 完成预留的全额奖励结算，保存唯一结算标识，不把已支付奖励重新视作可释放资金。 */
    @Update("UPDATE wallet_reservation SET status='SETTLED',settlement_key=#{key},released_at=CURRENT_TIMESTAMP(3) WHERE id=#{id} AND status='RESERVED'")
    int settle(@Param("id") long id,@Param("key") String key);
    /** 查询指定业务的预留记录，调用方应已持账户锁。 */
    @Select("SELECT * FROM wallet_reservation WHERE account_id=#{accountId} AND purpose=#{purpose} AND business_key=#{businessKey} FOR UPDATE")
    WalletReservation byBusiness(@Param("accountId") long accountId,@Param("purpose") String purpose,@Param("businessKey") String businessKey);

    /** 锁定属于指定账户的预留，避免其他账号探测或释放该笔资金。 */
    @Select("SELECT * FROM wallet_reservation WHERE id=#{id} AND account_id=#{accountId} FOR UPDATE")
    WalletReservation lock(@Param("id") long id,@Param("accountId") long accountId);

    /** 新增预留关系并回填ID，必须与资金分录在同一事务内提交。 */
    @Insert("INSERT INTO wallet_reservation(account_id,purpose,business_key,amount_fen,status,reserve_transaction_id) VALUES(#{accountId},#{purpose},#{businessKey},#{amountFen},'RESERVED',#{reserveTransactionId})")
    @Options(useGeneratedKeys=true,keyProperty="id", keyColumn="id")
    int insert(WalletReservation reservation);

    /** 只把尚未释放的记录改为已释放，并保存释放流水和时间。 */
    @Update("UPDATE wallet_reservation SET status='RELEASED',release_transaction_id=#{transactionId},released_at=CURRENT_TIMESTAMP(3) WHERE id=#{id} AND status='RESERVED'")
    int release(@Param("id") long id,@Param("transactionId") long transactionId);

    /** 分页读取本人账户的预留及释放记录。 */
    @Select("SELECT * FROM wallet_reservation WHERE account_id=#{accountId} ORDER BY id DESC LIMIT #{size} OFFSET #{offset}")
    List<WalletReservation> list(@Param("accountId") long accountId,@Param("size") int size,@Param("offset") int offset);

    /** 计算本人账户预留记录总数。 */
    @Select("SELECT COUNT(*) FROM wallet_reservation WHERE account_id=#{accountId}")
    long count(long accountId);

    /** 汇总仍然有效的预留，以独立核对冻结余额。 */
    @Select("SELECT COALESCE(SUM(amount_fen),0) FROM wallet_reservation WHERE account_id=#{accountId} AND status='RESERVED'")
    long reserved(long accountId);
}
