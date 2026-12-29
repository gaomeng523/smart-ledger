package com.smartledger.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.smartledger.dto.response.CategoryNodeDTO;
import com.smartledger.dto.response.DictItemDTO;
import com.smartledger.dto.response.DictResponse;
import com.smartledger.entity.Category;
import com.smartledger.entity.PayChannel;
import com.smartledger.mapper.CategoryMapper;
import com.smartledger.mapper.PayChannelMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 字典服务：分类与渠道。变化频率低，使用本地 Caffeine 缓存 10 分钟。
 * 分类为两级结构：一级分类（level=1）下挂二级分类（level=2，parentCode 指向一级）。
 */
@Service
@RequiredArgsConstructor
public class DictService {

    private static final String ALL_KEY = "all";

    private final CategoryMapper categoryMapper;
    private final PayChannelMapper payChannelMapper;

    private final Cache<String, Snapshot> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(10))
            .maximumSize(1)
            .build();

    /** 列表、树及索引同时发布，嵌套节点也不可修改。 */
    public record Snapshot(List<DictItemDTO> channels, List<DictItemDTO> categories,
                           List<CategoryNodeDTO> tree, Map<String, DictItemDTO> channelIndex,
                           Map<String, DictItemDTO> categoryIndex, Map<String, String> channelNames,
                           Map<String, String> categoryNames, Map<String, String> parents) {
    }

    public Snapshot snapshot() {
        return cache.get(ALL_KEY, key -> loadSnapshot());
    }

    private Snapshot loadSnapshot() {
        // 1. 统一读取启用项，保留原有字典顺序。
        List<DictItemDTO> channels = payChannelMapper.selectList(new LambdaQueryWrapper<PayChannel>()
                        .eq(PayChannel::getStatus, 1).orderByAsc(PayChannel::getSortNo)).stream()
                .map(c -> new DictItemDTO(c.getCode(), c.getName(), null, c.getSortNo(), null, null, null))
                .toList();
        List<DictItemDTO> categories = categoryMapper.selectList(new LambdaQueryWrapper<Category>()
                        .eq(Category::getStatus, 1).orderByAsc(Category::getBillType)
                        .orderByAsc(Category::getLevel).orderByAsc(Category::getSortNo)).stream()
                .map(c -> new DictItemDTO(c.getCode(), c.getName(), c.getBillType(), c.getSortNo(),
                        c.getParentCode(), c.getLevel() == null ? 1 : c.getLevel(), c.getIcon()))
                .toList();

        // 2. 树和各类映射每个缓存周期只构建一次。
        Map<String, List<DictItemDTO>> children = categories.stream().filter(item -> !isLevel1(item))
                .filter(item -> item.getParentCode() != null)
                .collect(Collectors.groupingBy(DictItemDTO::getParentCode, Collectors.toUnmodifiableList()));
        List<CategoryNodeDTO> tree = categories.stream().filter(this::isLevel1)
                .map(item -> new CategoryNodeDTO(item.getCode(), item.getName(), item.getBillType(), item.getIcon(),
                        children.getOrDefault(item.getCode(), List.of()))).toList();
        return new Snapshot(channels, categories, tree, index(channels, Function.identity()),
                index(categories, Function.identity()), index(channels, DictItemDTO::getName),
                index(categories, DictItemDTO::getName),
                index(categories, item -> item.getParentCode() == null ? item.getCode() : item.getParentCode()));
    }

    private <T> Map<String, T> index(List<DictItemDTO> items, Function<DictItemDTO, T> value) {
        Map<String, T> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        items.forEach(item -> result.putIfAbsent(item.getCode(), value.apply(item)));
        return Collections.unmodifiableMap(result);
    }

    public List<DictItemDTO> listChannels() {
        return snapshot().channels();
    }

    public List<DictItemDTO> listCategories() {
        return snapshot().categories();
    }

    public List<CategoryNodeDTO> categoryTree() {
        return snapshot().tree();
    }

    public Map<String, String> categoryParentMap() {
        return snapshot().parents();
    }

    public DictResponse getAll() {
        Snapshot current = snapshot();
        DictResponse response = new DictResponse();
        response.setChannels(current.channels());
        response.setCategories(current.categories());
        response.setCategoryTree(current.tree());
        return response;
    }

    public Map<String, String> channelNameMap() {
        return snapshot().channelNames();
    }

    public Map<String, String> categoryNameMap() {
        return snapshot().categoryNames();
    }

    public String channelName(String code) {
        return code == null ? null : channelNameMap().getOrDefault(code, code);
    }

    public String categoryName(String code) {
        return code == null ? null : categoryNameMap().getOrDefault(code, code);
    }

    public DictItemDTO getChannel(String code) {
        return code == null ? null : snapshot().channelIndex().get(code);
    }

    public DictItemDTO getCategory(String code) {
        return code == null ? null : snapshot().categoryIndex().get(code);
    }

    /** 按名称或编码匹配渠道，用于 AI 结果归一化 */
    public DictItemDTO matchChannel(String nameOrCode) {
        if (nameOrCode == null || nameOrCode.isBlank()) {
            return null;
        }
        String target = nameOrCode.trim();
        Function<DictItemDTO, Boolean> hit = item ->
                target.equals(item.getName()) || target.equalsIgnoreCase(item.getCode());
        return listChannels().stream().filter(hit::apply).findFirst().orElse(null);
    }

    /**
     * 按名称或编码匹配指定收支类型下的分类，用于 AI 结果归一化。
     * 先精确匹配；未命中再做包含匹配，优先二级分类、其次名称更长者，
     * 这样「买菜」能落到「买菜食材」，而不会落到一级「买菜餐饮」。
     */
    public DictItemDTO matchCategory(String nameOrCode, Integer billType) {
        if (nameOrCode == null || nameOrCode.isBlank()) {
            return null;
        }
        String target = nameOrCode.trim();
        List<DictItemDTO> candidates = listCategories().stream()
                .filter(item -> billType == null || billType.equals(item.getBillType()))
                .collect(Collectors.toList());

        DictItemDTO exact = candidates.stream()
                .filter(item -> target.equals(item.getName()) || target.equalsIgnoreCase(item.getCode()))
                .findFirst()
                .orElse(null);
        if (exact != null) {
            return exact;
        }

        return candidates.stream()
                .filter(item -> target.contains(item.getName()) || item.getName().contains(target))
                .max(Comparator.comparingInt(item -> item.getName().length() * 2 + (isLevel1(item) ? 0 : 1)))
                .orElse(null);
    }

    /** 清空缓存（字典维护后调用） */
    public void evictAll() {
        cache.invalidateAll();
    }

    private boolean isLevel1(DictItemDTO item) {
        return item.getLevel() == null || item.getLevel() == 1;
    }
}
