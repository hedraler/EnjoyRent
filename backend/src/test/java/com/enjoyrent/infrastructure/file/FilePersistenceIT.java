package com.enjoyrent.infrastructure.file;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.enjoyrent.infrastructure.file.config.FileStorageProperties;
import com.enjoyrent.infrastructure.file.mapper.FileObjectMapper;
import com.enjoyrent.infrastructure.file.model.*;
import com.enjoyrent.infrastructure.file.service.*;
import com.enjoyrent.infrastructure.file.storage.LocalFileStorage;
import com.zaxxer.hikari.*;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

/**
 * 文件模块的数据库与磁盘集成测试，负责验证真实Mapper持久化、上传读取、独立事务提交和数据库约束。
 * 使用本机MySQL、随机测试账号及临时存储目录，仅加载数据访问和事务组件，不加载Spring Boot或启动HTTP后端。
 */
@SpringJUnitConfig(FilePersistenceIT.Config.class)
class FilePersistenceIT {
    @Autowired DataSource dataSource;
    @Autowired FileMetadataService metadata;
    @Autowired PlatformTransactionManager transactions;
    @TempDir Path temporary;
    private JdbcTemplate jdbc;
    private Long userId;
    private String username;
    private FileService service;

    /** 创建随机测试账号及临时文件存储，既有用户和开发上传目录不受影响。 */
    @BeforeEach
    void setup() throws Exception {
        jdbc = new JdbcTemplate(dataSource);
        username = "file_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        jdbc.update("INSERT INTO app_user(username,password_hash,enabled) VALUES (?,?,TRUE)", username, "test-only-no-login");
        userId = jdbc.queryForObject("SELECT id FROM app_user WHERE username=?", Long.class, username);
        var properties = new FileStorageProperties(temporary.resolve("storage"), 2048, 20, 20, 400);
        service = new FileService(new ImageUploadValidator(properties), metadata, new LocalFileStorage(properties));
    }

    /** 仅按本次随机账号删除测试文件记录和账号，磁盘临时目录由JUnit清理。 */
    @AfterEach
    void cleanup() {
        if (userId != null) {
            jdbc.update("DELETE FROM file_object WHERE uploader_user_id=?", userId);
            jdbc.update("DELETE FROM app_user WHERE id=? AND username=?", userId, username);
        }
    }

    /** 验证真实Mapper可插入、回填ID、更新READY及读取规范化文件。 */
    @Test
    void uploadAndReadUseRealMetadataAndDisk() throws Exception {
        var result = service.upload(new MockMultipartFile("file", "proof.png", "image/png",
                FileTestImages.image("png", 2, 2)), FilePurpose.OWNER_IDENTITY, new FileActor(userId, false));
        FileObject saved = metadata.find(result.id());
        assertThat(saved.getStatus()).isEqualTo("READY");
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getSha256()).hasSize(64);
        try (var input = service.content(result.id(), new FileActor(userId, false)).resource().getInputStream()) {
            assertThat(input.readAllBytes()).hasSize((int) result.sizeBytes());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM file_object WHERE uploader_user_id=?",
                Integer.class, userId)).isEqualTo(1);
    }

    /** 验证PENDING元数据使用REQUIRES_NEW独立提交，不随调用方事务回滚而消失。 */
    @Test
    void pendingRecordSurvivesOuterTransactionRollback() {
        FileObject file = pending();
        new TransactionTemplate(transactions).execute(status -> {
            metadata.createPending(file);
            status.setRollbackOnly();
            return null;
        });
        assertThat(metadata.find(file.getId()).getStatus()).isEqualTo("PENDING");
        assertThat(metadata.failed(file.getId())).isTrue();
        assertThat(metadata.find(file.getId()).getStatus()).isEqualTo("FAILED");
    }

    /** 验证数据库拒绝无哈希的READY状态及私有材料设为公开，防止绕过服务层约束。 */
    @Test
    void databaseEnforcesReadyHashAndPrivatePurpose() {
        FileObject file = pending();
        metadata.createPending(file);
        assertCheckViolation(() -> jdbc.update("UPDATE file_object SET status='READY' WHERE id=?", file.getId()));
        assertCheckViolation(() -> jdbc.update("UPDATE file_object SET visibility='PUBLIC' WHERE id=?", file.getId()));
        assertThat(metadata.find(file.getId()).getStatus()).isEqualTo("PENDING");
    }

    /** 构造只属于本次测试账号的待处理文件元数据。 */
    private FileObject pending() {
        FileObject file = new FileObject();
        file.setUploaderUserId(userId); file.setOriginalFilename("proof.png"); file.setMediaType("image/png");
        file.setSizeBytes(3L); file.setPurpose("OWNER_IDENTITY"); file.setVisibility("PRIVATE"); file.setStatus("PENDING");
        file.setStorageKey("private/" + UUID.randomUUID() + ".png");
        return file;
    }

    /** 检查真实MySQL的3819错误码，不依赖驱动将CHECK约束翻译成哪种Spring异常子类。 */
    private void assertCheckViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(DataAccessException.class, exception -> {
            Throwable cause = exception;
            while (cause != null && !(cause instanceof java.sql.SQLException)) cause = cause.getCause();
            assertThat(cause).isInstanceOf(java.sql.SQLException.class);
            assertThat(((java.sql.SQLException) cause).getErrorCode()).isEqualTo(3819);
        });
    }

    /**
     * 文件持久化集成测试的Spring配置，负责创建数据库连接池、MyBatis映射组件和事务管理器，并导入元数据服务。
     * 从本地环境读取测试连接参数，不扫描Web控制器或启动服务器。
     */
    @Configuration
    @EnableTransactionManagement
    @Import(FileMetadataService.class)
    static class Config {
        /** 以本机项目数据库变量创建测试连接池，凭据不进入日志或源码。 */
        @Bean(destroyMethod = "close")
        HikariDataSource dataSource() throws Exception {
            Map<String, String> env = environment();
            String database = env.getOrDefault("MYSQL_DATABASE", "enjoy_rent");
            if (!database.matches("[a-zA-Z0-9_]+")) throw new IllegalArgumentException("数据库名不合法");
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:mysql://127.0.0.1:13306/" + database
                    + "?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
            config.setUsername(env.getOrDefault("MYSQL_USER", "enjoy_rent_app"));
            config.setPassword(env.get("MYSQL_PASSWORD"));
            config.setMaximumPoolSize(3); config.setConnectionTimeout(3000); config.setPoolName("file-module-test");
            return new HikariDataSource(config);
        }

        /** 创建真实MyBatis-Plus映射工厂，验证BaseMapper及自定义SQL均可执行。 */
        @Bean
        SqlSessionFactory sqlSessionFactory(DataSource source) throws Exception {
            var factory = new MybatisSqlSessionFactoryBean();
            factory.setDataSource(source);
            var configuration = new MybatisConfiguration();
            configuration.addMapper(FileObjectMapper.class);
            factory.setConfiguration(configuration);
            return factory.getObject();
        }

        /** 将真实Mapper代理注册到测试上下文，参与Spring管理的事务。 */
        @Bean
        FileObjectMapper mapper(SqlSessionFactory factory) {
            return new SqlSessionTemplate(factory).getMapper(FileObjectMapper.class);
        }

        /** 为独立事务测试提供数据库事务管理器。 */
        @Bean
        PlatformTransactionManager transactionManager(DataSource source) {
            return new DataSourceTransactionManager(source);
        }

        /** 在内存读取本地数据库变量，显式进程环境优先，不向测试报告输出密码。 */
        private Map<String, String> environment() throws Exception {
            Map<String, String> values = new HashMap<>();
            Path file = Files.exists(Path.of(".env")) ? Path.of(".env") : Path.of("../.env");
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file)) {
                    String text = line.trim(); int split = text.indexOf('=');
                    if (split < 1 || text.startsWith("#")) continue;
                    String key = text.substring(0, split).trim();
                    if (!Set.of("MYSQL_DATABASE", "MYSQL_USER", "MYSQL_PASSWORD").contains(key)) continue;
                    String value = text.substring(split + 1).trim();
                    if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                            || (value.startsWith("'") && value.endsWith("'")))) value = value.substring(1, value.length() - 1);
                    values.put(key, value);
                }
            }
            for (String key : Set.of("MYSQL_DATABASE", "MYSQL_USER", "MYSQL_PASSWORD")) {
                if (System.getenv(key) != null) values.put(key, System.getenv(key));
            }
            return values;
        }
    }
}
