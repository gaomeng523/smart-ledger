package com.smartledger.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.ai.parse.ParseResultCache;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.response.ParseResultDTO;
import com.smartledger.entity.UploadFile;
import com.smartledger.mapper.AiParseLogMapper;
import com.smartledger.mapper.AliasDictMapper;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.BillTemplateMapper;
import com.smartledger.mapper.BudgetMapper;
import com.smartledger.mapper.ImportRecordMapper;
import com.smartledger.mapper.SavingsGoalMapper;
import com.smartledger.mapper.SubscriptionMapper;
import com.smartledger.mapper.UploadFileMapper;
import com.smartledger.service.impl.AiDataResetHandler;
import com.smartledger.service.impl.BillDataResetHandler;
import com.smartledger.service.impl.PlanDataResetHandler;
import com.smartledger.service.impl.UserServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 用真实 Spring 事务代理、临时图片和解析缓存检查提交边界，JDBC 连接及 Mapper 均为模拟对象。 */
class UserResetAtomicityTest {

    @EnableTransactionManagement
    static class Transactions {
    }

    private static final String USER = "alice";
    private static final String URL = "/uploads/2026/01/0123456789abcdef0123456789abcdef.png";
    private static final List<String> STEPS = List.of("BillMapper", "BillTemplateMapper", "AliasDictMapper",
            "ImportRecordMapper", "SubscriptionMapper", "SavingsGoalMapper", "BudgetMapper",
            "AiParseLogMapper", "UploadFileMapper");

    @TempDir
    Path root;
    private Path image;
    private final ParseResultCache cache = new ParseResultCache(new AiProperties(), Clock.systemUTC());
    private final ParseResultDTO draft = new ParseResultDTO();
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private final DataSource source = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final DataSourceTransactionManager manager = new DataSourceTransactionManager(source);
    private final List<String> steps = new ArrayList<>();
    private String failAt;
    private UserService users;

    @BeforeEach
    void setUp() throws Exception {
        // 1. 准备真实文件与缓存，不为测试放宽生产缓存的包内可见性。
        image = root.resolve(URL.substring("/uploads/".length()));
        Files.createDirectories(image.getParent());
        Files.write(image, new byte[]{1, 2, 3});
        ReflectionTestUtils.invokeMethod(cache, "put", key(), draft);
        when(source.getConnection()).thenReturn(connection);
        when(connection.getAutoCommit()).thenReturn(true);
        doAnswer(call -> {
            assertPending();
            return null;
        }).when(connection).commit();

        // 2. 刻意打乱注册顺序，验证注入顺序来自各域的 @Order。
        context.register(Transactions.class, UserServiceImpl.class, ImageStorageService.class,
                AiDataResetHandler.class, PlanDataResetHandler.class, BillDataResetHandler.class);
        context.registerBean(DataSourceTransactionManager.class, () -> manager);
        context.registerBean(ImageFileStore.class, () -> new ImageFileStore(root.toString()));
        context.registerBean(ParseResultCache.class, () -> cache);
        var metadata = new MybatisConfiguration();
        register(metadata, BillMapper.class);
        register(metadata, BillTemplateMapper.class);
        register(metadata, AliasDictMapper.class);
        register(metadata, ImportRecordMapper.class);
        register(metadata, BudgetMapper.class);
        register(metadata, SavingsGoalMapper.class);
        register(metadata, SubscriptionMapper.class);
        register(metadata, AiParseLogMapper.class);

        UploadFileMapper uploads = mock(UploadFileMapper.class);
        var file = new UploadFile();
        file.setId(1L);
        file.setFilePath(URL);
        when(uploads.lockForReset(USER)).thenReturn(List.of(file));
        when(uploads.markCleaned(1L, USER)).thenAnswer(call -> recordStep("UploadFileMapper"));
        context.registerBean(UploadFileMapper.class, () -> uploads);
        context.refresh();
        users = context.getBean(UserService.class);
    }

    @AfterEach
    void close() {
        context.close();
    }

    private <T extends BaseMapper<?>> void register(MybatisConfiguration metadata, Class<T> type) {
        metadata.addMapper(type);
        T mapper = mock(type);
        when(mapper.delete(any())).thenAnswer(call -> {
            LambdaQueryWrapper<?> filter = call.getArgument(0);
            assertThat(filter.getSqlSegment()).contains("openid =");
            assertThat(filter.getParamNameValuePairs().values()).containsExactly(USER);
            return recordStep(type.getSimpleName());
        });
        context.registerBean(type, () -> mapper);
    }

    private int recordStep(String step) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        assertThat(TransactionSynchronizationManager.hasResource(source)).isTrue();
        steps.add(step);
        if (step.equals(failAt)) {
            throw new DataAccessResourceFailureException(step);
        }
        return 1;
    }

    private Object key() {
        return ReflectionTestUtils.invokeMethod(cache, "key", USER, "午餐");
    }

    private ParseResultDTO cachedDraft() {
        return ReflectionTestUtils.invokeMethod(cache, "get", key());
    }

    private void assertPending() {
        assertThat(image).exists();
        assertThat(cachedDraft()).isSameAs(draft);
    }

    @Test
    void allDomainsCommitOnceBeforeFileAndCacheCleanup() throws Exception {
        users.reset(USER);
        assertThat(steps).containsExactlyElementsOf(STEPS);
        verify(source).getConnection();
        verify(connection).commit();
        verify(connection, never()).rollback();
        assertThat(image).doesNotExist();
        assertThat(cachedDraft()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"BillMapper", "BillTemplateMapper", "AliasDictMapper", "ImportRecordMapper",
            "SubscriptionMapper", "SavingsGoalMapper", "BudgetMapper", "AiParseLogMapper", "UploadFileMapper"})
    void failureStopsRemainingWorkAndRollsBack(String failedStep) throws Exception {
        failAt = failedStep;
        assertThatThrownBy(() -> users.reset(USER))
                .isInstanceOf(DataAccessResourceFailureException.class).hasMessage(failedStep);
        assertThat(steps).containsExactlyElementsOf(STEPS.subList(0, STEPS.indexOf(failedStep) + 1));
        verify(source).getConnection();
        verify(connection).rollback();
        verify(connection, never()).commit();
        assertPending();
    }

    @Test
    void outerRollbackDiscardsAlreadyRegisteredCleanup() throws Exception {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            users.reset(USER);
            assertPending();
            status.setRollbackOnly();
        });
        assertThat(steps).containsExactlyElementsOf(STEPS);
        verify(connection).rollback();
        verify(connection, never()).commit();
        assertPending();
    }
}
