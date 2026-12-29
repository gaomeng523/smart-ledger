package com.smartledger.service;

import com.smartledger.common.exception.BizException;
import com.smartledger.converter.BillConverter;
import com.smartledger.entity.Bill;
import com.smartledger.entity.Category;
import com.smartledger.entity.PayChannel;
import com.smartledger.mapper.CategoryMapper;
import com.smartledger.mapper.PayChannelMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class DictServiceTest {

    private final CategoryMapper categories = mock(CategoryMapper.class);
    private final PayChannelMapper channels = mock(PayChannelMapper.class);
    private final DictService dict = new DictService(categories, channels);

    @BeforeEach
    void setUp() {
        Category parent = new Category();
        parent.setCode("FOOD");
        parent.setName("餐饮");
        parent.setBillType(0);
        Category child = new Category();
        child.setCode("TEA");
        child.setName("奶茶");
        child.setLevel(2);
        child.setParentCode("FOOD");
        child.setBillType(0);
        PayChannel channel = new PayChannel();
        channel.setCode("CASH");
        channel.setName("现金");
        when(categories.selectList(any())).thenReturn(List.of(parent, child));
        when(channels.selectList(any())).thenReturn(List.of(channel));
    }

    @Test
    void immutableSnapshotIsReusedAndEvictedAsOneUnit() {
        var first = dict.snapshot();
        assertThat(dict.categoryNameMap()).isSameAs(first.categoryNames());
        assertThat(dict.categoryParentMap()).isSameAs(first.parents()).containsEntry("TEA", "FOOD");
        assertThat(dict.categoryTree().get(0).getChildren()).containsExactly(dict.getCategory("tea"));
        assertThatThrownBy(() -> first.tree().get(0).getChildren().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> first.categoryNames().clear()).isInstanceOf(UnsupportedOperationException.class);
        verify(categories).selectList(any());
        verify(channels).selectList(any());
        dict.evictAll();
        assertThat(dict.snapshot()).isNotSameAs(first);
    }

    @Test
    void validatesReferencesAndReturnsCanonicalCodes() {
        var refs = new BillReferenceValidator(dict);
        assertThat(refs.channel("cash")).isEqualTo("CASH");
        assertThat(refs.category("FoOd", 0)).isEqualTo("FOOD");
        assertThatThrownBy(() -> refs.category("FOOD", 1)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> refs.category("unknown", null)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> refs.channel("unknown")).isInstanceOf(BizException.class);
    }

    @Test
    void hundredBillsReadSnapshotOnce() {
        var source = spy(dict);
        var bill = new Bill();
        bill.setCategoryCode("tea");
        bill.setPayChannelCode("cash");
        bill.setRecordText("仅详情可见");
        var page = new BillConverter(source).toDTOList(Collections.nCopies(100, bill));
        assertThat(page).hasSize(100);
        assertThat(page.get(0).getCategoryName()).isEqualTo("奶茶");
        assertThat(page.get(0).getPayChannelName()).isEqualTo("现金");
        assertThat(page.get(0).getRecordText()).isNull();
        verify(source).snapshot();
    }
}
