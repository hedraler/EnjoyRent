package com.enjoyrent.wallet.mapper;

import com.enjoyrent.wallet.model.*;
import org.apache.ibatis.annotations.*;
import java.util.List;

/** 不可变业务流水与分录的数据访问接口，仅提供新增和查询操作。幂等键防止重复记账，分录聚合供管理员核对余额投影。 */
@Mapper
public interface WalletLedgerMapper {
    /** 在调用方事务内新增已经计算完成的业务流水并回填ID。 */
    @Insert("INSERT INTO wallet_transaction(operation_key,request_hash,account_id,kind,business_type,business_key,amount_fen,available_after,frozen_after,note) VALUES(#{operationKey},#{requestHash},#{accountId},#{kind},#{businessType},#{businessKey},#{amountFen},#{availableAfter},#{frozenAfter},#{note})")
    @Options(useGeneratedKeys=true,keyProperty="id", keyColumn="id")
    int insertTransaction(WalletTransaction transaction);

    /** 新增一条不可变余额桶分录。 */
    @Insert("INSERT INTO wallet_entry(transaction_id,account_id,entry_number,bucket,delta_fen,balance_after) VALUES(#{transactionId},#{accountId},#{entryNumber},#{bucket},#{deltaFen},#{balanceAfter})")
    int insertEntry(WalletEntry entry);

    /** 账户已加锁。PG 在 READ COMMITTED 下逐句读取只追加账表，不为查询授予 UPDATE 权限。 */
    @Select("SELECT * FROM wallet_transaction WHERE operation_key=#{key} FOR UPDATE")
    @Select(databaseId="postgresql",value="SELECT * FROM wallet_transaction WHERE operation_key=#{key}")
    WalletTransaction byOperation(String key);

    /** 按ID读取内部流水，以重建预留或释放的稳定结果。 */
    @Select("SELECT * FROM wallet_transaction WHERE id=#{id}")
    WalletTransaction byId(long id);

    /** 按本人账户及充值UUID读取结果，网络响应丢失后可只读确认而无需再次发起充值。 */
    @Select("SELECT * FROM wallet_transaction WHERE account_id=#{accountId} AND kind='SIMULATED_TOP_UP' AND business_key=#{requestId}")
    WalletTransaction topUp(@Param("accountId") long accountId,@Param("requestId") String requestId);

    /** 写入事务以当前读取回流水，避免外层旧快照隐藏刚刚等待到的幂等结果。 */
    @Select("SELECT * FROM wallet_transaction WHERE id=#{id} FOR UPDATE")
    @Select(databaseId="postgresql",value="SELECT * FROM wallet_transaction WHERE id=#{id}")
    WalletTransaction current(long id);

    /** 仅查询指定账户在该笔业务中的分录，不能暴露系统账户分录。 */
    @Select("SELECT * FROM wallet_entry WHERE transaction_id=#{transactionId} AND account_id=#{accountId} ORDER BY entry_number")
    List<WalletEntry> entries(@Param("transactionId") long transactionId,@Param("accountId") long accountId);

    /** 按本页流水编号批量读取同一账户的分录，保留分录顺序与对手账户隔离。 */
    @Select("""
            <script>
            SELECT transaction_id, account_id, entry_number, bucket, delta_fen, balance_after
            FROM wallet_entry WHERE account_id=#{accountId} AND transaction_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            ORDER BY transaction_id, entry_number
            </script>
            """)
    List<WalletEntry> pageEntries(@Param("accountId") long accountId,@Param("ids") List<Long> ids);

    /** 写入或重复请求使用当前读取得本人分录，避免REPEATABLE_READ旧快照导致空响应。 */
    @Select("SELECT * FROM wallet_entry WHERE transaction_id=#{transactionId} AND account_id=#{accountId} ORDER BY entry_number FOR UPDATE")
    @Select(databaseId="postgresql",value="SELECT * FROM wallet_entry WHERE transaction_id=#{transactionId} AND account_id=#{accountId} ORDER BY entry_number")
    List<WalletEntry> currentEntries(@Param("transactionId") long transactionId,@Param("accountId") long accountId);

    /** 分页查询本人账户的业务流水。 */
    @Select("SELECT t.id,t.operation_key,t.request_hash,#{accountId} account_id,t.kind,t.business_type,t.business_key,t.amount_fen,t.note,t.created_at,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='AVAILABLE' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) available_after,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='FROZEN' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) frozen_after "
            + "FROM wallet_transaction t WHERE EXISTS(SELECT 1 FROM wallet_entry e WHERE e.transaction_id=t.id AND e.account_id=#{accountId}) ORDER BY t.id DESC LIMIT #{size} OFFSET #{offset}")
    List<WalletTransaction> list(@Param("accountId") long accountId,@Param("size") int size,@Param("offset") int offset);

    /** 计算本人业务流水总数。 */
    @Select("SELECT COUNT(DISTINCT transaction_id) FROM wallet_entry WHERE account_id=#{accountId}")
    long count(long accountId);

    String SEARCH_FILTER = " FROM wallet_transaction t WHERE EXISTS(SELECT 1 FROM wallet_entry e WHERE e.transaction_id=t.id AND e.account_id=#{accountId})"
            + " AND (CAST(t.id AS CHAR)=#{keyword} OR POSITION(#{keyword} IN t.business_key)>0 OR POSITION(#{keyword} IN t.note)>0)";
    String SEARCH_FILTER_PG = " FROM wallet_transaction t WHERE EXISTS(SELECT 1 FROM wallet_entry e WHERE e.transaction_id=t.id AND e.account_id=#{accountId})"
            + " AND (CAST(t.id AS text)=#{keyword} OR POSITION(#{keyword} IN t.business_key)>0 OR POSITION(#{keyword} IN t.note)>0)";

    /** 搜索在分页之前执行，操作后余额仍按本人历史分录计算。 */
    @Select("SELECT t.id,t.operation_key,t.request_hash,#{accountId} account_id,t.kind,t.business_type,t.business_key,t.amount_fen,t.note,t.created_at,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='AVAILABLE' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) available_after,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='FROZEN' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) frozen_after "
            + SEARCH_FILTER + " ORDER BY t.id DESC LIMIT #{size} OFFSET #{offset}")
    @Select(databaseId="postgresql",value="SELECT t.id,t.operation_key,t.request_hash,#{accountId} account_id,t.kind,t.business_type,t.business_key,t.amount_fen,t.note,t.created_at,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='AVAILABLE' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) available_after,"
            + "COALESCE((SELECT balance_after FROM wallet_entry h WHERE h.account_id=#{accountId} AND h.bucket='FROZEN' AND h.id<=(SELECT MAX(x.id) FROM wallet_entry x WHERE x.transaction_id=t.id) ORDER BY h.id DESC LIMIT 1),0) frozen_after "
            + SEARCH_FILTER_PG + " ORDER BY t.id DESC LIMIT #{size} OFFSET #{offset}")
    List<WalletTransaction> search(@Param("accountId") long accountId,@Param("keyword") String keyword,@Param("size") int size,@Param("offset") int offset);

    /** 与流水搜索共用账户和关键词条件，统计分页前匹配的业务流水总数。 */
    @Select("SELECT COUNT(*)" + SEARCH_FILTER)
    @Select(databaseId="postgresql",value="SELECT COUNT(*)" + SEARCH_FILTER_PG)
    long searchCount(@Param("accountId") long accountId,@Param("keyword") String keyword);

    /** 从分录独立计算某个账户余额桶的净额。 */
    @Select("SELECT COALESCE(SUM(delta_fen),0) FROM wallet_entry WHERE account_id=#{accountId} AND bucket=#{bucket}")
    long balance(@Param("accountId") long accountId,@Param("bucket") String bucket);

    /** 检查每笔业务是否恰有两条相抵分录，包含缺失分录的业务。 */
    @Select("SELECT COUNT(*) FROM (SELECT t.id FROM wallet_transaction t LEFT JOIN wallet_entry e ON e.transaction_id=t.id GROUP BY t.id HAVING COUNT(e.id)<>2 OR COALESCE(SUM(e.delta_fen),0)<>0) broken")
    long unbalancedTransactions();

    /** 全局检查账户两种余额是否与分录相符，以及用户冻结余额是否由有效业务预留解释。 */
    @Select("SELECT COUNT(*) FROM wallet_account a "
            + "LEFT JOIN (SELECT account_id,SUM(CASE WHEN bucket='AVAILABLE' THEN delta_fen ELSE 0 END) av,SUM(CASE WHEN bucket='FROZEN' THEN delta_fen ELSE 0 END) fr FROM wallet_entry GROUP BY account_id) e ON e.account_id=a.id "
            + "LEFT JOIN (SELECT account_id,SUM(amount_fen) held FROM wallet_reservation WHERE status='RESERVED' GROUP BY account_id) r ON r.account_id=a.id "
            + "WHERE a.available_fen<>COALESCE(e.av,0) OR a.frozen_fen<>COALESCE(e.fr,0) OR (a.account_type='USER' AND a.frozen_fen<>COALESCE(r.held,0))")
    long mismatchedAccounts();
}
