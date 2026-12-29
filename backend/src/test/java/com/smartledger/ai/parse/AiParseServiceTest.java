package com.smartledger.ai.parse;

import com.smartledger.ai.client.DeepSeekClient;
import com.smartledger.ai.dto.DeepSeekResult;
import com.smartledger.ai.rag.RagService;
import com.smartledger.common.exception.BizException;
import com.smartledger.config.AiProperties;
import com.smartledger.dto.request.AliasSaveRequest;
import com.smartledger.dto.request.AliasUpdateRequest;
import com.smartledger.dto.response.AliasResolveDTO;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.dto.response.ParseResultDTO;
import com.smartledger.entity.AliasDict;
import com.smartledger.mapper.AliasDictMapper;
import com.smartledger.service.AiParseLogService;
import com.smartledger.service.BillReferenceValidator;
import com.smartledger.service.DictService;
import com.smartledger.service.ImageStorageService;
import com.smartledger.service.UserDataResetHandler;
import com.smartledger.service.impl.AliasServiceImpl;
import com.smartledger.service.impl.UserServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AiParseServiceTest {

    private final AiProperties config = new AiProperties();
    private final Clock clock = mock(Clock.class);
    private final DictService dict = mock(DictService.class);
    private final AliasDictMapper aliases = mock(AliasDictMapper.class);
    private final ParseResultCache cache = new ParseResultCache(config, clock);
    private final AliasServiceImpl aliasService = new AliasServiceImpl(aliases, dict, new BillReferenceValidator(dict), cache);
    private final DeepSeekClient model = mock(DeepSeekClient.class);

    @Test
    void localRulesHandleQuantityDateAndChannel() {
        when(dict.getChannel("WECHAT")).thenReturn(new DictItemDTO("WECHAT", "微信", null, 1, null, null, null));
        when(dict.getCategory("FOOD_COFFEE")).thenReturn(new DictItemDTO("FOOD_COFFEE", "咖啡", 0, 1, "FOOD", 2, null));
        LocalRuleBillParser parser = new LocalRuleBillParser(dict);
        var result = parser.parse("昨天微信咖啡18元买了2杯", new AliasResolveDTO());
        assertThat(result.getAmount()).isEqualByComparingTo("18");
        assertThat(result.getRecordDate()).isEqualTo(LocalDate.now().minusDays(1).toString());
        assertThat(result.getCategoryCode()).isEqualTo("FOOD_COFFEE");
        assertThat(result.getPayChannelCode()).isEqualTo("WECHAT");
        assertThatThrownBy(() -> parser.parse("咖啡2杯", new AliasResolveDTO())).isInstanceOf(BizException.class);
    }

    @Test
    void separatesDaysAndInvalidatesOnlyAfterAliasCommit() throws Exception {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(Instant.parse("2026-02-28T23:59:59Z"));
        var service = parser();
        String text = "今天午餐20";
        service.parse("u", text);
        service.parse("u", text);
        verify(model).chat(any(), eq(text));
        when(clock.instant()).thenReturn(Instant.parse("2026-03-01T00:00:00Z"));
        service.parse("u", text);
        service.parse("v", text);
        verify(model, times(3)).chat(any(), eq(text));

        AliasDict alias = new AliasDict();
        alias.setId(1L);
        alias.setOpenid("u");
        when(aliases.selectById(1L)).thenReturn(alias);
        when(aliases.edit(any())).thenReturn(1);
        when(dict.getChannel("cash")).thenReturn(new DictItemDTO("CASH", "现金", null, 1, null, null, null));
        AliasUpdateRequest edit = new AliasUpdateRequest();
        edit.setAliasId(1L);
        edit.setTargetType(2);
        edit.setTargetCode("cash");
        edit.setKeyword("午餐");

        // 1. 回滚不丢缓存，提交前的读取仍命中。
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(mock(Connection.class));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.executeWithoutResult(status -> {
            aliasService.update("u", edit);
            status.setRollbackOnly();
        });
        var oldKey = cache.key("u", text);
        tx.executeWithoutResult(status -> {
            aliasService.update("u", edit);
            service.parse("u", text);
            verify(model, times(3)).chat(any(), eq(text));
        });
        // 2. 旧版本回填无效，其他用户不受影响。
        cache.put(oldKey, new ParseResultDTO());
        assertThat(cache.get(oldKey)).isNull();
        assertThat(alias.getTargetCode()).isEqualTo("CASH");
        service.parse("v", text);
        verify(model, times(3)).chat(any(), eq(text));
        service.parse("u", text);
        verify(model, times(4)).chat(any(), eq(text));
    }

    @Test
    void aliasCreateDeleteAndUserResetInvalidateDrafts() throws Exception {
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.instant()).thenReturn(Instant.EPOCH);
        var users = new UserServiceImpl(java.util.List.of(mock(UserDataResetHandler.class)),
                mock(ImageStorageService.class), cache);
        var alias = new AliasDict();
        alias.setOpenid("u");
        when(aliases.selectById(1L)).thenReturn(alias);
        when(aliases.delete(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(1);
        when(dict.getChannel("cash")).thenReturn(new DictItemDTO("CASH", "现金", null, 1, null, null, null));
        AliasSaveRequest add = new AliasSaveRequest();
        add.setTargetType(2);
        add.setTargetCode("cash");
        add.setKeyword("午餐");
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(mock(Connection.class));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        for (Runnable change : java.util.List.<Runnable>of(() -> aliasService.create("u", add),
                () -> aliasService.delete("u", 1L), () -> users.reset("u"))) {
            var key = cache.key("u", "午餐");
            cache.put(key, new ParseResultDTO());
            tx.executeWithoutResult(status -> {
                change.run();
                assertThat(cache.get(key)).isNotNull();
            });
            assertThat(cache.get(key)).isNull();
        }
    }

    @Test
    void rateLimitSeparatesUsersAndScenes() {
        config.setRateLimitPerMinute(1);
        var limiter = new UserRateLimiter(config);
        limiter.check(UserRateLimiter.Scene.PARSE, "u");
        limiter.check(UserRateLimiter.Scene.ASK, "u");
        limiter.check(UserRateLimiter.Scene.PARSE, "v");
        assertThatThrownBy(() -> limiter.check(UserRateLimiter.Scene.PARSE, "u")).isInstanceOf(BizException.class);
    }

    private AiParseService parser() {
        var validator = mock(ParseResultValidator.class);
        var draft = new ParseResultDTO();
        draft.setAmount(BigDecimal.TEN);
        when(validator.normalize(any())).thenReturn(draft);
        when(model.chat(any(), any())).thenReturn(new DeepSeekResult());
        return new AiParseService(config, null, mock(PromptBuilder.class), model, null, validator,
                mock(AiParseLogService.class), aliasService, new LocalRuleBillParser(dict), null,
                mock(RagService.class), cache, new UserRateLimiter(config));
    }
}
