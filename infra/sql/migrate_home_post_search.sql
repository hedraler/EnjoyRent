-- 单次迁移。在选定的存量库单独执行，遇错即停（不要使用 mysql --force）。
-- 首个 InnoDB FULLTEXT 索引可能重建表。预留磁盘、排空长事务并安排暂停帖子写入的窗口。
SELECT DATABASE() AS target_database, VERSION() AS mysql_version, @@ngram_token_size AS token_size;
CREATE TEMPORARY TABLE home_search_preflight (
    is_mysql84 BOOLEAN NOT NULL CHECK (is_mysql84 = TRUE),
    token_size INT NOT NULL CHECK (token_size = 2)
);
INSERT INTO home_search_preflight VALUES (VERSION() LIKE '8.4.%', @@ngram_token_size);
DROP TEMPORARY TABLE home_search_preflight;
SET @previous_home_search_lock_wait = @@SESSION.lock_wait_timeout;
SET SESSION lock_wait_timeout = 15;
-- 仅为这个全文索引关闭停用词，保留“A座”和“WiFi”等租住用词。
SET @home_search_saved_stopword = @@SESSION.innodb_ft_enable_stopword;
SET SESSION innodb_ft_enable_stopword = OFF;
ALTER TABLE community_post
    ADD FULLTEXT INDEX ft_home_post_text (title,body) WITH PARSER ngram,
    ALGORITHM=INPLACE, LOCK=SHARED;
SET SESSION innodb_ft_enable_stopword = @home_search_saved_stopword;
SET SESSION lock_wait_timeout = @previous_home_search_lock_wait;
SHOW CREATE TABLE community_post;
