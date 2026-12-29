/**
 * 日历账本（设计稿 02 屏）
 * 月历按日汇总 → 选日看流水 → 消费洞察；搜索 + 高级筛选保留。
 */
const billApi = require('../../../api/bill');
const statApi = require('../../../api/stat');
const request = require('../../../utils/request');
const format = require('../../../utils/format');
const storage = require('../../../utils/storage');
const auth = require('../../../utils/auth');
const categoryIcon = require('../../../utils/category-icon');
const palette = require('../../../utils/palette');
const { BILL_TYPE } = require('../../../config/const');

const WEEK_HEAD = ['一', '二', '三', '四', '五', '六', '日'];

const PAGE_SIZE = 50;

Page({
  data: {
    month: '',
    monthText: '',
    monthNum: 0,
    yearText: '',

    weekHead: WEEK_HEAD,
    cells: [],
    seg: 'out',
    segOptions: [
      { value: 'out', label: '支出' },
      { value: 'in', label: '收入' },
      { value: 'net', label: '结余' }
    ],

    selectedDate: '',
    selectedLabel: '',
    selectedWeek: '',
    selectedTitle: '',
    dayBills: [],
    dayLoading: false,
    dayMore: false,
    dayError: false,
    dayCount: 0,
    daySummary: '',

    monthCount: 0,
    monthOutText: '0.00',
    monthInText: '0.00',

    insightPrefix: '',
    insightHighlight: '',
    insightSuffix: '',

    loading: true,
    error: false,

    // 搜索
    searchMode: false,
    keyword: '',
    searchLoading: false,
    searchMore: false,
    searchError: false,
    searchGroups: [],
    searchTotal: 0,
    /** 搜索态但关键词与筛选条件都为空：展示本月全部账单 */
    searchIdle: false,

    // 筛选
    filterVisible: false,
    filterValue: {},
    filterCount: -1,
    tagSuggestions: []
  },

  /** 按日聚合 { 'yyyy-MM-dd': {expense, income, count} } */
  dayMap: {},

  onLoad() {
    this.setMonth(format.currentMonthStr(), true);
    // 游客态不请求接口
    if (auth.guard()) {
      this.loadTagSuggest();
    }
  },

  onShow() {
    if (typeof this.getTabBar === 'function' && this.getTabBar()) {
      this.getTabBar().setSelected(1);
    }
    // 游客态展示空日历，点「记一笔」等写入动作时再引导登录
    if (!auth.guard()) {
      this.setData({ loading: false });
      return;
    }
    this.loadMonth();
    if (!this.data.tagSuggestions.length) {
      this.loadTagSuggest();
    }

    // 「我的 → 搜索账单」跳转过来时直接进入搜索态
    if (storage.get('pendingBillSearch', 0)) {
      storage.set('pendingBillSearch', 0);
      this.onSearchOpen();
    }
  },

  onPullDownRefresh() {
    this.loadMonth(() => wx.stopPullDownRefresh());
  },

  setMonth(month, initial) {
    const parts = month.split('-');
    this.setData({
      month,
      monthNum: Number(parts[1]),
      yearText: parts[0],
      monthText: parts[0] + '年' + Number(parts[1]) + '月'
    });
    if (!initial) {
      this.setData({
        selectedDate: '',
        searchMode: false,
        keyword: '',
        searchGroups: [],
        searchTotal: 0,
        searchIdle: false
      });
      this.dayPager = null;
      this.searchPager = null;
      this.dayMap = {};
      this.setData({
        cells: [], dayBills: [], dayCount: 0, daySummary: '', selectedTitle: '',
        dayMore: false, dayLoading: false, dayError: false, loading: true, insightPrefix: ''
      });
    }
  },

  /* ---------- 月份切换 ---------- */

  onPrevMonth() {
    this.shiftMonth(-1);
  },

  onNextMonth() {
    this.shiftMonth(1);
  },

  shiftMonth(delta) {
    const parts = this.data.month.split('-');
    const d = new Date(Number(parts[0]), Number(parts[1]) - 1 + delta, 1);
    this.setMonth(format.toMonthStr(d));
    this.loadMonth();
  },

  /* ---------- 数据 ---------- */

  loadMonth(callback) {
    this.setData({ loading: true, error: false });
    const month = this.data.month;
    const loadId = (this.loadId || 0) + 1;
    this.loadId = loadId;
    if (this.data.searchMode) this.doSearch();
    statApi.daily({ month }, { silent: true })
      .then((stat) => {
        if (loadId !== this.loadId) return;
        // 1. 月汇总和日历格子使用同一份数据库聚合结果。
        const map = {};
        stat.days.forEach((day) => {
          map[day.date] = {
            expense: Number(day.expense), income: Number(day.income), count: day.billCount
          };
        });
        this.dayMap = map;
        this.setData({
          loading: false,
          monthCount: stat.billCount,
          monthOutText: format.formatMoney(stat.expense),
          monthInText: format.formatMoney(stat.income)
        });
        this.applySelection(this.data.selectedDate || this.pickSelectedDate());
        this.loadInsight(loadId);
      })
      .catch(() => {
        if (loadId !== this.loadId) return;
        this.setData({ loading: false, error: true });
        request.toast('加载失败，请下拉重试');
      })
      .finally(() => {
        if (callback) callback();
      });
  },

  pickSelectedDate() {
    const today = format.todayStr();
    if (today.indexOf(this.data.month) === 0) {
      return today;
    }
    const dates = Object.keys(this.dayMap).sort();
    return dates.length ? dates[dates.length - 1] : this.data.month + '-01';
  },

  /* ---------- 月历 ---------- */

  buildCells(selectedDate) {
    const parts = this.data.month.split('-');
    const year = Number(parts[0]);
    const monthIndex = Number(parts[1]) - 1;
    const days = new Date(year, monthIndex + 1, 0).getDate();
    const firstWeekday = (new Date(year, monthIndex, 1).getDay() + 6) % 7;
    const today = format.todayStr();
    const seg = this.data.seg;
    const cells = [];

    for (let i = 0; i < firstWeekday; i += 1) {
      cells.push({ key: 'blank' + i, blank: true });
    }

    for (let day = 1; day <= days; day += 1) {
      const date = this.data.month + '-' + format.pad2(day);
      const stat = this.dayMap[date];
      cells.push({
        key: date,
        date,
        day,
        count: stat ? stat.count : 0,
        amountText: this.cellAmount(stat, seg),
        isToday: date === today,
        isSelected: date === selectedDate
      });
    }

    this.setData({ cells });
  },

  cellAmount(stat, seg) {
    if (!stat) {
      return '';
    }
    let value = 0;
    if (seg === 'in') {
      value = stat.income;
    } else if (seg === 'net') {
      value = stat.income - stat.expense;
    } else {
      value = stat.expense;
    }
    if (Math.abs(value) < 0.005) {
      return '';
    }
    const n = Math.abs(value);
    const text = n >= 10000
      ? (n / 10000).toFixed(1) + 'w'
      : (n >= 1000 ? Math.round(n / 100) / 10 + 'k' : String(Math.round(n)));
    return (value < 0 ? '-' : '') + text;
  },

  onSegTap(e) {
    const seg = e.currentTarget.dataset.seg;
    if (seg === this.data.seg) {
      return;
    }
    this.setData({ seg });
    this.buildCells(this.data.selectedDate);
  },

  onDayTap(e) {
    const date = e.currentTarget.dataset.date;
    if (!date) {
      return;
    }
    this.applySelection(date);
  },

  applySelection(date) {
    const stat = this.dayMap[date] || { expense: 0, income: 0, count: 0 };
    const out = stat.expense;
    const inc = stat.income;
    const isToday = date === format.todayStr();
    const dayText = date ? Number(date.split('-')[1]) + '月' + Number(date.split('-')[2]) + '日' : '';
    const week = format.weekdayText(date);
    let daySummary = '';
    if (out > 0) {
      daySummary = '支出 ¥' + format.formatMoney(out);
    } else if (inc > 0) {
      daySummary = '收入 ¥' + format.formatMoney(inc);
    }

    this.setData({
      selectedDate: date,
      selectedLabel: dayText,
      selectedWeek: isToday ? '今天 · ' + week : week,
      selectedTitle: dayText + (isToday ? ' 今天' : '') + (week ? ' · ' + week : ''),
      dayCount: stat.count,
      daySummary,
      dayBills: [],
      dayLoading: false,
      dayMore: false,
      dayError: false
    });
    this.buildCells(date);
    // 2. 只取选中日的明细，翻页不重算日金额或笔数。
    this.dayPager = null;
    if (stat.count) this.startPages('day', { dateStart: date, dateEnd: date });
  },

  startPages(kind, query) {
    this[kind + 'Pager'] = { query, page: 0, pages: 1, loading: false };
    this.loadPage(kind);
  },

  loadPage(kind) {
    const pager = this[kind + 'Pager'];
    if (!pager || pager.loading || pager.page >= pager.pages) return;
    pager.loading = true;
    const page = pager.page + 1;
    const query = Object.assign({}, pager.query, { page, size: PAGE_SIZE });
    this.setData({ [kind + 'Loading']: true, [kind + 'Error']: false });
    billApi.list(query, { silent: true })
      .then((res) => {
        // 3. 切换月份、日期或搜索条件后丢弃旧请求，失败时仍可重试原页。
        if (pager !== this[kind + 'Pager']) return;
        const patch = { [kind + 'Loading']: false, [kind + 'More']: page < res.pages };
        if (kind === 'search') {
          patch.searchTotal = res.total;
          this.appendGroups(patch, res.records);
        } else {
          const offset = this.data.dayBills.length;
          res.records.forEach((record, i) => {
            patch['dayBills[' + (offset + i) + ']'] = this.toRow(record, offset + i);
          });
        }
        this.setData(patch);
        pager.page = page;
        pager.pages = res.pages;
        pager.loading = false;
      })
      .catch(() => {
        if (pager !== this[kind + 'Pager']) return;
        pager.loading = false;
        this.setData({ [kind + 'Loading']: false, [kind + 'Error']: true });
        request.toast('明细加载失败，请重试');
      });
  },

  onLoadMore() {
    this.loadPage(this.data.searchMode ? 'search' : 'day');
  },

  onReachBottom() {
    if (this.data.searchMode ? this.data.searchMore : this.data.dayMore) this.onLoadMore();
  },

  toRow(record, index) {
    const income = Number(record.billType) === BILL_TYPE.INCOME;
    const catColor = palette.colorFor(record.categoryName);
    return {
      billId: record.billId,
      icon: categoryIcon.iconOf({ code: record.categoryCode, icon: record.categoryIcon }),
      name: record.remark || record.categoryName || '未分类',
      meta: [record.categoryName, record.payChannelName].filter(Boolean).join(' · '),
      amountText: (income ? '+' : '-') + '¥' + format.formatMoney(record.amount),
      income,
      catColor,
      catBg: palette.rgba(catColor, 0.15),
      tint: index % 3
    };
  },

  /* ---------- 消费洞察 ---------- */

  loadInsight(loadId) {
    this.setData({ insightPrefix: '', insightHighlight: '', insightSuffix: '' });
    if (!this.data.monthCount) return;
    statApi.category(this.data.month, BILL_TYPE.EXPENSE, { silent: true })
      .then((res) => {
        if (loadId !== this.loadId) return;
        const items = (res && res.items) || [];
        if (!items.length) {
          return;
        }
        const top = items[0];
        const ratio = Number(top.ratio) || 0;
        const ratioText = Math.round(ratio * 100) + '%';
        const prevMonth = this.prevMonth();
        statApi.category(prevMonth, BILL_TYPE.EXPENSE, { silent: true })
          .then((prevRes) => {
            if (loadId !== this.loadId) return;
            const prev = ((prevRes && prevRes.items) || [])
              .find((it) => it.categoryCode === top.categoryCode);
            if (prev && Number(prev.amount) > 0) {
              const delta = (Number(top.amount) - Number(prev.amount)) / Number(prev.amount);
              if (Math.abs(delta) >= 0.03) {
                this.setData({
                  insightPrefix: '本月' + top.categoryName + '共 ¥' + format.formatMoney(top.amount) + '，比上月',
                  insightHighlight: (delta < 0 ? '少 ' : '多 ') + Math.round(Math.abs(delta) * 100) + '%',
                  insightSuffix: '。'
                });
                return;
              }
            }
            this.setData({
              insightPrefix: '本月' + top.categoryName + '支出 ¥' + format.formatMoney(top.amount),
              insightHighlight: '占 ' + ratioText,
              insightSuffix: '，是支出最多的分类。'
            });
          })
          .catch(() => {
            if (loadId !== this.loadId) return;
            this.setData({
              insightPrefix: '本月' + top.categoryName + '支出 ¥' + format.formatMoney(top.amount),
              insightHighlight: '占 ' + ratioText,
              insightSuffix: '。'
            });
          });
      })
      .catch(() => {});
  },

  prevMonth() {
    const parts = this.data.month.split('-');
    const d = new Date(Number(parts[0]), Number(parts[1]) - 2, 1);
    return format.toMonthStr(d);
  },

  /** 统一日期格式：11月12日 · 周四 */
  dateLabel(date) {
    if (!date) {
      return '';
    }
    const parts = date.split('-');
    const weekday = format.weekdayText(date);
    return Number(parts[1]) + '月' + Number(parts[2]) + '日' + (weekday ? ' · ' + weekday : '');
  },

  /* ---------- 搜索 / 筛选 ---------- */

  onSearchOpen() {
    this.setData({
      searchMode: true,
      keyword: '',
      searchGroups: [],
      searchTotal: 0,
      searchIdle: true
    });
    this.doSearch();
  },

  onSearchClose() {
    this.searchPager = null;
    this.setData({
      searchMode: false,
      keyword: '',
      searchGroups: [],
      searchTotal: 0,
      searchIdle: false
    });
  },

  onKeywordInput(e) {
    const keyword = e.detail.value || '';
    this.setData({ keyword });
    // 清空关键词且无其它筛选时，回到本月全部账单
    if (this.isSearchIdle()) {
      this.doSearch();
    }
  },

  onKeywordConfirm() {
    this.doSearch();
  },

  doSearch() {
    this.setData({
      searchIdle: this.isSearchIdle(), searchGroups: [], searchTotal: 0, searchMore: false
    });
    this.startPages('search', this.buildQuery(1, PAGE_SIZE));
  },

  /** 关键词与所有筛选条件是否都为空 */
  isSearchIdle() {
    const keyword = (this.data.keyword || '').trim();
    return !keyword && !this.hasFilter();
  },

  hasFilter() {
    const f = this.data.filterValue || {};
    return !!(f.amountMin || f.amountMax || f.dateStart || f.dateEnd ||
      (f.tags && f.tags.length) || (f.source !== '' && f.source !== undefined && f.source !== null));
  },

  buildQuery(page, size, filter) {
    const f = filter || this.data.filterValue || {};
    const query = { page, size, month: this.data.month };
    const keyword = (this.data.keyword || '').trim();
    if (keyword) {
      query.keyword = keyword;
    }
    ['amountMin', 'amountMax', 'dateStart', 'dateEnd'].forEach((k) => {
      if (f[k] !== '' && f[k] !== undefined && f[k] !== null) {
        query[k] = k === 'dateStart' || k === 'dateEnd' ? f[k] : Number(f[k]);
      }
    });
    if (f.source !== '' && f.source !== undefined && f.source !== null) {
      query.source = Number(f.source);
    }
    if (f.tags && f.tags.length) {
      query.tag = f.tags.join(',');
    }
    return query;
  },

  /** 跨页同一天追加到末组，只传输新增的明细。 */
  appendGroups(patch, records) {
    const groups = this.data.searchGroups;
    let index = groups.length - 1;
    const last = groups[index];
    let group;
    let offset = last ? last.items.length : 0;
    records.forEach((record) => {
      const date = record.recordDate;
      if (last && last.date === date) {
        patch['searchGroups[' + index + '].items[' + offset + ']'] = this.toRow(record, offset);
        offset += 1;
        return;
      }
      if (!group || group.date !== date) {
        group = { date, label: this.dateLabel(date), items: [] };
        index += 1;
        patch['searchGroups[' + index + ']'] = group;
      }
      group.items.push(this.toRow(record, group.items.length));
    });
  },

  onFilterOpen() {
    this.setData({ filterVisible: true, filterCount: -1 });
    this.requestFilterCount();
  },

  onFilterClose() {
    this.setData({ filterVisible: false });
  },

  onFilterChange(e) {
    this.filterDraft = e.detail || {};
    if (this._countTimer) {
      clearTimeout(this._countTimer);
    }
    this._countTimer = setTimeout(() => {
      this._countTimer = null;
      this.requestFilterCount();
    }, 320);
  },

  onFilterConfirm(e) {
    this.setData({ filterVisible: false, filterValue: e.detail || {} });
    this.doSearch();
  },

  onFilterReset() {
    this.setData({ filterValue: {}, filterVisible: false });
    this.doSearch();
  },

  requestFilterCount() {
    billApi.list(this.buildQuery(1, 1, this.filterDraft || {}), { silent: true })
      .then((res) => this.setData({ filterCount: (res && res.total) || 0 }))
      .catch(() => this.setData({ filterCount: -1 }));
  },

  loadTagSuggest() {
    billApi.tagSuggest({ silent: true })
      .then((res) => this.setData({ tagSuggestions: (res && res.tags) || [] }))
      .catch(() => {});
  },

  /* ---------- 跳转 ---------- */

  onBillTap(e) {
    const billId = e.currentTarget.dataset.id;
    if (!billId) {
      return;
    }
    wx.navigateTo({ url: '/pages/bill/detail/detail?billId=' + billId });
  },

  onRetry() {
    this.loadMonth();
  }
});
