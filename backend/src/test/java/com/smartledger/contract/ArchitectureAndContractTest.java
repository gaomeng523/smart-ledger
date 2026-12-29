package com.smartledger.contract;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.SmartLedgerApplication;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.mybatis.spring.annotation.MapperScannerRegistrar;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.AnnotationMetadata;

import javax.sql.DataSource;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 固定 HTTP 契约和分层边界，整个测试只使用本地类路径及模拟数据源。 */
class ArchitectureAndContractTest {

    private static final Path SOURCE = Path.of("src/main/java/com/smartledger");

    private static final HttpContract CONTRACT = new HttpContract();

    @BeforeAll
    static void inspectMvc() {
        CONTRACT.inspect();
    }

    @Test
    void preservesAllRoutesParametersAndResponseTypes() throws IOException {
        assertThat(CONTRACT.controllerCount()).isEqualTo(17);
        assertThat(CONTRACT.endpoints()).hasSize(47).containsExactlyElementsOf(baseline("routes"));
    }

    @Test
    void preservesJsonPropertiesAndErrorCodes() throws IOException {
        assertThat(CONTRACT.fieldsAndCodes()).containsExactlyElementsOf(baseline("fields"));
    }

    private List<String> baseline(String name) throws IOException {
        return new ClassPathResource("contracts/" + name + ".txt")
                .getContentAsString(StandardCharsets.UTF_8).lines().toList();
    }

    @Test
    void applicationMapperScanRegistersAllTwelveInterfaces() throws Exception {
        // 1. 从启动类加载真实扫描声明，不启动应用或连接业务库。
        var application = SmartLedgerApplication.class;
        var packages = application.getAnnotation(MapperScan.class).value();
        assertThat(packages).containsExactly("com.smartledger.mapper");
        DataSource source = mock(DataSource.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            var config = new MybatisConfiguration();
            config.setEnvironment(new Environment("test", new SpringManagedTransactionFactory(), source));
            context.registerBean(SqlSessionFactory.class, () -> new MybatisSqlSessionFactoryBuilder().build(config));
            var registrar = new MapperScannerRegistrar();
            registrar.registerBeanDefinitions(AnnotationMetadata.introspect(application), context);
            context.refresh();

            // 2. 独立遍历生产源码，防止新增 Mapper 放在扫描范围外而漏装配。
            Set<String> names = new TreeSet<>();
            for (Path file : javaFiles(SOURCE)) {
                if (!file.getFileName().toString().endsWith("Mapper.java")) {
                    continue;
                }
                String relative = SOURCE.relativize(file).toString().replace(File.separatorChar, '.');
                Class<?> type = Class.forName("com.smartledger." + relative.replace(".java", ""));
                assertThat(type.isInterface()).isTrue();
                assertThat(packages).contains(type.getPackageName());
                assertThat(context.getBean(type)).isInstanceOf(BaseMapper.class);
                assertThat(config.hasMapper(type)).isTrue();
                names.add(type.getSimpleName());
            }
            assertThat(names).containsExactlyInAnyOrder("AliasDictMapper", "BillMapper", "BillTemplateMapper",
                    "ImportRecordMapper", "BudgetMapper", "SavingsGoalMapper", "SubscriptionMapper",
                    "AiParseLogMapper", "CategoryMapper", "PayChannelMapper", "UploadFileMapper", "UserMapper");
            assertThat(context.getBeansOfType(BaseMapper.class)).hasSize(12);
        }
        verifyNoInteractions(source);
    }

    @Test
    void commonDoesNotDependOnApplicationLayers() throws IOException {
        List<Path> files = javaFiles(SOURCE.resolve("common"));
        assertThat(files).isNotEmpty();
        for (Path file : files) {
            assertThat(Files.readString(file)).as(file.toString())
                    .doesNotContainPattern("\\bcom\\.smartledger\\."
                            + "(controller|service|mapper|entity|dto|converter|interceptor|ai|config)\\.");
        }
    }

    @Test
    void userResetDelegatesToHandlersWithoutDirectMapperDependencies() throws IOException {
        Path service = SOURCE.resolve("service/impl/UserServiceImpl.java");
        assertThat(service).isRegularFile();
        assertThat(Files.readString(service))
                .contains("List<UserDataResetHandler>")
                .doesNotContain("com.smartledger.mapper.", "BillMapper", "BudgetMapper",
                        "SavingsGoalMapper", "SubscriptionMapper", "AiParseLogMapper");
    }

    private List<Path> javaFiles(Path root) throws IOException {
        try (var files = Files.walk(root)) {
            return files.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }
}
