package com.smartledger.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.smartledger.ai.client.VisionClient;
import com.smartledger.ai.parse.AiParseService;
import com.smartledger.ai.parse.LocalRuleBillParser;
import com.smartledger.ai.parse.ParseResultCache;
import com.smartledger.ai.parse.PromptBuilder;
import com.smartledger.ai.parse.UserRateLimiter;
import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.common.util.UserContext;
import com.smartledger.config.AiProperties;
import com.smartledger.config.VisionProperties;
import com.smartledger.controller.UploadController;
import com.smartledger.dto.request.BillSaveRequest;
import com.smartledger.dto.request.BillUpdateRequest;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.dto.response.ParseResultDTO;
import com.smartledger.entity.Bill;
import com.smartledger.entity.UploadFile;
import com.smartledger.mapper.BillMapper;
import com.smartledger.mapper.UploadFileMapper;
import com.smartledger.service.impl.BillServiceImpl;
import com.smartledger.service.impl.UserServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.HexFormat;
import java.util.List;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 使用临时目录和模拟连接验证归属及 Spring 事务同步回调，不启动数据库。
 */
class ImageStorageOwnershipTest {

    @TempDir
    Path root;

    private final UploadFileMapper uploads = mock(UploadFileMapper.class);
    private final BillMapper bills = mock(BillMapper.class);
    private final DictService dict = mock(DictService.class);
    private final byte[] png = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452");
    private final MockMultipartFile file = new MockMultipartFile("file", "test.PNG", "text/plain", png);
    private ImageStorageService images;
    private BillServiceImpl service;
    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() throws Exception {
        images = new ImageStorageService(new ImageFileStore(root.toString()), uploads);
        when(uploads.insert(any(UploadFile.class))).thenReturn(1);
        DataSource source = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(source.getConnection()).thenReturn(connection);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        service = new BillServiceImpl(bills, dict, new BillReferenceValidator(dict), null, mock(InsightService.class), images,
                mock(SubscriptionService.class), transaction);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), Bill.class);
        when(dict.getCategory("FOOD")).thenReturn(new DictItemDTO("FOOD", "餐饮", 0, 1, null, 1, null));
        when(bills.update(any(), any())).thenReturn(1);
        when(bills.delete(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void storesMetadataAndServesPrivateResponse() {
        UserContext.setOpenid("alice");
        UploadController controller = new UploadController(images);
        String path = controller.uploadImage(file).getData().getUrl();
        UploadFile record = captureUpload();
        assertThat(record.getOpenid()).isEqualTo("alice");
        assertThat(record.getFilePath()).isEqualTo(path);
        assertThat(record.getContentType()).isEqualTo("image/png");
        assertThat(record.getOriginalName()).isEqualTo("test.PNG");
        assertThat(record.getFileSize()).isEqualTo(png.length);
        assertThat(record.getStatus()).isZero();
        var response = controller.viewImage(path);
        assertThat(response.getHeaders().getCacheControl()).contains("private", "max-age=604800").doesNotContain("public");
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(response.getBody()).containsExactly(png);
    }

    @Test
    void anotherUserCannotReadOrAttachReceipt() {
        String url = images.store("alice", file).url();
        captureUpload();
        assertThat(assertThrows(BizException.class, () -> images.readOwnedImage("bob", url)).getCode()).isEqualTo(403);
        BillSaveRequest request = manualBill(url);
        assertThat(assertThrows(BizException.class, () -> service.save("bob", request)).getCode()).isEqualTo(403);
        verify(uploads, never()).bind(any(), any(), any());
    }

    @Test
    void missingAndCleanedImagesCannotBeReadOrBound() {
        String url = images.store("alice", file).url();
        assertThat(assertThrows(BizException.class, () -> images.readOwnedImage("alice", url)).getCode()).isEqualTo(404);
        captureUpload().setStatus(2);
        assertThat(assertThrows(BizException.class, () -> images.readOwnedImage("alice", url)).getCode()).isEqualTo(404);
        assertThat(assertThrows(BizException.class, () -> images.bind("alice", url, 7L)).getCode()).isEqualTo(400);
    }

    @Test
    void failedOcrStillAllowsOwnerToSaveManually() {
        AiProperties ai = new AiProperties();
        ai.setRateLimitPerMinute(0);
        VisionProperties config = new VisionProperties();
        config.setEnabled(true);
        config.setApiKey("test");
        VisionClient vision = mock(VisionClient.class);
        when(vision.chat(any(), any(), any())).thenThrow(new BizException(ErrorCode.AI_PARSE_FAILED));
        AiParseService parser = new AiParseService(ai, config, mock(PromptBuilder.class), null, vision,
                null, mock(AiParseLogService.class), null, new LocalRuleBillParser(dict), images, null,
                mock(ParseResultCache.class), new UserRateLimiter(ai));

        BizException failure = assertThrows(BizException.class, () -> parser.parseImage("alice", file));
        String url = ((ParseResultDTO) failure.getData()).getImageUrl();
        assertThat(captureUpload().getFilePath()).isEqualTo(url);
        when(uploads.bind(1L, "alice", 7L)).thenReturn(1);
        assertThat(service.save("alice", manualBill(url)).getBillId()).isEqualTo(7L);
        verify(uploads).bind(1L, "alice", 7L);
    }

    @Test
    void sameBillIsIdempotentButSecondBillCannotTakeOver() {
        String url = images.store("alice", file).url();
        UploadFile upload = captureUpload();
        upload.setStatus(1);
        upload.setBoundBillId(7L);
        images.bind("alice", url, 7L);
        assertThat(assertThrows(BizException.class, () -> images.bind("alice", url, 8L)).getCode()).isEqualTo(400);
        verify(uploads, never()).bind(any(), any(), any());
    }

    @Test
    void replacingAndDeletingOnlyReleaseTheCurrentBinding() {
        String url = images.store("alice", file).url();
        captureUpload();
        Bill bill = new Bill();
        bill.setOpenid("alice");
        bill.setId(7L);
        bill.setImageUrl("old");
        bill.setCategoryCode("FOOD");
        bill.setBillType(0);
        when(bills.lockById(7L)).thenReturn(bill);
        when(uploads.bind(1L, "alice", 7L)).thenReturn(1);
        BillUpdateRequest request = new BillUpdateRequest();
        request.setBillId(7L);
        request.setImageUrl(url);
        service.update("alice", request);
        verify(uploads).unbind("old", "alice", 7L);
        verify(uploads).bind(1L, "alice", 7L);
        bill.setImageUrl(url);
        service.delete("alice", 7L);
        verify(uploads).unbind(url, "alice", 7L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void clearingImageWritesNullAndReleasesBinding() {
        Bill bill = new Bill();
        bill.setOpenid("alice");
        bill.setId(7L);
        bill.setImageUrl("old");
        bill.setCategoryCode("FOOD");
        bill.setBillType(0);
        when(bills.lockById(7L)).thenReturn(bill);
        BillUpdateRequest request = new BillUpdateRequest();
        request.setBillId(7L);
        request.setImageUrl("");
        service.update("alice", request);
        verify(uploads).unbind("old", "alice", 7L);
        ArgumentCaptor<LambdaUpdateWrapper<Bill>> wrapper = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(bills).update(org.mockito.ArgumentMatchers.isNull(), wrapper.capture());
        assertThat(wrapper.getValue().getSqlSet()).contains("image_url=");
        assertThat(wrapper.getValue().getParamNameValuePairs()).containsValue(null);
    }

    @Test
    void failedInsertLeavesNoOrphanFile() throws Exception {
        when(uploads.insert(any(UploadFile.class))).thenThrow(new IllegalStateException("登记失败"));
        assertThrows(IllegalStateException.class, () -> images.store("alice", file));
        try (var paths = Files.walk(root)) {
            assertThat(paths.filter(Files::isRegularFile)).isEmpty();
        }
    }

    @Test
    void resetRollsBackWithoutDeletingAndDeletesOnlyAfterCommit() {
        Path path = diskPath(images.store("alice", file).url());
        UploadFile record = captureUpload();
        UserServiceImpl users = new UserServiceImpl(List.of(mock(UserDataResetHandler.class)),
                images, mock(ParseResultCache.class));
        when(uploads.lockForReset("alice")).thenReturn(List.of(record));
        when(uploads.markCleaned(1L, "alice")).thenReturn(1);
        transaction.executeWithoutResult(status -> {
            users.reset("alice");
            assertThat(path).exists();
            status.setRollbackOnly();
        });
        assertThat(path).exists();
        transaction.executeWithoutResult(status -> {
            users.reset("alice");
            assertThat(path).exists();
        });
        assertThat(path).doesNotExist();
    }

    @Test
    void expiryDeletesOnlyAfterSuccessfulConditionalUpdate() {
        Path path = diskPath(images.store("alice", file).url());
        UploadFile record = captureUpload();
        when(uploads.findExpired(any())).thenReturn(List.of(record));
        when(uploads.expire(eq(1L), any())).thenReturn(0, 1);
        transaction.executeWithoutResult(status -> images.cleanupExpired());
        assertThat(path).exists();
        transaction.executeWithoutResult(status -> {
            images.cleanupExpired();
            assertThat(path).exists();
        });
        assertThat(path).doesNotExist();
    }

    @Test
    void rejectsInvalidHeaderExtensionOversizeAndTraversal() {
        for (MockMultipartFile invalid : List.of(new MockMultipartFile("file", "x.png", null, new byte[16]),
                new MockMultipartFile("file", "x.txt", null, png),
                new MockMultipartFile("file", "x.png", null, new byte[5 * 1024 * 1024 + 1]))) {
            assertThat(assertThrows(BizException.class, () -> images.store("alice", invalid)).getCode()).isEqualTo(400);
        }
        assertThat(assertThrows(BizException.class, () -> images.readOwnedImage("alice", "/uploads/../x.png"))
                .getCode()).isEqualTo(400);
    }

    private Path diskPath(String url) {
        return root.resolve(url.substring("/uploads/".length()));
    }

    private UploadFile captureUpload() {
        ArgumentCaptor<UploadFile> captor = ArgumentCaptor.forClass(UploadFile.class);
        verify(uploads).insert(captor.capture());
        UploadFile record = captor.getValue();
        record.setId(1L);
        when(uploads.findByPath(record.getFilePath())).thenReturn(record);
        when(uploads.lockByPath(record.getFilePath())).thenReturn(record);
        return record;
    }

    private BillSaveRequest manualBill(String url) {
        DictItemDTO item = new DictItemDTO("FOOD", "餐饮", 0, 1, null, 1, null);
        when(dict.getChannel("CASH")).thenReturn(new DictItemDTO("CASH", "现金", null, 1, null, null, null));
        when(dict.getCategory("FOOD")).thenReturn(item);
        when(bills.insert(any(Bill.class))).thenAnswer(invocation -> {
            invocation.<Bill>getArgument(0).setId(7L);
            return 1;
        });
        BillSaveRequest request = new BillSaveRequest();
        request.setRequestId("manual");
        request.setAmount(BigDecimal.ONE);
        request.setBillType(0);
        request.setRecordDate("2026-01-01");
        request.setCategoryCode("FOOD");
        request.setPayChannelCode("CASH");
        request.setImageUrl(url);
        request.setForce(true);
        return request;
    }
}
